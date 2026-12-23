use meshcore_protocol::{
    airtime::{lora_airtime_ms, neighbour_search_ms, reply_budget_ms, sealed_bytes, trace_budget_ms, AirtimeRadio, ReplySize, ReplyWay},
    bytes::{from_hex, path_byte_length, path_hash_count, to_hex},
    codes::*,
    commands,
    frames::{decode_frame, read_access_list, read_avg_min_max, read_neighbours, read_node_stats, read_owner_info, Frame},
    framing::{frame_for_stream, StreamFrameDecoder},
    group::{channel_hash, group_text_payload, heard_group_text_payload, relays_audible},
    identity::{private_key_fault, public_key_of, sign_with, PrivateKeyFault},
    lpp::{decode_lpp, lpp_type_name, LppReading},
    mcrs::{encode_send_peer_data_body, has_mcrs_cap, is_meshcore_rs_version, mcrs_board_name, read_mcrs_info, read_peer_data_frame, read_peer_data_sent, BOARD_HELTEC_V4, CAP_PEER_DATA, CAP_WIFI, ROLE_COMPANION, SUB_INFO, SUB_SEND_PEER_DATA, SUB_SYNC_PEER_DATA},
    packet::{parse_advert, parse_raw_packet, PAYLOAD_TYPE_GROUP_TEXT, ROUTE_TYPE_FLOOD},
    peer::{
        delivery_entry_key, delivery_entry_value, delivery_of, echo_entry_key, echo_entry_value,
        echoes_of, is_meta_entry_key, parse_delivery_key, parse_echo_key, peer_entry,
        peer_entry_max_value_len, peer_keep, peer_saved, peer_saved_meta, read_mark_of,
        read_mark_value, text_hash, PeerDelivery, PeerEcho, PeerSide, ReadMark,
    },
    push::{encode_thresholds, read_pushed, read_subscribe_answer, subscribe_request, unsubscribe_request, PushThreshold, PushableType},
    reaction::{crockford, decode_reaction, direct_reaction_text, encode_reaction, looks_like_emoji, message_hash, parse_direct_reaction, parse_text_reaction, Reaction},
    region::{read_region_list, region_key, region_name, regions_request, UNSCOPED},
};

#[test]
fn bytes_hex_and_path_math() {
    assert_eq!(to_hex(&[0x00, 0xab, 0xff]), "00abff");
    assert_eq!(from_hex("0x00ABff").unwrap(), vec![0x00, 0xab, 0xff]);
    assert!(from_hex("abc").is_err());
    assert_eq!(path_hash_count(0x41), 1);
    assert_eq!(path_byte_length(0x41), 2);
    assert_eq!(path_byte_length(0x83), 9);
}

#[test]
fn stream_framing_roundtrip_and_resync() {
    let payload = vec![CMD_DEVICE_QUERY, APP_PROTOCOL_VERSION];
    let framed = frame_for_stream(&payload).unwrap();
    assert_eq!(framed, vec![b'<', 2, 0, CMD_DEVICE_QUERY, APP_PROTOCOL_VERSION]);

    let mut dec = StreamFrameDecoder::new();
    let mut wire = b"boot banner\r\n".to_vec();
    wire.extend_from_slice(&[b'>', 2, 0, RESP_OK, 0x42]);
    let frames = dec.push(&wire, 100);
    assert_eq!(frames, vec![vec![RESP_OK, 0x42]]);

    // Partial frame times out after 1000ms and resyncs on next frame.
    assert!(dec.push(&[b'>', 5, 0, 1, 2], 200).is_empty());
    let frames = dec.push(&[b'>', 1, 0, RESP_NO_MORE_MESSAGES], 1300);
    assert_eq!(frames, vec![vec![RESP_NO_MORE_MESSAGES]]);
}

#[test]
fn airtime_matches_semtech_formula() {
    let radio = AirtimeRadio {
        bandwidth_hz: 62_500.0,
        spreading_factor: 7,
        coding_rate: 5,
    };
    let toa = lora_airtime_ms(40, radio);
    assert!(toa > 100.0 && toa < 300.0, "unexpected toa: {toa}");
    assert_eq!(sealed_bytes(1), 20);
    assert_eq!(sealed_bytes(16), 20);
    assert_eq!(sealed_bytes(17), 36);
    assert!(trace_budget_ms(2, 1, radio) > 1500.0);
    assert!(
        reply_budget_ms(
            ReplyWay { hops: 2, hash_size: 1, flood: true },
            ReplySize { ask_bytes: 20, answer_bytes: 48, hold_ms: 500.0 },
            radio,
        ) > 2000.0
    );
    assert!(neighbour_search_ms(radio) <= 60_000.0);
}

#[test]
fn region_names_keys_and_list() {
    assert_eq!(region_name("  ##EU-West-1 "), Some("eu-west-1".into()));
    assert_eq!(region_name("bad space"), None);
    let k1 = region_key("eu");
    let k2 = region_key("#eu");
    assert_eq!(k1, k2);
    assert_eq!(regions_request(), vec![0x01, 0x00]);
    let mut raw = 1_700_000_000u32.to_le_bytes().to_vec();
    raw.extend_from_slice(b"*, #omsk, siberia, omsk\0trailing");
    assert_eq!(read_region_list(&raw), vec![UNSCOPED, "omsk", "siberia"]);
}

#[test]
fn identity_ed25519_public_key_and_sign() {
    let mut priv_key = [0u8; 64];
    priv_key[0] = 0x08;
    priv_key[31] = 0x40;
    priv_key[32..64].fill(0x5a);
    let pk = public_key_of(&priv_key).unwrap();
    assert_eq!(pk.len(), 32);
    let sig1 = sign_with(&priv_key, b"hello meshcore").unwrap();
    let sig2 = sign_with(&priv_key, b"hello meshcore").unwrap();
    assert_eq!(sig1, sig2);

    let bad_shape = [0u8; 64];
    assert_eq!(private_key_fault(&bad_shape), Some(PrivateKeyFault::Shape));
}

#[test]
fn group_encryption_is_deterministic() {
    let secret = [0x8b, 0x33, 0x87, 0xe9, 0xc5, 0xcd, 0xea, 0x6a, 0xc9, 0xe5, 0xed, 0xba, 0xa1, 0x15, 0xcd, 0x72];
    assert_eq!(channel_hash(&secret), 0x11);
    let p1 = group_text_payload(&secret, 1_700_000_000, "Alice", "hello");
    let p2 = heard_group_text_payload(&secret, 1_700_000_000, 0, "Alice: hello");
    assert_eq!(p1, p2);
    assert!(relays_audible("Alice", "hello"));
}

#[test]
fn reactions_roundtrip_and_text_parse() {
    let hash = message_hash("Alice: hello", 1_700_000_000);
    let encoded = encode_reaction(&Reaction {
        target: hash.to_vec(),
        emoji: "👍".into(),
        by: "Bob".into(),
        stamp: 1_700_000_010,
    })
    .unwrap();
    let decoded = decode_reaction(&encoded).unwrap();
    assert_eq!(decoded.emoji, "👍");
    assert_eq!(decoded.by, "Bob");
    assert_eq!(decoded.stamp, 1_700_000_010);
    assert_eq!(decoded.target, hash);

    let text = format!("@[Alice]👍\n{}", crockford(&hash));
    let parsed = parse_text_reaction(&text).unwrap();
    assert_eq!(parsed.to, "Alice");
    assert_eq!(parsed.emoji, "👍");
    assert_eq!(parsed.target, hash);

    let dm = direct_reaction_text("🔥", &hash);
    let dm_parsed = parse_direct_reaction(&dm).unwrap();
    assert_eq!(dm_parsed.emoji, "🔥");
    assert_eq!(dm_parsed.target, hash);

    assert!(looks_like_emoji("👍"));
    assert!(!looks_like_emoji("Ok"));
}

#[test]
fn lpp_and_push_decode() {
    // ch 1, temp 23.4C (0x00ea), ch 1, voltage -0.16V (0xfff0)
    let raw = [1, 0x67, 0x00, 0xea, 1, 0x74, 0xff, 0xf0, 0, 0];
    let readings = decode_lpp(&raw);
    assert_eq!(
        readings,
        vec![
            LppReading::Temperature { channel: 1, celsius: 23.4 },
            LppReading::Voltage { channel: 1, volts: -0.16 },
        ]
    );
    assert_eq!(lpp_type_name(0x67), "temperature");

    let req = subscribe_request(
        42,
        3600.0,
        &[PushThreshold {
            channel: 1,
            kind: PushableType::Temperature,
            delta: 0.5,
        }],
    )
    .unwrap();
    assert_eq!(req[0], REQ_SUBSCRIBE);
    assert_eq!(unsubscribe_request(), vec![REQ_UNSUBSCRIBE]);
    let ans = read_subscribe_answer(&[0x10, 0x0e, 0, 0, b'o', b'm', b's', b'k', 0]);
    assert_eq!(ans.secs, 3600);
    assert_eq!(ans.region.as_deref(), Some("omsk"));
    let mut pushed = 1234u32.to_le_bytes().to_vec();
    pushed.extend_from_slice(&raw);
    let p = read_pushed(&pushed).unwrap();
    assert_eq!(p.time, 1234);
    assert_eq!(p.readings.len(), 2);
    assert!(encode_thresholds(&[]).unwrap().is_empty());
}

#[test]
fn mcrs_and_frames_decode() {
    assert!(is_meshcore_rs_version(Some("v1.17.1-rs")));
    assert_eq!(mcrs_board_name(BOARD_HELTEC_V4), Some("heltec-v4"));
    let mut info_raw = vec![SUB_INFO, 2, BOARD_HELTEC_V4, ROLE_COMPANION];
    info_raw.extend_from_slice(&123u32.to_le_bytes());
    info_raw.extend_from_slice(&(CAP_WIFI | CAP_PEER_DATA).to_le_bytes());
    info_raw.push(5);
    info_raw.extend_from_slice(b"0.9.0");
    let info = read_mcrs_info(&info_raw).unwrap();
    assert_eq!(info.product_version, "0.9.0");
    assert!(has_mcrs_cap(Some(&info), CAP_PEER_DATA));
    assert!(info.has_feature(meshcore_protocol::mcrs::FEAT_PEER_DATA, 1));

    // MCEP v4 wire format (versioned feature list, no legacy u32 caps on wire)
    let mut v4_raw = vec![SUB_INFO, 4, BOARD_HELTEC_V4, ROLE_COMPANION];
    v4_raw.extend_from_slice(&42u32.to_le_bytes());
    v4_raw.push(11);
    v4_raw.extend_from_slice(b"ommesh-fw 1");
    v4_raw.push(3); // 3 features
    v4_raw.extend_from_slice(&[
        meshcore_protocol::mcrs::FEAT_PEER_DATA, 1,
        meshcore_protocol::mcrs::FEAT_ALERTS, 1,
        meshcore_protocol::mcrs::FEAT_ALERT_PIEZO, 1,
    ]);
    let v4 = read_mcrs_info(&v4_raw).unwrap();
    assert_eq!(v4.version, 4);
    assert_eq!(v4.counter, 42);
    assert_eq!(v4.product_version, "ommesh-fw 1");
    assert_eq!(v4.features.len(), 3);
    assert!(v4.has_feature(meshcore_protocol::mcrs::FEAT_ALERTS, 1));
    assert!(v4.has_feature(meshcore_protocol::mcrs::FEAT_ALERT_PIEZO, 1));
    assert!(!v4.has_feature(meshcore_protocol::mcrs::FEAT_ALERT_EXT_LED, 1));
    assert!(has_mcrs_cap(Some(&v4), CAP_PEER_DATA));

    let body = encode_send_peer_data_body(&[1, 2, 3, 4, 5, 6], 256, &[9, 8], 0, 1000).unwrap();
    assert_eq!(body.len(), 1 + 4 + 6 + 2 + 2);
    let sent = read_peer_data_sent(&[SUB_SEND_PEER_DATA, 1, 10, 0, 0, 0, 20, 0, 0, 0]).unwrap();
    assert!(sent.flood);
    assert_eq!(sent.ack_tag, 10);

    let mut pd = vec![SUB_SYNC_PEER_DATA, 24, 1, 2, 3, 4, 5, 6, 0xff];
    pd.extend_from_slice(&1000u32.to_le_bytes());
    pd.extend_from_slice(&256u16.to_le_bytes());
    pd.push(2);
    pd.extend_from_slice(&[0xaa, 0xbb]);
    let pdf = read_peer_data_frame(&pd).unwrap();
    assert_eq!(pdf.snr, 6.0);
    assert_eq!(pdf.hops, None);
    assert_eq!(pdf.payload, vec![0xaa, 0xbb]);

    // Frames decode
    assert_eq!(decode_frame(&[RESP_OK]), Frame::Ok);
    assert_eq!(decode_frame(&[RESP_ERR, ERR_NOT_FOUND]), Frame::Err { code: ERR_NOT_FOUND });
    assert_eq!(decode_frame(&[PEER, PEER_HELLO, 2, 1]), Frame::PeerHello { version: 2, side: PeerSide::Computer });
    assert_eq!(decode_frame(&[]), Frame::Unknown { code: -1, raw: vec![] });

    let owner = read_owner_info(b"v1.17\nNode\nOwner\nLine2");
    assert_eq!(owner.firmware, "v1.17");
    assert_eq!(owner.name, "Node");
    assert_eq!(owner.owner, "Owner\nLine2");

    assert!(read_node_stats(&[0u8; 48], false).is_some());
    assert!(read_neighbours(&[0, 0, 0, 0], 6).unwrap().neighbours.is_empty());
    assert!(read_access_list(&[0u8; 7]).is_empty());
    assert_eq!(read_avg_min_max(&[1, 0, 0, 0]).unwrap().time, 1);

    let cmd = commands::send_channel_text_message(0, "hi", 100, Some("Alice")).unwrap();
    assert_eq!(cmd[0], CMD_SEND_CHANNEL_TXT_MSG);
}

#[test]
fn packet_and_peer_helpers() {
    let raw_pkt = vec![(PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD, 2, 0xaa, 0xbb, 0x11, 0x22];
    let pkt = parse_raw_packet(&raw_pkt).unwrap();
    assert!(pkt.flood);
    assert_eq!(pkt.path, vec!["aa", "bb"]);
    assert_eq!(pkt.payload, vec![0x11, 0x22]);

    let mut adv = vec![0x11u8; 32];
    adv.extend_from_slice(&1_700_000_000u32.to_le_bytes());
    adv.extend_from_slice(&[0u8; 64]);
    adv.push(0x80 | ADV_TYPE_REPEATER);
    adv.extend_from_slice(b"Hill");
    let parsed_adv = parse_advert(&adv).unwrap();
    assert_eq!(parsed_adv.name, "Hill");
    assert_eq!(parsed_adv.kind, ADV_TYPE_REPEATER);

    assert_eq!(peer_keep(), vec![PEER, PEER_KEEP, KEEP_MIRRORS | KEEP_META]);
    assert_eq!(peer_saved(3, 1).len(), 10);
    assert_eq!(peer_saved_meta(3, 1, 0).len(), 10);
    assert_eq!(peer_saved_meta(3, 1, 2).len(), 14);
    assert_eq!(peer_entry("r:ch:0", &[1, 2]).unwrap()[0], PEER);
    let mark = ReadMark { timestamp: 123, hash: text_hash("hi") };
    assert_eq!(read_mark_of(&read_mark_value(mark)), Some(mark));

    // Echo peer entry roundtrip (0-hop direct, 1-byte, 2-byte, 3-byte hashes, negative SNR).
    let full_contact = format!("c:{}", "ab".repeat(32));
    let ch_key = echo_entry_key(true, "ch:0", 1_760_000_123, text_hash("hello mesh"));
    assert!(is_meta_entry_key(&ch_key));
    assert!(!is_meta_entry_key("r:ch:0"));
    assert!(!is_meta_entry_key("s:theme"));
    let parsed_ch = parse_echo_key(&ch_key).unwrap();
    assert!(parsed_ch.outgoing);
    assert_eq!(parsed_ch.conversation, "ch:0");
    assert_eq!(parsed_ch.timestamp, 1_760_000_123);
    assert_eq!(parsed_ch.hash, text_hash("hello mesh"));

    let dm_key = echo_entry_key(false, &full_contact, 1_760_000_456, text_hash("dm"));
    let parsed_dm = parse_echo_key(&dm_key).unwrap();
    assert!(!parsed_dm.outgoing);
    assert_eq!(parsed_dm.conversation, "c:abababababab");

    let echoes = vec![
        PeerEcho { path: vec![], snr: 12.25 },
        PeerEcho { path: vec!["79".into()], snr: -4.5 },
        PeerEcho { path: vec!["7932".into(), "abcd".into()], snr: 8.75 },
        PeerEcho { path: vec!["112233".into()], snr: 0.0 },
    ];
    let val = echo_entry_value(&echoes, peer_entry_max_value_len(&ch_key));
    assert!(3 + ch_key.len() + val.len() <= MAX_FRAME_SIZE);
    assert_eq!(echoes_of(&val), Some(echoes));

    // When echoes overflow max_bytes, 1-hop direct repeaters are prioritized over multi-hop chains.
    let overflow = vec![
        PeerEcho { path: vec!["aa".into(), "bb".into(), "cc".into(), "dd".into()], snr: 1.0 },
        PeerEcho { path: vec!["11".into()], snr: 9.0 },
        PeerEcho { path: vec!["22".into()], snr: 6.5 },
    ];
    let tight = echo_entry_value(&overflow, 1 + 3 + 3);
    let kept = echoes_of(&tight).unwrap();
    assert_eq!(kept.len(), 2);
    assert_eq!(kept[0].path, vec!["11"]);
    assert_eq!(kept[1].path, vec!["22"]);

    // DM delivery entry roundtrip (direct route, 0-hop route, flood without route).
    let d_key = delivery_entry_key(&full_contact, 1_760_000_789, text_hash("ping"));
    assert!(is_meta_entry_key(&d_key));
    let parsed_d = parse_delivery_key(&d_key).unwrap();
    assert_eq!(parsed_d.conversation, "c:abababababab");
    assert_eq!(parsed_d.timestamp, 1_760_000_789);
    assert_eq!(parsed_d.hash, text_hash("ping"));

    for delivery in [
        PeerDelivery {
            delivered: true,
            flood: false,
            round_trip_ms: Some(1450),
            route: Some(vec!["aa".into(), "bb".into()]),
        },
        PeerDelivery {
            delivered: true,
            flood: false,
            round_trip_ms: Some(320),
            route: Some(vec![]),
        },
        PeerDelivery {
            delivered: true,
            flood: true,
            round_trip_ms: None,
            route: None,
        },
    ] {
        let encoded = delivery_entry_value(&delivery);
        assert!(3 + d_key.len() + encoded.len() <= MAX_FRAME_SIZE);
        assert_eq!(delivery_of(&encoded), Some(delivery));
    }
}

#[test]
fn device_query_mcrs_probe_recognizes_only_expected_firmware_hints() {
    use meshcore_protocol::mcrs::should_probe_mcrs_info;
    for version in [
        "v1.17.1-rs",
        "v1.18.0-rs ",
        "ommesh-fw",
        "ommesh-fw 1",
        "ommesh-fw D325",
        "ommesh-fw D328",
        "ommesh-fw-D328",
        "Ommesh-FW D328",
        "ommesh-fw D320-rs",
        "ommesh-fw D320LBTW-r",
        "ommesh-fw D320LBTWXY",
    ] {
        assert!(is_meshcore_rs_version(Some(version)), "{version}");
        assert!(should_probe_mcrs_info(version), "{version}");
    }
    for version in [
        "",
        "v1.17.1",
        "v1.18.0",
        "v1.18.0-81dbae5",
        "MeshCore v1.19",
        "MeshCore D320LBTW-r",
        "ommesh-fwfoo",
        "custom ommesh-fw D325",
    ] {
        assert!(!is_meshcore_rs_version(Some(version)), "{version}");
        assert!(!should_probe_mcrs_info(version), "{version}");
    }
}
