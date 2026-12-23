use meshcore_protocol::bytes::ByteWriter;
use meshcore_protocol::codes::*;
use meshcore_session::{
    channel_conversation, contact_conversation, prefix_conversation, MeshSession, MessageDirection,
    MessageStatus, SessionEffect, SessionStatus,
};

fn build_self_info(name: &str, pub_key: &[u8; 32]) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_SELF_INFO)
        .u8(ADV_TYPE_CHAT)
        .i8(20)
        .i8(22)
        .bytes(pub_key)
        .i32(55_000_000)
        .i32(73_000_000)
        .u8(0)
        .u8(0)
        .u8(0)
        .u8(0)
        .u32(869_525)
        .u32(250_000)
        .u8(11)
        .u8(5)
        .string(name);
    w.into_bytes()
}

fn build_device_info(max_channels: u8) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_DEVICE_INFO)
        .u8(8) // firmware_ver_code
        .u8(50) // max_contacts / 2 -> 100
        .u8(max_channels)
        .u32(123456)
        .fixed_string("2026-11-20", 12)
        .fixed_string("Heltec V4", 40)
        .fixed_string("v1.18.0", 20);
    w.into_bytes()
}

fn build_contact_frame(code: u8, name: &str, pub_key: &[u8; 32], kind: u8) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(code)
        .bytes(pub_key)
        .u8(kind)
        .u8(0)
        .u8(OUT_PATH_UNKNOWN)
        .zeros(MAX_PATH_SIZE)
        .fixed_string(name, 32)
        .u32(1_730_000_000)
        .i32(55_010_000)
        .i32(73_020_000)
        .u32(1_730_000_010);
    w.into_bytes()
}

fn build_channel_info(index: u8, name: &str, secret: &[u8; 16]) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_CHANNEL_INFO)
        .u8(index)
        .fixed_string(name, 32)
        .bytes(secret);
    w.into_bytes()
}

fn build_batt(mv: u16) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_BATT_AND_STORAGE).u16(mv).u32(12).u32(512);
    w.into_bytes()
}

fn sent_frames(effects: &[SessionEffect]) -> Vec<(u64, Vec<u8>)> {
    effects
        .iter()
        .filter_map(|e| match e {
            SessionEffect::SendFrame { write_id, bytes } => Some((*write_id, bytes.clone())),
            _ => None,
        })
        .collect()
}

fn ack_writes(session: &mut MeshSession, effects: &[SessionEffect], now_ms: i64) -> Vec<SessionEffect> {
    let mut out = Vec::new();
    for (write_id, _) in sent_frames(effects) {
        out.extend(session.on_write_done(write_id, true, None, now_ms));
    }
    out
}

fn complete_handshake(session: &mut MeshSession, now_ms: i64) {
    handshake_with_channel_key(session, now_ms, &[0x8b; 16]);
}

fn handshake_with_channel_key(
    session: &mut MeshSession,
    now_ms: i64,
    key: &[u8; 16],
) -> Vec<SessionEffect> {
    handshake_with_info(session, now_ms, key, None)
}

fn handshake_with_info(
    session: &mut MeshSession,
    now_ms: i64,
    key: &[u8; 16],
    info: Option<&[u8]>,
) -> Vec<SessionEffect> {
    let self_key = [0x11u8; 32];
    let alice_key = [0xAAu8; 32];

    let eff = session.connect(now_ms);
    let sends = sent_frames(&eff);
    assert_eq!(sends.len(), 1);
    assert_eq!(sends[0].1[0], CMD_APP_START);
    ack_writes(session, &eff, now_ms);

    // SelfInfo -> queues deviceQuery, setDeviceTime, getContacts, getBattAndStorage
    let eff = session.on_frame(&build_self_info("MyRadio", &self_key), now_ms);
    assert_eq!(session.status(), SessionStatus::Syncing);
    let sends = sent_frames(&eff);
    assert_eq!(sends[0].1[0], CMD_DEVICE_QUERY);
    ack_writes(session, &eff, now_ms);

    // DeviceInfo (2 channels) -> queues getChannel(0..2) + syncNextMessage
    let mut device = build_device_info(2);
    if info.is_some() {
        let version = b"ommesh-fw D336";
        let start = device.len() - 20;
        device[start..].fill(0);
        device[start..start + version.len()].copy_from_slice(version);
    }
    let eff = session.on_frame(&device, now_ms);
    let sends = sent_frames(&eff);
    assert_eq!(sends[0].1[0], CMD_SET_DEVICE_TIME);
    ack_writes(session, &eff, now_ms);

    // RESP_OK for setDeviceTime -> pumps getContacts
    let eff = session.on_frame(&[RESP_OK], now_ms);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_CONTACTS);
    ack_writes(session, &eff, now_ms);

    // Contacts stream: Start, Contact(Alice), EndOfContacts -> pumps getBattAndStorage
    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now_ms);
    session.on_frame(
        &build_contact_frame(RESP_CONTACT, "Alice", &alice_key, ADV_TYPE_CHAT),
        now_ms,
    );
    let mut end = ByteWriter::new();
    end.u8(RESP_END_OF_CONTACTS).u32(1_730_000_010);
    let eff = session.on_frame(&end.into_bytes(), now_ms);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_BATT_AND_STORAGE);
    ack_writes(session, &eff, now_ms);

    // Battery -> pumps getDefaultFloodScope
    let eff = session.on_frame(&build_batt(4120), now_ms);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_DEFAULT_FLOOD_SCOPE);
    ack_writes(session, &eff, now_ms);

    // DefaultFloodScope (none) -> pumps getChannel(0)
    let mut eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0], now_ms);
    if let Some(reply) = info {
        assert_eq!(sent_frames(&eff)[0].1, [CMD_MCRS, MCRS_SUB_INFO]);
        ack_writes(session, &eff, now_ms);
        eff = session.on_frame(reply, now_ms);
    }
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_CHANNEL);
    ack_writes(session, &eff, now_ms);

    // Channel 0 ("Public") -> pumps getChannel(1)
    let eff = session.on_frame(&build_channel_info(0, "Public", key), now_ms);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_CHANNEL);
    ack_writes(session, &eff, now_ms);

    // Channel 1 (empty) -> pumps syncNextMessage and becomes Ready
    let eff = session.on_frame(&build_channel_info(1, "", &[0u8; 16]), now_ms);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SYNC_NEXT_MESSAGE);
    ack_writes(session, &eff, now_ms);

    // NoMoreMessages
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now_ms);
    assert_eq!(session.status(), SessionStatus::Ready);
    eff
}

#[test]
fn app_start_rejection_is_typed_and_scoped_to_one_connection() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    let effects = session.connect(now);
    ack_writes(&mut session, &effects, now);
    session.on_frame(&[RESP_ERR, ERR_UNSUPPORTED_CMD], now + 1);
    assert_eq!(session.status(), SessionStatus::Disconnected);
    let meta = serde_json::to_value(session.meta_snapshot()).unwrap();
    assert_eq!(meta["appStartErrorCode"], ERR_UNSUPPORTED_CMD);
    assert_eq!(meta["error"], "appStart: unsupported command");
    let effects = session.connect(now + 2);
    ack_writes(&mut session, &effects, now + 2);
    let fresh = serde_json::to_value(session.meta_snapshot()).unwrap();
    assert!(fresh.get("appStartErrorCode").is_none());
    session.on_frame(&[RESP_ERR, 4], now + 3);
    let other = serde_json::to_value(session.meta_snapshot()).unwrap();
    assert_eq!(other["appStartErrorCode"], 4);
}

#[test]
fn handshake_becomes_ready_after_clock_sync_before_contacts_and_channels() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    let self_key = [0x11u8; 32];

    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    assert_eq!(session.status(), SessionStatus::Connecting);

    let eff = session.on_frame(&build_self_info("MyRadio", &self_key), now);
    ack_writes(&mut session, &eff, now);
    assert_eq!(session.status(), SessionStatus::Syncing);

    let eff = session.on_frame(&build_device_info(32), now);
    ack_writes(&mut session, &eff, now);
    assert_eq!(session.status(), SessionStatus::Syncing);

    // Once setDeviceTime answers OK, the link is online and usable even while contacts and
    // 32 channel slots are still streaming in the background over BLE.
    let eff = session.on_frame(&[RESP_OK], now);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_CONTACTS);
    assert_eq!(session.status(), SessionStatus::Ready);
}

#[test]
fn handshake_populates_self_contacts_channels_and_battery() {
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, 1_730_000_500_000);

    let snap = session.snapshot();
    assert_eq!(snap.status, SessionStatus::Ready);
    assert_eq!(snap.self_info.as_ref().unwrap().name, "MyRadio");
    assert_eq!(snap.battery.unwrap().battery_mv, 4120);
    assert_eq!(snap.contacts.len(), 1);
    assert_eq!(snap.contacts[0].name, "Alice");
    assert_eq!(snap.channels.len(), 1);
    assert_eq!(snap.channels[0].name, "Public");
}

#[test]
fn incoming_messages_update_unread_and_focus_clears() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    // Radio signals waiting messages
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SYNC_NEXT_MESSAGE);
    ack_writes(&mut session, &eff, now);

    // Direct message from Alice (prefix 0xAA * 6)
    let mut dm = ByteWriter::new();
    dm.u8(RESP_CONTACT_MSG_RECV_V3)
        .i8(28) // +7.0 dB
        .u8(0)
        .u8(0)
        .bytes(&[0xAAu8; 6])
        .u8(0) // direct
        .u8(TXT_TYPE_PLAIN)
        .u32(1_730_000_600)
        .string("Hello from LoRa!");
    let eff = session.on_frame(&dm.into_bytes(), now + 100);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SYNC_NEXT_MESSAGE);
    ack_writes(&mut session, &eff, now + 100);

    // Channel 0 message
    let mut ch = ByteWriter::new();
    ch.u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(16) // +4.0 dB
        .u8(0)
        .u8(0)
        .u8(0) // channel 0
        .u8(2) // 2 hops
        .u8(TXT_TYPE_PLAIN)
        .u32(1_730_000_610)
        .string("Bob: Testing Public");
    let eff = session.on_frame(&ch.into_bytes(), now + 200);
    ack_writes(&mut session, &eff, now + 200);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 300);

    let alice_conv = contact_conversation(&"aa".repeat(32));
    let ch0 = channel_conversation(0);
    let snap = session.snapshot();
    assert_eq!(snap.unread.get(&alice_conv), Some(&1));
    assert_eq!(snap.unread.get(&ch0), Some(&1));
    assert_eq!(snap.messages[&alice_conv][0].text, "Hello from LoRa!");
    assert_eq!(snap.messages[&ch0][0].sender_name.as_deref(), Some("Bob"));
    assert_eq!(snap.messages[&ch0][0].text, "Testing Public");

    // Focus Alice -> clears unread
    session.focus(Some(alice_conv.clone()));
    let snap = session.snapshot();
    assert_eq!(snap.unread.get(&alice_conv), None);
    assert_eq!(snap.unread.get(&ch0), Some(&1));
}

#[test]
fn send_direct_transitions_sending_sent_delivered() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let alice_hex = "aa".repeat(32);
    let eff = session.send_direct(&alice_hex, "Ping!", now + 1000);
    let sends = sent_frames(&eff);
    assert_eq!(sends.len(), 1);
    assert_eq!(sends[0].1[0], CMD_SEND_TXT_MSG);
    ack_writes(&mut session, &eff, now + 1000);

    let conv = contact_conversation(&alice_hex);
    assert_eq!(session.snapshot().messages[&conv][0].status, MessageStatus::Sending);

    // RESP_SENT with ack_tag = 0x12345678
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x1234_5678).u32(2500);
    session.on_frame(&sent.into_bytes(), now + 1100);
    let msg = &session.snapshot().messages[&conv][0];
    assert_eq!(msg.status, MessageStatus::Sent);
    assert_eq!(msg.ack_tag, Some(0x1234_5678));

    // PUSH_SEND_CONFIRMED
    let mut conf = ByteWriter::new();
    conf.u8(PUSH_SEND_CONFIRMED).u32(0x1234_5678).u32(480);
    let conf = conf.into_bytes();
    session.on_frame(&conf, now + 1580);
    let msg = &session.snapshot().messages[&conv][0];
    assert_eq!(msg.status, MessageStatus::Delivered);
    assert_eq!(msg.round_trip_ms, Some(480));
    assert_eq!(msg.direction, MessageDirection::Out);
    let repeat = session.on_frame(&conf, now + 1600);
    assert!(!repeat.iter().any(|e| matches!(e, SessionEffect::MessageUpdated { .. })));
    assert_eq!(session.snapshot().messages[&conv][0].round_trip_ms, Some(480));
}

#[test]
fn send_while_disconnected_marks_failed_and_new_advert_updates_contacts() {
    let mut session = MeshSession::new("Ommesh");
    let alice_hex = "aa".repeat(32);
    session.send_direct(&alice_hex, "Offline test", 1_730_000_000_000);
    let conv = contact_conversation(&alice_hex);
    assert_eq!(session.snapshot().messages[&conv][0].status, MessageStatus::Failed);

    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);
    let rpt_key = [0xBBu8; 32];
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Tower-1", &rpt_key, ADV_TYPE_REPEATER),
        now + 500,
    );
    let snap = session.snapshot();
    assert!(snap.contacts.iter().any(|c| c.name == "Tower-1" && c.kind == ADV_TYPE_REPEATER));
}

#[test]
fn restore_clears_stale_focus_and_fails_interrupted_sending_messages() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let alice_hex = "aa".repeat(32);
    let conv = contact_conversation(&alice_hex);
    session.focus(Some(conv.clone()));
    let eff = session.send_direct(&alice_hex, "Mid-flight", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    assert_eq!(session.snapshot().messages[&conv][0].status, MessageStatus::Sending);
    assert_eq!(session.snapshot().focused.as_deref(), Some(conv.as_str()));

    let saved = session.snapshot();
    let mut restored = MeshSession::new("Ommesh");
    restored.restore(saved);
    let snap = restored.snapshot();
    assert_eq!(snap.focused, None);
    assert_eq!(snap.messages[&conv][0].status, MessageStatus::Failed);
    assert!(snap.messages[&conv][0].error.is_some());
}

#[test]
fn new_advert_reconciles_prefix_conversation_into_full_contact() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let charlie_key = [0xCCu8; 32];
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 100);
    ack_writes(&mut session, &eff, now + 100);

    let mut dm = ByteWriter::new();
    dm.u8(RESP_CONTACT_MSG_RECV_V3)
        .i8(20)
        .u8(0)
        .u8(0)
        .bytes(&charlie_key[..6])
        .u8(0)
        .u8(TXT_TYPE_PLAIN)
        .u32(1_730_000_700)
        .string("From unknown sender");
    let eff = session.on_frame(&dm.into_bytes(), now + 150);
    ack_writes(&mut session, &eff, now + 150);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 200);

    let prefix_conv = meshcore_session::prefix_conversation(&"cc".repeat(6));
    assert_eq!(session.snapshot().messages[&prefix_conv].len(), 1);
    assert_eq!(session.snapshot().unread.get(&prefix_conv), Some(&1));

    // Charlie's advert arrives later -> messages & unread migrate to c:<full_key>
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Charlie", &charlie_key, ADV_TYPE_CHAT),
        now + 300,
    );
    let full_conv = contact_conversation(&"cc".repeat(32));
    let snap = session.snapshot();
    assert!(!snap.messages.contains_key(&prefix_conv));
    assert!(!snap.unread.contains_key(&prefix_conv));
    assert_eq!(snap.messages[&full_conv].len(), 1);
    assert_eq!(snap.messages[&full_conv][0].sender_name.as_deref(), Some("Charlie"));
    assert_eq!(snap.messages[&full_conv][0].conversation, full_conv);
    assert_eq!(snap.unread.get(&full_conv), Some(&1));
}

#[test]
fn msg_waiting_during_connecting_does_not_race_ahead_of_contacts() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    // Push arrives while still in Connecting (before RESP_SELF_INFO)
    let push_eff = session.on_frame(&[PUSH_MSG_WAITING], now + 5);
    assert!(sent_frames(&push_eff).is_empty());
}

fn ack_inbox_read(session: &mut MeshSession, effects: &[SessionEffect], now: i64) -> u64 {
    let frames = sent_frames(effects);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1, vec![CMD_SYNC_NEXT_MESSAGE]);
    ack_writes(session, effects, now)
        .into_iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis: 8_000 } => Some(timer_id),
            _ => None,
        })
        .expect("inbox response timer")
}

#[test]
fn msg_waiting_burst_racing_an_empty_reply_triggers_one_extra_read() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let first = session.on_frame(&[PUSH_MSG_WAITING], now + 1);
    ack_inbox_read(&mut session, &first, now + 2);

    // Android can deliver the notifications and the older empty reply in one batch.
    let check = session.on_frames_batch(
        &[vec![PUSH_MSG_WAITING], vec![PUSH_MSG_WAITING], vec![RESP_NO_MORE_MESSAGES]],
        now + 3,
    );
    ack_inbox_read(&mut session, &check, now + 4);
    assert!(sent_frames(&session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 5)).is_empty());
}

#[test]
fn msg_waiting_during_a_message_read_is_satisfied_by_the_normal_continuation() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let first = session.on_frame(&[PUSH_MSG_WAITING], now + 1);
    ack_inbox_read(&mut session, &first, now + 2);
    assert!(sent_frames(&session.on_frame(&[PUSH_MSG_WAITING], now + 3)).is_empty());
    let message = build_channel_msg_v3(0, 1_730_000_500, "Alice: hello");
    let next = session.on_frame(&message, now + 4);
    ack_inbox_read(&mut session, &next, now + 5);
    assert!(sent_frames(&session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 6)).is_empty());
    let snap = session.snapshot();
    assert_eq!(snap.messages["ch:0"].len(), 1);
    assert_eq!(snap.messages["ch:0"][0].text, "hello");
}

#[test]
fn msg_waiting_survives_one_inbox_timeout_without_starting_a_poll_loop() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let first = session.on_frame(&[PUSH_MSG_WAITING], now + 1);
    let timer = ack_inbox_read(&mut session, &first, now + 2);
    assert!(sent_frames(&session.on_frame(&[PUSH_MSG_WAITING], now + 3)).is_empty());
    let check = session.on_timeout(timer, now + 8_002);
    let second_timer = ack_inbox_read(&mut session, &check, now + 8_003);
    assert!(sent_frames(&session.on_timeout(second_timer, now + 16_003)).is_empty());
    let fresh = session.on_frame(&[PUSH_MSG_WAITING], now + 16_004);
    ack_inbox_read(&mut session, &fresh, now + 16_005);
}

#[test]
fn msg_waiting_deferred_check_does_not_survive_disconnect() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let first = session.on_frame(&[PUSH_MSG_WAITING], now + 1);
    let old_timer = ack_inbox_read(&mut session, &first, now + 2);
    assert!(sent_frames(&session.on_frame(&[PUSH_MSG_WAITING], now + 3)).is_empty());
    assert!(sent_frames(&session.disconnect(None, now + 4)).is_empty());
    assert!(sent_frames(&session.on_frame(&[PUSH_MSG_WAITING], now + 5)).is_empty());
    let ready = handshake_with_channel_key(&mut session, now + 6, &[0x8b; 16]);
    assert!(sent_frames(&ready).is_empty());
    assert!(sent_frames(&session.on_timeout(old_timer, now + 8_002)).is_empty());
}

#[test]
fn remove_contact_preserves_local_chat_history() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let alice_hex = "aa".repeat(32);
    let conv = contact_conversation(&alice_hex);
    let eff = session.send_direct(&alice_hex, "Keep my history", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x1122_3344).u32(1500);
    session.on_frame(&sent.into_bytes(), now + 110);
    assert_eq!(session.snapshot().messages[&conv].len(), 1);

    let eff = session.remove_contact(&alice_hex, now + 200);
    ack_writes(&mut session, &eff, now + 200);
    session.on_frame(&[RESP_OK], now + 210);

    let snap = session.snapshot();
    assert!(!snap.contacts.iter().any(|c| c.public_key == alice_hex));
    assert_eq!(snap.messages[&conv].len(), 1);
    assert_eq!(snap.messages[&conv][0].text, "Keep my history");
}

#[test]
fn channel_reaction_updates_message_and_tracks_unread() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let ch_conv = channel_conversation(0);
    let eff = session.send_channel(0, "Hello mesh", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);
    let msg_id = session.snapshot().messages[&ch_conv][0].id.clone();

    let eff = session.send_reaction(&ch_conv, &msg_id, "🔥", now + 200);
    let sends = sent_frames(&eff);
    assert!(!sends.is_empty());
    assert_eq!(sends[0].1[0], CMD_SEND_CHANNEL_DATA);
    ack_writes(&mut session, &eff, now + 200);

    let snap = session.snapshot();
    assert_eq!(snap.messages[&ch_conv][0].reactions.len(), 1);
    assert_eq!(snap.messages[&ch_conv][0].reactions[0].emoji, "🔥");
}

#[test]
fn favourite_toggle_and_own_cli_console_work() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let alice_hex = "aa".repeat(32);
    let eff = session.set_contact_favourite(&alice_hex, true, now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);
    let alice = session
        .snapshot()
        .contacts
        .into_iter()
        .find(|c| c.public_key == alice_hex)
        .unwrap();
    assert_ne!(alice.flags & 0x01, 0);

    let eff = session.run_own_cli("ver", now + 200);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_RUN_CLI_COMMAND);
    ack_writes(&mut session, &eff, now + 200);
    let mut reply = ByteWriter::new();
    reply.u8(RESP_CLI_REPLY).string("v1.18.0-test");
    session.on_frame(&reply.into_bytes(), now + 210);
    let snap = session.snapshot();
    assert_eq!(snap.own_console.len(), 1);
    assert_eq!(snap.own_console[0].reply.as_deref(), Some("v1.18.0-test"));
}

#[test]
fn restore_backup_merges_messages() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);
    let alice_hex = "aa".repeat(32);
    let conv = contact_conversation(&alice_hex);
    let eff = session.send_direct(&alice_hex, "From backup", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    let backup = session.snapshot();

    let mut fresh = MeshSession::new("Ommesh");
    complete_handshake(&mut fresh, now + 1000);
    fresh.restore_backup(backup);
    assert_eq!(fresh.snapshot().messages[&conv].len(), 1);
    assert_eq!(fresh.snapshot().messages[&conv][0].text, "From backup");
}

#[test]
fn who_hears_sorts_by_heard_us_and_add_heard_uses_direct_zero_advert() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    // Ask repeaters only (`1 << ADV_TYPE_REPEATER` = 0x04)
    let eff = session.send_node_discover(1 << ADV_TYPE_REPEATER, now + 100);
    let sent = sent_frames(&eff);
    assert_eq!(sent.len(), 1);
    assert_eq!(sent[0].1[0], CMD_SEND_CONTROL_DATA);
    assert_eq!(sent[0].1[2], 1 << ADV_TYPE_REPEATER);
    let tag_bytes = [sent[0].1[3], sent[0].1[4], sent[0].1[5], sent[0].1[6]];
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);

    // Repeater A: heardUs = -2.0 dB (q4 = -8), heardThem = +10.0 dB (q4 = 40)
    let rep_a = [0x22u8; 32];
    let mut f_a = vec![PUSH_CONTROL_DATA, 40u8, (-80i8) as u8, 0];
    f_a.push(CTL_NODE_DISCOVER_RESP | ADV_TYPE_REPEATER);
    f_a.push((-8i8) as u8);
    f_a.extend_from_slice(&tag_bytes);
    f_a.extend_from_slice(&rep_a);
    session.on_frame(&f_a, now + 150);

    // Repeater B: heardUs = +6.0 dB (q4 = 24), heardThem = +1.0 dB (q4 = 4)
    let rep_b = [0x33u8; 32];
    let mut f_b = vec![PUSH_CONTROL_DATA, 4u8, (-92i8) as u8, 0];
    f_b.push(CTL_NODE_DISCOVER_RESP | ADV_TYPE_REPEATER);
    f_b.push(24u8);
    f_b.extend_from_slice(&tag_bytes);
    f_b.extend_from_slice(&rep_b);
    session.on_frame(&f_b, now + 180);

    // Stop listening; late response C should be ignored.
    session.stop_node_discover();
    let rep_c = [0x44u8; 32];
    let mut f_c = vec![PUSH_CONTROL_DATA, 48u8, (-70i8) as u8, 0];
    f_c.push(CTL_NODE_DISCOVER_RESP | ADV_TYPE_REPEATER);
    f_c.push(48u8);
    f_c.extend_from_slice(&tag_bytes);
    f_c.extend_from_slice(&rep_c);
    session.on_frame(&f_c, now + 220);

    let hits = session.snapshot().discovered_nodes;
    assert_eq!(hits.len(), 2);
    // Must be sorted by `snr_in` (`heardUs`): rep_b (+6.0 dB) before rep_a (-2.0 dB).
    assert_eq!(hits[0].key_hex, "33".repeat(32));
    assert!((hits[0].snr_in - 6.0).abs() < 0.01);
    assert!((hits[0].snr_out - 1.0).abs() < 0.01);
    assert_eq!(hits[1].key_hex, "22".repeat(32));

    // Adding an unknown repeater via `add_heard_contact` writes direct route (0), empty name, last_advert=0.
    let eff = session.add_heard_contact(&"33".repeat(32), ADV_TYPE_REPEATER, now + 300);
    ack_writes(&mut session, &eff, now + 300);
    session.on_frame(&[RESP_OK], now + 310);
    let added = session
        .snapshot()
        .contacts
        .into_iter()
        .find(|c| c.public_key == "33".repeat(32))
        .expect("repeater added");
    assert_eq!(added.kind, ADV_TYPE_REPEATER);
    assert_eq!(added.out_path_len, 0);
    assert_eq!(added.name, "");
    assert_eq!(added.last_advert, 0);
}

#[test]
fn who_hears_listen_timer_rate_limit_and_error() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    // 1. Asking sets listening=true, starts a 10s timer on RESP_OK, and expires cleanly on timeout.
    let eff = session.send_node_discover(1 << ADV_TYPE_REPEATER, now + 100);
    assert!(eff.iter().any(|e| matches!(e, SessionEffect::MetaChanged)));
    let snap = session.snapshot();
    assert!(snap.who_hears.listening);
    assert_eq!(snap.who_hears.at_ms, Some(now + 100));
    assert_eq!(snap.who_hears.asks, vec![now + 100]);
    ack_writes(&mut session, &eff, now + 100);

    let ok_eff = session.on_frame(&[RESP_OK], now + 120);
    let listen_timer = ok_eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 10_000 => Some(*timer_id),
            _ => None,
        })
        .expect("10s listen timer scheduled");

    // Duplicate ask while already listening is ignored.
    assert!(session.send_node_discover(1 << ADV_TYPE_REPEATER, now + 500).is_empty());

    let done_eff = session.on_timeout(listen_timer, now + 10_120);
    assert!(done_eff.iter().any(|e| matches!(e, SessionEffect::MetaChanged)));
    assert!(!session.snapshot().who_hears.listening);

    // 2. Three more asks fill the 4-in-2-minutes budget; a 5th ask inside 120s is rejected.
    for i in 1..4i64 {
        let t = now + i * 20_000;
        let e = session.send_node_discover(1 << ADV_TYPE_REPEATER, t);
        assert_eq!(sent_frames(&e).len(), 1);
        ack_writes(&mut session, &e, t);
        let ok = session.on_frame(&[RESP_OK], t + 10);
        let tid = ok
            .iter()
            .find_map(|ev| match ev {
                SessionEffect::SetTimer { timer_id, millis } if *millis == 10_000 => Some(*timer_id),
                _ => None,
            })
            .expect("listen timer");
        session.on_timeout(tid, t + 10_010);
    }
    assert_eq!(session.snapshot().who_hears.asks.len(), 4);
    assert!(
        session
            .send_node_discover(1 << ADV_TYPE_REPEATER, now + 90_000)
            .is_empty(),
        "5th ask inside 2-minute window must be rate-limited"
    );

    // Once the first ask (now + 100) ages past 120s, asking works again; radio refusal records error.
    let t5 = now + 120_200;
    let e5 = session.send_node_discover(1 << ADV_TYPE_REPEATER, t5);
    assert_eq!(sent_frames(&e5).len(), 1);
    ack_writes(&mut session, &e5, t5);
    session.on_frame(&[RESP_ERR, 0x01], t5 + 20);
    let snap5 = session.snapshot();
    assert!(!snap5.who_hears.listening);
    assert!(snap5.who_hears.error.is_some());
}

#[test]
fn channel_reaction_wire_format_replace_toggle_and_rollback() {
    use meshcore_protocol::reaction::{decode_reaction, message_hash};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let ch_conv = channel_conversation(0);
    let eff = session.send_channel(0, "Hello mesh", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);
    let msg = session.snapshot().messages[&ch_conv][0].clone();
    let expected_hash = message_hash(&msg.text, msg.timestamp);

    // 1. Add reaction 👍
    let eff1 = session.send_reaction(&ch_conv, &msg.id, "👍", now + 200);
    let sends1 = sent_frames(&eff1);
    assert_eq!(sends1.len(), 1);
    assert_eq!(sends1[0].1[0], CMD_SEND_CHANNEL_DATA);
    assert_eq!(sends1[0].1[1], 0); // channel 0
    assert_eq!(sends1[0].1[2], 0xff); // flood
    let dtype = u16::from_le_bytes([sends1[0].1[3], sends1[0].1[4]]);
    assert_eq!(dtype, REACTION_DATA_TYPE);
    let decoded1 = decode_reaction(&sends1[0].1[5..]).expect("valid datagram");
    assert_eq!(decoded1.target, expected_hash.to_vec());
    assert_eq!(decoded1.emoji, "👍");
    assert_eq!(decoded1.by, "MyRadio");
    ack_writes(&mut session, &eff1, now + 200);
    session.on_frame(&[RESP_OK], now + 210);

    // 2. Replace with ❤️ in the SAME second -> monotonic stamp + replaces 👍
    let eff2 = session.send_reaction(&ch_conv, &msg.id, "❤️", now + 250);
    let sends2 = sent_frames(&eff2);
    let decoded2 = decode_reaction(&sends2[0].1[5..]).expect("valid datagram");
    assert_eq!(decoded2.emoji, "❤️");
    assert!(decoded2.stamp > decoded1.stamp, "stamp must advance monotonically");
    ack_writes(&mut session, &eff2, now + 250);
    session.on_frame(&[RESP_OK], now + 260);

    let snap = session.snapshot();
    assert_eq!(snap.messages[&ch_conv][0].reactions.len(), 1);
    assert_eq!(snap.messages[&ch_conv][0].reactions[0].emoji, "❤️");
    assert!(snap.messages[&ch_conv][0].reactions[0].mine);

    // 3. Toggle ❤️ off -> empty emoji on wire
    let eff3 = session.send_reaction(&ch_conv, &msg.id, "❤️", now + 300);
    let sends3 = sent_frames(&eff3);
    let decoded3 = decode_reaction(&sends3[0].1[5..]).expect("valid removal datagram");
    assert_eq!(decoded3.emoji, "");
    assert!(decoded3.stamp > decoded2.stamp);
    ack_writes(&mut session, &eff3, now + 300);
    session.on_frame(&[RESP_OK], now + 310);
    assert!(session.snapshot().messages[&ch_conv][0].reactions.is_empty());

    // 4. Radio error rolls back local reaction
    let eff4 = session.send_reaction(&ch_conv, &msg.id, "🔥", now + 400);
    ack_writes(&mut session, &eff4, now + 400);
    assert_eq!(session.snapshot().messages[&ch_conv][0].reactions.len(), 1);
    session.on_frame(&[RESP_ERR, 1], now + 410);
    assert!(
        session.snapshot().messages[&ch_conv][0].reactions.is_empty(),
        "failed send must roll back reaction"
    );
}

#[test]
fn failed_reaction_change_rolls_back_only_own_reaction_and_keeps_others() {
    use meshcore_protocol::reaction::{encode_reaction, message_hash, Reaction};

    let now = 1_750_000_000_000i64;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let ch_conv = channel_conversation(0);

    // Send a channel message so we have a message to react to.
    let eff = session.send_channel(0, "hello everyone", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);
    let msg = session.snapshot().messages[&ch_conv][0].clone();
    let hash = message_hash(&msg.text, msg.timestamp);

    let make_ch_reaction = |by: &str, emoji: &str, stamp: u32| {
        let payload = encode_reaction(&Reaction {
            target: hash.to_vec(),
            emoji: emoji.into(),
            by: by.into(),
            stamp,
        })
        .unwrap();
        let mut w = ByteWriter::new();
        w.u8(RESP_CHANNEL_DATA_RECV)
            .i8(24)
            .u8(0)
            .u8(0)
            .u8(0)
            .u8(1)
            .u16(REACTION_DATA_TYPE)
            .u8(payload.len() as u8)
            .bytes(&payload);
        w.into_bytes()
    };

    // Bob reacts first via normal inbox drain.
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 150);
    ack_writes(&mut session, &eff, now + 150);
    let eff = session.on_frame(&make_ch_reaction("Bob", "🔥", 1_750_000_001), now + 160);
    ack_writes(&mut session, &eff, now + 160);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 170);

    // We put 👍 and it succeeds.
    let eff1 = session.send_reaction(&ch_conv, &msg.id, "👍", now + 200);
    ack_writes(&mut session, &eff1, now + 200);
    session.on_frame(&[RESP_OK], now + 210);

    // Radio signals an incoming message is waiting; while SyncNextMessage is in flight,
    // user changes 👍 -> ❤️ (queued behind SyncNextMessage).
    let eff_wait = session.on_frame(&[PUSH_MSG_WAITING], now + 290);
    ack_writes(&mut session, &eff_wait, now + 290);
    let eff2 = session.send_reaction(&ch_conv, &msg.id, "❤️", now + 300);
    ack_writes(&mut session, &eff2, now + 300);

    // Carol's reaction 😂 arrives before our SendReaction runs and fails!
    let eff_carol = session.on_frame(&make_ch_reaction("Carol", "😂", 1_750_000_002), now + 320);
    ack_writes(&mut session, &eff_carol, now + 320);
    let eff_done = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 330);
    ack_writes(&mut session, &eff_done, now + 330);

    // Now our SendReaction frame is in flight and the radio rejects it -> must restore 👍
    // WITHOUT wiping Bob's 🔥 or Carol's 😂 (#144).
    session.on_frame(&[RESP_ERR, 1], now + 350);

    let reactions = &session.snapshot().messages[&ch_conv][0].reactions;
    let summary: Vec<(&str, &str, bool)> = reactions
        .iter()
        .map(|r| (r.by.as_str(), r.emoji.as_str(), r.mine))
        .collect();
    assert!(
        summary.contains(&("Bob", "🔥", false)),
        "Bob's reaction must survive rollback: {summary:?}"
    );
    assert!(
        summary.contains(&("Carol", "😂", false)),
        "Carol's in-flight reaction must survive rollback: {summary:?}"
    );
    assert!(
        summary.contains(&("MyRadio", "👍", true)),
        "Our previous reaction must be restored: {summary:?}"
    );
    assert_eq!(summary.len(), 3);
}

#[test]
fn direct_reaction_uses_cli_data_both_ways_and_pending_reaction_adopts() {
    use meshcore_protocol::reaction::{
        direct_reaction_text, encode_reaction, message_hash, parse_direct_reaction, Reaction,
    };

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    let alice_hex = "aa".repeat(32);
    let dm_conv = contact_conversation(&alice_hex);
    let eff = session.send_direct(&alice_hex, "Ping from native", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    // Firmware replies RESP_SENT
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x11223344).u32(1000);
    session.on_frame(&sent.into_bytes(), now + 110);
    let msg = session.snapshot().messages[&dm_conv][0].clone();
    let expected_hash = message_hash(&msg.text, msg.timestamp);

    // 1. Outgoing DM reaction MUST use TXT_TYPE_CLI_DATA
    let eff = session.send_reaction(&dm_conv, &msg.id, "🎉", now + 200);
    let sends = sent_frames(&eff);
    assert_eq!(sends.len(), 1);
    assert_eq!(sends[0].1[0], CMD_SEND_TXT_MSG);
    assert_eq!(sends[0].1[1], TXT_TYPE_CLI_DATA);
    let body = std::str::from_utf8(&sends[0].1[13..]).expect("utf8 body");
    let parsed = parse_direct_reaction(body).expect("valid direct reaction body");
    assert_eq!(parsed.emoji, "🎉");
    assert_eq!(parsed.target, expected_hash.to_vec());
    ack_writes(&mut session, &eff, now + 200);
    let mut sent_cli = ByteWriter::new();
    sent_cli.u8(RESP_SENT).u8(0).u32(0).u32(1000);
    session.on_frame(&sent_cli.into_bytes(), now + 210);

    // 2. Incoming DM reaction from Alice via TXT_TYPE_CLI_DATA lands on message, NOT console
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 300);
    ack_writes(&mut session, &eff, now + 300);
    let mut dm_react = ByteWriter::new();
    dm_react
        .u8(RESP_CONTACT_MSG_RECV_V3)
        .i8(20)
        .u8(0)
        .u8(0)
        .bytes(&[0xAAu8; 6])
        .u8(0)
        .u8(TXT_TYPE_CLI_DATA)
        .u32(((now + 300) / 1000) as u32)
        .string(&direct_reaction_text("💯", &expected_hash));
    let eff = session.on_frame(&dm_react.into_bytes(), now + 310);
    ack_writes(&mut session, &eff, now + 310);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 320);

    let snap = session.snapshot();
    assert!(snap.consoles.get(&alice_hex).is_none(), "DM reaction must not pollute CLI console");
    assert_eq!(snap.messages[&dm_conv][0].reactions.len(), 2);
    assert!(snap.messages[&dm_conv][0]
        .reactions
        .iter()
        .any(|r| r.by == "Alice" && r.emoji == "💯" && !r.mine));
    assert_eq!(snap.unread_reactions.get(&dm_conv), Some(&msg.id));

    // 3. Out-of-order channel reaction arrives BEFORE its message and gets adopted
    let ch_conv = channel_conversation(0);
    let msg_ts = ((now + 500) / 1000) as u32;
    let late_hash = message_hash("Arrived second", msg_ts);
    let payload = encode_reaction(&Reaction {
        target: late_hash.to_vec(),
        emoji: "🫡".into(),
        by: "Bob".into(),
        stamp: msg_ts + 1,
    })
    .unwrap();

    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 450);
    ack_writes(&mut session, &eff, now + 450);
    let mut ch_data = ByteWriter::new();
    ch_data
        .u8(RESP_CHANNEL_DATA_RECV)
        .i8(24)
        .u8(0)
        .u8(0)
        .u8(0)
        .u8(1)
        .u16(REACTION_DATA_TYPE)
        .u8(payload.len() as u8)
        .bytes(&payload);
    let eff = session.on_frame(&ch_data.into_bytes(), now + 460);
    ack_writes(&mut session, &eff, now + 460);

    let mut ch_msg = ByteWriter::new();
    ch_msg
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(24)
        .u8(0)
        .u8(0)
        .u8(0)
        .u8(1)
        .u8(TXT_TYPE_PLAIN)
        .u32(msg_ts)
        .string("Alice: Arrived second");
    let eff = session.on_frame(&ch_msg.into_bytes(), now + 500);
    ack_writes(&mut session, &eff, now + 500);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 510);

    let snap = session.snapshot();
    let adopted = snap.messages[&ch_conv]
        .iter()
        .find(|m| m.text == "Arrived second")
        .expect("late message present");
    assert_eq!(adopted.reactions.len(), 1);
    assert_eq!(adopted.reactions[0].emoji, "🫡");
    assert_eq!(adopted.reactions[0].by, "Bob");
}

#[test]
fn mcrs_peer_data_round_trip() {
    use meshcore_protocol::codes::{
        CMD_MCRS, MCRS_SUB_INFO, MCRS_SUB_PEER_DATA_WAITING, MCRS_SUB_SEND_PEER_DATA,
        MCRS_SUB_SYNC_PEER_DATA, PUSH_MCRS, PUSH_SEND_CONFIRMED, RESP_MCRS,
    };
    use meshcore_protocol::mcrs::{BOARD_HELTEC_V3, CAP_PEER_DATA, ROLE_COMPANION};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    // Use Omsk LoRa preset: BW 62.5 kHz, SF 7, CR 4/7 (~160ms per 22-byte packet)
    let mut si = ByteWriter::new();
    si.u8(RESP_SELF_INFO)
        .u8(ADV_TYPE_CHAT)
        .i8(20)
        .i8(22)
        .bytes(&[0x11; 32])
        .i32(55_000_000)
        .i32(73_000_000)
        .u8(0)
        .u8(0)
        .u8(0)
        .u8(0)
        .u32(868_731)
        .u32(62_500)
        .u8(7)
        .u8(7)
        .string("Me");
    let eff = session.on_frame(&si.into_bytes(), now + 10);
    ack_writes(&mut session, &eff, now + 10);

    // DeviceInfo with `-rs` firmware suffix triggers MCRS info query
    let mut dev = ByteWriter::new();
    dev.u8(RESP_DEVICE_INFO)
        .u8(14)
        .u8(100)
        .u8(2)
        .u32(0)
        .fixed_string("2026-04-01", 12)
        .fixed_string("Heltec", 40)
        .fixed_string("v1.18.0-rs", 20);
    let eff = session.on_frame(&dev.into_bytes(), now + 20);
    ack_writes(&mut session, &eff, now + 20);

    // Finish SetTime, GetContacts, GetBattery, GetDefaultFloodScope first in queue
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);
    let eff = session.on_frame(&[RESP_CONTACTS_START, 0, 0, 0, 0], now + 30);
    ack_writes(&mut session, &eff, now + 30);
    let eff = session.on_frame(&[RESP_END_OF_CONTACTS, 0, 0, 0, 0], now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_BATT_AND_STORAGE, 0x00, 0x0F, 1, 0, 0, 0, 10, 0, 0, 0], now + 40);
    ack_writes(&mut session, &eff, now + 40);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 45);
    ack_writes(&mut session, &eff, now + 45);

    // Now the queued CMD_MCRS(SUB_INFO) is in flight; respond with MCRS v3 + CAP_PEER_DATA
    let mut mcrs_info = ByteWriter::new();
    mcrs_info
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_INFO)
        .u8(3)
        .u8(BOARD_HELTEC_V3)
        .u8(ROLE_COMPANION)
        .u32(1)
        .u32(CAP_PEER_DATA)
        .u8(5)
        .bytes(b"1.0.0");
    let eff = session.on_frame(&mcrs_info.into_bytes(), now + 50);
    ack_writes(&mut session, &eff, now + 50);

    let snap = session.snapshot();
    assert!(snap.mcrs.is_some());
    assert_eq!(snap.mcrs.as_ref().unwrap().caps & CAP_PEER_DATA, CAP_PEER_DATA);

    // Finish 2 channels + SyncNextMessage + initial SyncPeerData
    for idx in 0..2u8 {
        let mut ch = ByteWriter::new();
        ch.u8(RESP_CHANNEL_INFO).u8(idx).fixed_string("Public", 32).bytes(&[idx + 1; 16]);
        let eff = session.on_frame(&ch.into_bytes(), now + 55 + idx as i64);
        ack_writes(&mut session, &eff, now + 55 + idx as i64);
    }
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 60);
    ack_writes(&mut session, &eff, now + 60);
    // Initial SyncPeerData empty reply -> pumps ClearTempFloodScope
    let eff = session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 65);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SET_FLOOD_SCOPE_KEY);
    ack_writes(&mut session, &eff, now + 65);
    let eff = session.on_frame(&[RESP_OK], now + 66);
    ack_writes(&mut session, &eff, now + 66);
    assert_eq!(session.status(), SessionStatus::Ready);

    // 1. Outgoing peerData send + ACK delivery
    let (pkt_id, eff) = session
        .send_peer_data("aaaaaaaaaaaa", 0x0101, &[1, 2, 3, 4], 0, now + 100)
        .expect("send_peer_data ok");
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_MCRS);
    assert_eq!(frames[0].1[1], MCRS_SUB_SEND_PEER_DATA);
    ack_writes(&mut session, &eff, now + 100);

    // Radio replies with PeerDataSent (direct, ack_tag = 0x11223344, timeout = 3500)
    let mut sent_resp = ByteWriter::new();
    sent_resp
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SEND_PEER_DATA)
        .u8(0)
        .u32(0x11223344)
        .u32(3500);
    let eff = session.on_frame(&sent_resp.into_bytes(), now + 110);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataDelivery { update }
            if update.packet_id == pkt_id && update.status == "sent" && update.flood == Some(false)
    )));

    // Push SendConfirmed resolves delivery to "delivered"
    let mut conf = ByteWriter::new();
    conf.u8(PUSH_SEND_CONFIRMED).u32(0x11223344).u32(420);
    let eff = session.on_frame(&conf.into_bytes(), now + 200);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataDelivery { update }
            if update.packet_id == pkt_id && update.status == "delivered" && update.rtt_ms == Some(420)
    )));

    // 2. Incoming peerData push -> drain -> PeerDataReceived
    let eff = session.on_frame(&[PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING], now + 300);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1, vec![CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA]);
    ack_writes(&mut session, &eff, now + 300);

    let mut incoming = ByteWriter::new();
    incoming
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SYNC_PEER_DATA)
        .i8(28)
        .bytes(&[0xAA; 6])
        .u8(1)
        .u32(1_750_000_005)
        .u16(0x0101)
        .u8(3)
        .bytes(&[9, 8, 7]);
    let eff = session.on_frame(&incoming.into_bytes(), now + 310);
    ack_writes(&mut session, &eff, now + 310);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataReceived { packet }
            if packet.sender_prefix == "aaaaaaaaaaaa"
                && packet.app_id == 0x0101
                && packet.payload == vec![9, 8, 7]
                && packet.hops == Some(1)
    )));
    // Empty frame finishes drain
    session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 320);

    // 3. Push arriving while a syncPeerData read is already in flight must not be dropped:
    // once the in-flight read gets an empty reply, the session must immediately re-check.
    let eff = session.on_frame(&[PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING], now + 400);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1, vec![CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA]);
    ack_writes(&mut session, &eff, now + 400);

    // Second push arrives before the first read's empty response comes back.
    let eff = session.on_frame(&[PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING], now + 410);
    assert!(
        sent_frames(&eff).is_empty(),
        "coalesces while syncPeerData is already in flight"
    );

    // Empty reply for the first read triggers one follow-up syncPeerData.
    let eff = session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 420);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1, "re-checks peer data after coalesced push");
    assert_eq!(frames[0].1, vec![CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA]);
    ack_writes(&mut session, &eff, now + 420);

    let mut incoming2 = ByteWriter::new();
    incoming2
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SYNC_PEER_DATA)
        .i8(24)
        .bytes(&[0xAA; 6])
        .u8(0xff)
        .u32(1_750_000_009)
        .u16(0x0101)
        .u8(2)
        .bytes(&[4, 2]);
    let eff = session.on_frame(&incoming2.into_bytes(), now + 430);
    ack_writes(&mut session, &eff, now + 430);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataReceived { packet }
            if packet.sender_prefix == "aaaaaaaaaaaa"
                && packet.app_id == 0x0101
                && packet.payload == vec![4, 2]
    )));

    // Empty reply with no new push finishes cleanly without looping.
    let eff = session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 440);
    assert!(sent_frames(&eff).is_empty());
}

#[test]
fn routing_policies_manual_flood_pin_stale_sweep_and_trace_rtt() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    let alice_key = [0xAAu8; 32];
    let alice_hex = "aa".repeat(32);

    // Complete handshake with Alice (1-hop route via 0xdd)
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("Self", &[0x11u8; 32]), now + 10);
    ack_writes(&mut session, &eff, now + 10);
    let eff = session.on_frame(&build_device_info(1), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);
    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 30);
    let mut alice_path = [0u8; 64];
    alice_path[0] = 0xDD;
    let mut c_frame = ByteWriter::new();
    c_frame
        .u8(RESP_CONTACT)
        .bytes(&alice_key)
        .u8(ADV_TYPE_CHAT)
        .u8(0)
        .u8(1)
        .bytes(&alice_path)
        .fixed_string("Alice", 32)
        .u32(1_750_000_000)
        .i32(55_000_000)
        .i32(73_000_000)
        .u32(1_750_000_000);
    session.on_frame(&c_frame.into_bytes(), now + 31);
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_750_000_000);
    let eff = session.on_frame(&ce.into_bytes(), now + 32);
    ack_writes(&mut session, &eff, now + 32);
    let eff = session.on_frame(&[RESP_BATT_AND_STORAGE, 0x00, 0x0F, 1, 0, 0, 0, 10, 0, 0, 0], now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 38);
    ack_writes(&mut session, &eff, now + 38);
    let mut ch = ByteWriter::new();
    ch.u8(RESP_CHANNEL_INFO).u8(0).fixed_string("Public", 32).bytes(&[1u8; 16]);
    let eff = session.on_frame(&ch.into_bytes(), now + 40);
    ack_writes(&mut session, &eff, now + 40);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 45);
    assert_eq!(session.status(), SessionStatus::Ready);

    // 1. Set manual route through 0xdd, 0xee
    let eff = session.set_contact_route(&alice_hex, 2, "ddee", None, now + 100);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_ADD_UPDATE_CONTACT));
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 105);
    let snap = session.snapshot();
    assert_eq!(snap.contacts[0].out_path_len, 2);
    assert!(snap.contacts[0].out_path.starts_with("ddee"));
    assert_eq!(
        snap.routing.contacts.get(&alice_hex).and_then(|p| p.manual.as_deref()),
        Some("2:ddee")
    );

    // Manual route must NOT be swept even when default reset is 5 min and 10 min elapse
    let eff = session.set_routing_defaults(Some(5), false, now + 120);
    assert!(sent_frames(&eff).is_empty());
    let eff = session.sweep_stale_routes(now + 120 + 10 * 60_000);
    assert!(sent_frames(&eff).is_empty());

    // 2. Pin flood -> immediately resets path on radio; unpin -> restores manual route!
    let eff = session.set_flood_pinned(&alice_hex, true, now + 200);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_RESET_PATH));
    ack_writes(&mut session, &eff, now + 200);
    session.on_frame(&[RESP_OK], now + 205);
    assert_eq!(session.snapshot().contacts[0].out_path_len, 0xFF);
    assert!(session.snapshot().routing.contacts[&alice_hex].flood);

    // PathDiscoveryResponse while flood-pinned records discovery with kept=false and keeps path unknown
    let mut pd = ByteWriter::new();
    pd.u8(PUSH_PATH_DISCOVERY_RESPONSE)
        .u8(0)
        .bytes(&alice_key[..6])
        .u8(1)
        .bytes(&[0xEE])
        .u8(1)
        .bytes(&[0xDD]);
    let eff = session.on_frame(&pd.into_bytes(), now + 220);
    ack_writes(&mut session, &eff, now + 220);
    session.on_frame(&[RESP_OK], now + 225);
    let last_pd = session.snapshot().last_path_discovery.expect("discovery recorded");
    assert!(!last_pd.kept);
    assert_eq!(last_pd.out_path, "ee");
    assert_eq!(last_pd.in_path, "dd");

    // Unpin flood -> restores manual 2-hop route (ddee)
    let eff = session.set_flood_pinned(&alice_hex, false, now + 240);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_ADD_UPDATE_CONTACT));
    ack_writes(&mut session, &eff, now + 240);
    session.on_frame(&[RESP_OK], now + 245);
    assert_eq!(session.snapshot().contacts[0].out_path_len, 2);

    // 3. Switch back to learned routes -> after 6 min (> 5 min default), sweep drops it!
    session.use_learned_routes(&alice_hex, now + 300);
    let eff = session.sweep_stale_routes(now + 300 + 6 * 60_000);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_RESET_PATH));
    ack_writes(&mut session, &eff, now + 300 + 6 * 60_000);
    session.on_frame(&[RESP_OK], now + 300 + 6 * 60_000 + 5);
    assert_eq!(session.snapshot().contacts[0].out_path_len, 0xFF);

    // 4. Tagged trace records RTT accurately
    let eff = session.send_trace_path_tagged(0x12345678, &[0xDD], 0, now + 500);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_SEND_TRACE_PATH));
    ack_writes(&mut session, &eff, now + 500);
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x12345678).u32(2500);
    session.on_frame(&sent.into_bytes(), now + 510);

    let mut td = ByteWriter::new();
    td.u8(PUSH_TRACE_DATA)
        .u8(0)
        .u8(1)
        .u8(0)
        .u32(0x12345678)
        .u32(0)
        .bytes(&[0xDD])
        .i8(24)
        .i8(20);
    session.on_frame(&td.into_bytes(), now + 850);
    let tr = session.snapshot().last_trace.expect("trace recorded");
    assert_eq!(tr.tag, 0x12345678);
    assert_eq!(tr.rtt_ms, Some(350));
    assert_eq!(tr.snrs, vec![6.0, 5.0]);
}

fn direct_peer_session() -> (MeshSession, [u8; 32], i64) {
    use meshcore_protocol::mcrs::{BOARD_HELTEC_V3, CAP_PEER_DATA, ROLE_COMPANION};
    use meshcore_session::PeerDataPolicy;

    let mut session = MeshSession::new("Ommesh");
    let mut policy = PeerDataPolicy::default();
    policy.fixed_random = Some(0.5);
    session.set_peer_data_policy(policy);

    let now = 1_750_000_000_000i64;
    let peer_key = [0xAAu8; 32];

    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    // Use Omsk LoRa preset: BW 62.5 kHz, SF 7, CR 4/7 (~191ms per 22-byte packet)
    let mut si = ByteWriter::new();
    si.u8(RESP_SELF_INFO)
        .u8(ADV_TYPE_CHAT)
        .i8(20)
        .i8(22)
        .bytes(&[0x11; 32])
        .i32(55_000_000)
        .i32(73_000_000)
        .u8(0)
        .u8(0)
        .u8(0)
        .u8(0)
        .u32(868_731)
        .u32(62_500)
        .u8(7)
        .u8(7)
        .string("Me");
    let eff = session.on_frame(&si.into_bytes(), now + 10);
    ack_writes(&mut session, &eff, now + 10);

    let mut dev = ByteWriter::new();
    dev.u8(RESP_DEVICE_INFO)
        .u8(14)
        .u8(100)
        .u8(2)
        .u32(0)
        .fixed_string("2026-04-01", 12)
        .fixed_string("Heltec", 40)
        .fixed_string("v1.18.0-rs", 20);
    let eff = session.on_frame(&dev.into_bytes(), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);
    let eff = session.on_frame(&[RESP_CONTACTS_START, 0, 0, 0, 0], now + 30);
    ack_writes(&mut session, &eff, now + 30);
    // Add peer with direct 0-hop route
    let mut cf = ByteWriter::new();
    cf.u8(RESP_CONTACT)
        .bytes(&peer_key)
        .u8(1)
        .u8(0)
        .u8(0) // out_path_len = 0 (direct 0-hop)
        .zeros(MAX_PATH_SIZE)
        .fixed_string("Peer", 32)
        .u32(1_730_000_000)
        .i32(55_010_000)
        .i32(73_020_000)
        .u32(1_730_000_010);
    let eff = session.on_frame(&cf.into_bytes(), now + 32);
    ack_writes(&mut session, &eff, now + 32);
    let eff = session.on_frame(&[RESP_END_OF_CONTACTS, 0, 0, 0, 0], now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_BATT_AND_STORAGE, 0x00, 0x0F, 1, 0, 0, 0, 10, 0, 0, 0], now + 40);
    ack_writes(&mut session, &eff, now + 40);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 45);
    ack_writes(&mut session, &eff, now + 45);
    let mut mcrs_info = ByteWriter::new();
    mcrs_info
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_INFO)
        .u8(3)
        .u8(BOARD_HELTEC_V3)
        .u8(ROLE_COMPANION)
        .u32(1)
        .u32(CAP_PEER_DATA)
        .u8(5)
        .bytes(b"1.0.0");
    let eff = session.on_frame(&mcrs_info.into_bytes(), now + 50);
    ack_writes(&mut session, &eff, now + 50);
    for idx in 0..2u8 {
        let mut ch = ByteWriter::new();
        ch.u8(RESP_CHANNEL_INFO).u8(idx).fixed_string("Public", 32).bytes(&[idx + 1; 16]);
        let eff = session.on_frame(&ch.into_bytes(), now + 55 + idx as i64);
        ack_writes(&mut session, &eff, now + 55 + idx as i64);
    }
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 60);
    ack_writes(&mut session, &eff, now + 60);
    let eff = session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 65);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SET_FLOOD_SCOPE_KEY);
    ack_writes(&mut session, &eff, now + 65);
    let eff = session.on_frame(&[RESP_OK], now + 66);
    ack_writes(&mut session, &eff, now + 66);
    assert_eq!(session.status(), SessionStatus::Ready);

    (session, peer_key, now)
}

#[test]
fn direct_game_turns_are_evenly_spaced_and_keep_the_shared_window() {
    // At BW62.5/SF7/CR4/7 all three games fit four short packets per minute.
    for (app_id, len) in [(0x0100, 8), (0x0101, 8), (0x0102, 6)] {
        let (mut session, key, start) = direct_peer_session();
        let peer = key[..6].iter().map(|b| format!("{b:02x}")).collect::<String>();
        let mut now = start + 1_000;
        for turn in 0..12u8 {
            let (handle, mut effects) = session
                .send_peer_data_with_options(&peer, app_id, &[turn; 8][..len], Default::default(), now)
                .unwrap();
            assert_eq!(handle.queued, turn != 0);
            if turn != 0 {
                assert!(sent_frames(&effects).is_empty());
                assert!(effects.iter().any(|e| matches!(e,
                    SessionEffect::PeerDataDelivery { update }
                        if update.packet_id == handle.packet_id
                        && update.reason.as_deref() == Some("airtime_budget")
                        && update.retry_after_ms == Some(5_000)
                )));
                let timer = effects.iter().find_map(|e| match e {
                    SessionEffect::SetTimer { timer_id, millis: 5_000 } => Some(*timer_id),
                    _ => None,
                }).expect("paced send timer");
                now += 5_000;
                effects = session.on_timeout(timer, now);
            }
            let frames = sent_frames(&effects);
            assert_eq!(frames.len(), 1);
            assert_eq!(&frames[0].1[..2], &[CMD_MCRS, MCRS_SUB_SEND_PEER_DATA]);
            ack_writes(&mut session, &effects, now);
            let tag = 0x1234_0000 + u32::from(turn);
            let mut sent = ByteWriter::new();
            sent.u8(RESP_MCRS).u8(MCRS_SUB_SEND_PEER_DATA).u8(0).u32(tag).u32(1_890);
            session.on_frame(&sent.into_bytes(), now);
            let mut ack = ByteWriter::new();
            ack.u8(PUSH_SEND_CONFIRMED).u32(tag).u32(550);
            let effects = session.on_frame(&ack.into_bytes(), now + 550);
            assert!(effects.iter().any(|e| matches!(e,
                SessionEffect::PeerDataDelivery { update } if update.status == "delivered"
            )));
            // Player takes 10 seconds from the actual send, not from the tap.
            now += 10_000;
        }
    }
}

#[test]
fn different_peers_cannot_spend_the_same_last_airtime_slot() {
    let (mut session, _, start) = direct_peer_session();
    // Use an unrelated app to spend three slots, then race two senders for
    // slot four. The local radio has not acknowledged the first command yet.
    for i in 0..4u32 {
        let now = start + 1_000 + i64::from(i) * 10_000;
        let (_, effects) = session
            .send_peer_data_with_options("aaaaaaaaaaaa", 0x0103, &[i as u8], Default::default(), now)
            .unwrap();
        assert_eq!(sent_frames(&effects).len(), 1);
        ack_writes(&mut session, &effects, now);
        let mut sent = ByteWriter::new();
        sent.u8(RESP_MCRS).u8(MCRS_SUB_SEND_PEER_DATA).u8(0).u32(i + 1).u32(1_890);
        if i == 3 {
            let (second, effects) = session
                .send_peer_data_with_options("bbbbbbbbbbbb", 0x0101, &[1; 8], Default::default(), now)
                .unwrap();
            assert!(second.queued);
            let timer = effects.iter().find_map(|e| match e {
                SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
                _ => None,
            }).unwrap();
            let reply = session.on_frame(&sent.into_bytes(), now + 10);
            assert!(sent_frames(&reply).is_empty());
            let check = session.on_timeout(timer, now + 250);
            assert!(sent_frames(&check).is_empty());
            assert!(check.iter().any(|e| matches!(e,
                SessionEffect::PeerDataDelivery { update }
                    if update.packet_id == second.packet_id
                    && update.reason.as_deref() == Some("airtime_budget")
                    && update.retry_after_ms == Some(29_750)
            )));
            return;
        }
        session.on_frame(&sent.into_bytes(), now);
        let mut ack = ByteWriter::new();
        ack.u8(PUSH_SEND_CONFIRMED).u32(i + 1).u32(550);
        session.on_frame(&ack.into_bytes(), now + 550);
    }
}

#[test]
fn peer_data_guard_enforces_queue_turnaround_cooldown_and_limits() {
    use meshcore_session::PeerDataSendOptions;
    let (mut session, peer_key, now) = direct_peer_session();
    let peer_hex = peer_key.iter().map(|b| format!("{b:02x}")).collect::<String>();
    let peer_prefix = &peer_hex[..12];

    // 1. Incoming peerData enforces 1000ms RX->TX turnaround on immediate auto-reply
    let eff = session.on_frame(&[PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING], now + 1_000);
    ack_writes(&mut session, &eff, now + 1_000);
    let mut rx = ByteWriter::new();
    rx.u8(RESP_MCRS)
        .u8(MCRS_SUB_SYNC_PEER_DATA)
        .i8(28)
        .bytes(&peer_key[..6])
        .u8(0)
        .u32(1_750_000_001)
        .u16(0x0102)
        .u8(4)
        .bytes(&[5, 1, 2, 3]);
    let eff = session.on_frame(&rx.into_bytes(), now + 1_010);
    assert!(eff.iter().any(|e| matches!(e, SessionEffect::PeerDataReceived { .. })));
    ack_writes(&mut session, &eff, now + 1_010);
    let eff = session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 1_015);
    ack_writes(&mut session, &eff, now + 1_015);

    // Immediate auto-reply at +50ms must be deferred (~950ms), NOT sent on air!
    let (res1, eff) = session
        .send_peer_data_with_options(
            peer_prefix,
            0x0102,
            &[6, 1, 2, 3],
            PeerDataSendOptions::default(),
            now + 1_060,
        )
        .expect("deferred send");
    assert!(res1.queued);
    assert!(sent_frames(&eff).is_empty(), "must not TX during turnaround");
    let pump_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis >= 900 => Some(*timer_id),
            _ => None,
        })
        .expect("turnaround pump timer scheduled");
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataDelivery { update }
            if update.packet_id == res1.packet_id
                && update.status == "deferred"
                && update.reason.as_deref() == Some("turnaround")
    )));

    // 2. Identical payload coalesces instead of duplicating; different payload queues behind head
    let (dup, dup_eff) = session
        .send_peer_data_with_options(
            peer_prefix,
            0x0102,
            &[6, 1, 2, 3],
            PeerDataSendOptions::default(),
            now + 1_070,
        )
        .expect("coalesce");
    assert!(dup.coalesced);
    assert_eq!(dup.packet_id, res1.packet_id);
    assert!(dup_eff.is_empty());

    let (res2, eff2) = session
        .send_peer_data_with_options(
            peer_prefix,
            0x0102,
            &[10, 1],
            PeerDataSendOptions {
                replace_key: Some("sync".into()),
                ..Default::default()
            },
            now + 1_080,
        )
        .expect("queued second");
    assert!(res2.queued);
    assert!(sent_frames(&eff2).is_empty());

    // 3. replaceKey supersedes queued sync packet
    let (_res3, eff3) = session
        .send_peer_data_with_options(
            peer_prefix,
            0x0102,
            &[10, 2],
            PeerDataSendOptions {
                replace_key: Some("sync".into()),
                ..Default::default()
            },
            now + 1_090,
        )
        .expect("replace sync");
    assert!(eff3.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataDelivery { update }
            if update.packet_id == res2.packet_id && update.status == "replaced"
    )));

    // Route status reports real queuedCount = 2, mode = direct, healthy = true
    let rs = session
        .peer_data_route_status(peer_prefix, now + 1_100)
        .expect("route status");
    assert_eq!(rs.mode, "direct");
    assert_eq!(rs.hops, Some(0));
    assert!(rs.healthy);
    assert_eq!(rs.queued_count, 2);

    // 4. When turnaround timer fires at now + 2_010, ONLY head (res1) transmits (in-flight = 1)
    let eff = session.on_timeout(pump_timer, now + 2_010);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_MCRS);
    assert_eq!(frames[0].1[1], MCRS_SUB_SEND_PEER_DATA);
    ack_writes(&mut session, &eff, now + 2_010);

    let mut sent_resp = ByteWriter::new();
    sent_resp
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SEND_PEER_DATA)
        .u8(0)
        .u32(0x1111_2222)
        .u32(3000);
    let eff = session.on_frame(&sent_resp.into_bytes(), now + 2_020);
    ack_writes(&mut session, &eff, now + 2_020);
    // res3 still queued (not transmitted while res1 is awaiting ACK!)
    assert!(sent_frames(&eff).is_empty());

    // 5. ACK for res1 immediately pumps res3
    let mut ack = ByteWriter::new();
    ack.u8(PUSH_SEND_CONFIRMED).u32(0x1111_2222).u32(250);
    let eff = session.on_frame(&ack.into_bytes(), now + 2_270);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataDelivery { update }
            if update.packet_id == res1.packet_id && update.status == "delivered"
    )));
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1, "res3 should pump right after res1 ACK");
    ack_writes(&mut session, &eff, now + 2_270);

    // Radio answers res3 sent; let res3 time out across retries -> attempt 1 direct, attempt 2 resets path + floods!
    let mut sent3 = ByteWriter::new();
    sent3
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SEND_PEER_DATA)
        .u8(0)
        .u32(0x3333_4444)
        .u32(3000);
    let eff = session.on_frame(&sent3.into_bytes(), now + 2_280);
    let retry1_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis >= 6_000 => Some(*timer_id),
            _ => None,
        })
        .expect("retry1 timer");

    // Fire attempt 1 retry (still direct, no reset_path yet)
    let eff = session.on_timeout(retry1_timer, now + 8_280);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_MCRS);
    ack_writes(&mut session, &eff, now + 8_280);
    let mut sent3_r1 = ByteWriter::new();
    sent3_r1
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SEND_PEER_DATA)
        .u8(0)
        .u32(0x3333_4445)
        .u32(3000);
    let eff = session.on_frame(&sent3_r1.into_bytes(), now + 8_290);
    let retry2_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis >= 15_000 => Some(*timer_id),
            _ => None,
        })
        .expect("retry2 backoff timer >= 15s");

    // Fire attempt 2 retry -> triggers path discovery (CMD_RESET_PATH queued before MCRS send)
    let eff = session.on_timeout(retry2_timer, now + 23_290);
    let frames = sent_frames(&eff);
    assert_eq!(frames[0].1[0], CMD_RESET_PATH);
    ack_writes(&mut session, &eff, now + 23_290);
    // Complete ResetPath -> radio receives queued MCRS flood send
    let eff = session.on_frame(&[RESP_OK], now + 23_300);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_MCRS && b[1] == MCRS_SUB_SEND_PEER_DATA));
    ack_writes(&mut session, &eff, now + 23_300);
    let mut sent3_flood = ByteWriter::new();
    sent3_flood
        .u8(RESP_MCRS)
        .u8(MCRS_SUB_SEND_PEER_DATA)
        .u8(1) // flood = true
        .u32(0x3333_4446)
        .u32(8000);
    let eff = session.on_frame(&sent3_flood.into_bytes(), now + 23_310);
    let flood_ack_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis >= 12_000 => Some(*timer_id),
            _ => None,
        })
        .expect("flood ack wait timer");
    // Flood ACK confirms res3 -> flood cooldown now active (~90s)
    let mut ack3 = ByteWriter::new();
    ack3.u8(PUSH_SEND_CONFIRMED).u32(0x3333_4446).u32(500);
    let eff = session.on_frame(&ack3.into_bytes(), now + 23_800);
    assert!(eff.iter().any(|e| matches!(e, SessionEffect::CancelTimer { timer_id } if *timer_id == flood_ack_timer)));
    let rs = session.peer_data_route_status(peer_prefix, now + 24_000).unwrap();
    assert_eq!(rs.mode, "flood");
    assert!(rs.flood_cooldown_remaining_ms > 80_000);

    // 6. Oversized payload (> 64B) and directOnly are rejected on flood route
    let big = vec![0x42u8; 80];
    assert!(session
        .send_peer_data_with_options(peer_prefix, 0x0102, &big, PeerDataSendOptions::default(), now + 24_000)
        .is_err());
    assert!(session
        .send_peer_data_with_options(
            peer_prefix,
            0x0102,
            &[1, 2],
            PeerDataSendOptions {
                direct_only: true,
                ..Default::default()
            },
            now + 24_000
        )
        .is_err());

    // 7. Heavy LogRxData marks channel busy
    for i in 0..12 {
        let mut rx_log = ByteWriter::new();
        rx_log.u8(PUSH_LOG_RX_DATA).i8(10).i8(-90).bytes(&[0x05; 24]);
        session.on_frame(&rx_log.into_bytes(), now + 25_000 + i * 100);
    }
    let rs_busy = session.peer_data_route_status(peer_prefix, now + 26_500).unwrap();
    assert!(rs_busy.channel_busy);
    assert!(rs_busy.airtime_wait_ms >= 2_500);
}

#[test]
fn path_discovery_response_pushes_updated_contact_to_radio_when_kept_and_changed() {
    let mut session = MeshSession::new("test");
    let now = 1_750_000_000_000i64;
    let self_key = [0x11u8; 32];
    let alice_key = [0x22u8; 32];
    let alice_hex = alice_key.iter().map(|b| format!("{b:02x}")).collect::<String>();

    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("Me", &self_key), now + 10);
    ack_writes(&mut session, &eff, now + 10);
    let eff = session.on_frame(&build_device_info(1), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);

    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 30);
    let mut alice_path = [0u8; 64];
    alice_path[0] = 0xAA;
    let mut c_frame = ByteWriter::new();
    c_frame
        .u8(RESP_CONTACT)
        .bytes(&alice_key)
        .u8(ADV_TYPE_CHAT)
        .u8(0)
        .u8(1)
        .bytes(&alice_path)
        .fixed_string("Alice", 32)
        .u32(1_750_000_000)
        .i32(55_000_000)
        .i32(73_000_000)
        .u32(1_750_000_000);
    session.on_frame(&c_frame.into_bytes(), now + 31);
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_750_000_000);
    let eff = session.on_frame(&ce.into_bytes(), now + 32);
    ack_writes(&mut session, &eff, now + 32);
    let eff = session.on_frame(&build_batt(4000), now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 38);
    ack_writes(&mut session, &eff, now + 38);
    let eff = session.on_frame(&build_channel_info(0, "Public", &[1u8; 16]), now + 40);
    ack_writes(&mut session, &eff, now + 40);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 45);
    assert_eq!(session.status(), SessionStatus::Ready);

    // 1. PathDiscoveryResponse with a NEW route (kept=true, changed=true) must update memory
    // AND push CMD_ADD_UPDATE_CONTACT to the radio.
    let mut pd = ByteWriter::new();
    pd.u8(PUSH_PATH_DISCOVERY_RESPONSE)
        .u8(0)
        .bytes(&alice_key[..6])
        .u8(2)
        .bytes(&[0xBB, 0xCC])
        .u8(1)
        .bytes(&[0xDD]);
    let eff = session.on_frame(&pd.into_bytes(), now + 100);
    let frames = sent_frames(&eff);
    let add_cmd = frames
        .iter()
        .find(|(_, b)| b.first().copied() == Some(CMD_ADD_UPDATE_CONTACT))
        .expect("discovered route must be pushed via CMD_ADD_UPDATE_CONTACT");
    // CMD_ADD_UPDATE_CONTACT layout: [cmd(1), pubkey(32), kind(1), flags(1), out_path_len(1), out_path(64), ...]
    assert_eq!(add_cmd.1[35], 2);
    assert_eq!(&add_cmd.1[36..38], &[0xBB, 0xCC]);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 105);

    let snap = session.snapshot();
    let alice = snap.contacts.iter().find(|c| c.public_key == alice_hex).unwrap();
    assert_eq!(alice.out_path_len, 2);
    assert_eq!(alice.out_path.len(), 128);
    assert!(alice.out_path.starts_with("bbcc"));
    assert_eq!(alice.path_since, Some(now + 100));
    let last_pd = snap.last_path_discovery.expect("discovery recorded");
    assert!(last_pd.kept);
    assert!(last_pd.changed);
    assert_eq!(last_pd.out_path, "bbcc");
    assert_eq!(last_pd.in_path, "dd");

    // 2. Same route discovered again (kept=true, changed=false) refreshes path_since in memory
    // WITHOUT pushing CMD_ADD_UPDATE_CONTACT.
    let mut pd_same = ByteWriter::new();
    pd_same
        .u8(PUSH_PATH_DISCOVERY_RESPONSE)
        .u8(0)
        .bytes(&alice_key[..6])
        .u8(2)
        .bytes(&[0xBB, 0xCC])
        .u8(1)
        .bytes(&[0xDD]);
    let eff = session.on_frame(&pd_same.into_bytes(), now + 200);
    assert!(
        sent_frames(&eff).is_empty(),
        "unchanged discovery must not push CMD_ADD_UPDATE_CONTACT"
    );
    let snap = session.snapshot();
    let alice = snap.contacts.iter().find(|c| c.public_key == alice_hex).unwrap();
    assert_eq!(alice.path_since, Some(now + 200));
    let last_pd = snap.last_path_discovery.expect("discovery recorded");
    assert!(last_pd.kept);
    assert!(!last_pd.changed);

    // 3. With a manual route set, PathDiscoveryResponse keeps kept=false and sends nothing.
    let eff = session.set_contact_route(&alice_hex, 2, "ddee", None, now + 300);
    ack_writes(&mut session, &eff, now + 300);
    session.on_frame(&[RESP_OK], now + 305);

    let mut pd_over_manual = ByteWriter::new();
    pd_over_manual
        .u8(PUSH_PATH_DISCOVERY_RESPONSE)
        .u8(0)
        .bytes(&alice_key[..6])
        .u8(1)
        .bytes(&[0xEE])
        .u8(1)
        .bytes(&[0xFF]);
    let eff = session.on_frame(&pd_over_manual.into_bytes(), now + 400);
    assert!(sent_frames(&eff).is_empty());
    let snap = session.snapshot();
    let alice = snap.contacts.iter().find(|c| c.public_key == alice_hex).unwrap();
    assert_eq!(alice.out_path_len, 2);
    assert!(alice.out_path.starts_with("ddee"));
    assert!(!snap.last_path_discovery.unwrap().kept);
}

#[test]
fn manual_route_preserved_and_pushed_back_on_get_contacts_and_path_updated() {
    let mut session = MeshSession::new("test");
    let now = 1_750_000_000_000i64;
    let self_key = [0x11u8; 32];
    let alice_key = [0x33u8; 32];
    let alice_hex = alice_key.iter().map(|b| format!("{b:02x}")).collect::<String>();

    let build_alice = |path_len: u8, path_prefix: &[u8], name: &str| -> Vec<u8> {
        let mut path = [0u8; 64];
        path[..path_prefix.len()].copy_from_slice(path_prefix);
        let mut w = ByteWriter::new();
        w.u8(RESP_CONTACT)
            .bytes(&alice_key)
            .u8(ADV_TYPE_CHAT)
            .u8(0)
            .u8(path_len)
            .bytes(&path)
            .fixed_string(name, 32)
            .u32(1_750_000_000)
            .i32(55_000_000)
            .i32(73_000_000)
            .u32(1_750_000_100);
        w.into_bytes()
    };

    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("Me", &self_key), now + 10);
    ack_writes(&mut session, &eff, now + 10);
    let eff = session.on_frame(&build_device_info(1), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);

    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 30);
    session.on_frame(&build_alice(1, &[0xAA], "Alice"), now + 31);
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_750_000_100);
    let eff = session.on_frame(&ce.into_bytes(), now + 32);
    ack_writes(&mut session, &eff, now + 32);
    let eff = session.on_frame(&build_batt(4000), now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 38);
    ack_writes(&mut session, &eff, now + 38);
    let eff = session.on_frame(&build_channel_info(0, "Public", &[1u8; 16]), now + 40);
    ack_writes(&mut session, &eff, now + 40);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 45);
    assert_eq!(session.status(), SessionStatus::Ready);

    // Set hand-set manual route 2:ddee (not flood-pinned).
    let eff = session.set_contact_route(&alice_hex, 2, "ddee", None, now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 105);
    assert_eq!(
        session.snapshot().routing.contacts.get(&alice_hex).and_then(|p| p.manual.as_deref()),
        Some("2:ddee")
    );

    // 1. GetContacts reports Alice with a different route (1:aa) and updated name ("Alice v2").
    // Must keep new name, restore manual route 2:ddee in memory, and push CMD_ADD_UPDATE_CONTACT.
    let eff = session.refresh_contacts(now + 200);
    ack_writes(&mut session, &eff, now + 200);
    let mut cs2 = ByteWriter::new();
    cs2.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs2.into_bytes(), now + 210);
    session.on_frame(&build_alice(1, &[0xAA], "Alice v2"), now + 211);
    let mut ce2 = ByteWriter::new();
    ce2.u8(RESP_END_OF_CONTACTS).u32(1_750_000_200);
    let eff = session.on_frame(&ce2.into_bytes(), now + 212);

    let frames = sent_frames(&eff);
    let add_cmd = frames
        .iter()
        .find(|(_, b)| b.first().copied() == Some(CMD_ADD_UPDATE_CONTACT))
        .expect("GetContacts overwrite of manual route must push CMD_ADD_UPDATE_CONTACT");
    assert_eq!(add_cmd.1[35], 2);
    assert_eq!(&add_cmd.1[36..38], &[0xDD, 0xEE]);
    ack_writes(&mut session, &eff, now + 212);
    session.on_frame(&[RESP_OK], now + 215);

    let snap = session.snapshot();
    let alice = snap.contacts.iter().find(|c| c.public_key == alice_hex).unwrap();
    assert_eq!(alice.name, "Alice v2");
    assert_eq!(alice.out_path_len, 2);
    assert!(alice.out_path.starts_with("ddee"));

    // 2. PathUpdated push -> getContactByKey returns radio's overwritten route (1:bb).
    // Must restore manual route 2:ddee in memory AND push CMD_ADD_UPDATE_CONTACT back to radio.
    let mut pu = ByteWriter::new();
    pu.u8(PUSH_PATH_UPDATED).bytes(&alice_key);
    let eff = session.on_frame(&pu.into_bytes(), now + 300);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_GET_CONTACT_BY_KEY));
    ack_writes(&mut session, &eff, now + 300);

    let eff = session.on_frame(&build_alice(1, &[0xBB], "Alice v2"), now + 310);
    let frames = sent_frames(&eff);
    let add_cmd = frames
        .iter()
        .find(|(_, b)| b.first().copied() == Some(CMD_ADD_UPDATE_CONTACT))
        .expect("PathUpdated overwrite of manual route must push CMD_ADD_UPDATE_CONTACT");
    assert_eq!(add_cmd.1[35], 2);
    assert_eq!(&add_cmd.1[36..38], &[0xDD, 0xEE]);
    ack_writes(&mut session, &eff, now + 310);
    session.on_frame(&[RESP_OK], now + 315);

    let snap = session.snapshot();
    let alice = snap.contacts.iter().find(|c| c.public_key == alice_hex).unwrap();
    assert_eq!(alice.out_path_len, 2);
    assert!(alice.out_path.starts_with("ddee"));

    // 3. When radio already reports the matching manual route (2:ddee), do NOT send CMD_ADD_UPDATE_CONTACT.
    let mut pu_same = ByteWriter::new();
    pu_same.u8(PUSH_PATH_UPDATED).bytes(&alice_key);
    let eff = session.on_frame(&pu_same.into_bytes(), now + 400);
    ack_writes(&mut session, &eff, now + 400);
    let eff = session.on_frame(&build_alice(2, &[0xDD, 0xEE], "Alice v2"), now + 410);
    assert!(
        sent_frames(&eff).is_empty(),
        "matching manual route must not trigger redundant CMD_ADD_UPDATE_CONTACT"
    );

    // 4. When flood-pinned (even with saved manual route), PathUpdated drops route via CMD_RESET_PATH
    // instead of restoring manual route.
    let eff = session.set_flood_pinned(&alice_hex, true, now + 500);
    ack_writes(&mut session, &eff, now + 500);
    session.on_frame(&[RESP_OK], now + 505);

    let mut pu_flood = ByteWriter::new();
    pu_flood.u8(PUSH_PATH_UPDATED).bytes(&alice_key);
    let eff = session.on_frame(&pu_flood.into_bytes(), now + 600);
    ack_writes(&mut session, &eff, now + 600);
    let eff = session.on_frame(&build_alice(1, &[0xCC], "Alice v2"), now + 610);
    let frames = sent_frames(&eff);
    assert!(frames.iter().any(|(_, b)| b[0] == CMD_RESET_PATH));
    assert!(!frames.iter().any(|(_, b)| b[0] == CMD_ADD_UPDATE_CONTACT));
}

fn setup_ready_session_with_alice(
    now: i64,
    alice_key: &[u8; 32],
    initial_path_len: u8,
    initial_path: &[u8],
) -> (MeshSession, String) {
    let mut session = MeshSession::new("test");
    let self_key = [0x11u8; 32];
    let alice_hex = alice_key.iter().map(|b| format!("{b:02x}")).collect::<String>();

    let mut path = [0u8; 64];
    path[..initial_path.len()].copy_from_slice(initial_path);
    let mut alice_frame = ByteWriter::new();
    alice_frame
        .u8(RESP_CONTACT)
        .bytes(alice_key)
        .u8(ADV_TYPE_CHAT)
        .u8(0)
        .u8(initial_path_len)
        .bytes(&path)
        .fixed_string("Alice", 32)
        .u32(1_750_000_000)
        .i32(55_000_000)
        .i32(73_000_000)
        .u32(1_750_000_100);

    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("Me", &self_key), now + 10);
    ack_writes(&mut session, &eff, now + 10);
    let eff = session.on_frame(&build_device_info(1), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);

    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 30);
    session.on_frame(&alice_frame.into_bytes(), now + 31);
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_750_000_100);
    let eff = session.on_frame(&ce.into_bytes(), now + 32);
    ack_writes(&mut session, &eff, now + 32);
    let eff = session.on_frame(&build_batt(4000), now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 38);
    ack_writes(&mut session, &eff, now + 38);
    let eff = session.on_frame(&build_channel_info(0, "Public", &[1u8; 16]), now + 40);
    ack_writes(&mut session, &eff, now + 40);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 45);
    assert_eq!(session.status(), SessionStatus::Ready);

    (session, alice_hex)
}

#[test]
fn direct_zero_hop_route_in_2_byte_hash_mode_does_not_repush_on_get_contacts() {
    let now = 1_750_000_000_000i64;
    let alice_key = [0x44u8; 32];
    // Start Alice with a 2-byte hash route (mode=1 -> 0x41) so contact_hash_bytes() is 2.
    let (mut session, alice_hex) =
        setup_ready_session_with_alice(now, &alice_key, (1 << 6) | 1, &[0xAA, 0xBB]);

    // Apply a 0-hop direct route via routing engine (uses encode_route(&[], 2))
    // AND also test setting 0x40 directly via set_contact_route.
    let (ok, eff) = session.routing_set_route(&alice_hex, &[], None, now + 100);
    assert!(ok, "routing_set_route for 0-hop direct route must succeed");
    let add_cmd = sent_frames(&eff)
        .into_iter()
        .find(|(_, b)| b.first().copied() == Some(CMD_ADD_UPDATE_CONTACT))
        .expect("direct route must push CMD_ADD_UPDATE_CONTACT");
    assert_eq!(add_cmd.1[35], 0x00, "0-hop direct route must encode out_path_len = 0x00");
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 105);

    assert_eq!(
        session
            .snapshot()
            .routing
            .contacts
            .get(&alice_hex)
            .and_then(|p| p.manual.as_deref()),
        Some("0:")
    );

    // Even if a caller passes 0x40 (0 hops with 2-byte hash mode bits), it normalizes to 0x00 / "0:".
    let eff = session.set_contact_route(&alice_hex, 0x40, "", None, now + 150);
    let add_cmd = sent_frames(&eff)
        .into_iter()
        .find(|(_, b)| b.first().copied() == Some(CMD_ADD_UPDATE_CONTACT))
        .expect("set_contact_route(0x40) must push normalized 0x00");
    assert_eq!(add_cmd.1[35], 0x00);
    ack_writes(&mut session, &eff, now + 150);
    session.on_frame(&[RESP_OK], now + 155);

    // Now GetContacts returns Alice with out_path_len = 0x00.
    // Must NOT trigger a repeated CMD_ADD_UPDATE_CONTACT re-push.
    let eff = session.refresh_contacts(now + 200);
    ack_writes(&mut session, &eff, now + 200);
    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 210);
    let mut alice_direct = ByteWriter::new();
    alice_direct
        .u8(RESP_CONTACT)
        .bytes(&alice_key)
        .u8(ADV_TYPE_CHAT)
        .u8(0)
        .u8(0x00)
        .bytes(&[0u8; 64])
        .fixed_string("Alice", 32)
        .u32(1_750_000_000)
        .i32(55_000_000)
        .i32(73_000_000)
        .u32(1_750_000_200);
    session.on_frame(&alice_direct.into_bytes(), now + 211);
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_750_000_200);
    let eff = session.on_frame(&ce.into_bytes(), now + 212);
    assert!(
        sent_frames(&eff).is_empty(),
        "0-hop direct route returning out_path_len=0x00 must not re-push CMD_ADD_UPDATE_CONTACT"
    );
}

#[test]
fn set_contact_route_rejects_invalid_and_non_ascii_hex_without_panicking() {
    let now = 1_750_000_000_000i64;
    let alice_key = [0x55u8; 32];
    let (mut session, alice_hex) =
        setup_ready_session_with_alice(now, &alice_key, 1, &[0xAA]);

    // Establish a valid manual route first.
    let eff = session.set_contact_route(&alice_hex, 2, "ddee", None, now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 105);

    let invalid_cases = [
        (2u8, "абвг"),         // multi-byte UTF-8 Cyrillic
        (1u8, "🔥"),           // 4-byte UTF-8 emoji
        (2u8, "zzzz"),         // non-hex ASCII
        (1u8, "abc"),          // odd-length hex
        (2u8, "dd"),           // fewer bytes than required for 2 hops
        ((1 << 6) | 33, "aa"), // hops * hash_size > 64 bytes
    ];

    for (path_len, hex) in invalid_cases {
        let eff = session.set_contact_route(&alice_hex, path_len, hex, None, now + 200);
        assert!(
            eff.is_empty(),
            "invalid set_contact_route({path_len}, {hex:?}) must be a safe no-op"
        );
    }

    let snap = session.snapshot();
    assert_eq!(
        snap.routing
            .contacts
            .get(&alice_hex)
            .and_then(|p| p.manual.as_deref()),
        Some("2:ddee"),
        "invalid inputs must not corrupt policy.manual"
    );
    let alice = snap
        .contacts
        .iter()
        .find(|c| c.public_key == alice_hex)
        .unwrap();
    assert_eq!(alice.out_path_len, 2);
    assert!(alice.out_path.starts_with("ddee"));
}

#[test]
fn path_discovery_respects_manual_policy_even_when_contact_holds_flood() {
    let now = 1_750_000_000_000i64;
    let alice_key = [0x66u8; 32];
    let (mut session, alice_hex) =
        setup_ready_session_with_alice(now, &alice_key, 1, &[0xAA]);

    // Set manual route 2:ddee.
    let eff = session.set_contact_route(&alice_hex, 2, "ddee", None, now + 100);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 105);

    // Temporarily put contacts[alice] into flood (0xFF) via reset_contact_path while policy.manual stays set.
    let eff = session.reset_contact_path(&alice_hex, now + 150);
    ack_writes(&mut session, &eff, now + 150);
    session.on_frame(&[RESP_OK], now + 155);

    let snap = session.snapshot();
    let alice = snap
        .contacts
        .iter()
        .find(|c| c.public_key == alice_hex)
        .unwrap();
    assert_eq!(alice.out_path_len, OUT_PATH_UNKNOWN);
    assert_eq!(
        snap.routing
            .contacts
            .get(&alice_hex)
            .and_then(|p| p.manual.as_deref()),
        Some("2:ddee")
    );

    // Incoming PathDiscoveryResponse must see policy.manual and refuse to keep the discovered route.
    let mut pd = ByteWriter::new();
    pd.u8(PUSH_PATH_DISCOVERY_RESPONSE)
        .u8(0)
        .bytes(&alice_key[..6])
        .u8(1)
        .bytes(&[0xEE])
        .u8(1)
        .bytes(&[0xFF]);
    let eff = session.on_frame(&pd.into_bytes(), now + 200);
    assert!(
        sent_frames(&eff).is_empty(),
        "PathDiscoveryResponse must not push discovered route when policy.manual is configured"
    );
    let snap = session.snapshot();
    let last_pd = snap.last_path_discovery.expect("discovery recorded");
    assert!(!last_pd.kept, "kept must be false when manual_route is set");
    let alice = snap
        .contacts
        .iter()
        .find(|c| c.public_key == alice_hex)
        .unwrap();
    assert_eq!(alice.out_path_len, OUT_PATH_UNKNOWN);
}

#[test]
fn flash_saving_contact_commands_use_saving_timeout() {
    let now = 1_750_000_000_000i64;
    let alice_key = [0x77u8; 32];
    let (mut session, alice_hex) =
        setup_ready_session_with_alice(now, &alice_key, 1, &[0xAA]);

    let saving_ms = meshcore_session::client::SAVING_TIMEOUT_MS;
    assert_eq!(saving_ms, 30_000);

    // 1. push_contact_record (via set_contact_route -> addUpdateContact)
    let eff = session.set_contact_route(&alice_hex, 2, "ddee", None, now + 100);
    let post_ack = ack_writes(&mut session, &eff, now + 100);
    let timer_ms = eff.iter().chain(post_ack.iter()).find_map(|e| match e {
        SessionEffect::SetTimer { millis, .. } => Some(*millis),
        _ => None,
    });
    assert_eq!(
        timer_ms,
        Some(saving_ms),
        "addUpdateContact must schedule 30s saving timeout"
    );
    session.on_frame(&[RESP_OK], now + 105);

    // 2. reset_contact_path (resetPath)
    let eff = session.reset_contact_path(&alice_hex, now + 200);
    let post_ack = ack_writes(&mut session, &eff, now + 200);
    let timer_ms = eff.iter().chain(post_ack.iter()).find_map(|e| match e {
        SessionEffect::SetTimer { millis, .. } => Some(*millis),
        _ => None,
    });
    assert_eq!(
        timer_ms,
        Some(saving_ms),
        "resetPath must schedule 30s saving timeout"
    );
    session.on_frame(&[RESP_OK], now + 205);

    // 3. remove_contact (removeContact)
    let eff = session.remove_contact(&alice_hex, now + 300);
    let post_ack = ack_writes(&mut session, &eff, now + 300);
    let timer_ms = eff.iter().chain(post_ack.iter()).find_map(|e| match e {
        SessionEffect::SetTimer { millis, .. } => Some(*millis),
        _ => None,
    });
    assert_eq!(
        timer_ms,
        Some(saving_ms),
        "removeContact must schedule 30s saving timeout"
    );
    session.on_frame(&[RESP_OK], now + 305);
}

fn handshake_protocol13_with_region(
    session: &mut MeshSession,
    now_ms: i64,
    initial_region: Option<&str>,
    contacts: &[(&str, [u8; 32], u8, u8, &[u8])],
) {
    let self_key = [0x11u8; 32];
    let eff = session.connect(now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_self_info("MyRadio", &self_key), now_ms);
    ack_writes(session, &eff, now_ms);

    // DeviceInfo v13 (supports channel v8, radio v11, unscoped v12, strangers v13)
    let mut dev = ByteWriter::new();
    dev.u8(RESP_DEVICE_INFO)
        .u8(13)
        .u8(50)
        .u8(2)
        .u32(123456)
        .fixed_string("2026-11-20", 12)
        .fixed_string("Heltec V4", 40)
        .fixed_string("v1.18.0", 20);
    let eff = session.on_frame(&dev.into_bytes(), now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&[RESP_OK], now_ms); // SetTime
    ack_writes(session, &eff, now_ms);

    let mut start = ByteWriter::new();
    start.u8(RESP_CONTACTS_START).u32(contacts.len() as u32);
    session.on_frame(&start.into_bytes(), now_ms);
    for &(name, key, kind, out_path_len, path) in contacts {
        let mut w = ByteWriter::new();
        let mut padded = [0u8; MAX_PATH_SIZE];
        padded[..path.len()].copy_from_slice(path);
        w.u8(RESP_CONTACT)
            .bytes(&key)
            .u8(kind)
            .u8(0)
            .u8(out_path_len)
            .bytes(&padded)
            .fixed_string(name, 32)
            .u32(1_730_000_000)
            .i32(55_010_000)
            .i32(73_020_000)
            .u32(1_730_000_010);
        session.on_frame(&w.into_bytes(), now_ms);
    }
    let mut end = ByteWriter::new();
    end.u8(RESP_END_OF_CONTACTS).u32(1_730_000_010);
    let eff = session.on_frame(&end.into_bytes(), now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_batt(4120), now_ms);
    ack_writes(session, &eff, now_ms);

    let fs_frame = match initial_region {
        Some(name) => {
            let key = meshcore_protocol::region::region_key(name);
            let mut w = ByteWriter::new();
            w.u8(RESP_DEFAULT_FLOOD_SCOPE)
                .fixed_string(name, 31)
                .bytes(&key);
            w.into_bytes()
        }
        None => vec![RESP_DEFAULT_FLOOD_SCOPE],
    };
    let eff = session.on_frame(&fs_frame, now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_channel_info(0, "Public", &[0x8b; 16]), now_ms);
    ack_writes(session, &eff, now_ms);
    let eff = session.on_frame(&build_channel_info(1, "Friends", &[0x42; 16]), now_ms);
    ack_writes(session, &eff, now_ms);

    // NoMoreMessages -> pumps ClearTempFloodScope on protocol >= 11
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now_ms);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_SET_FLOOD_SCOPE_KEY, 0]);
    ack_writes(session, &eff, now_ms);
    let eff = session.on_frame(&[RESP_OK], now_ms);
    ack_writes(session, &eff, now_ms);
    assert_eq!(session.status(), SessionStatus::Ready);
}

#[test]
fn radio_region_reads_sets_clears_and_validates() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    handshake_protocol13_with_region(&mut session, now, Some("#msk"), &[]);

    let snap = session.snapshot();
    assert!(snap.flood_region_loaded);
    assert_eq!(snap.flood_region.as_deref(), Some("msk"));

    // Invalid region name is refused without touching radio or clearing current region
    let eff = session.set_default_flood_scope(Some("bad name"), now + 10);
    assert!(sent_frames(&eff).is_empty());
    assert_eq!(session.snapshot().flood_region.as_deref(), Some("msk"));

    // Set radio region to "mow" -> sends CMD_SET_DEFAULT_FLOOD_SCOPE then reads back CMD_GET_DEFAULT_FLOOD_SCOPE
    let eff = session.set_default_flood_scope(Some("mow"), now + 20);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_SET_DEFAULT_FLOOD_SCOPE);
    assert_eq!(&frames[0].1[1..5], b"mow\0");
    assert_eq!(&frames[0].1[32..48], &meshcore_protocol::region::region_key("mow"));
    ack_writes(&mut session, &eff, now + 20);

    let eff = session.on_frame(&[RESP_OK], now + 25);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_GET_DEFAULT_FLOOD_SCOPE]);
    ack_writes(&mut session, &eff, now + 25);

    let mut readback = ByteWriter::new();
    readback
        .u8(RESP_DEFAULT_FLOOD_SCOPE)
        .fixed_string("mow", 31)
        .bytes(&meshcore_protocol::region::region_key("mow"));
    session.on_frame(&readback.into_bytes(), now + 30);
    assert_eq!(session.snapshot().flood_region.as_deref(), Some("mow"));

    // Clear radio region
    let eff = session.set_default_flood_scope(None, now + 40);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_SET_DEFAULT_FLOOD_SCOPE]);
    ack_writes(&mut session, &eff, now + 40);
    let eff = session.on_frame(&[RESP_OK], now + 45);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_GET_DEFAULT_FLOOD_SCOPE]);
    ack_writes(&mut session, &eff, now + 45);
    session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE], now + 50);
    assert!(session.snapshot().flood_region_loaded);
    assert_eq!(session.snapshot().flood_region, None);
}

#[test]
fn channel_region_wraps_channel_send_reaction_unscoped_and_persists_by_secret() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    handshake_protocol13_with_region(&mut session, now, Some("msk"), &[]);

    // 1. Channel 0 with own region "msk-sao" wraps text send in [setFloodScope(key), sendChannel, setFloodScope(None)]
    session.set_channel_region(0, Some("msk-sao"));
    assert_eq!(session.channel_region(0).as_deref(), Some("msk-sao"));
    let expected_key = meshcore_protocol::region::region_key("msk-sao");

    let eff = session.send_channel(0, "south of the ring road", now + 100);
    let f1 = sent_frames(&eff);
    assert_eq!(f1.len(), 1);
    assert_eq!(f1[0].1[0], CMD_SET_FLOOD_SCOPE_KEY);
    assert_eq!(f1[0].1[1], 0);
    assert_eq!(&f1[0].1[2..18], &expected_key);
    ack_writes(&mut session, &eff, now + 100);

    let eff = session.on_frame(&[RESP_OK], now + 105);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
    ack_writes(&mut session, &eff, now + 105);

    let eff = session.on_frame(&[RESP_OK], now + 110);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_SET_FLOOD_SCOPE_KEY, 0]);
    ack_writes(&mut session, &eff, now + 110);
    session.on_frame(&[RESP_OK], now + 115);

    // 2. Channel reaction also wraps in channel region!
    let msg_id = session.snapshot().messages["ch:0"][0].id.clone();
    let eff = session.send_reaction("ch:0", &msg_id, "👍", now + 120);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SET_FLOOD_SCOPE_KEY);
    ack_writes(&mut session, &eff, now + 120);
    let eff = session.on_frame(&[RESP_OK], now + 125);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SEND_CHANNEL_DATA);
    ack_writes(&mut session, &eff, now + 125);
    let eff = session.on_frame(&[RESP_OK], now + 130);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_SET_FLOOD_SCOPE_KEY, 0]);
    ack_writes(&mut session, &eff, now + 130);
    session.on_frame(&[RESP_OK], now + 135);

    // 3. Channel set to UNSCOPED ("*") on protocol >= 12 while radio has "msk" sends [CMD_SET_FLOOD_SCOPE_KEY, 1]
    session.set_channel_region(0, Some("*"));
    let eff = session.send_channel(0, "to everyone", now + 200);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_SET_FLOOD_SCOPE_KEY, 1]);
    ack_writes(&mut session, &eff, now + 200);
    let eff = session.on_frame(&[RESP_OK], now + 205);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
    ack_writes(&mut session, &eff, now + 205);
    let eff = session.on_frame(&[RESP_OK], now + 210);
    assert_eq!(sent_frames(&eff)[0].1, vec![CMD_SET_FLOOD_SCOPE_KEY, 0]);
    ack_writes(&mut session, &eff, now + 210);
    session.on_frame(&[RESP_OK], now + 215);

    // 4. Channel set to same as radio ("msk") or None sends directly without CMD_SET_FLOOD_SCOPE_KEY
    session.set_channel_region(0, Some("msk"));
    let eff = session.send_channel(0, "same as radio", now + 300);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
    ack_writes(&mut session, &eff, now + 300);
    let eff = session.on_frame(&[RESP_OK], now + 305);
    assert!(sent_frames(&eff).is_empty());

    // 5. Persisted by channel secret across restore_parts
    session.set_channel_region(0, Some("mow"));
    let meta = session.meta_snapshot();
    assert_eq!(
        meta.channel_regions.get(&"8b".repeat(16)).map(String::as_str),
        Some("mow")
    );
    let mut restored = MeshSession::new("Ommesh");
    restored.restore_parts(meta, Default::default());
    assert_eq!(restored.channel_region(0).as_deref(), Some("mow"));
}

#[test]
fn region_survey_discovers_repeaters_and_uses_temp_direct_route_for_routeless() {
    let now = 1_730_000_500_000;
    let bob = [0xB1u8; 32];
    let hill = [0xC1u8; 32];
    let stranger = [0xD2u8; 32];
    let bob_hex = meshcore_protocol::bytes::to_hex(&bob);
    let hill_hex = meshcore_protocol::bytes::to_hex(&hill);

    let mut session = MeshSession::new("Ommesh");
    handshake_protocol13_with_region(
        &mut session,
        now,
        None,
        &[
            ("Bob", bob, ADV_TYPE_REPEATER, 1, &[0x3F]),
            ("Hill", hill, ADV_TYPE_REPEATER, OUT_PATH_UNKNOWN, &[]),
        ],
    );

    let eff = session.start_region_survey(Some(60), now + 100);
    let discover_frames = sent_frames(&eff);
    assert_eq!(discover_frames.len(), 1);
    assert_eq!(discover_frames[0].1[0], CMD_SEND_CONTROL_DATA);
    let tag_bytes = discover_frames[0].1[3..7].to_vec();
    ack_writes(&mut session, &eff, now + 100);

    let eff = session.on_frame(&[RESP_OK], now + 105);
    let listen_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 60 => Some(*timer_id),
            _ => None,
        })
        .expect("listen timer scheduled");
    assert_eq!(
        session.snapshot().region_survey.as_ref().map(|s| s.phase.as_str()),
        Some("listening")
    );

    // Three repeaters answer discover with different heardThem SNRs: Hill (30) > Bob (20) > Stranger (10)
    for (key, snr) in [(bob, 20i8), (hill, 30i8), (stranger, 10i8)] {
        let mut w = ByteWriter::new();
        w.u8(PUSH_CONTROL_DATA)
            .i8(snr)
            .i8(-100)
            .u8(0)
            .u8(0x92) // CTL_NODE_DISCOVER_RESP | ADV_TYPE_REPEATER
            .i8(-10)
            .bytes(&tag_bytes)
            .bytes(&key);
        session.on_frame(&w.into_bytes(), now + 120);
    }

    // Listen timer finishes -> asks Hill first, setting temporary direct route (out_path_len = 0)
    let eff = session.on_timeout(listen_timer, now + 170);
    let f_hill_route = sent_frames(&eff);
    assert_eq!(f_hill_route.len(), 1);
    assert_eq!(f_hill_route[0].1[0], CMD_ADD_UPDATE_CONTACT);
    assert_eq!(&f_hill_route[0].1[1..33], &hill);
    assert_eq!(f_hill_route[0].1[35], 0); // direct 0-hop
    // Contact's stored out_path_len remains 0xFF (not mutated in session state)
    assert_eq!(
        session
            .snapshot()
            .contacts
            .iter()
            .find(|c| c.public_key == hill_hex)
            .unwrap()
            .out_path_len,
        OUT_PATH_UNKNOWN
    );
    ack_writes(&mut session, &eff, now + 170);

    let eff = session.on_frame(&[RESP_OK], now + 175);
    let f_hill_anon = sent_frames(&eff);
    assert_eq!(f_hill_anon[0].1[0], CMD_SEND_ANON_REQ);
    assert_eq!(&f_hill_anon[0].1[1..33], &hill);
    assert_eq!(&f_hill_anon[0].1[33..], &[0x01, 0x00]);
    ack_writes(&mut session, &eff, now + 175);

    // Radio replies Sent(tag=101) -> pumps resetPath for Hill!
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(101).u32(2500);
    let eff = session.on_frame(&sent.into_bytes(), now + 180);
    let f_hill_reset = sent_frames(&eff);
    assert_eq!(f_hill_reset[0].1[0], CMD_RESET_PATH);
    assert_eq!(&f_hill_reset[0].1[1..33], &hill);
    ack_writes(&mut session, &eff, now + 180);
    session.on_frame(&[RESP_OK], now + 185);

    // Hill replies with "msk"
    let mut hill_bin = ByteWriter::new();
    hill_bin
        .u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(101)
        .u32(1_730_000_500)
        .bytes(b"msk");
    let eff = session.on_frame(&hill_bin.into_bytes(), now + 200);

    // Next up: Bob (already holds a route -> direct sendAnonReq with no addUpdateContact)
    let f_bob_anon = sent_frames(&eff);
    assert_eq!(f_bob_anon.len(), 1);
    assert_eq!(f_bob_anon[0].1[0], CMD_SEND_ANON_REQ);
    assert_eq!(&f_bob_anon[0].1[1..33], &bob);
    let _ = bob_hex;
    ack_writes(&mut session, &eff, now + 200);

    let mut sent_bob = ByteWriter::new();
    sent_bob.u8(RESP_SENT).u8(0).u32(102).u32(2500);
    session.on_frame(&sent_bob.into_bytes(), now + 205);

    let mut bob_bin = ByteWriter::new();
    bob_bin
        .u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(102)
        .u32(1_730_000_501)
        .bytes(b"*,msk,mow");
    let eff = session.on_frame(&bob_bin.into_bytes(), now + 220);

    // Next up: Stranger (not in contacts, allowed on protocol 13)
    let f_stranger_anon = sent_frames(&eff);
    assert_eq!(f_stranger_anon.len(), 1);
    assert_eq!(f_stranger_anon[0].1[0], CMD_SEND_ANON_REQ);
    assert_eq!(&f_stranger_anon[0].1[1..33], &stranger);
    ack_writes(&mut session, &eff, now + 220);

    let mut sent_str = ByteWriter::new();
    sent_str.u8(RESP_SENT).u8(0).u32(103).u32(2500);
    session.on_frame(&sent_str.into_bytes(), now + 225);

    let mut str_bin = ByteWriter::new();
    str_bin
        .u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(103)
        .u32(1_730_000_502)
        .bytes(b"*,msk");
    session.on_frame(&str_bin.into_bytes(), now + 240);

    let survey = session.snapshot().region_survey.expect("survey done");
    assert_eq!(survey.phase, "done");
    assert_eq!(survey.asked, 3);
    assert_eq!(survey.answered, 3);
    let got: Vec<(&str, u32)> = survey
        .regions
        .iter()
        .map(|r| (r.name.as_str(), r.repeaters))
        .collect();
    assert_eq!(got, vec![("msk", 3), ("*", 2), ("mow", 1)]);
}

#[test]
fn survey_ask_check_and_chunked_sign_data_match_protocol() {
    let mut session = MeshSession::new("test");
    let now = 1_750_000_000_000i64;
    let rep_key = [0xAAu8; 32];
    let rep_hex = rep_key.iter().map(|b| format!("{b:02x}")).collect::<String>();
    handshake_protocol13_with_region(&mut session, now, None, &[("Hill", rep_key, ADV_TYPE_REPEATER, 0, &[])]);

    // 1. Survey ask sends prefix-only repeater discover and resolves on listen timeout.
    let eff = session.send_survey_ask(now + 1_000);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_SEND_CONTROL_DATA);
    assert_eq!(frames[0].1[1], CTL_NODE_DISCOVER_REQ | 1, "prefix_only bit must be set");
    assert_eq!(frames[0].1[2], 1 << ADV_TYPE_REPEATER);
    let ask_tag = u32::from_le_bytes(frames[0].1[3..7].try_into().unwrap());
    ack_writes(&mut session, &eff, now + 1_000);
    let eff = session.on_frame(&[RESP_OK], now + 1_020);
    let listen_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 10_000 => Some(*timer_id),
            _ => None,
        })
        .expect("10s listen timer");

    // Prefix-only repeater reply resolves to full contact key.
    let mut resp = ByteWriter::new();
    resp.u8(PUSH_CONTROL_DATA)
        .i8(20) // +5.0 dB heardThem
        .i8(-88)
        .u8(0)
        .u8(CTL_NODE_DISCOVER_RESP | ADV_TYPE_REPEATER)
        .i8(12) // +3.0 dB heardUs
        .u32(ask_tag)
        .bytes(&rep_key[..8]);
    session.on_frame(&resp.into_bytes(), now + 1_500);

    let eff = session.on_timeout(listen_timer, now + 11_020);
    let ask_res = eff.iter().find_map(|e| match e {
        SessionEffect::SurveyAskResult { ok, replies } => Some((*ok, replies.clone())),
        _ => None,
    });
    let (ok, replies) = ask_res.expect("SurveyAskResult emitted");
    assert!(ok);
    assert_eq!(replies.len(), 1);
    assert_eq!(replies[0].key_hex, rep_hex);
    assert_eq!(replies[0].snr_in, 3.0);
    assert_eq!(replies[0].snr_out, 5.0);

    // 2. Survey check sends 1-hop trace with power-of-two hash width (3 -> 2 bytes, flags = 1)
    // and emits SurveyCheckResult without overwriting last_trace.
    let eff = session.send_survey_check(&rep_hex, 3, now + 12_000);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_SEND_TRACE_PATH);
    let check_tag = u32::from_le_bytes(frames[0].1[1..5].try_into().unwrap());
    let check_flags = frames[0].1[9];
    assert_eq!(check_flags, 1, "3-byte route mode traces on 2-byte hashes (flags=1)");
    assert_eq!(&frames[0].1[10..], &rep_key[..2]);
    ack_writes(&mut session, &eff, now + 12_000);
    let mut sent_trace = ByteWriter::new();
    sent_trace.u8(RESP_SENT).u8(0).u32(check_tag).u32(2_400);
    let eff = session.on_frame(&sent_trace.into_bytes(), now + 12_020);
    let check_timer = eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 2_400 => Some(*timer_id),
            _ => None,
        })
        .expect("check timer armed from est_timeout_ms");

    let mut trace_push = ByteWriter::new();
    trace_push
        .u8(PUSH_TRACE_DATA)
        .u8(0)
        .u8(2) // path len
        .u8(1) // flags
        .u32(check_tag)
        .u32(0)
        .bytes(&rep_key[..2])
        .i8(16) // +4.0 dB us
        .i8(24); // +6.0 dB them
    let eff = session.on_frame(&trace_push.into_bytes(), now + 12_400);
    assert!(eff
        .iter()
        .any(|e| matches!(e, SessionEffect::CancelTimer { timer_id } if *timer_id == check_timer)));
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::SurveyCheckResult { key, ok: true, refused: false, snrs }
            if key == &rep_hex && snrs == &vec![4.0, 6.0]
    )));
    assert!(session.snapshot().last_trace.is_none());

    // 3. Multi-chunk sign_data (> 128 bytes -> SignStart, 2x SignData, SignFinish -> SignResult).
    let payload = vec![0x5Au8; 200];
    let eff = session.sign_data(42, payload.clone(), now + 15_000);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1, vec![CMD_SIGN_START]);
    ack_writes(&mut session, &eff, now + 15_000);

    let mut sign_start_resp = ByteWriter::new();
    sign_start_resp.u8(RESP_SIGN_START).u8(0).u32(8192);
    let eff = session.on_frame(&sign_start_resp.into_bytes(), now + 15_020);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_SIGN_DATA);
    assert_eq!(frames[0].1.len(), 1 + 128);
    ack_writes(&mut session, &eff, now + 15_020);

    let eff = session.on_frame(&[RESP_OK], now + 15_040);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_SIGN_DATA);
    assert_eq!(frames[0].1.len(), 1 + 72);
    ack_writes(&mut session, &eff, now + 15_040);

    let eff = session.on_frame(&[RESP_OK], now + 15_060);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1, vec![CMD_SIGN_FINISH]);
    ack_writes(&mut session, &eff, now + 15_060);

    let expected_sig = vec![0xCDu8; 64];
    let mut sig_resp = ByteWriter::new();
    sig_resp.u8(RESP_SIGNATURE).bytes(&expected_sig);
    let eff = session.on_frame(&sig_resp.into_bytes(), now + 15_080);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::SignResult {
            request_id: 42,
            signature: Some(sig),
            error: None
        } if sig == &expected_sig
    )));
}

#[test]
fn routing_tool_stack_steps_back_through_links_nested_neighbours_and_route() {
    use meshcore_domain::routing::{MeshRoutingTool, NeighbourFilter};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    let key_a = "aa".repeat(32);
    let key_b = "bb".repeat(32);
    let key_c = "cc".repeat(32);

    // 1. Neighbours(A) -> link B -> Neighbours(B) -> step back step-by-step preserving filter edits.
    session.routing_open_neighbours(&key_a, None, now);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert!(matches!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Neighbours { ref key, link: None, .. }) if key == &key_a
    ));

    let filter1 = NeighbourFilter {
        min_snr: Some(-5.0),
        from_km: 1.0,
        to_km: Some(20.0),
        recent: false,
    };
    session.routing_set_neighbour_filter(filter1.clone(), now + 10);
    session.routing_set_neighbour_link(Some(key_b.clone()), now + 20);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert!(matches!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Neighbours { ref key, link: Some(ref l), .. }) if key == &key_a && l == &key_b
    ));

    // Drill into neighbour B's neighbours: link A—B goes onto stack, filter carries over.
    session.routing_open_neighbours(&key_b, None, now + 30);
    assert!(session.routing_snapshot().has_previous_tool);
    assert_eq!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Neighbours {
            key: key_b.clone(),
            link: None,
            filter: filter1,
        })
    );

    // Tightening filter inside B's neighbours stays when stepping back to A—B.
    let filter2 = NeighbourFilter {
        min_snr: Some(0.0),
        from_km: 0.0,
        to_km: None,
        recent: true,
    };
    session.routing_set_neighbour_filter(filter2.clone(), now + 40);
    session.routing_set_neighbour_link(Some(key_c.clone()), now + 50);

    // Step 1: link B—C -> list B (stack still holds A—B).
    session.routing_close_tool(now + 60);
    assert!(session.routing_snapshot().has_previous_tool);
    assert_eq!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Neighbours {
            key: key_b.clone(),
            link: None,
            filter: filter2.clone(),
        })
    );

    // Step 2: list B -> link A—B with filter2 preserved (stack now empty).
    session.routing_close_tool(now + 70);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert_eq!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Neighbours {
            key: key_a.clone(),
            link: Some(key_b.clone()),
            filter: filter2.clone(),
        })
    );

    // Step 3: link A—B -> list A.
    session.routing_close_tool(now + 80);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert_eq!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Neighbours {
            key: key_a.clone(),
            link: None,
            filter: filter2,
        })
    );

    // Step 4: list A -> None (UI returns to node A's profile).
    session.routing_close_tool(now + 90);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert!(session.routing_snapshot().active_tool.is_none());

    // 2. Route(A) -> Neighbours(A) -> Back returns to Route(A) -> Back returns to None.
    session.routing_open_route(&key_a, None, now + 100);
    assert!(!session.routing_snapshot().has_previous_tool);
    session.routing_open_neighbours(&key_a, None, now + 110);
    assert!(session.routing_snapshot().has_previous_tool);
    session.routing_close_tool(now + 120);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert_eq!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Route {
            key: key_a.clone(),
            draft: None,
        })
    );

    // 3. Route(A) -> Span(A) -> select B -> Back returns to Route(A); close_all clears stack.
    session.routing_open_span(&key_a, None, now + 130);
    assert!(session.routing_snapshot().has_previous_tool);
    session.routing_open_span(&key_a, Some(key_b.clone()), now + 140);
    assert!(session.routing_snapshot().has_previous_tool);
    session.routing_close_tool(now + 150);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert_eq!(
        session.routing_snapshot().active_tool,
        Some(MeshRoutingTool::Route {
            key: key_a.clone(),
            draft: None,
        })
    );
    session.routing_open_neighbours(&key_a, Some(key_b.clone()), now + 160);
    assert!(session.routing_snapshot().has_previous_tool);
    session.routing_close_all_tools(now + 170);
    assert!(!session.routing_snapshot().has_previous_tool);
    assert!(session.routing_snapshot().active_tool.is_none());
}

#[test]
fn repeater_card_parity_histories_clock_owner_mcrs_access_settings_and_undo() {
    use meshcore_protocol::codes::{
        ADV_TYPE_REPEATER, CMD_ADD_UPDATE_CONTACT, CMD_RESET_PATH, CMD_SEND_BINARY_REQ,
        CMD_SEND_LOGIN, CMD_SEND_TXT_MSG, MCRS_SUB_INFO, PUSH_BINARY_RESPONSE, PUSH_LOGIN_SUCCESS,
        PUSH_MSG_WAITING, PUSH_STATUS_RESPONSE, PUSH_TELEMETRY_RESPONSE, REQ_GET_ACCESS_LIST,
        REQ_GET_OWNER_INFO, REQ_MCRS, RESP_CONTACT_MSG_RECV_V3, RESP_NO_MORE_MESSAGES, RESP_OK,
        RESP_SENT, TXT_TYPE_CLI_DATA,
    };

    let mut session = MeshSession::new("Ommesh");
    let now = 1_760_000_000_000i64;
    let rep_key = [0xDDu8; 32];
    let rep_hex = "dd".repeat(32);

    // Handshake with 1 repeater contact (1-hop route via 0xEE)
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("Self", &[0x11u8; 32]), now + 10);
    ack_writes(&mut session, &eff, now + 10);
    let eff = session.on_frame(&build_device_info(1), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);
    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 30);
    let mut rep_path = [0u8; 64];
    rep_path[0] = 0xEE;
    let mut cf = ByteWriter::new();
    cf.u8(RESP_CONTACT)
        .bytes(&rep_key)
        .u8(ADV_TYPE_REPEATER)
        .u8(0)
        .u8(1)
        .bytes(&rep_path)
        .fixed_string("Marksa", 32)
        .u32(1_760_000_000)
        .i32(54_935_000)
        .i32(73_389_000)
        .u32(1_760_000_000);
    session.on_frame(&cf.into_bytes(), now + 31);
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_760_000_000);
    let eff = session.on_frame(&ce.into_bytes(), now + 32);
    ack_writes(&mut session, &eff, now + 32);
    let eff = session.on_frame(&[RESP_BATT_AND_STORAGE, 0x8C, 0x0F, 1, 0, 0, 0, 10, 0, 0, 0], now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 38);
    ack_writes(&mut session, &eff, now + 38);
    let mut ch = ByteWriter::new();
    ch.u8(RESP_CHANNEL_INFO).u8(0).fixed_string("Public", 32).bytes(&[1u8; 16]);
    let eff = session.on_frame(&ch.into_bytes(), now + 40);
    ack_writes(&mut session, &eff, now + 40);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 45);
    assert_eq!(session.status(), SessionStatus::Ready);

    // 1. Login records server_time, firmware_level and clears remote_active
    let eff = session.send_login(&rep_hex, "", now + 100);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_SEND_LOGIN));
    let active = session.meta_snapshot().remote_active.expect("remote_active set on login");
    assert_eq!(active.label, "sign in");
    assert_eq!(active.until_ms, Some(now + 100 + 15_000));
    ack_writes(&mut session, &eff, now + 100);
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(101).u32(1200);
    session.on_frame(&sent.into_bytes(), now + 110);
    let server_ts = ((now + 200) / 1000 - 120) as u32; // 120s behind
    let mut login_ok = ByteWriter::new();
    login_ok
        .u8(PUSH_LOGIN_SUCCESS)
        .u8(1)
        .bytes(&rep_key[..6])
        .u32(server_ts)
        .u8(3) // admin
        .u8(2); // firmware_level
    session.on_frame(&login_ok.into_bytes(), now + 200);
    let snap = session.meta_snapshot();
    assert!(snap.remote_active.is_none());
    let lr = snap.logins.get(&rep_hex).expect("login recorded");
    assert!(lr.ok);
    assert_eq!(lr.role, Some(3));
    assert_eq!(lr.firmware_level, Some(2));
    assert_eq!(lr.server_time, Some(server_ts));

    // 2. Two status polls record status_history (battery + noise) and clear/restore undo works
    for (i, (mv, noise)) in [(4100u16, -112i16), (4020u16, -110i16)].into_iter().enumerate() {
        let t = now + 1_000 + (i as i64) * 60_000;
        let mut st = ByteWriter::new();
        st.u8(PUSH_STATUS_RESPONSE)
            .u8(0)
            .bytes(&rep_key[..6])
            .u16(mv)
            .u16(0)
            .u16(noise as u16)
            .u16((-96i16) as u16)
            .u32(1000)
            .u32(500)
            .u32(120)
            .u32(86400)
            .u32(400)
            .u32(100)
            .u32(800)
            .u32(200)
            .u16(0)
            .u16(24u16)
            .u16(10)
            .u16(20)
            .u32(3600)
            .u32(5);
        session.on_frame(&st.into_bytes(), t);
    }
    assert_eq!(session.meta_snapshot().status_history[&rep_hex].len(), 2);

    // 3. Telemetry records voltage/current reading_history lines
    for (i, volts_cv) in [1240i16, 1255i16].into_iter().enumerate() {
        let t = now + 200_000 + (i as i64) * 60_000;
        let mut tel = ByteWriter::new();
        tel.u8(PUSH_TELEMETRY_RESPONSE)
            .u8(0)
            .bytes(&rep_key[..6])
            .u8(2)
            .u8(0x74)
            .bytes(&volts_cv.to_be_bytes());
        session.on_frame(&tel.into_bytes(), t);
    }
    assert_eq!(session.meta_snapshot().reading_history[&rep_hex]["2:voltage"].len(), 2);

    // Clear noise line down to latest sample and undo
    let (kept, _) = session.restart_reading_line(&rep_hex, "noise");
    let kept = kept.expect("kept backup");
    assert_eq!(session.meta_snapshot().status_history[&rep_hex].len(), 2); // battery stays, noise stripped on older
    assert!(session.meta_snapshot().status_history[&rep_hex][0].noise_floor.is_none());
    assert!(session.meta_snapshot().status_history[&rep_hex][1].noise_floor.is_some());
    session.restore_node_readings(kept);
    assert!(session.meta_snapshot().status_history[&rep_hex][0].noise_floor.is_some());

    // 4. OwnerInfo, NodeMcrs, and AccessList binary requests
    let eff = session.request_owner_info(&rep_hex, now + 300_000);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_SEND_BINARY_REQ && b[33] == REQ_GET_OWNER_INFO));
    ack_writes(&mut session, &eff, now + 300_000);
    let mut s1 = ByteWriter::new();
    s1.u8(RESP_SENT).u8(0).u32(501).u32(1500);
    session.on_frame(&s1.into_bytes(), now + 300_010);
    let mut br1 = ByteWriter::new();
    br1.u8(PUSH_BINARY_RESPONSE).u8(0).u32(501).string("v1.18.0-rs\nMarksa\nOmsk club");
    session.on_frame(&br1.into_bytes(), now + 300_100);
    let owner = session.meta_snapshot().owner_info.get(&rep_hex).cloned().expect("owner parsed");
    assert_eq!(owner.firmware, "v1.18.0-rs");
    assert_eq!(owner.owner, "Omsk club");

    let eff = session.request_node_mcrs(&rep_hex, now + 310_000);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_SEND_BINARY_REQ && b[33] == REQ_MCRS));
    ack_writes(&mut session, &eff, now + 310_000);
    let mut s2 = ByteWriter::new();
    s2.u8(RESP_SENT).u8(0).u32(502).u32(1500);
    session.on_frame(&s2.into_bytes(), now + 310_010);
    let mut br2 = ByteWriter::new();
    br2.u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(502)
        .u8(MCRS_SUB_INFO)
        .u8(3)
        .u8(1)
        .u8(1)
        .u32(42)
        .u32(0x14200)
        .u8(9)
        .bytes(b"1.18.0-rs");
    session.on_frame(&br2.into_bytes(), now + 310_100);
    let mcrs = session.meta_snapshot().node_mcrs.get(&rep_hex).cloned().expect("mcrs parsed");
    assert_eq!(mcrs.counter, 42);
    assert_eq!(mcrs.product_version, "1.18.0-rs");

    let eff = session.request_access_list(&rep_hex, now + 320_000);
    assert!(sent_frames(&eff).iter().any(|(_, b)| b[0] == CMD_SEND_BINARY_REQ && b[33] == REQ_GET_ACCESS_LIST));
    ack_writes(&mut session, &eff, now + 320_000);
    let mut s3 = ByteWriter::new();
    s3.u8(RESP_SENT).u8(0).u32(503).u32(1500);
    session.on_frame(&s3.into_bytes(), now + 320_010);
    let mut br3 = ByteWriter::new();
    br3.u8(PUSH_BINARY_RESPONSE).u8(0).u32(503).bytes(&[0x11; 6]).u8(3).bytes(&[0xAA; 6]).u8(2);
    session.on_frame(&br3.into_bytes(), now + 320_100);
    let acl = session.meta_snapshot().access_lists.get(&rep_hex).cloned().expect("acl parsed");
    assert_eq!(acl.entries.len(), 2);
    assert_eq!(acl.entries[0].permissions, 3);
    assert_eq!(acl.entries[1].permissions, 2);

    // 5. CLI get/set captures node_settings and updates clock drift from reply timestamp
    let cli_t = now + 330_000;
    let eff = session.send_cli(&rep_hex, "get tx", cli_t);
    let sent_cli = sent_frames(&eff)
        .into_iter()
        .find(|(_, b)| b[0] == CMD_SEND_TXT_MSG)
        .expect("cli sent");
    let raw_cmd = String::from_utf8(sent_cli.1[13..].to_vec()).unwrap();
    let tag = &raw_cmd[..2];
    ack_writes(&mut session, &eff, cli_t);
    let mut s4 = ByteWriter::new();
    s4.u8(RESP_SENT).u8(0).u32(504).u32(1200);
    let sent_eff = session.on_frame(&s4.into_bytes(), cli_t + 10);
    assert_eq!(
        session.meta_snapshot().consoles[&rep_hex].last().unwrap().status,
        "waiting",
        "CLI entry must stay waiting after local RESP_SENT until remote reply arrives"
    );
    assert!(
        sent_eff.iter().any(|e| matches!(e, SessionEffect::SetTimer { millis: 18_000, .. })),
        "CLI reply timeout timer should be scheduled on RESP_SENT"
    );
    let eff = session.on_frame(&[PUSH_MSG_WAITING], cli_t + 100);
    ack_writes(&mut session, &eff, cli_t + 100);
    let mut reply_frame = ByteWriter::new();
    let reply_ts = ((cli_t + 200) / 1000 - 45) as u32; // 45s behind
    reply_frame
        .u8(RESP_CONTACT_MSG_RECV_V3)
        .i8(28)
        .u16(0)
        .bytes(&rep_key[..6])
        .u8(0)
        .u8(TXT_TYPE_CLI_DATA)
        .u32(reply_ts)
        .string(&format!("{tag}|> 22"));
    let eff = session.on_frame(&reply_frame.into_bytes(), cli_t + 200);
    ack_writes(&mut session, &eff, cli_t + 200);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], cli_t + 210);
    let snap = session.meta_snapshot();
    assert_eq!(snap.node_settings[&rep_hex]["tx"].value, "22");
    let clock = snap.logins[&rep_hex].clock.as_ref().expect("clock recorded from CLI reply");
    assert_eq!(clock.drift, 45);
    assert!(!clock.reset);

    // 6. reset_node_clock marks clock as reset
    let eff = session.reset_node_clock(&rep_hex, now + 340_000);
    ack_writes(&mut session, &eff, now + 340_000);
    let mut s_clk = ByteWriter::new();
    s_clk.u8(RESP_SENT).u8(0).u32(5040).u32(1200);
    session.on_frame(&s_clk.into_bytes(), now + 340_010);
    assert!(session.meta_snapshot().logins[&rep_hex].clock.as_ref().unwrap().reset);

    // 7. relearn_return_path queues ResetPath -> SendLogin -> AddUpdateContact (restore route)
    let eff = session.relearn_return_path(&rep_hex, "secret", now + 350_000);
    let first_cmd = sent_frames(&eff).into_iter().next().unwrap().1[0];
    assert_eq!(first_cmd, CMD_RESET_PATH);
    ack_writes(&mut session, &eff, now + 350_000);
    let eff = session.on_frame(&[RESP_OK], now + 350_010);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SEND_LOGIN);
    ack_writes(&mut session, &eff, now + 350_010);
    let mut s5 = ByteWriter::new();
    s5.u8(RESP_SENT).u8(1).u32(505).u32(2500);
    let eff = session.on_frame(&s5.into_bytes(), now + 350_020);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_ADD_UPDATE_CONTACT);

    // 8. forget_node wipes managed state while keeping the contact
    session.forget_node(&rep_hex);
    let snap = session.meta_snapshot();
    assert!(!snap.logins.contains_key(&rep_hex));
    assert!(!snap.status_history.contains_key(&rep_hex));
    assert!(!snap.node_settings.contains_key(&rep_hex));
    assert!(snap.contacts.iter().any(|c| c.public_key == rep_hex));
}

fn build_device_info_v(max_channels: u8, firmware_ver_code: u8) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_DEVICE_INFO)
        .u8(firmware_ver_code)
        .u8(50) // max_contacts / 2 -> 100
        .u8(max_channels)
        .u32(654321) // ble_pin
        .fixed_string("2026-11-20", 12)
        .fixed_string("Heltec V4", 40)
        .fixed_string("v1.18.0", 20);
    w.into_bytes()
}

fn complete_handshake_v18(session: &mut MeshSession, now_ms: i64) {
    complete_handshake_with_device_info(session, now_ms, &build_device_info_v(2, 14));
}

fn complete_handshake_with_device_info(session: &mut MeshSession, now_ms: i64, device_info: &[u8]) {
    let self_key = [0x11u8; 32];
    let alice_key = [0xAAu8; 32];

    let eff = session.connect(now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_self_info("MyRadio", &self_key), now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(device_info, now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&[RESP_OK], now_ms);
    ack_writes(session, &eff, now_ms);

    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now_ms);
    session.on_frame(
        &build_contact_frame(RESP_CONTACT, "Alice", &alice_key, ADV_TYPE_CHAT),
        now_ms,
    );
    let mut end = ByteWriter::new();
    end.u8(RESP_END_OF_CONTACTS).u32(1_730_000_010);
    let eff = session.on_frame(&end.into_bytes(), now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_batt(4120), now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0], now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_channel_info(0, "Public", &[0x8b; 16]), now_ms);
    ack_writes(session, &eff, now_ms);

    let eff = session.on_frame(&build_channel_info(1, "", &[0u8; 16]), now_ms);
    ack_writes(session, &eff, now_ms);

    // NoMoreMessages triggers temporary flood scope cleanup on fw >= 11
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now_ms);
    if !sent_frames(&eff).is_empty() {
        ack_writes(session, &eff, now_ms);
        session.on_frame(&[RESP_OK], now_ms);
    }
    assert_eq!(session.status(), SessionStatus::Ready);
}

#[test]
fn routing_cancel_edit_clears_draft_via_ping_and_message_ping_tracks_live_retries() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    // Add a repeater so we can test a draft `via` ping on Alice.
    let rep_key = [0xBBu8; 32];
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "RepB", &rep_key, ADV_TYPE_REPEATER),
        now + 10,
    );
    let alice_hex = "aa".repeat(32);

    // Open route tool on Alice, start a draft `via` ping, then cancel route edit -> via ping MUST clear.
    session.routing_open_route(&alice_hex, Some(vec!["bb".into()]), now + 20);
    let eff = session.routing_ping(&alice_hex, Some(vec!["bb".into()]), now + 30);
    ack_writes(&mut session, &eff, now + 30);
    let mut trace_sent = ByteWriter::new();
    trace_sent.u8(RESP_SENT).u8(0).u32(0x0000_0099).u32(1_500);
    session.on_frame(&trace_sent.into_bytes(), now + 35);
    assert!(
        session.routing_snapshot().pings.contains_key(&alice_hex),
        "draft via ping must be active"
    );

    let cancel_eff = session.routing_cancel_route_edit(now + 40);
    assert!(
        !session.routing_snapshot().pings.contains_key(&alice_hex),
        "cancel_route_edit must clear draft via ping"
    );
    assert!(
        cancel_eff
            .iter()
            .any(|e| matches!(e, SessionEffect::RoutingChanged)),
        "cancel_route_edit must emit RoutingChanged"
    );

    // Message ping live try_no / tries tracking across DM auto-retry.
    session.set_send_tries(3);
    let eff = session.routing_ping_by_message(&alice_hex, now + 100);
    ack_writes(&mut session, &eff, now + 100);

    // First attempt RESP_SENT (ack_tag 0x0001_0001)
    let mut s1 = ByteWriter::new();
    s1.u8(RESP_SENT).u8(0).u32(0x0001_0001).u32(2_000);
    let eff_s1 = session.on_frame(&s1.into_bytes(), now + 110);
    let mp1 = session
        .routing_snapshot()
        .message_pings
        .get(&alice_hex)
        .cloned()
        .expect("message ping active on try 1");
    assert!(mp1.running);
    assert_eq!(mp1.try_no, 1);
    assert_eq!(mp1.tries, 3);

    // Fire ack timeout -> automatic retry 2 fires immediately and updates try_no = 2 of 3.
    let ack_timer_1 = eff_s1
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
            _ => None,
        })
        .expect("ack timer armed after RESP_SENT");
    let eff_retry = session.on_timeout(ack_timer_1, now + 10_000);
    assert!(
        sent_frames(&eff_retry)
            .iter()
            .any(|(_, b)| b[0] == CMD_SEND_TXT_MSG),
        "try 2 must transmit immediately on first ack timeout"
    );
    ack_writes(&mut session, &eff_retry, now + 10_000);
    let mp2 = session
        .routing_snapshot()
        .message_pings
        .get(&alice_hex)
        .cloned()
        .expect("message ping active on try 2");
    assert!(mp2.running);
    assert_eq!(mp2.try_no, 2);
    assert_eq!(mp2.tries, 3);

    // Confirm delivery on try 2 -> message ping succeeds.
    let mut s2 = ByteWriter::new();
    s2.u8(RESP_SENT).u8(1).u32(0x0001_0002).u32(2_000);
    session.on_frame(&s2.into_bytes(), now + 10_050);
    let mut conf = ByteWriter::new();
    conf.u8(PUSH_SEND_CONFIRMED).u32(0x0001_0002).u32(620);
    session.on_frame(&conf.into_bytes(), now + 10_670);

    let mp_done = session
        .routing_snapshot()
        .message_pings
        .get(&alice_hex)
        .cloned()
        .expect("completed message ping kept");
    assert!(!mp_done.running);
    assert!(mp_done.ok);
    assert_eq!(mp_done.ms, Some(10_670 - 100));
    assert_eq!(mp_done.try_no, 2);
    assert_eq!(mp_done.tries, 3);
}

#[test]
fn disconnect_only_requeues_channel_text_never_handed_to_transport() {
    let now = 1_730_000_500_000;
    let conv = channel_conversation(0);
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);

    // SendFrame may already have reached the radio, even without on_write_done.
    let first = session.send_channel(0, "uncertain", now + 1);
    assert_eq!(sent_frames(&first)[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
    let second = session.send_channel(0, "still local", now + 2);
    assert!(sent_frames(&second).is_empty());
    assert!(sent_frames(&session.disconnect(None, now + 3)).is_empty());
    let saved = session.snapshot();
    let rows = &saved.messages[&conv];
    assert_eq!(rows[0].status, MessageStatus::Failed);
    assert!(rows[0].error.as_deref().is_some_and(|s| s.contains("delivery unknown")));
    assert_eq!(rows[1].status, MessageStatus::Queued);
    assert_eq!(rows[1].attempt, 0);

    let mut resumed = MeshSession::new("Ommesh");
    resumed.restore(saved);
    let eff = handshake_with_channel_key(&mut resumed, now + 4, &[0x8b; 16]);
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
    assert_eq!(frames[0].1[2], 0);
    assert!(frames[0].1[7..].starts_with(b"still local"));
    assert!(sent_frames(&ack_writes(&mut resumed, &eff, now + 5)).is_empty());
    assert!(sent_frames(&resumed.on_frame(&[RESP_OK], now + 6)).is_empty());
    let done = resumed.snapshot();
    assert_eq!(done.messages[&conv][0].status, MessageStatus::Failed);
    assert_eq!(done.messages[&conv][1].status, MessageStatus::Sent);
}

#[test]
fn channel_timeout_after_write_is_ambiguous_and_never_automatically_replayed() {
    let now = 1_730_000_500_000;
    let conv = channel_conversation(0);
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let sent = session.send_channel(0, "write succeeded locally", now + 1);
    let timer = ack_writes(&mut session, &sent, now + 2).into_iter().find_map(|e| match e {
        SessionEffect::SetTimer { timer_id, millis: 8_000 } => Some(timer_id),
        _ => None,
    }).expect("channel response timeout");
    let expired = session.on_timeout(timer, now + 8_002);
    assert!(sent_frames(&expired).is_empty());
    session.disconnect(None, now + 8_003);
    let saved = session.snapshot();
    let row = &saved.messages[&conv][0];
    assert_eq!(row.status, MessageStatus::Failed);
    assert!(row.error.as_deref().is_some_and(|s| s.contains("delivery unknown")));
    let mut resumed = MeshSession::new("Ommesh");
    resumed.restore(saved);
    let eff = handshake_with_channel_key(&mut resumed, now + 8_004, &[0x8b; 16]);
    assert!(sent_frames(&eff).is_empty());
    assert_eq!(resumed.snapshot().messages[&conv][0].status, MessageStatus::Failed);
}

#[test]
fn disconnect_keeps_unsent_channel_text_held_when_the_slot_key_changes() {
    let now = 1_730_000_500_000;
    let conv = channel_conversation(0);
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    session.send_channel(0, "uncertain", now + 1);
    let second = session.send_channel(0, "for the original channel", now + 2);
    assert!(sent_frames(&second).is_empty());
    let fingerprint = session.snapshot().messages[&conv][1].channel_fingerprint.clone().unwrap();
    session.disconnect(None, now + 3);

    let eff = handshake_with_channel_key(&mut session, now + 4, &[0x42; 16]);
    assert!(sent_frames(&eff).is_empty());
    let snap = session.snapshot();
    let held = &snap.messages[&conv][1];
    assert_eq!(held.status, MessageStatus::Queued);
    assert_eq!(held.channel_fingerprint.as_ref(), Some(&fingerprint));
    assert!(held.error.as_deref().is_some_and(|s| !s.is_empty()));
}

#[test]
fn disconnect_does_not_requeue_a_manual_channel_retry_waiting_in_the_fifo() {
    let now = 1_730_000_500_000;
    let conv = channel_conversation(0);
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    session.send_channel(0, "possibly sent", now + 1);
    session.disconnect(None, now + 2);
    let id = session.snapshot().messages[&conv][0].id.clone();
    let eff = handshake_with_channel_key(&mut session, now + 3, &[0x8b; 16]);
    assert!(sent_frames(&eff).is_empty());

    let blocker = session.send_channel(0, "in flight", now + 4);
    assert_eq!(sent_frames(&blocker)[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
    let retry = session.retry_message(&conv, &id, false, now + 5);
    assert!(sent_frames(&retry).is_empty());
    assert_eq!(session.snapshot().messages[&conv][0].attempt, 1);
    session.disconnect(None, now + 6);
    assert_eq!(session.snapshot().messages[&conv][0].status, MessageStatus::Failed);
    let eff = handshake_with_channel_key(&mut session, now + 7, &[0x8b; 16]);
    assert!(sent_frames(&eff).is_empty());
}

#[test]
fn offline_channel_queue_requires_current_link_confirmation_of_the_composed_channel() {
    let now = 1_730_000_500_000;
    let conv = channel_conversation(0);
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    session.disconnect(None, now + 1);
    session.send_channel(0, "offline note", now + 2);
    let saved = session.snapshot();
    let fingerprint = saved.messages[&conv][0].channel_fingerprint.clone().unwrap();
    assert_eq!(fingerprint.len(), 64);
    assert_ne!(fingerprint, "8b".repeat(16));

    // The usual EARLY Ready (clock synced, channels not yet read) isn't a send permit.
    let mut resumed = MeshSession::new("Ommesh");
    resumed.restore(saved.clone());
    let eff = resumed.connect(now + 3);
    ack_writes(&mut resumed, &eff, now + 3);
    let eff = resumed.on_frame(&build_self_info("MyRadio", &[0x11; 32]), now + 4);
    ack_writes(&mut resumed, &eff, now + 4);
    let eff = resumed.on_frame(&build_device_info(2), now + 5);
    ack_writes(&mut resumed, &eff, now + 5);
    resumed.on_frame(&[RESP_OK], now + 6);
    assert_eq!(resumed.status(), SessionStatus::Ready);
    assert_eq!(resumed.snapshot().messages[&conv][0].status, MessageStatus::Queued);

    // Registry on the radio confirms the same key; the stored outbox item is released.
    let mut confirmed = MeshSession::new("Ommesh");
    confirmed.restore(saved.clone());
    complete_handshake(&mut confirmed, now + 7);
    assert_eq!(confirmed.snapshot().messages[&conv][0].status, MessageStatus::Sending);

    for original in [None, Some("a".repeat(64))] {
        let mut saved = saved.clone();
        let prior = &mut saved.messages.get_mut(&conv).unwrap()[0];
        prior.channel_fingerprint = original;
        let mut held = MeshSession::new("Ommesh");
        held.restore(saved);
        complete_handshake(&mut held, now + 8);
        let snap = held.snapshot();
        let row = &snap.messages[&conv][0];
        assert_eq!(row.status, MessageStatus::Queued);
        assert!(row.error.as_ref().is_some_and(|s| !s.is_empty()));
        assert_eq!(row.text, "offline note");
        assert!(sent_frames(&held.retry_message(&conv, &row.id, false, now + 9)).is_empty());
    }
}

#[test]
fn offline_queue_flushes_on_ready_and_discard_queued_removes_message() {
    use meshcore_session::SelfInfoRecord;

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    let self_key = "11".repeat(32);
    let alice_hex = "aa".repeat(32);

    // Resume cached radio offline (no transport yet).
    let cached_self = SelfInfoRecord {
        name: "MyRadio".into(),
        public_key: self_key,
        adv_type: ADV_TYPE_CHAT,
        tx_power: 20,
        max_tx_power: 22,
        lat: 55.0,
        lon: 73.0,
        frequency_khz: 869_525,
        bandwidth_hz: 250_000,
        spreading_factor: 11,
        coding_rate: 5,
        manual_add_contacts: 0,
        telemetry_mode_base: 0,
        telemetry_mode_location: 0,
        telemetry_mode_environment: 0,
        advert_loc_policy: 0,
        multi_acks: 0,
    };
    session.resume_cached(Some(cached_self), None);

    // Queue a DM (with explicit flood + original text) and a channel message while offline.
    let dm_eff = session.send_direct_options(
        &alice_hex,
        "packed text",
        true,
        Some("original typed text"),
        now,
    );
    assert!(sent_frames(&dm_eff).is_empty(), "offline send must not emit frames");
    let ch_eff = session.send_channel_options(0, "queued channel msg", Some("raw ch"), now + 10);
    assert!(sent_frames(&ch_eff).is_empty());

    let dm_conv = contact_conversation(&alice_hex);
    let ch_conv = channel_conversation(0);
    let snap = session.snapshot();
    assert_eq!(snap.messages[&dm_conv].len(), 1);
    assert_eq!(snap.messages[&dm_conv][0].status, MessageStatus::Queued);
    assert!(snap.messages[&dm_conv][0].flood);
    assert_eq!(
        snap.messages[&dm_conv][0].original.as_deref(),
        Some("original typed text")
    );
    assert_eq!(snap.messages[&ch_conv][0].status, MessageStatus::Queued);
    assert_eq!(snap.messages[&ch_conv][0].original.as_deref(), Some("raw ch"));

    // Discard the queued channel message before reconnecting.
    let ch_msg_id = snap.messages[&ch_conv][0].id.clone();
    let disc_eff = session.discard_queued_message(&ch_conv, &ch_msg_id);
    assert!(disc_eff
        .iter()
        .any(|e| matches!(e, SessionEffect::MessageDeleted { message_id, .. } if message_id == &ch_msg_id)));
    assert!(session.snapshot().messages[&ch_conv].is_empty());

    // Now connect and drive handshake until Ready -> queued DM flushes automatically!
    let eff = session.connect(now + 1_000);
    ack_writes(&mut session, &eff, now + 1_000);
    let eff = session.on_frame(&build_self_info("MyRadio", &[0x11u8; 32]), now + 1_010);
    ack_writes(&mut session, &eff, now + 1_010);
    let eff = session.on_frame(&build_device_info(2), now + 1_020);
    ack_writes(&mut session, &eff, now + 1_020);
    // RESP_OK for SetTime transitions session to Ready and flushes queued DM.
    let eff_ready = session.on_frame(&[RESP_OK], now + 1_030);
    assert_eq!(session.status(), SessionStatus::Ready);
    let dm_msg = &session.snapshot().messages[&dm_conv][0];
    assert_eq!(
        dm_msg.status,
        MessageStatus::Sending,
        "queued DM must transition to Sending on Ready"
    );
    let _ = eff_ready;
}

#[test]
fn dm_auto_retry_ladder_cancel_late_ack_and_room_no_retry() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    // Also add a Room Server contact to verify rooms never auto-retry past attempt 1.
    let room_key = [0xDDu8; 32];
    let room_hex = "dd".repeat(32);
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "TownHall", &room_key, ADV_TYPE_ROOM),
        now + 10,
    );

    // Clamp check: set_send_tries(99) -> 8, set_send_tries(0) -> 1, then set to 3.
    session.set_send_tries(99);
    assert_eq!(session.meta_snapshot().send_tries, 8);
    session.set_send_tries(0);
    assert_eq!(session.meta_snapshot().send_tries, 1);
    session.set_send_tries(3);
    assert_eq!(session.meta_snapshot().send_tries, 3);

    // Room post gets max_attempts = 1 even with send_tries = 3.
    let r_eff = session.send_direct(&room_hex, "Room post", now + 50);
    ack_writes(&mut session, &r_eff, now + 50);
    let mut r_sent = ByteWriter::new();
    r_sent.u8(RESP_SENT).u8(0).u32(0x7777_0001).u32(1_500);
    let r_ack_eff = session.on_frame(&r_sent.into_bytes(), now + 60);
    let room_conv = contact_conversation(&room_hex);
    assert_eq!(session.snapshot().messages[&room_conv][0].max_attempts, 1);
    let r_timer = r_ack_eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
            _ => None,
        })
        .expect("room ack timer");
    let r_to_eff = session.on_timeout(r_timer, now + 10_000);
    assert!(sent_frames(&r_to_eff).is_empty(), "room must not auto-retry");
    assert_eq!(
        session.snapshot().messages[&room_conv][0].status,
        MessageStatus::Unconfirmed
    );

    // Direct message to Alice with send_tries = 3:
    let alice_hex = "aa".repeat(32);
    let alice_conv = contact_conversation(&alice_hex);
    let eff = session.send_direct(&alice_hex, "Reach Alice", now + 20_000);
    ack_writes(&mut session, &eff, now + 20_000);
    let msg_id = session.snapshot().messages[&alice_conv][0].id.clone();

    // Attempt 1 RESP_SENT (ack_tag 0xAAAA_0001)
    let mut s1 = ByteWriter::new();
    s1.u8(RESP_SENT).u8(0).u32(0xAAAA_0001).u32(2_000);
    let e1 = session.on_frame(&s1.into_bytes(), now + 20_050);
    let ack1_timer = e1
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
            _ => None,
        })
        .expect("ack1 timer");

    // Attempt 1 times out -> immediate attempt 2 (DIRECT_LADDER_MS[1] == 0).
    let e_try2 = session.on_timeout(ack1_timer, now + 30_000);
    assert!(sent_frames(&e_try2).iter().any(|(_, b)| b[0] == CMD_SEND_TXT_MSG));
    ack_writes(&mut session, &e_try2, now + 30_000);

    // Attempt 2 RESP_SENT (ack_tag 0xAAAA_0002), while 0xAAAA_0001 stays in past_ack_tags.
    let mut s2 = ByteWriter::new();
    s2.u8(RESP_SENT).u8(1).u32(0xAAAA_0002).u32(2_000);
    let e2 = session.on_frame(&s2.into_bytes(), now + 30_050);
    let ack2_timer = e2
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
            _ => None,
        })
        .expect("ack2 timer");
    assert!(session.snapshot().messages[&alice_conv][0]
        .past_ack_tags
        .contains(&0xAAAA_0001));

    // Attempt 2 times out -> schedules retry 3 after 45_000ms (DIRECT_LADDER_MS[2]).
    let e_wait3 = session.on_timeout(ack2_timer, now + 40_000);
    let retry3_timer = e_wait3
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 45_000 => Some(*timer_id),
            _ => None,
        })
        .expect("45s retry ladder timer");
    let m_waiting = &session.snapshot().messages[&alice_conv][0];
    assert_eq!(m_waiting.status, MessageStatus::Unconfirmed);
    assert_eq!(m_waiting.next_retry_at, Some(now + 40_000 + 45_000));

    // User cancels scheduled retry -> timer cancelled & next_retry_at cleared.
    let e_cancel = session.cancel_message_retry(&alice_conv, &msg_id, now + 41_000);
    assert!(e_cancel
        .iter()
        .any(|e| matches!(e, SessionEffect::CancelTimer { timer_id } if *timer_id == retry3_timer)));
    assert_eq!(
        session.snapshot().messages[&alice_conv][0].next_retry_at,
        None
    );

    // Late PUSH_SEND_CONFIRMED for Attempt 1's old ack_tag STILL delivers the message!
    let mut late_conf = ByteWriter::new();
    late_conf.u8(PUSH_SEND_CONFIRMED).u32(0xAAAA_0001).u32(950);
    session.on_frame(&late_conf.into_bytes(), now + 42_000);
    let m_done = &session.snapshot().messages[&alice_conv][0];
    assert_eq!(m_done.status, MessageStatus::Delivered);
    assert_eq!(m_done.round_trip_ms, Some(950));
}

#[test]
fn channel_echoes_unheard_and_reaction_echoes_unread_read_retry() {
    use meshcore_protocol::group::{group_data_payload, group_text_payload};
    use meshcore_protocol::packet::{PAYLOAD_TYPE_GROUP_DATA, PAYLOAD_TYPE_GROUP_TEXT, ROUTE_TYPE_FLOOD};
    use meshcore_protocol::reaction::{encode_reaction, message_hash, Reaction};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake(&mut session, now);

    // Register a named repeater so echo `by_name` resolves.
    let rep_key = [0x42u8; 32];
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Hilltop-42", &rep_key, ADV_TYPE_REPEATER),
        now + 10,
    );

    let ch_conv = channel_conversation(0);
    let secret = [0x8bu8; 16];

    // 1. Send channel message -> RESP_OK arms 20s silence timer -> timeout marks Unheard.
    let eff = session.send_channel(0, "Hello hills!", now + 100);
    ack_writes(&mut session, &eff, now + 100);
    let ok_eff = session.on_frame(&[RESP_OK], now + 110);
    let silence_timer = ok_eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 20_000 => Some(*timer_id),
            _ => None,
        })
        .expect("20s channel silence timer");
    session.on_timeout(silence_timer, now + 20_110);
    let msg = session.snapshot().messages[&ch_conv][0].clone();
    assert_eq!(msg.status, MessageStatus::Unheard);

    // 2. Repeater echo arrives via PUSH_LOG_RX_DATA -> populates echoes & flips Unheard -> Sent!
    let group_payload = group_text_payload(&secret, msg.timestamp, "MyRadio", "Hello hills!");
    let mut raw_pkt = Vec::new();
    raw_pkt.push((PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD);
    raw_pkt.push(1); // 1 hop, 1-byte hash
    raw_pkt.push(0x42); // Hilltop-42
    raw_pkt.extend_from_slice(&group_payload);
    let mut log_rx = ByteWriter::new();
    log_rx.u8(PUSH_LOG_RX_DATA).i8(32).i8(-82).bytes(&raw_pkt); // +8.0 dB
    session.on_frame(&log_rx.into_bytes(), now + 21_000);

    let msg_after = session.snapshot().messages[&ch_conv][0].clone();
    assert_eq!(msg_after.status, MessageStatus::Sent);
    assert_eq!(msg_after.echoes.len(), 1);
    assert_eq!(msg_after.echoes[0].hops, 1);
    assert_eq!(msg_after.echoes[0].path_hex, "42");
    assert_eq!(msg_after.echoes[0].by_name.as_deref(), Some("Hilltop-42"));
    assert!((msg_after.echoes[0].snr - 8.0).abs() < 0.01);

    // 3. Outgoing channel reaction -> silence marks unheard -> retry -> echo increments relays & clears unheard!
    let r_eff = session.send_reaction(&ch_conv, &msg.id, "👍", now + 22_000);
    ack_writes(&mut session, &r_eff, now + 22_000);
    let r_ok = session.on_frame(&[RESP_OK], now + 22_010);
    let r_silence = r_ok
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 20_000 => Some(*timer_id),
            _ => None,
        })
        .expect("20s reaction silence timer");
    session.on_timeout(r_silence, now + 42_010);
    assert!(session.snapshot().messages[&ch_conv][0].reactions[0].unheard);

    // Retry reaction and deliver matching PUSH_LOG_RX_DATA PAYLOAD_TYPE_GROUP_DATA echo.
    let retry_r_eff = session.retry_reaction(&ch_conv, &msg.id, "👍", now + 43_000);
    let sent_r = sent_frames(&retry_r_eff);
    assert_eq!(sent_r.len(), 1);
    assert_eq!(sent_r[0].1[0], CMD_SEND_CHANNEL_DATA);
    let reaction_raw_payload = sent_r[0].1[5..].to_vec();
    ack_writes(&mut session, &retry_r_eff, now + 43_000);
    session.on_frame(&[RESP_OK], now + 43_010);

    let enc_data = group_data_payload(&secret, REACTION_DATA_TYPE, &reaction_raw_payload);
    let mut raw_data_pkt = Vec::new();
    raw_data_pkt.push((PAYLOAD_TYPE_GROUP_DATA << 2) | ROUTE_TYPE_FLOOD);
    raw_data_pkt.push(1);
    raw_data_pkt.push(0x42);
    raw_data_pkt.extend_from_slice(&enc_data);
    let mut log_rx2 = ByteWriter::new();
    log_rx2.u8(PUSH_LOG_RX_DATA).i8(20).i8(-90).bytes(&raw_data_pkt);
    session.on_frame(&log_rx2.into_bytes(), now + 43_200);

    let r0 = &session.snapshot().messages[&ch_conv][0].reactions[0];
    assert_eq!(r0.relays, 1);
    assert!(!r0.unheard);

    // 4. Incoming reaction from Alice to our message while unfocused -> unread=true + meta unreadReactionCounts -> mark_reactions_read clears.
    let hash = message_hash(&msg.text, msg.timestamp);
    let incoming_r = encode_reaction(&Reaction {
        target: hash.to_vec(),
        emoji: "🎉".into(),
        by: "Alice".into(),
        stamp: msg.timestamp + 50,
    })
    .unwrap();
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 44_000);
    ack_writes(&mut session, &eff, now + 44_000);
    let mut ch_data = ByteWriter::new();
    ch_data
        .u8(RESP_CHANNEL_DATA_RECV)
        .i8(24)
        .u16(0)
        .u8(0)
        .u8(1)
        .u16(REACTION_DATA_TYPE)
        .u8(incoming_r.len() as u8)
        .bytes(&incoming_r);
    let eff = session.on_frame(&ch_data.into_bytes(), now + 44_050);
    ack_writes(&mut session, &eff, now + 44_050);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 44_060);

    let meta = session.meta_snapshot();
    assert_eq!(meta.unread_reaction_counts.get(&ch_conv), Some(&1));
    assert_eq!(
        meta.unread_reaction_msg_ids.get(&ch_conv),
        Some(&vec![msg.id.clone()])
    );

    session.mark_reactions_read(&ch_conv, &[msg.id.clone()]);
    let meta2 = session.meta_snapshot();
    assert!(meta2.unread_reaction_counts.is_empty());
    assert!(meta2.unread_reaction_msg_ids.is_empty());
    assert!(session.snapshot().messages[&ch_conv][0]
        .reactions
        .iter()
        .all(|r| !r.unread));
}

#[test]
fn frequency_page_reads_back_radio_power_repeat_and_hash_after_ok() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    // All three writes go through the public session methods used by the Android screen.
    let mut device_info = build_device_info_v(2, 14);
    device_info.extend([0, 0]); // repeat and hash controls available, both initially off/zero
    complete_handshake_with_device_info(&mut session, now, &device_info);
    let params = session.set_radio_params_ext(869_525, 250_000, 10, 5, Some(true), now);
    assert_eq!(sent_frames(&params)[0].1[0], CMD_SET_RADIO_PARAMS);
    ack_writes(&mut session, &params, now);
    assert!(sent_frames(&session.set_tx_power(15, now)).is_empty());
    assert!(sent_frames(&session.set_path_hash_mode(2, now)).is_empty());

    for next in [CMD_SET_RADIO_TX_POWER, CMD_SET_PATH_HASH_MODE, CMD_APP_START] {
        let eff = session.on_frame(&[RESP_OK], now);
        // OK is not a report of what changed, even for radios that implement every setter.
        let meta = session.meta_snapshot();
        assert_eq!((meta.radio_self_reads, meta.radio_device_reads), (0, 0));
        let radio = meta.self_info.unwrap();
        assert_eq!((radio.spreading_factor, radio.tx_power), (11, 20));
        let device = meta.device_info.unwrap();
        assert_eq!((device.repeat_enabled, device.path_hash_mode), (Some(false), Some(0)));
        assert_eq!(sent_frames(&eff)[0].1[0], next);
        ack_writes(&mut session, &eff, now);
    }

    // The device kept SF10 but clamped transmit power to 14 and did not enable repeat.
    let mut reported = build_self_info("MyRadio", &[0x11; 32]);
    reported[2] = 14; // tx power
    reported[56] = 10; // spreading factor after frequency and bandwidth
    let eff = session.on_frame(&reported, now);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_DEVICE_QUERY);
    ack_writes(&mut session, &eff, now);
    let partial = session.meta_snapshot();
    assert_eq!((partial.radio_self_reads, partial.radio_device_reads), (1, 0));
    let mut info = build_device_info_v(2, 14);
    info.extend([0, 2]);
    assert!(sent_frames(&session.on_frame(&info, now)).is_empty());
    let meta = session.meta_snapshot();
    let radio = meta.self_info.unwrap();
    assert_eq!((radio.spreading_factor, radio.tx_power), (10, 14));
    let device = meta.device_info.unwrap();
    assert_eq!((device.repeat_enabled, device.path_hash_mode), (Some(false), Some(2)));
    assert_eq!((meta.radio_self_reads, meta.radio_device_reads), (1, 1));
    assert_eq!(meta.status, SessionStatus::Ready);
}

#[test]
fn frequency_page_old_radio_tx_only_reads_self_and_offline_keeps_last_report() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake(&mut session, now);
    let set = session.set_tx_power(17, now);
    ack_writes(&mut session, &set, now);
    let eff = session.on_frame(&[RESP_OK], now);
    assert_eq!(session.meta_snapshot().self_info.unwrap().tx_power, 20);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_APP_START);
    ack_writes(&mut session, &eff, now);
    let mut reported = build_self_info("MyRadio", &[0x11; 32]);
    reported[2] = 17;
    assert!(sent_frames(&session.on_frame(&reported, now)).is_empty());
    assert_eq!(session.meta_snapshot().self_info.unwrap().tx_power, 17);

    let set = session.set_tx_power(12, now);
    ack_writes(&mut session, &set, now);
    let eff = session.on_frame(&[RESP_OK], now);
    ack_writes(&mut session, &eff, now);
    session.disconnect(None, now);
    assert_eq!(session.meta_snapshot().self_info.unwrap().tx_power, 17);
}

#[test]
fn radio_settings_wifi_cli_sensors_archive_shared_resync_and_frame_recording() {
    use meshcore_protocol::push::{PushThreshold, PushableType};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_000_500_000;
    complete_handshake_v18(&mut session, now);

    // Enable raw frame recording and verify capture.
    session.set_record_frames(true);

    // 1. Auto-add config, allowed repeat freq, tuning, custom vars.
    let eff = session.set_auto_add_config(0x03, 4, now + 100);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SET_AUTO_ADD_CONFIG);
    ack_writes(&mut session, &eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);
    let aa = session.meta_snapshot().auto_add_config.expect("autoAdd saved");
    assert_eq!(aa.config, 0x03);
    assert_eq!(aa.max_hops, 4);

    let eff = session.get_allowed_repeat_freq(now + 200);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_ALLOWED_REPEAT_FREQ);
    ack_writes(&mut session, &eff, now + 200);
    let mut arf = ByteWriter::new();
    arf.u8(RESP_ALLOWED_REPEAT_FREQ)
        .u32(868_000)
        .u32(869_650)
        .u32(433_050)
        .u32(434_790);
    session.on_frame(&arf.into_bytes(), now + 210);
    let ranges = session
        .meta_snapshot()
        .allowed_repeat_freqs
        .expect("allowed repeat freqs read");
    assert_eq!(ranges.len(), 2);
    assert_eq!(ranges[0].lower_khz, 868_000);
    assert_eq!(ranges[1].upper_khz, 434_790);

    let eff = session.refresh_custom_vars(now + 300);
    ack_writes(&mut session, &eff, now + 300);
    let mut cv = ByteWriter::new();
    cv.u8(RESP_CUSTOM_VARS).string("gps:1,smartui_cli:1");
    session.on_frame(&cv.into_bytes(), now + 310);
    let vars = session.meta_snapshot().custom_vars;
    assert_eq!(vars.get("gps").map(String::as_str), Some("1"));
    assert_eq!(vars.get("smartui_cli").map(String::as_str), Some("1"));

    // 2. Trusted (flags 0x0E) & Remote control (0x10) on Alice.
    let alice_hex = "aa".repeat(32);
    let eff = session.set_trusted(&alice_hex, true, now + 400);
    ack_writes(&mut session, &eff, now + 400);
    session.on_frame(&[RESP_OK], now + 410);
    let eff = session.set_remote_control(&alice_hex, true, now + 420);
    ack_writes(&mut session, &eff, now + 420);
    session.on_frame(&[RESP_OK], now + 430);
    let alice = session
        .snapshot()
        .contacts
        .into_iter()
        .find(|c| c.public_key == alice_hex)
        .unwrap();
    assert_eq!(alice.flags & 0x0E, 0x0E);
    assert_eq!(alice.flags & 0x10, 0x10);

    // 3. sync_own_clock sets time when radio lags behind; sync_time_zone uses quiet CLI.
    let eff = session.sync_own_clock(0, now + 500);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_GET_DEVICE_TIME);
    ack_writes(&mut session, &eff, now + 500);
    let mut lagging_time = ByteWriter::new();
    lagging_time
        .u8(RESP_CURR_TIME)
        .u32(((now + 500) / 1000 - 120) as u32);
    let set_eff = session.on_frame(&lagging_time.into_bytes(), now + 510);
    assert_eq!(sent_frames(&set_eff)[0].1[0], CMD_SET_DEVICE_TIME);
    ack_writes(&mut session, &set_eff, now + 510);
    session.on_frame(&[RESP_OK], now + 520);

    // 4. Wi-Fi quiet CLI chain: read_wifi & read_wifi_password without polluting own_console!
    let eff = session.read_wifi(now + 600);
    let sent_ssid = sent_frames(&eff);
    assert_eq!(sent_ssid[0].1[0], CMD_RUN_CLI_COMMAND);
    let ssid_tag = std::str::from_utf8(&sent_ssid[0].1[1..3]).unwrap().to_string();
    ack_writes(&mut session, &eff, now + 600);
    let mut r1 = ByteWriter::new();
    r1.u8(RESP_CLI_REPLY).string(&format!("{ssid_tag}|> MeshWiFi"));
    let eff = session.on_frame(&r1.into_bytes(), now + 610);
    let en_tag = std::str::from_utf8(&sent_frames(&eff)[0].1[1..3]).unwrap().to_string();
    ack_writes(&mut session, &eff, now + 610);
    let mut r2 = ByteWriter::new();
    r2.u8(RESP_CLI_REPLY).string(&format!("{en_tag}|> on"));
    let eff = session.on_frame(&r2.into_bytes(), now + 620);
    let st_tag = std::str::from_utf8(&sent_frames(&eff)[0].1[1..3]).unwrap().to_string();
    ack_writes(&mut session, &eff, now + 620);
    let mut r3 = ByteWriter::new();
    r3.u8(RESP_CLI_REPLY).string(&format!("{st_tag}|> connected"));
    let eff = session.on_frame(&r3.into_bytes(), now + 630);
    let ip_tag = std::str::from_utf8(&sent_frames(&eff)[0].1[1..3]).unwrap().to_string();
    ack_writes(&mut session, &eff, now + 630);
    let mut r4 = ByteWriter::new();
    r4.u8(RESP_CLI_REPLY).string(&format!("{ip_tag}|> 192.168.1.42"));
    session.on_frame(&r4.into_bytes(), now + 640);

    let wifi = session.meta_snapshot().wifi_state.expect("wifi_state read");
    assert_eq!(wifi.ssid.as_deref(), Some("MeshWiFi"));
    assert!(wifi.enabled);
    assert!(wifi.connected);
    assert_eq!(wifi.ip.as_deref(), Some("192.168.1.42"));
    assert!(
        session.snapshot().own_console.is_empty(),
        "quiet Wi-Fi CLI must not pollute own_console"
    );

    // 5. Sensor series & push watch + unsolicited push telemetry ingestion.
    let sens_key = [0x55u8; 32];
    let sens_hex = "55".repeat(32);
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Weather-55", &sens_key, ADV_TYPE_SENSOR),
        now + 700,
    );

    let eff = session.request_sensor_series(&sens_hex, 3600, now + 710);
    assert_eq!(sent_frames(&eff)[0].1[0], CMD_SEND_BINARY_REQ);
    ack_writes(&mut session, &eff, now + 710);
    let mut s_ser = ByteWriter::new();
    s_ser.u8(RESP_SENT).u8(0).u32(0x5501).u32(1500);
    session.on_frame(&s_ser.into_bytes(), now + 720);
    // Binary AvgMinMax response: time(u32 LE), [ch(1), type(0x67 temp), min(i16 BE=200), max(i16 BE=250), avg(i16 BE=225)]
    let mut ser_resp = ByteWriter::new();
    ser_resp
        .u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(0x5501)
        .u32(((now + 730) / 1000) as u32)
        .u8(1)
        .u8(0x67)
        .bytes(&200i16.to_be_bytes())
        .bytes(&250i16.to_be_bytes())
        .bytes(&225i16.to_be_bytes());
    session.on_frame(&ser_resp.into_bytes(), now + 730);
    let series = session
        .meta_snapshot()
        .sensor_series
        .get(&sens_hex)
        .cloned()
        .expect("sensor series stored");
    assert_eq!(series.window_secs, 3600);
    assert_eq!(series.series.len(), 1);
    assert!((series.series[0].avg - 22.5).abs() < 0.01);

    // Subscribe sensor push
    let eff = session.watch_sensor(
        &sens_hex,
        vec![PushThreshold {
            channel: 1,
            kind: PushableType::Temperature,
            delta: 0.5,
        }],
        now + 800,
    );
    ack_writes(&mut session, &eff, now + 800);
    let watch_tag = session.meta_snapshot().sensor_watches[&sens_hex].tag;
    let mut s_sub = ByteWriter::new();
    s_sub.u8(RESP_SENT).u8(0).u32(0x5502).u32(1500);
    session.on_frame(&s_sub.into_bytes(), now + 810);
    // Subscribe answer: secs(u16 LE = 3600), reserved(u16 LE = 0), optional region
    let mut sub_ans = ByteWriter::new();
    sub_ans
        .u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(0x5502)
        .u16(3600)
        .u16(0)
        .string("omsk");
    session.on_frame(&sub_ans.into_bytes(), now + 820);
    let w_on = &session.meta_snapshot().sensor_watches[&sens_hex];
    assert_eq!(w_on.state, "on");
    assert_eq!(w_on.until_ms, Some(now + 820 + 3_600_000));
    assert_eq!(w_on.region.as_deref(), Some("omsk"));

    // Unsolicited sensor push with watch_tag: time(u32 LE) + Cayenne LPP temperature 3.5C (35)
    let mut push_telem = ByteWriter::new();
    push_telem
        .u8(PUSH_BINARY_RESPONSE)
        .u8(0)
        .u32(watch_tag)
        .u32(((now + 900) / 1000) as u32)
        .u8(1)
        .u8(0x67)
        .bytes(&35i16.to_be_bytes());
    session.on_frame(&push_telem.into_bytes(), now + 900);
    assert!(
        session.meta_snapshot().telemetry.contains_key(&sens_hex),
        "unsolicited sensor push must ingest LPP telemetry"
    );

    let eff = session.unwatch_sensor(&sens_hex, now + 950);
    ack_writes(&mut session, &eff, now + 950);
    let mut s_unsub = ByteWriter::new();
    s_unsub.u8(RESP_SENT).u8(0).u32(0x5503).u32(1500);
    session.on_frame(&s_unsub.into_bytes(), now + 960);
    assert!(!session.meta_snapshot().sensor_watches.contains_key(&sens_hex));

    // 6. Removed contacts 90-day archive: remove -> archived -> restore -> remove -> forget.
    let eff = session.remove_contact(&alice_hex, now + 1_000);
    ack_writes(&mut session, &eff, now + 1_000);
    session.on_frame(&[RESP_OK], now + 1_010);
    assert!(session
        .meta_snapshot()
        .removed_contacts
        .values()
        .any(|r| r.contact.public_key == alice_hex && r.by == "you"));

    let eff = session.restore_contact(&alice_hex, now + 1_100);
    ack_writes(&mut session, &eff, now + 1_100);
    session.on_frame(&[RESP_OK], now + 1_110);
    assert!(session
        .snapshot()
        .contacts
        .iter()
        .any(|c| c.public_key == alice_hex));
    assert!(session
        .meta_snapshot()
        .removed_contacts
        .values()
        .all(|r| r.contact.public_key != alice_hex));

    // Delete via radio push -> forget_removed drops it from archive.
    let mut del_push = ByteWriter::new();
    del_push.u8(PUSH_CONTACT_DELETED).bytes(&[0xAAu8; 32]);
    session.on_frame(&del_push.into_bytes(), now + 1_200);
    assert!(session
        .meta_snapshot()
        .removed_contacts
        .values()
        .any(|r| r.contact.public_key == alice_hex && r.by == "radio"));
    session.forget_removed(&alice_hex);
    assert!(session.meta_snapshot().removed_contacts.is_empty());

    // 7. Stray frame detection after OPENING_MS (4s) sets shared_at and still ingests message.
    let mut stray_ch = ByteWriter::new();
    stray_ch
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(12)
        .u16(0)
        .u8(0)
        .u8(1)
        .u8(TXT_TYPE_PLAIN)
        .u32(((now + 10_000) / 1000) as u32)
        .string("OtherApp: Stray hello");
    session.on_frame(&stray_ch.into_bytes(), now + 10_000);
    assert_eq!(session.meta_snapshot().shared_at, Some(now + 10_000));
    assert!(session.snapshot().messages[&channel_conversation(0)]
        .iter()
        .any(|m| m.text == "Stray hello"));

    // 8. 8-step sequential resync tracks progress and counts new contacts/messages.
    let eff = session.resync(now + 12_000);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "device");
    ack_writes(&mut session, &eff, now + 12_000);
    // Step 1: DeviceInfo (fw >= 11 also queries default flood scope) -> SelfInfo
    let eff = session.on_frame(&build_device_info_v(1, 14), now + 12_010);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "self");
    ack_writes(&mut session, &eff, now + 12_010);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0], now + 12_015);
    ack_writes(&mut session, &eff, now + 12_015);
    // Step 2: SelfInfo -> Clock
    let eff = session.on_frame(&build_self_info("MyRadio", &[0x11u8; 32]), now + 12_020);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "clock");
    ack_writes(&mut session, &eff, now + 12_020);
    // Step 3: CurrTime (up-to-date) -> Contacts
    let mut cur_t = ByteWriter::new();
    cur_t.u8(RESP_CURR_TIME).u32(((now + 12_030) / 1000) as u32);
    let eff = session.on_frame(&cur_t.into_bytes(), now + 12_030);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "contacts");
    ack_writes(&mut session, &eff, now + 12_030);
    // Step 4: Contacts (adds new contact Eve) -> Channels
    let eve_key = [0xEEu8; 32];
    let mut cs = ByteWriter::new();
    cs.u8(RESP_CONTACTS_START).u32(1);
    session.on_frame(&cs.into_bytes(), now + 12_040);
    session.on_frame(
        &build_contact_frame(RESP_CONTACT, "Eve", &eve_key, ADV_TYPE_CHAT),
        now + 12_040,
    );
    let mut ce = ByteWriter::new();
    ce.u8(RESP_END_OF_CONTACTS).u32(1_730_000_020);
    let eff = session.on_frame(&ce.into_bytes(), now + 12_040);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "channels");
    ack_writes(&mut session, &eff, now + 12_040);
    // Step 5: Channel 0 -> AutoAdd
    let eff = session.on_frame(&build_channel_info(0, "Public", &[0x8b; 16]), now + 12_050);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "autoAdd");
    ack_writes(&mut session, &eff, now + 12_050);
    // Step 6: AutoAddConfig -> Messages
    let eff = session.on_frame(&[RESP_AUTO_ADD_CONFIG, 0x03, 4], now + 12_060);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "messages");
    ack_writes(&mut session, &eff, now + 12_060);
    // Step 7: One new message + NoMoreMessages -> Battery
    let mut new_m = ByteWriter::new();
    new_m
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(18)
        .u16(0)
        .u8(0)
        .u8(0)
        .u8(TXT_TYPE_PLAIN)
        .u32(((now + 12_070) / 1000) as u32)
        .string("Eve: Caught up!");
    let eff = session.on_frame(&new_m.into_bytes(), now + 12_070);
    ack_writes(&mut session, &eff, now + 12_070);
    // Explicit resync drains the same typed direct frames as a live inbox.
    let stamp = ((now + 12_070) / 1000) as u32;
    let dm = |kind, body: &str| {
        let mut frame = ByteWriter::new();
        frame.u8(RESP_CONTACT_MSG_RECV_V3).i8(18).u16(0).bytes(&eve_key[..6])
            .u8(0).u8(kind).u32(stamp).string(body);
        frame.into_bytes()
    };
    let body = "Good morning";
    let eff = session.on_frame(&dm(TXT_TYPE_PLAIN, body), now + 12_071);
    ack_writes(&mut session, &eff, now + 12_071);
    let reaction = meshcore_protocol::reaction::direct_reaction_text(
        "👍", &meshcore_protocol::reaction::message_hash(body, stamp),
    );
    let eff = session.on_frame(&dm(TXT_TYPE_CLI_DATA, &reaction), now + 12_072);
    ack_writes(&mut session, &eff, now + 12_072);
    let snap = session.snapshot();
    let eve = "ee".repeat(32);
    let row = &snap.messages[&contact_conversation(&eve)][0];
    assert_eq!(row.reactions.len(), 1);
    assert_eq!(row.reactions[0].emoji, "👍");
    assert!(snap.consoles.get(&eve).is_none());
    let eff = session.on_frame(&dm(TXT_TYPE_CLI_DATA, "ordinary console reply"), now + 12_073);
    ack_writes(&mut session, &eff, now + 12_073);
    assert_eq!(session.snapshot().consoles[&eve][0].reply.as_deref(), Some("ordinary console reply"));
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 12_080);
    assert_eq!(session.meta_snapshot().resync_progress.as_ref().unwrap().step, "battery");
    ack_writes(&mut session, &eff, now + 12_080);
    // Step 8: Battery -> done!
    session.on_frame(&build_batt(4050), now + 12_090);
    let prog = session.meta_snapshot().resync_progress.expect("resync finished");
    assert_eq!(prog.step, "done");
    assert_eq!(prog.done, 8);
    assert!(!prog.running);
    assert_eq!(prog.new_contacts, 1);
    assert_eq!(prog.new_messages, 2);

    // Raw frames were recorded for both TX and RX.
    let frames = session.recent_frames();
    assert!(frames.iter().any(|f| f.direction == "out"));
    assert!(frames.iter().any(|f| f.direction == "in"));

    // 9. power_off sends answerless `poweroff` CLI command and disconnects on write_done.
    let eff = session.power_off(now + 13_000);
    let po_frames = sent_frames(&eff);
    assert_eq!(po_frames.len(), 1);
    assert_eq!(po_frames[0].1[0], CMD_RUN_CLI_COMMAND);
    assert_eq!(&po_frames[0].1[1..], b"poweroff");
    ack_writes(&mut session, &eff, now + 13_000);
    assert_eq!(session.status(), SessionStatus::Disconnected);
}

#[test]
fn peer_hello_keep_saved_read_marks_and_settings_roundtrip() {
    use meshcore_protocol::codes::{KEEP_META, KEEP_MIRRORS, PEER, PEER_ENTRY, PEER_HELLO, PEER_KEEP, PEER_SAVED};
    use meshcore_protocol::peer::{
        peer_entry, read_mark_of, read_mark_value, text_hash, PeerSide, ReadMark,
    };

    let mut session = MeshSession::new("Ommesh Android");
    let now = 1_730_001_000_000;
    complete_handshake_v18(&mut session, now);
    assert_eq!(session.peer_side(), None);

    // 1. PEER_HELLO (v2, Phone) enables keeping, emits PEER_KEEP(KEEP_MIRRORS | KEEP_META), and fires PeerReady.
    let eff = session.on_frame(&[PEER, PEER_HELLO, 2, 0], now + 10);
    assert_eq!(session.peer_side(), Some(PeerSide::Phone));
    assert_eq!(session.meta_snapshot().peer, Some(PeerSide::Phone));
    assert!(eff.iter().any(|e| matches!(e, SessionEffect::PeerReady)));
    let keep_frames = sent_frames(&eff);
    assert!(
        keep_frames
            .iter()
            .any(|(_, b)| b.as_slice() == [PEER, PEER_KEEP, KEEP_MIRRORS | KEEP_META]),
        "expected PEER_KEEP frame, got {keep_frames:?}"
    );
    ack_writes(&mut session, &eff, now + 10);

    // 2. Incoming channel message increments unread and counts toward PEER_SAVED.
    let ts1 = ((now + 1_000) / 1000) as u32;
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 1_000);
    ack_writes(&mut session, &eff, now + 1_000);
    let mut ch_msg = ByteWriter::new();
    ch_msg
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(28)
        .u16(0)
        .u8(0)
        .u8(1)
        .u8(TXT_TYPE_PLAIN)
        .u32(ts1)
        .string("Alice: Hello desktop");
    let eff = session.on_frame(&ch_msg.into_bytes(), now + 1_010);
    ack_writes(&mut session, &eff, now + 1_010);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 1_020);
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&1));

    let saved_eff = session.ack_peer_saved(now + 1_030);
    let saved_frames = sent_frames(&saved_eff);
    assert_eq!(saved_frames.len(), 1);
    assert_eq!(saved_frames[0].1[0], PEER);
    assert_eq!(saved_frames[0].1[1], PEER_SAVED);
    assert_eq!(u32::from_le_bytes(saved_frames[0].1[2..6].try_into().unwrap()), 1);
    assert_eq!(u32::from_le_bytes(saved_frames[0].1[6..10].try_into().unwrap()), 0);
    ack_writes(&mut session, &saved_eff, now + 1_030);

    // 3. Incoming PEER_ENTRY `s:theme` forwards as SessionEffect::PeerEntry.
    let theme_val = br#"[1730001000000,"nord"]"#;
    let entry_frame = peer_entry("s:theme", theme_val).unwrap();
    let eff = session.on_frame(&entry_frame, now + 1_100);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerEntry { key, value } if key == "s:theme" && value == theme_val
    )));

    // 4. Incoming PEER_ENTRY `r:ch:0` clears unread when timestamp + text hash match.
    let mark = ReadMark {
        timestamp: ts1,
        hash: text_hash("Hello desktop"),
    };
    let rm_frame = peer_entry("r:ch:0", &read_mark_value(mark)).unwrap();
    let eff = session.on_frame(&rm_frame, now + 1_200);
    assert!(eff.iter().any(|e| matches!(
        e,
        SessionEffect::UnreadChanged { conversation, count } if conversation == "ch:0" && *count == 0
    )));
    assert_eq!(session.snapshot().unread.get("ch:0"), None);

    // 5. Pending read mark arriving BEFORE the message clears unread as soon as the message arrives.
    let ts2 = ts1 + 10;
    let future_mark = ReadMark {
        timestamp: ts2,
        hash: text_hash("Arrived after mark"),
    };
    let future_rm = peer_entry("r:ch:0", &read_mark_value(future_mark)).unwrap();
    session.on_frame(&future_rm, now + 2_000);
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 2_100);
    ack_writes(&mut session, &eff, now + 2_100);
    let mut ch_msg2 = ByteWriter::new();
    ch_msg2
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(28)
        .u16(0)
        .u8(0)
        .u8(1)
        .u8(TXT_TYPE_PLAIN)
        .u32(ts2)
        .string("Alice: Arrived after mark");
    let eff = session.on_frame(&ch_msg2.into_bytes(), now + 2_110);
    ack_writes(&mut session, &eff, now + 2_110);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 2_120);
    assert_eq!(session.snapshot().unread.get("ch:0"), None);

    // 6. Focusing a chat with a new message schedules a debounced read-mark PEER_ENTRY back to desktop.
    let ts3 = ts2 + 10;
    let eff = session.on_frame(&[PUSH_MSG_WAITING], now + 3_000);
    ack_writes(&mut session, &eff, now + 3_000);
    let mut ch_msg3 = ByteWriter::new();
    ch_msg3
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(28)
        .u16(0)
        .u8(0)
        .u8(1)
        .u8(TXT_TYPE_PLAIN)
        .u32(ts3)
        .string("Alice: Read on phone");
    let eff = session.on_frame(&ch_msg3.into_bytes(), now + 3_010);
    ack_writes(&mut session, &eff, now + 3_010);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 3_020);
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&1));

    let focus_eff = session.focus(Some("ch:0".into()));
    let mark_timer = focus_eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 500 => Some(*timer_id),
            _ => None,
        })
        .expect("debounced read mark timer");
    let rm_out = session.on_timeout(mark_timer, now + 3_600);
    let rm_sent = sent_frames(&rm_out);
    assert_eq!(rm_sent.len(), 1);
    assert_eq!(rm_sent[0].1[0], PEER);
    assert_eq!(rm_sent[0].1[1], PEER_ENTRY);
    let key_len = rm_sent[0].1[2] as usize;
    assert_eq!(&rm_sent[0].1[3..3 + key_len], b"r:ch:0");
    let decoded_rm = read_mark_of(&rm_sent[0].1[3 + key_len..]).expect("valid ReadMark");
    assert_eq!(decoded_rm.timestamp, ts3);
    assert_eq!(decoded_rm.hash, text_hash("Read on phone"));
    ack_writes(&mut session, &rm_out, now + 3_600);

    // 7. tell_peer sends PEER_ENTRY and drops oversized payloads (>176 bytes) safely.
    let eff = session.tell_peer("s:background", br#"[1730001005000,"doodles"]"#, now + 4_000);
    assert_eq!(sent_frames(&eff).len(), 1);
    ack_writes(&mut session, &eff, now + 4_000);
    let oversized = vec![b'x'; 200];
    let eff = session.tell_peer("s:huge", &oversized, now + 4_100);
    assert!(sent_frames(&eff).is_empty());
}

#[test]
fn peer_mirror_applies_desktop_dm_channel_reactions_and_peer_data() {
    use meshcore_protocol::codes::{
        CMD_MCRS, CMD_SEND_CHANNEL_DATA, CMD_SEND_CHANNEL_TXT_MSG, CMD_SEND_TXT_MSG,
        OUT_PATH_UNKNOWN, PEER, PEER_HELLO, PEER_SAVED, PUSH_MIRROR, PUSH_SEND_CONFIRMED,
        REACTION_DATA_TYPE, RESP_OK, RESP_SENT, TXT_TYPE_CLI_DATA, TXT_TYPE_PLAIN,
    };
    use meshcore_protocol::mcrs::SUB_SEND_PEER_DATA;
    use meshcore_protocol::reaction::{direct_reaction_text, encode_reaction, message_hash, Reaction};

    let mut session = MeshSession::new("Ommesh Android");
    let now = 1_730_002_000_000;
    complete_handshake_v18(&mut session, now);

    // Enable peer keeping.
    let eff = session.on_frame(&[PEER, PEER_HELLO, 2, 0], now + 10);
    ack_writes(&mut session, &eff, now + 10);

    // 1. Mirrored direct message sent from Desktop to Alice (prefix 0xaa*6).
    let dm_ts = ((now + 1_000) / 1000) as u32;
    let mut dm_cmd = ByteWriter::new();
    dm_cmd
        .u8(CMD_SEND_TXT_MSG)
        .u8(TXT_TYPE_PLAIN)
        .u8(0)
        .u32(dm_ts)
        .bytes(&[0xaa; 6])
        .string("Sent from Desktop");
    let dm_cmd_bytes = dm_cmd.into_bytes();
    let mut dm_ans = ByteWriter::new();
    dm_ans.u8(RESP_SENT).u8(0).u32(0x1234_5678).u32(4_000);
    let dm_ans_bytes = dm_ans.into_bytes();
    let mut mirror = vec![PUSH_MIRROR, dm_cmd_bytes.len() as u8];
    mirror.extend_from_slice(&dm_cmd_bytes);
    mirror.extend_from_slice(&dm_ans_bytes);
    session.on_frame(&mirror, now + 1_000);

    let alice_conv = format!("c:{}", "aa".repeat(32));
    let alice_msgs = &session.snapshot().messages[&alice_conv];
    assert_eq!(alice_msgs.len(), 1);
    assert_eq!(alice_msgs[0].direction, MessageDirection::Out);
    assert_eq!(alice_msgs[0].text, "Sent from Desktop");
    assert_eq!(alice_msgs[0].status, MessageStatus::Sent);

    // PUSH_SEND_CONFIRMED for the mirrored ack_tag marks it Delivered on Phone too (and shares `d:`).
    let mut confirm = ByteWriter::new();
    confirm.u8(PUSH_SEND_CONFIRMED).u32(0x1234_5678).u32(315);
    let confirm_eff = session.on_frame(&confirm.into_bytes(), now + 1_315);
    ack_writes(&mut session, &confirm_eff, now + 1_315);
    assert_eq!(
        session.snapshot().messages[&alice_conv][0].status,
        MessageStatus::Delivered
    );
    assert_eq!(
        session.snapshot().messages[&alice_conv][0].round_trip_ms,
        Some(315)
    );

    // 2. Mirrored channel message from Desktop + deduplicated retry.
    let ch_ts = dm_ts + 5;
    let mut ch_cmd = ByteWriter::new();
    ch_cmd
        .u8(CMD_SEND_CHANNEL_TXT_MSG)
        .u8(TXT_TYPE_PLAIN)
        .u8(0)
        .u32(ch_ts)
        .string("Channel hello from PC");
    let ch_cmd_bytes = ch_cmd.into_bytes();
    let mut ch_mirror = vec![PUSH_MIRROR, ch_cmd_bytes.len() as u8];
    ch_mirror.extend_from_slice(&ch_cmd_bytes);
    ch_mirror.push(RESP_OK);
    session.on_frame(&ch_mirror, now + 5_000);
    assert_eq!(session.snapshot().messages["ch:0"].len(), 1);
    assert_eq!(session.snapshot().messages["ch:0"][0].text, "Channel hello from PC");

    // 3. Mirrored channel reaction from Desktop applies onto the channel message.
    let ch_hash = message_hash("Channel hello from PC", ch_ts);
    let r_bytes = encode_reaction(&Reaction {
        target: ch_hash.to_vec(),
        emoji: "🔥".into(),
        by: "Self".into(),
        stamp: ch_ts + 2,
    })
    .unwrap();
    let mut ch_react_cmd = ByteWriter::new();
    ch_react_cmd
        .u8(CMD_SEND_CHANNEL_DATA)
        .u8(0)
        .u8(OUT_PATH_UNKNOWN)
        .u16(REACTION_DATA_TYPE)
        .bytes(&r_bytes);
    let ch_react_cmd_bytes = ch_react_cmd.into_bytes();
    let mut react_mirror = vec![PUSH_MIRROR, ch_react_cmd_bytes.len() as u8];
    react_mirror.extend_from_slice(&ch_react_cmd_bytes);
    react_mirror.push(RESP_OK);
    session.on_frame(&react_mirror, now + 6_000);
    assert_eq!(session.snapshot().messages["ch:0"][0].reactions.len(), 1);
    assert_eq!(session.snapshot().messages["ch:0"][0].reactions[0].emoji, "🔥");

    // 4. Mirrored direct reaction (CLI data) from Desktop applies onto Alice's DM.
    let dm_hash = message_hash("Sent from Desktop", dm_ts);
    let dr_text = direct_reaction_text("👍", &dm_hash);
    let mut dr_cmd = ByteWriter::new();
    dr_cmd
        .u8(CMD_SEND_TXT_MSG)
        .u8(TXT_TYPE_CLI_DATA)
        .u8(0)
        .u32(dm_ts + 10)
        .bytes(&[0xaa; 6])
        .string(&dr_text);
    let dr_cmd_bytes = dr_cmd.into_bytes();
    let mut dr_mirror = vec![PUSH_MIRROR, dr_cmd_bytes.len() as u8];
    dr_mirror.extend_from_slice(&dr_cmd_bytes);
    dr_mirror.extend_from_slice(&dm_ans_bytes);
    session.on_frame(&dr_mirror, now + 7_000);
    assert_eq!(session.snapshot().messages[&alice_conv][0].reactions.len(), 1);
    assert_eq!(session.snapshot().messages[&alice_conv][0].reactions[0].emoji, "👍");

    // 5. Mirrored MCRS v2 peer-data send emits PeerDataReceived.
    let mut pd_cmd = ByteWriter::new();
    pd_cmd
        .u8(CMD_MCRS)
        .u8(SUB_SEND_PEER_DATA)
        .u8(0)
        .u32(dm_ts + 20)
        .bytes(&[0xaa; 6])
        .u16(0x4348)
        .bytes(b"e2e4");
    let pd_cmd_bytes = pd_cmd.into_bytes();
    let mut pd_mirror = vec![PUSH_MIRROR, pd_cmd_bytes.len() as u8];
    pd_mirror.extend_from_slice(&pd_cmd_bytes);
    pd_mirror.extend_from_slice(&[0xE0, SUB_SEND_PEER_DATA]);
    let pd_eff = session.on_frame(&pd_mirror, now + 8_000);
    assert!(pd_eff.iter().any(|e| matches!(
        e,
        SessionEffect::PeerDataReceived { packet }
            if packet.app_id == 0x4348 && packet.payload == b"e2e4"
    )));

    // 6. ack_peer_saved acknowledges all 5 mirrors cleanly.
    let saved_eff = session.ack_peer_saved(now + 9_000);
    let saved_frames = sent_frames(&saved_eff);
    assert_eq!(saved_frames.len(), 1);
    assert_eq!(saved_frames[0].1[0], PEER);
    assert_eq!(saved_frames[0].1[1], PEER_SAVED);
    assert_eq!(u32::from_le_bytes(saved_frames[0].1[2..6].try_into().unwrap()), 0);
    assert_eq!(u32::from_le_bytes(saved_frames[0].1[6..10].try_into().unwrap()), 5);
}

fn build_channel_msg_v3(channel_index: u8, timestamp: u32, text: &str) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(12) // snr * 4 = +3.0 dB
        .u8(0)
        .u8(0)
        .u8(channel_index)
        .u8(1) // hops
        .u8(TXT_TYPE_PLAIN)
        .u32(timestamp)
        .string(text);
    w.into_bytes()
}

#[test]
fn scroll_based_reading_advances_monotonically_and_sends_partial_read_marks() {
    use meshcore_protocol::peer::{read_mark_of, text_hash};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_010_000_000;
    complete_handshake(&mut session, now);

    // Tell the session it shares the radio as the phone so ReadMarks are emitted.
    let hello_eff = session.on_frame(&[PEER, PEER_HELLO, PEER_VERSION, 0], now + 10);
    ack_writes(&mut session, &hello_eff, now + 10);

    // 4 incoming messages arrive on ch:0 while unfocused -> unread = 4.
    let push_eff = session.on_frame(&[PUSH_MSG_WAITING], now + 100);
    ack_writes(&mut session, &push_eff, now + 100);
    for i in 1..=4u32 {
        let f = build_channel_msg_v3(0, 1_730_010_000 + i, &format!("Bob: msg {i}"));
        let eff = session.on_frame(&f, now + 100 + i64::from(i) * 10);
        ack_writes(&mut session, &eff, now + 100 + i64::from(i) * 10);
    }
    let done = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 200);
    ack_writes(&mut session, &done, now + 200);

    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&4));
    let msg_ids: Vec<String> = session.snapshot().messages["ch:0"]
        .iter()
        .map(|m| m.id.clone())
        .collect();
    assert_eq!(msg_ids.len(), 4);

    // Opening ch:0 in scroll-read mode must NOT clear unread!
    let view_eff = session.set_viewing(Some("ch:0".into()), false);
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&4));
    assert_eq!(session.snapshot().focused.as_deref(), Some("ch:0"));
    assert!(
        !view_eff
            .iter()
            .any(|e| matches!(e, SessionEffect::UnreadChanged { .. })),
        "set_viewing must not clear unread on entry"
    );

    // Scrolling through msg 2 leaves 2 unread (msgs 3 and 4) and schedules ReadMark.
    let read2 = session.mark_read_up_to("ch:0", &msg_ids[1]);
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&2));
    assert!(read2.iter().any(|e| matches!(
        e,
        SessionEffect::UnreadChanged { conversation, count }
            if conversation == "ch:0" && *count == 2
    )));

    // Scrolling UP to msg 1 must be a strict no-op (never re-adds unread).
    let scroll_up = session.mark_read_up_to("ch:0", &msg_ids[0]);
    assert!(scroll_up.is_empty());
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&2));

    // Firing the 500ms ReadMark timer sends a partial read mark pointing to msg 2!
    let mark_timer = read2
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
            _ => None,
        })
        .expect("mark_read_up_to must schedule ReadMark timer");
    let mark_eff = session.on_timeout(mark_timer, now + 1_000);
    let peer_frame = sent_frames(&mark_eff)
        .into_iter()
        .find(|(_, b)| b.len() > 3 && b[0] == PEER && b[1] == PEER_ENTRY)
        .expect("partial ReadMark must be sent to peer")
        .1;
    let klen = peer_frame[2] as usize;
    assert_eq!(&peer_frame[3..3 + klen], b"r:ch:0");
    let mark = read_mark_of(&peer_frame[3 + klen..]).expect("valid ReadMark payload");
    assert_eq!(mark.timestamp, 1_730_010_002);
    assert_eq!(mark.hash, text_hash("msg 2"));
    ack_writes(&mut session, &mark_eff, now + 1_000);

    // While still having unread > 0, another incoming message increments unread 2 -> 3.
    let push5 = session.on_frame(&[PUSH_MSG_WAITING], now + 1_100);
    ack_writes(&mut session, &push5, now + 1_100);
    let f5 = build_channel_msg_v3(0, 1_730_010_005, "Bob: msg 5");
    let eff5 = session.on_frame(&f5, now + 1_110);
    ack_writes(&mut session, &eff5, now + 1_110);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 1_120);
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&3));

    // Reaching msg 5 clears unread to 0.
    let last_id = session.snapshot().messages["ch:0"].last().unwrap().id.clone();
    let read_all = session.mark_read_up_to("ch:0", &last_id);
    assert_eq!(session.snapshot().unread.get("ch:0"), None);
    assert!(read_all.iter().any(|e| matches!(
        e,
        SessionEffect::UnreadChanged { conversation, count }
            if conversation == "ch:0" && *count == 0
    )));

    // Now at bottom with unread == 0 -> arriving message stays read immediately!
    session.set_viewing(Some("ch:0".into()), true);
    let push6 = session.on_frame(&[PUSH_MSG_WAITING], now + 1_200);
    ack_writes(&mut session, &push6, now + 1_200);
    let f6 = build_channel_msg_v3(0, 1_730_010_006, "Bob: msg 6");
    let eff6 = session.on_frame(&f6, now + 1_210);
    ack_writes(&mut session, &eff6, now + 1_210);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 1_220);
    assert_eq!(session.snapshot().unread.get("ch:0"), None);

    // App goes to background -> set_viewing(None, false) -> new message increments unread!
    session.set_viewing(None, false);
    assert_eq!(session.snapshot().focused, None);
    let push7 = session.on_frame(&[PUSH_MSG_WAITING], now + 1_300);
    ack_writes(&mut session, &push7, now + 1_300);
    let f7 = build_channel_msg_v3(0, 1_730_010_007, "Bob: msg 7");
    let eff7 = session.on_frame(&f7, now + 1_310);
    ack_writes(&mut session, &eff7, now + 1_310);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 1_320);
    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&1));
}

#[test]
fn explicit_mark_read_clears_unread_messages_and_unread_reactions() {
    use meshcore_protocol::reaction::{encode_reaction, message_hash, Reaction};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_020_000_000;
    complete_handshake(&mut session, now);

    // Send our own message in ch:0 so Bob can react to it.
    let send_eff = session.send_channel(0, "hello channel", now + 100);
    ack_writes(&mut session, &send_eff, now + 100);
    session.on_frame(&[RESP_OK], now + 110);
    let our_ts = session.snapshot().messages["ch:0"][0].timestamp;

    // Receive an incoming message AND an unread reaction on our message.
    let push = session.on_frame(&[PUSH_MSG_WAITING], now + 200);
    ack_writes(&mut session, &push, now + 200);
    let msg_frame = build_channel_msg_v3(0, our_ts + 1, "Bob: hi there");
    let eff1 = session.on_frame(&msg_frame, now + 210);
    ack_writes(&mut session, &eff1, now + 210);

    let r_bytes = encode_reaction(&Reaction {
        target: message_hash("hello channel", our_ts).to_vec(),
        emoji: "👍".into(),
        by: "Bob".into(),
        stamp: our_ts + 2,
    })
    .unwrap();
    let mut r_frame = ByteWriter::new();
    r_frame
        .u8(RESP_CHANNEL_DATA_RECV)
        .i8(8)
        .u8(0)
        .u8(0)
        .u8(0) // ch 0
        .u8(1)
        .u16(REACTION_DATA_TYPE)
        .u8(r_bytes.len() as u8)
        .bytes(&r_bytes);
    let eff2 = session.on_frame(&r_frame.into_bytes(), now + 220);
    ack_writes(&mut session, &eff2, now + 220);
    session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 230);

    assert_eq!(session.snapshot().unread.get("ch:0"), Some(&1));
    assert_eq!(session.snapshot().unread_reaction_counts.get("ch:0"), Some(&1));

    // Explicit mark_read clears BOTH unread count and unread reactions!
    let clear_eff = session.mark_read("ch:0");
    assert_eq!(session.snapshot().unread.get("ch:0"), None);
    assert!(session.snapshot().unread_reaction_counts.is_empty());
    assert!(clear_eff.iter().any(|e| matches!(
        e,
        SessionEffect::UnreadChanged { conversation, count }
            if conversation == "ch:0" && *count == 0
    )));
    assert!(clear_eff
        .iter()
        .any(|e| matches!(e, SessionEffect::PersistRequired)));
}

#[test]
fn mirrored_set_channel_and_lazy_get_channel_keep_channels_in_sync() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_030_000_000;
    complete_handshake(&mut session, now);
    assert!(session.snapshot().channels.iter().all(|c| c.index != 12));

    // 1. Computer adds #test_test on slot 12 -> mirrored CMD_SET_CHANNEL updates Phone immediately.
    let secret = [0xABu8; 16];
    let set_cmd = meshcore_protocol::commands::set_channel(12, "#test_test", &secret).unwrap();
    let mut set_mirror = vec![PUSH_MIRROR, set_cmd.len() as u8];
    set_mirror.extend_from_slice(&set_cmd);
    set_mirror.push(RESP_OK);
    let eff = session.on_frame(&set_mirror, now + 100);
    assert!(eff.iter().any(|e| matches!(e, SessionEffect::PersistRequired)));
    let ch12 = session
        .snapshot()
        .channels
        .iter()
        .find(|c| c.index == 12)
        .cloned()
        .expect("mirrored CMD_SET_CHANNEL must add slot 12");
    assert_eq!(ch12.name, "#test_test");
    assert_eq!(ch12.secret, "ab".repeat(16));

    // 2. Computer clears slot 12 -> mirrored empty CMD_SET_CHANNEL removes slot 12.
    let clear_cmd = meshcore_protocol::commands::set_channel(12, "", &[0u8; 16]).unwrap();
    let mut clear_mirror = vec![PUSH_MIRROR, clear_cmd.len() as u8];
    clear_mirror.extend_from_slice(&clear_cmd);
    clear_mirror.push(RESP_OK);
    session.on_frame(&clear_mirror, now + 200);
    assert!(session.snapshot().channels.iter().all(|c| c.index != 12));

    // 3. Message arrives on unknown slot 15 -> triggers on-demand CMD_GET_CHANNEL(15).
    let push = session.on_frame(&[PUSH_MSG_WAITING], now + 300);
    ack_writes(&mut session, &push, now + 300);
    let msg15 = build_channel_msg_v3(15, 1_730_030_010, "Alice: hello from 15");
    let eff15 = session.on_frame(&msg15, now + 310);
    ack_writes(&mut session, &eff15, now + 310);

    // Finish drain -> next queued request is CMD_GET_CHANNEL(15) (or sent right after sync).
    let mut got_ch15_req = sent_frames(&eff15)
        .iter()
        .any(|(_, b)| b.as_slice() == [CMD_GET_CHANNEL, 15]);
    let done = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 320);
    got_ch15_req |= sent_frames(&done)
        .iter()
        .any(|(_, b)| b.as_slice() == [CMD_GET_CHANNEL, 15]);
    ack_writes(&mut session, &done, now + 320);
    assert!(got_ch15_req, "unknown slot message must request CMD_GET_CHANNEL(15)");

    // Radio answers with slot 15 info -> channel appears in snapshot!
    let ch15_info = build_channel_info(15, "#late", &[0x55u8; 16]);
    let info_eff = session.on_frame(&ch15_info, now + 330);
    assert!(info_eff.iter().any(|e| matches!(e, SessionEffect::PersistRequired)));
    let ch15 = session
        .snapshot()
        .channels
        .iter()
        .find(|c| c.index == 15)
        .cloned()
        .expect("lazy FetchChannel must populate slot 15");
    assert_eq!(ch15.name, "#late");
}

#[test]
fn device_with_40_channels_queries_slots_past_32() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_040_000_000;
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("TEcho", &[0x22u8; 32]), now + 10);
    ack_writes(&mut session, &eff, now + 10);

    // Device reports max_channels = 40.
    let eff = session.on_frame(&build_device_info(40), now + 20);
    ack_writes(&mut session, &eff, now + 20);

    // Drain handshake commands and record every CMD_GET_CHANNEL index requested.
    let mut queried_slots = Vec::new();
    let mut pending_cmds = sent_frames(&eff);
    for step in 0..80 {
        let ts = now + 30 + step * 5;
        let Some((_, cmd)) = pending_cmds.first().cloned() else {
            break;
        };
        pending_cmds.remove(0);
        let reply = match cmd[0] {
            CMD_SET_DEVICE_TIME => vec![RESP_OK],
            CMD_GET_CONTACTS => {
                let mut cs = ByteWriter::new();
                cs.u8(RESP_CONTACTS_START).u32(0);
                session.on_frame(&cs.into_bytes(), ts);
                let mut eoc = ByteWriter::new();
                eoc.u8(RESP_END_OF_CONTACTS).u32(0);
                eoc.into_bytes()
            }
            CMD_GET_BATT_AND_STORAGE => build_batt(4000),
            CMD_GET_DEFAULT_FLOOD_SCOPE => vec![RESP_DEFAULT_FLOOD_SCOPE, 0],
            CMD_GET_CHANNEL => {
                queried_slots.push(cmd[1]);
                build_channel_info(cmd[1], if cmd[1] == 35 { "#slot35" } else { "" }, if cmd[1] == 35 { &[0x35; 16] } else { &[0; 16] })
            }
            CMD_SYNC_NEXT_MESSAGE => vec![RESP_NO_MORE_MESSAGES],
            _ => vec![RESP_ERR, 1],
        };
        let next_eff = session.on_frame(&reply, ts);
        ack_writes(&mut session, &next_eff, ts);
        pending_cmds.extend(sent_frames(&next_eff));
    }
    assert_eq!(queried_slots.len(), 40, "all 40 slots must be queried, not clamped to 32");
    assert!(queried_slots.contains(&35));
    assert!(session.snapshot().channels.iter().any(|c| c.index == 35 && c.name == "#slot35"));
}

#[test]
fn self_telemetry_is_fire_and_forget_and_keyed_under_self_for_own_prefix() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_730_050_000_000;
    let self_pk: [u8; 32] = [
        0x19, 0x51, 0x02, 0xf6, 0x5b, 0x60, 0x35, 0xda, 0xfc, 0x2f, 0x56, 0xe9, 0x69, 0x04, 0x54,
        0xb1, 0x1d, 0x24, 0xe4, 0x25, 0x88, 0x01, 0x90, 0x9f, 0xd8, 0x48, 0xbd, 0xec, 0x17, 0xcc,
        0xd4, 0xee,
    ];
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let eff = session.on_frame(&build_self_info("PKIO", &self_pk), now + 10);
    ack_writes(&mut session, &eff, now + 10);
    let eff = session.on_frame(&build_device_info(1), now + 20);
    ack_writes(&mut session, &eff, now + 20);
    let mut pending_cmds = sent_frames(&eff);
    for step in 0..16 {
        let ts = now + 30 + step * 5;
        let Some((_, cmd)) = pending_cmds.first().cloned() else {
            break;
        };
        pending_cmds.remove(0);
        let reply = match cmd[0] {
            CMD_SET_DEVICE_TIME => vec![RESP_OK],
            CMD_GET_CONTACTS => {
                let mut cs = ByteWriter::new();
                cs.u8(RESP_CONTACTS_START).u32(0);
                session.on_frame(&cs.into_bytes(), ts);
                let mut eoc = ByteWriter::new();
                eoc.u8(RESP_END_OF_CONTACTS).u32(0);
                eoc.into_bytes()
            }
            CMD_GET_BATT_AND_STORAGE => build_batt(4100),
            CMD_GET_DEFAULT_FLOOD_SCOPE => vec![RESP_DEFAULT_FLOOD_SCOPE, 0],
            CMD_GET_CHANNEL => build_channel_info(0, "Public", &[0x8b; 16]),
            CMD_SYNC_NEXT_MESSAGE => vec![RESP_NO_MORE_MESSAGES],
            _ => vec![RESP_OK],
        };
        let next = session.on_frame(&reply, ts);
        ack_writes(&mut session, &next, ts);
        pending_cmds.extend(sent_frames(&next));
    }

    // Request own telemetry: must emit 4-byte CMD_SEND_TELEMETRY_REQ and arm a 300ms fire-and-forget timer.
    let req_eff = session.send_telemetry_req(None, now + 500);
    let sent = sent_frames(&req_eff);
    assert_eq!(sent.len(), 1);
    assert_eq!(sent[0].1, vec![CMD_SEND_TELEMETRY_REQ, 0, 0, 0]);
    let write_eff = ack_writes(&mut session, &req_eff, now + 505);
    let timer = write_eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } => Some((*timer_id, *millis)),
            _ => None,
        })
        .expect("self telemetry must arm short fire-and-forget timer");
    assert_eq!(timer.1, 300);

    // Real firmware pushes PUSH_TELEMETRY_RESPONSE with the radio's own 6-byte public key prefix (no RESP_OK).
    let mut push = ByteWriter::new();
    push.u8(PUSH_TELEMETRY_RESPONSE)
        .u8(0)
        .bytes(&self_pk[..6])
        .bytes(&[
            1, 0x74, 0x01, 0xDE, // ch1 voltage: 4.78V (478 cV)
            1, 0x67, 0x01, 0x4D, // ch1 temperature: 33.3°C (333 / 10)
        ]);
    let push_eff = session.on_frame(&push.into_bytes(), now + 540);
    assert!(push_eff
        .iter()
        .any(|e| matches!(e, SessionEffect::StateChanged)));

    // 300ms timeout completes cleanly without emitting "command failed".
    let done_eff = session.on_timeout(timer.0, now + 805);
    assert!(
        !done_eff
            .iter()
            .any(|e| matches!(e, SessionEffect::Log { line } if line.contains("command failed"))),
        "self telemetry must not fail on timeout: {done_eff:?}"
    );

    let snap = session.snapshot();
    let self_tel = snap
        .telemetry
        .get("self")
        .expect("own telemetry must be stored under \"self\"");
    assert_eq!(self_tel.readings.len(), 2);
    assert!(
        !snap.telemetry.contains_key("195102f65b60"),
        "own telemetry must not leak under 6-byte prefix"
    );
    assert!(
        !snap.battery_history.contains_key("195102f65b60"),
        "own battery history must not leak under 6-byte prefix"
    );
    // Coalesced with handshake battery sample (4100 mV) into "self" (mean = 4440 mV, n = 2).
    assert_eq!(
        snap.battery_history
            .get("self")
            .and_then(|list| list.last())
            .map(|s| (s.mv, s.n)),
        Some((4440, 2))
    );
}

#[test]
fn restore_snapshot_migrates_legacy_self_prefix_telemetry_into_self() {
    use meshcore_protocol::lpp::LppReading;
    use meshcore_session::{BatterySampleRecord, SelfInfoRecord, TelemetryRecord};

    let mut session = MeshSession::new("Ommesh");
    let mut snap = session.snapshot();
    let self_key = "195102f65b6035dafc2f56e9690454b11d24e4258801909fd848bdec17ccd4ee".to_string();
    snap.self_info = Some(SelfInfoRecord {
        name: "PKIO".into(),
        public_key: self_key,
        adv_type: ADV_TYPE_CHAT,
        tx_power: 22,
        max_tx_power: 22,
        lat: 54.97,
        lon: 73.40,
        frequency_khz: 868_731,
        bandwidth_hz: 62_500,
        spreading_factor: 7,
        coding_rate: 7,
        manual_add_contacts: 0,
        telemetry_mode_base: 2,
        telemetry_mode_location: 0,
        telemetry_mode_environment: 0,
        advert_loc_policy: 0,
        multi_acks: 0,
    });
    snap.telemetry.insert(
        "195102f65b60".into(),
        TelemetryRecord {
            readings: vec![LppReading::Temperature {
                channel: 1,
                celsius: 33.3,
            }],
            at_ms: 1_796_704_775_318,
        },
    );
    snap.battery_history.insert(
        "195102f65b60".into(),
        vec![BatterySampleRecord {
            at_ms: 1_796_704_775_318,
            mv: 4780,
            n: 1,
        }],
    );

    session.restore(snap);
    let restored = session.snapshot();
    assert!(!restored.telemetry.contains_key("195102f65b60"));
    assert!(restored.telemetry.contains_key("self"));
    assert!(!restored.battery_history.contains_key("195102f65b60"));
    assert_eq!(restored.battery_history["self"][0].mv, 4780);
}

#[test]
fn send_cli_stays_waiting_after_radio_sent_and_times_out_if_node_is_silent() {
    use meshcore_session::ConsoleEntryRecord;

    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    let rep_key = [0x42u8; 32];
    let rep_hex = rep_key.iter().map(|b| format!("{b:02x}")).collect::<String>();
    complete_handshake(&mut session, now);
    session.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "AVA5", &rep_key, ADV_TYPE_REPEATER),
        now + 100,
    );

    let eff = session.send_cli(&rep_hex, "get name", now + 1_000);
    ack_writes(&mut session, &eff, now + 1_000);

    let mut resp_sent = ByteWriter::new();
    resp_sent.u8(RESP_SENT).u8(0).u32(901).u32(1200);
    let sent_eff = session.on_frame(&resp_sent.into_bytes(), now + 1_200);
    let entry = session.meta_snapshot().consoles[&rep_hex].last().unwrap().clone();
    assert_eq!(entry.status, "waiting");

    let reply_timer = sent_eff
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 18_000 => Some(*timer_id),
            _ => None,
        })
        .expect("18s CLI reply timeout timer scheduled");

    session.on_timeout(reply_timer, now + 19_200);
    let after = session.meta_snapshot();
    assert_eq!(after.consoles[&rep_hex].last().unwrap().status, "timeout");
    assert!(after.remote_active.is_none());

    // Legacy persisted `"sent"` console entries recover as `"timeout"` on restore.
    let mut snap = session.snapshot();
    snap.consoles.entry(rep_hex.clone()).or_default().push(ConsoleEntryRecord {
        id: "legacy-sent".into(),
        command: "get radio".into(),
        tag: "ab".into(),
        reply: None,
        status: "sent".into(),
        error: None,
        at_ms: now,
    });
    session.restore(snap);
    let restored = session.meta_snapshot();
    let legacy = restored.consoles[&rep_hex]
        .iter()
        .find(|e| e.id == "legacy-sent")
        .expect("legacy entry present");
    assert_eq!(legacy.status, "timeout");
}

#[test]
fn own_stats_tracks_radio_freshness_independently_of_other_readings() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    complete_handshake(&mut session, now);

    // First refresh: Core, Radio, and Packets all answer.
    let eff1 = session.request_own_stats(now + 1_000);
    ack_writes(&mut session, &eff1, now + 1_000);

    let mut core = ByteWriter::new();
    core.u8(RESP_STATS).u8(STATS_TYPE_CORE).u16(4_010).u32(1_200).u16(0).u8(0);
    let eff_core = session.on_frame(&core.into_bytes(), now + 1_100);
    ack_writes(&mut session, &eff_core, now + 1_100);

    // Core alone updates at_ms, never radio_at_ms.
    let after_core = session.snapshot().own_stats;
    assert_eq!(after_core.uptime_secs, Some(1_200));
    assert_eq!(after_core.at_ms, now + 1_100);
    assert_eq!(after_core.radio_at_ms, 0);
    assert_eq!(after_core.radio_failed_at_ms, 0);

    let mut radio = ByteWriter::new();
    radio.u8(RESP_STATS).u8(STATS_TYPE_RADIO).u16((-112i16) as u16).u8((-90i8) as u8).u8(20).u32(15).u32(45);
    let eff_radio = session.on_frame(&radio.into_bytes(), now + 1_200);
    ack_writes(&mut session, &eff_radio, now + 1_200);

    let mut packets = ByteWriter::new();
    packets.u8(RESP_STATS).u8(STATS_TYPE_PACKETS).u32(10).u32(5).u32(3).u32(2).u32(7).u32(3).u32(0);
    let eff_packets = session.on_frame(&packets.into_bytes(), now + 1_300);
    ack_writes(&mut session, &eff_packets, now + 1_300);

    // Packets bumped at_ms to +1_300, while radio_at_ms stays pinned to the StatsRadio reply at +1_200.
    let after_first = session.snapshot().own_stats;
    assert_eq!(after_first.noise_floor, Some(-112));
    assert_eq!(after_first.at_ms, now + 1_300);
    assert_eq!(after_first.radio_at_ms, now + 1_200);
    assert_eq!(after_first.radio_failed_at_ms, 0);

    // Battery refresh alone never touches radio_at_ms.
    let batt_req = session.refresh_battery(now + 20_000);
    ack_writes(&mut session, &batt_req, now + 20_000);
    let mut batt_resp = ByteWriter::new();
    batt_resp.u8(RESP_BATT_AND_STORAGE).u16(4_000).u32(100).u32(1_000);
    session.on_frame(&batt_resp.into_bytes(), now + 20_100);
    assert_eq!(session.snapshot().own_stats.radio_at_ms, now + 1_200);

    // Second refresh: Core answers, StatsRadio times out, Packets answers.
    let eff2 = session.request_own_stats(now + 60_000);
    ack_writes(&mut session, &eff2, now + 60_000);

    let mut core2 = ByteWriter::new();
    core2.u8(RESP_STATS).u8(STATS_TYPE_CORE).u16(4_000).u32(1_260).u16(0).u8(0);
    let eff_core2 = session.on_frame(&core2.into_bytes(), now + 60_100);
    let ack_core2 = ack_writes(&mut session, &eff_core2, now + 60_100);

    // Fire timeout for GetStatsRadio (armed once the GetStatsRadio frame finishes writing).
    let radio_timer = eff_core2
        .iter()
        .chain(ack_core2.iter())
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, .. } => Some(*timer_id),
            _ => None,
        })
        .expect("timeout timer armed for GetStatsRadio");
    let eff_timeout = session.on_timeout(radio_timer, now + 68_100);
    ack_writes(&mut session, &eff_timeout, now + 68_100);
    assert!(
        eff_timeout.iter().any(|e| matches!(e, SessionEffect::StateChanged)),
        "StatsRadio timeout must notify UI"
    );

    let mut packets2 = ByteWriter::new();
    packets2.u8(RESP_STATS).u8(STATS_TYPE_PACKETS).u32(12).u32(6).u32(4).u32(2).u32(8).u32(4).u32(0);
    session.on_frame(&packets2.into_bytes(), now + 68_200);

    // Previous noise floor and its timestamp stay intact; failure timestamp marks no new reading.
    let after_fail = session.snapshot().own_stats;
    assert_eq!(after_fail.noise_floor, Some(-112));
    assert_eq!(after_fail.radio_at_ms, now + 1_200);
    assert_eq!(after_fail.radio_failed_at_ms, now + 68_100);
    assert_eq!(after_fail.at_ms, now + 68_200);

    // Third refresh: StatsRadio answers again with the SAME -112 value -> radio_at_ms updates and failure clears.
    let eff3 = session.request_own_stats(now + 90_000);
    ack_writes(&mut session, &eff3, now + 90_000);
    let mut core3 = ByteWriter::new();
    core3.u8(RESP_STATS).u8(STATS_TYPE_CORE).u16(3_995).u32(1_290).u16(0).u8(0);
    let eff_core3 = session.on_frame(&core3.into_bytes(), now + 90_100);
    ack_writes(&mut session, &eff_core3, now + 90_100);

    let mut radio3 = ByteWriter::new();
    radio3.u8(RESP_STATS).u8(STATS_TYPE_RADIO).u16((-112i16) as u16).u8((-91i8) as u8).u8(18).u32(16).u32(50);
    let eff_radio3 = session.on_frame(&radio3.into_bytes(), now + 90_200);
    ack_writes(&mut session, &eff_radio3, now + 90_200);

    let after_recover = session.snapshot().own_stats;
    assert_eq!(after_recover.noise_floor, Some(-112));
    assert_eq!(after_recover.radio_at_ms, now + 90_200);
    assert_eq!(after_recover.radio_failed_at_ms, 0);
}

#[test]
fn last_heard_at_tracks_raw_adverts_reappearing_removed_contacts_acks_and_replies() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    complete_handshake(&mut session, now);

    // 1. Existing repeater whose adverts the radio drops after a clock reset: LogRxData advert
    // carries its full 32-byte key and advances last_heard_at (throttled to 60s).
    let rpt_key = [0x66u8; 32];
    let rpt_hex = "66".repeat(32);
    let mut old_contact = ByteWriter::new();
    old_contact
        .u8(RESP_CONTACT)
        .bytes(&rpt_key)
        .u8(ADV_TYPE_REPEATER)
        .u8(0)
        .u8(0xFF)
        .bytes(&[0u8; 64])
        .fixed_string("PereletaKrupskoy", 32)
        .u32(((now / 1000) - 40 * 86_400) as u32)
        .i32(0)
        .i32(0)
        .u32(((now / 1000) - 40 * 86_400) as u32);
    let eff_sync = session.refresh_contacts(now + 1_000);
    ack_writes(&mut session, &eff_sync, now + 1_000);
    session.on_frame(&[RESP_CONTACTS_START, 1, 0, 0, 0], now + 1_010);
    session.on_frame(&old_contact.into_bytes(), now + 1_020);
    let mut end_contacts = ByteWriter::new();
    end_contacts
        .u8(RESP_END_OF_CONTACTS)
        .u32(((now / 1000) - 40 * 86_400) as u32);
    session.on_frame(&end_contacts.into_bytes(), now + 1_030);
    assert_eq!(
        session.snapshot().contacts.iter().find(|c| c.public_key == rpt_hex).unwrap().last_heard_at,
        None
    );

    // Feed raw flood advert packet in LogRxData: header = route FLOOD (0x01) | (PAYLOAD_TYPE_ADVERT=4 << 2) = 0x11,
    // path_len = 0, payload = 32-byte key + 4-byte old timestamp.
    let mut raw_adv = vec![0x11u8, 0x00u8];
    raw_adv.extend_from_slice(&rpt_key);
    raw_adv.extend_from_slice(&1_000u32.to_le_bytes());
    let mut rx_frame = ByteWriter::new();
    rx_frame.u8(PUSH_LOG_RX_DATA).u8(20).u8(0xB0).bytes(&raw_adv);
    let eff_rx = session.on_frame(&rx_frame.into_bytes(), now + 2_000);
    assert!(
        eff_rx.iter().any(|e| matches!(e, SessionEffect::PersistRequired)),
        "raw advert in LogRxData must persist updated last_heard_at"
    );
    assert_eq!(
        session.snapshot().contacts.iter().find(|c| c.public_key == rpt_hex).unwrap().last_heard_at,
        Some(now + 2_000)
    );

    // 2. Remove the repeater, then have it advertise again (PUSH_ADVERT + GetContactByKey) while
    // still sitting in removed_contacts: pending_heard_at must populate last_heard_at on return.
    let eff_rm = session.remove_contact(&rpt_hex, now + 3_000);
    ack_writes(&mut session, &eff_rm, now + 3_000);
    session.on_frame(&[RESP_OK], now + 3_010);
    assert!(session.snapshot().contacts.iter().all(|c| c.public_key != rpt_hex));
    assert!(session.snapshot().removed_contacts.contains_key(&rpt_hex));

    let mut adv_push = ByteWriter::new();
    adv_push.u8(PUSH_ADVERT).bytes(&rpt_key);
    let eff_adv = session.on_frame(&adv_push.into_bytes(), now + 5_000);
    ack_writes(&mut session, &eff_adv, now + 5_000);
    // Radio returns contact with slow remote clock (2 years behind) but fresh local last_mod.
    let mut slow_returned = ByteWriter::new();
    slow_returned
        .u8(RESP_CONTACT)
        .bytes(&rpt_key)
        .u8(ADV_TYPE_REPEATER)
        .u8(0)
        .u8(0xFF)
        .bytes(&[0u8; 64])
        .fixed_string("PereletaKrupskoy", 32)
        .u32(((now / 1000) - 700 * 86_400) as u32)
        .i32(0)
        .i32(0)
        .u32(((now + 5_000) / 1000) as u32);
    session.on_frame(&slow_returned.into_bytes(), now + 5_050);

    let returned = session
        .snapshot()
        .contacts
        .iter()
        .find(|c| c.public_key == rpt_hex)
        .cloned()
        .expect("re-advertised contact must return");
    assert_eq!(returned.last_heard_at, Some(now + 5_000));

    // 3. StatusResponse also advances last_heard_at.
    let mut status = ByteWriter::new();
    status.u8(PUSH_STATUS_RESPONSE).u8(0).bytes(&rpt_key[..6]).bytes(&[0u8; 4]);
    session.on_frame(&status.into_bytes(), now + 10_000);
    assert_eq!(
        session.snapshot().contacts.iter().find(|c| c.public_key == rpt_hex).unwrap().last_heard_at,
        Some(now + 10_000)
    );
}

#[test]
fn room_author_is_separate_from_conversation_and_only_unique_prefix_gets_a_name() {
    let now = 1_730_000_500_000;
    let mut s = MeshSession::new("Android");
    complete_handshake(&mut s, now);
    let room = [0xDD; 32];
    let drain = |s: &mut MeshSession, sender: &[u8], author: Option<[u8; 4]>, at: i64| {
        let start = s.on_frame(&[PUSH_MSG_WAITING], at);
        ack_writes(s, &start, at);
        let mut f = ByteWriter::new();
        f.u8(RESP_CONTACT_MSG_RECV_V3).i8(20).zeros(2).bytes(sender).u8(0)
            .u8(if author.is_some() { TXT_TYPE_SIGNED_PLAIN } else { TXT_TYPE_PLAIN })
            .u32((at / 1000) as u32);
        if let Some(prefix) = author { f.bytes(&prefix); }
        f.string("Hello");
        let actions = s.on_frame(&f.into_bytes(), at + 1);
        ack_writes(s, &actions, at + 1);
        s.on_frame(&[RESP_NO_MORE_MESSAGES], at + 2);
    };
    drain(&mut s, &[0xAA; 6], None, now + 10);
    // Learn the room after this post; migration must move the conversation, not rename its author.
    drain(&mut s, &room[..6], Some([0xAA; 4]), now + 1000);
    s.on_frame(&build_contact_frame(PUSH_NEW_ADVERT, "Town Hall", &room, ADV_TYPE_ROOM), now + 1010);
    drain(&mut s, &room[..6], Some([0xCC; 4]), now + 2000);
    let mut alex = [0xAB; 32];
    alex[..4].fill(0xAA);
    s.on_frame(&build_contact_frame(PUSH_NEW_ADVERT, "Alex", &alex, ADV_TYPE_CHAT), now + 2010);
    drain(&mut s, &room[..6], Some([0xAA; 4]), now + 3000);

    let snap = s.snapshot();
    let direct = &snap.messages[&contact_conversation(&"aa".repeat(32))][0];
    assert_eq!(direct.sender_name.as_deref(), Some("Alice"));
    assert_eq!(direct.room_author_prefix, None);
    let posts = &snap.messages[&contact_conversation(&"dd".repeat(32))];
    assert_eq!(posts.len(), 3);
    for (post, (name, prefix)) in posts.iter().zip([
        ("Alice", "aaaaaaaa"), ("cccccccc", "cccccccc"), ("aaaaaaaa", "aaaaaaaa"),
    ]) {
        assert_eq!(post.sender_name.as_deref(), Some(name));
        assert_eq!(post.room_author_prefix.as_deref(), Some(prefix));
    }
}

#[test]
fn duplicate_incoming_contact_and_channel_messages_are_ignored_while_distinct_timestamps_stay() {
    let now = 1_730_000_500_000;
    let mut s = MeshSession::new("Android");
    complete_handshake(&mut s, now);

    let dm_conv = contact_conversation(&"aa".repeat(32));
    let ch_conv = channel_conversation(0);
    let room_key = [0xDD; 32];
    let room_conv = contact_conversation(&"dd".repeat(32));
    s.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Town Hall", &room_key, ADV_TYPE_ROOM),
        now + 5,
    );

    let deliver_contact = |s: &mut MeshSession,
                           sender: &[u8],
                           signer: Option<[u8; 4]>,
                           ts: u32,
                           text: &str,
                           at: i64|
     -> Vec<SessionEffect> {
        let mut effs = s.on_frame(&[PUSH_MSG_WAITING], at);
        ack_writes(s, &effs, at);
        let mut f = ByteWriter::new();
        f.u8(RESP_CONTACT_MSG_RECV_V3)
            .i8(20)
            .zeros(2)
            .bytes(sender)
            .u8(0)
            .u8(if signer.is_some() {
                TXT_TYPE_SIGNED_PLAIN
            } else {
                TXT_TYPE_PLAIN
            })
            .u32(ts);
        if let Some(prefix) = signer {
            f.bytes(&prefix);
        }
        f.string(text);
        let got = s.on_frame(&f.into_bytes(), at + 1);
        ack_writes(s, &got, at + 1);
        effs.extend(got);
        effs.extend(s.on_frame(&[RESP_NO_MORE_MESSAGES], at + 2));
        effs
    };

    let deliver_channel =
        |s: &mut MeshSession, channel_idx: u8, ts: u32, raw_text: &str, at: i64| -> Vec<SessionEffect> {
            let mut effs = s.on_frame(&[PUSH_MSG_WAITING], at);
            ack_writes(s, &effs, at);
            let mut f = ByteWriter::new();
            f.u8(RESP_CHANNEL_MSG_RECV_V3)
                .i8(24)
                .zeros(2)
                .u8(channel_idx)
                .u8(1)
                .u8(TXT_TYPE_PLAIN)
                .u32(ts)
                .string(raw_text);
            let got = s.on_frame(&f.into_bytes(), at + 1);
            ack_writes(s, &got, at + 1);
            effs.extend(got);
            effs.extend(s.on_frame(&[RESP_NO_MORE_MESSAGES], at + 2));
            effs
        };

    // 1. Same DM delivered 3 times at 0s, 10s, 40s (retry / relay replay): only 1 row & 1 MessageAdded.
    let base_ts = (now / 1000) as u32;
    let mut dm_added = 0usize;
    for offset_ms in [0i64, 10_000, 40_000] {
        let effs = deliver_contact(&mut s, &[0xAA; 6], None, base_ts, "Привет!", now + 100 + offset_ms);
        dm_added += effs
            .iter()
            .filter(|e| matches!(e, SessionEffect::MessageAdded { .. }))
            .count();
    }
    assert_eq!(dm_added, 1, "replayed DM must emit MessageAdded only once");
    assert_eq!(s.snapshot().messages[&dm_conv].len(), 1);
    assert_eq!(s.snapshot().unread.get(&dm_conv).copied(), Some(1));

    // Distinct message with identical text and newer timestamp must still be stored.
    let eff_dm2 = deliver_contact(&mut s, &[0xAA; 6], None, base_ts + 5, "Привет!", now + 50_000);
    assert_eq!(
        eff_dm2
            .iter()
            .filter(|e| matches!(e, SessionEffect::MessageAdded { .. }))
            .count(),
        1
    );
    assert_eq!(s.snapshot().messages[&dm_conv].len(), 2);
    assert_eq!(s.snapshot().unread.get(&dm_conv).copied(), Some(2));

    // 2. Same channel message delivered 3 times at 0s, 10s, 40s: only 1 row & 1 MessageAdded.
    let mut ch_added = 0usize;
    for offset_ms in [0i64, 10_000, 40_000] {
        let effs = deliver_channel(&mut s, 0, base_ts + 10, "Alice: Привет всем", now + 60_000 + offset_ms);
        ch_added += effs
            .iter()
            .filter(|e| matches!(e, SessionEffect::MessageAdded { .. }))
            .count();
    }
    assert_eq!(ch_added, 1, "replayed channel message must emit MessageAdded only once");
    assert_eq!(s.snapshot().messages[&ch_conv].len(), 1);
    assert_eq!(s.snapshot().unread.get(&ch_conv).copied(), Some(1));

    // Distinct timestamp or different sender with the same text must both be preserved.
    deliver_channel(&mut s, 0, base_ts + 15, "Alice: Привет всем", now + 110_000);
    deliver_channel(&mut s, 0, base_ts + 10, "Bob: Привет всем", now + 111_000);
    assert_eq!(s.snapshot().messages[&ch_conv].len(), 3);
    assert_eq!(s.snapshot().unread.get(&ch_conv).copied(), Some(3));

    // 3. Room posts deduplicate per (author prefix, timestamp, text), keeping other authors.
    let mut room_added = 0usize;
    for offset_ms in [0i64, 10_000] {
        let effs = deliver_contact(
            &mut s,
            &room_key[..6],
            Some([0xAA; 4]),
            base_ts + 20,
            "ok",
            now + 120_000 + offset_ms,
        );
        room_added += effs
            .iter()
            .filter(|e| matches!(e, SessionEffect::MessageAdded { .. }))
            .count();
    }
    assert_eq!(room_added, 1);
    deliver_contact(&mut s, &room_key[..6], Some([0xBB; 4]), base_ts + 20, "ok", now + 135_000);
    assert_eq!(s.snapshot().messages[&room_conv].len(), 2);
}

#[test]
fn reconcile_prefix_conversation_drops_duplicate_incoming_messages() {
    let now = 1_730_000_500_000;
    let mut s = MeshSession::new("Android");
    complete_handshake(&mut s, now);

    let alice_key = [0xAA; 32];
    let alice_hex = "aa".repeat(32);
    let dm_conv = contact_conversation(&alice_hex);
    let ts = (now / 1000) as u32;

    let deliver = |s: &mut MeshSession, at: i64| {
        let start = s.on_frame(&[PUSH_MSG_WAITING], at);
        ack_writes(s, &start, at);
        let mut f = ByteWriter::new();
        f.u8(RESP_CONTACT_MSG_RECV_V3)
            .i8(20)
            .zeros(2)
            .bytes(&alice_key[..6])
            .u8(0)
            .u8(TXT_TYPE_PLAIN)
            .u32(ts)
            .string("Same text");
        let got = s.on_frame(&f.into_bytes(), at + 1);
        ack_writes(s, &got, at + 1);
        s.on_frame(&[RESP_NO_MORE_MESSAGES], at + 2);
    };

    // First copy stored under full contact conversation.
    deliver(&mut s, now + 100);
    assert_eq!(s.snapshot().messages[&dm_conv].len(), 1);
    assert_eq!(s.snapshot().unread.get(&dm_conv).copied(), Some(1));

    // Remove contact so a replayed copy lands under p:<prefix>, then re-learn contact.
    let rm = s.remove_contact(&alice_hex, now + 200);
    ack_writes(&mut s, &rm, now + 200);
    s.on_frame(&[RESP_OK], now + 210);

    deliver(&mut s, now + 300);
    let pfx_conv = prefix_conversation(&"aa".repeat(6));
    assert_eq!(s.snapshot().messages[&pfx_conv].len(), 1);

    s.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Alice", &alice_key, ADV_TYPE_CHAT),
        now + 400,
    );
    assert!(!s.snapshot().messages.contains_key(&pfx_conv));
    assert_eq!(s.snapshot().messages[&dm_conv].len(), 1);
    assert_eq!(s.snapshot().unread.get(&dm_conv).copied(), Some(1));
}

fn mcep_v4_handshake(
    session: &mut MeshSession,
    features: &[(u8, u8)],
    role: u8,
    board: u8,
    firmware_version: &str,
    now: i64,
) -> u32 {
    let mut eff = session.connect(now);
    let mut cmds = sent_frames(&eff);
    for step in 0..70 {
        let Some((id, cmd)) = cmds.pop() else { break; };
        let t = now + step;
        session.on_write_done(id, true, None, t);
        let reply = match cmd[0] {
            CMD_APP_START => build_self_info("Bench", &[0x33; 32]),
            CMD_DEVICE_QUERY => {
                let mut d = build_device_info(1);
                d[1..4].copy_from_slice(&[14, 175, 40]);
                d.extend([0, 0]);
                let bytes = firmware_version.as_bytes();
                let n = bytes.len().min(20);
                d[60..80].fill(0);
                d[60..60 + n].copy_from_slice(&bytes[..n]);
                d
            }
            CMD_SET_DEVICE_TIME | CMD_SET_FLOOD_SCOPE_KEY => vec![RESP_OK],
            CMD_GET_BATT_AND_STORAGE => build_batt(4000),
            CMD_GET_DEFAULT_FLOOD_SCOPE => vec![RESP_DEFAULT_FLOOD_SCOPE, 0],
            CMD_GET_CONTACTS => {
                session.on_frame(&[RESP_CONTACTS_START, 0, 0, 0, 0], t);
                vec![RESP_END_OF_CONTACTS, 0, 0, 0, 0]
            }
            CMD_MCRS => {
                assert_eq!(cmd, vec![CMD_MCRS, MCRS_SUB_INFO]);
                let mut w = ByteWriter::new();
                w.u8(RESP_MCRS)
                    .u8(MCRS_SUB_INFO)
                    .u8(4)
                    .u8(board)
                    .u8(role)
                    .u32(5);
                let pv = b"ommesh-fw 1";
                w.u8(pv.len() as u8).bytes(pv);
                w.u8(features.len() as u8);
                for &(fid, fver) in features {
                    w.u8(fid).u8(fver);
                }
                w.into_bytes()
            }
            CMD_GET_CHANNEL => build_channel_info(cmd[1], "", &[0; 16]),
            CMD_SYNC_NEXT_MESSAGE => vec![RESP_NO_MORE_MESSAGES],
            _ => vec![RESP_ERR, 1],
        };
        eff = session.on_frame(&reply, t);
        cmds.extend(sent_frames(&eff));
    }
    assert_eq!(session.status(), SessionStatus::Ready);
    session.meta_snapshot().alerts.link
}

fn cli_reply_frame(sent_cmd: &[u8], body: &str) -> Vec<u8> {
    // Echo `XX|` prefix if the quiet CLI command carries one.
    assert_eq!(sent_cmd[0], meshcore_protocol::codes::CMD_RUN_CLI_COMMAND);
    let text = std::str::from_utf8(&sent_cmd[1..]).unwrap();
    let mut out = vec![meshcore_protocol::codes::RESP_CLI_REPLY];
    if text.len() > 3 && text.as_bytes()[2] == b'|' {
        out.extend_from_slice(&text.as_bytes()[..3]);
    }
    out.extend_from_slice(body.as_bytes());
    out
}

#[test]
fn companion_alerts_mcep_v4_quiet_cli_and_features() {
    use meshcore_protocol::alerts::*;
    use meshcore_protocol::mcrs::*;
    let t = 1_730_040_000_000;
    let mut s = MeshSession::new("WIP");
    let full_feats = [
        (FEAT_ALERTS, 1),
        (FEAT_ALERT_PIEZO, 1),
        (FEAT_ALERT_EXT_LED, 1),
        (FEAT_ALERT_FOCUS, 1),
        (FEAT_ALERT_REMINDER, 1),
    ];
    let link = mcep_v4_handshake(&mut s, &full_feats, ROLE_COMPANION, BOARD_HELTEC_V4, "ommesh-fw 1-rs", t);
    let meta = s.meta_snapshot();
    assert_eq!(meta.alerts.discovery, "supported");
    assert!(meta.alerts.piezo_supported);
    assert!(meta.alerts.ext_led_supported);
    assert!(meta.alerts.focus_supported);
    assert!(meta.alerts.reminder_supported);
    assert!(meta.mcrs.as_ref().unwrap().has_feature(FEAT_ALERTS, 1));

    // Refresh via quiet CLI (`get alert`), never polluting own_console
    let e = s.companion_alerts(link, 7, &[], t + 90);
    let sent = sent_frames(&e);
    assert_eq!(sent.len(), 1);
    let txt = std::str::from_utf8(&sent[0].1[1..]).unwrap();
    assert!(txt.ends_with("get alert"), "expected get alert CLI, got {txt}");
    ack_writes(&mut s, &e, t + 90);
    s.on_frame(
        &cli_reply_frame(
            &sent[0].1,
            "> led:stock tone:bridge pat:tiny quiet:off rem:15m out:0x0F saved:1",
        ),
        t + 92,
    );
    let st = s.meta_snapshot().alerts;
    assert_eq!(st.phase, "");
    assert_eq!(st.report.as_ref().unwrap().outputs, 0x0F);
    assert_eq!(st.report.as_ref().unwrap().profile, [1, 2, 0, 255, 255, 255, 255]);
    assert_eq!(st.reminder_report.as_ref().unwrap().minutes, 15);
    assert!(s.snapshot().consoles.values().all(|v| v.is_empty()), "quiet CLI must not pollute console");

    // Atomic APPLY (mask=3: profile + reminder) sends one `set alert ...`, then chains `get alert`
    let next_prof = [2u8, 1, 1, 0x64, 5, 0xa4, 1]; // ext, single, two, 23:00-07:00
    let mut payload = vec![3u8];
    payload.extend_from_slice(&next_prof);
    payload.extend_from_slice(&20u16.to_le_bytes());
    let e = s.companion_alerts(link, 8, &payload, t + 100);
    let sent = sent_frames(&e);
    assert_eq!(sent.len(), 1);
    let txt = std::str::from_utf8(&sent[0].1[1..]).unwrap();
    assert!(txt.ends_with("set alert ext single two 23:00-07:00 20"), "got {txt}");
    ack_writes(&mut s, &e, t + 100);
    let e2 = s.on_frame(&cli_reply_frame(&sent[0].1, "OK"), t + 102);
    let sent2 = sent_frames(&e2);
    assert_eq!(sent2.len(), 1);
    assert!(std::str::from_utf8(&sent2[0].1[1..]).unwrap().ends_with("get alert"));
    ack_writes(&mut s, &e2, t + 102);
    s.on_frame(
        &cli_reply_frame(
            &sent2[0].1,
            "> led:ext tone:single pat:two quiet:23:00-07:00 rem:20m out:0x0F saved:1",
        ),
        t + 104,
    );
    let st = s.meta_snapshot().alerts;
    assert_eq!(st.phase, "");
    assert_eq!(st.report.as_ref().unwrap().profile, next_prof);
    assert_eq!(st.reminder_report.as_ref().unwrap().minutes, 20);

    // Preview via quiet CLI (`alert test ...`) and stop (`alert stop`)
    let e = s.companion_alerts(link, TEST, &next_prof, t + 110);
    let sent = sent_frames(&e);
    assert!(std::str::from_utf8(&sent[0].1[1..]).unwrap().ends_with("alert test ext single two"));
    ack_writes(&mut s, &e, t + 110);
    s.on_frame(&cli_reply_frame(&sent[0].1, "OK"), t + 112);
    assert_eq!(s.meta_snapshot().alerts.phase, "");

    let e = s.companion_alerts(link, SILENCE, &[], t + 120);
    let sent = sent_frames(&e);
    assert!(std::str::from_utf8(&sent[0].1[1..]).unwrap().ends_with("alert stop"));
    ack_writes(&mut s, &e, t + 120);
    s.on_frame(&cli_reply_frame(&sent[0].1, "OK"), t + 122);
    assert_eq!(s.meta_snapshot().alerts.phase, "");

    // BLE Focus (`0x70 0x07` + 32-byte key, NO schema byte) works on any piezo board (Heltec V4)
    let e = s.companion_alerts(link, 4, &[0x44; 32], t + 130);
    let sent = sent_frames(&e);
    assert_eq!(sent.len(), 1);
    assert_eq!(sent[0].1.len(), 34);
    assert_eq!(&sent[0].1[..2], &[CMD_MCRS, FOCUS_SUB]);
    assert_eq!(&sent[0].1[2..], &[0x44; 32]);
    ack_writes(&mut s, &e, t + 130);
    s.on_frame(&[RESP_MCRS, FOCUS_SUB], t + 131);
    let e = s.companion_alerts(link, 4, &[], t + 132);
    assert_eq!(sent_frames(&e)[0].1, vec![CMD_MCRS, FOCUS_SUB]);

    // Stale link rejected after reconnect
    s.disconnect(None, t + 140);
    assert!(s.companion_alerts(link, GET, &[], t + 141).is_empty());
}

#[test]
fn companion_alerts_led_only_and_repeater_feature_gating() {
    use meshcore_protocol::mcrs::*;
    let t = 1_730_050_000_000;
    // Heltec Wireless Paper: alerts:1 ONLY (no piezo, no ext LED, no focus, no reminder)
    let mut s = MeshSession::new("Paper");
    let link = mcep_v4_handshake(&mut s, &[(FEAT_ALERTS, 1)], ROLE_COMPANION, BOARD_HELTEC_PAPER, "ommesh-fw 1-rs", t);
    let st = s.meta_snapshot().alerts;
    assert_eq!(st.discovery, "supported");
    assert!(!st.piezo_supported);
    assert!(!st.ext_led_supported);
    assert!(!st.focus_supported);
    assert!(!st.reminder_supported);
    assert!(s.companion_alerts(link, 4, &[1; 32], t + 10).is_empty(), "focus blocked without feature");

    // Repeater: never supported
    let mut r = MeshSession::new("Rptr");
    let rlink = mcep_v4_handshake(&mut r, &[(FEAT_OTA, 1)], ROLE_REPEATER, BOARD_HELTEC_V4, "ommesh-fw 1-rs", t);
    assert_eq!(r.meta_snapshot().alerts.discovery, "unsupported");
    assert!(r.companion_alerts(rlink, 7, &[], t + 10).is_empty());
}

fn reply_to_timezone_cli(
    session: &mut MeshSession,
    effects: &[SessionEffect],
    command: &str,
    reply: &str,
    now: i64,
) -> Vec<SessionEffect> {
    let frames = sent_frames(effects);
    assert_eq!(frames.len(), 1);
    let frame = &frames[0].1;
    assert_eq!(frame[0], CMD_RUN_CLI_COMMAND);
    let wire = std::str::from_utf8(&frame[1..]).unwrap().trim_end_matches('\0');
    let (tag, sent_command) = wire.split_once('|').unwrap();
    assert_eq!(sent_command, command);
    ack_writes(session, effects, now);
    let mut response = ByteWriter::new();
    response.u8(RESP_CLI_REPLY).string(&format!("{tag}|{reply}"));
    session.on_frame(&response.into_bytes(), now + 1)
}

#[test]
fn sync_time_zone_applies_and_verifies_decimal_firmware_offset() {
    for (phone, before, set, after) in [
        (360, "> 0.0", "set tz.offset 6", "> 6.0"),
        (345, "> 6.0", "set tz.offset 5.75", "> 5.75"),
        (-30, "> 0.0", "set tz.offset -0.5", "> -0.50"),
        (330, "> 0", "set tz.offset 6", "> 6"),
    ] {
        let now = 1_730_000_500_000;
        let mut session = MeshSession::new("Ommesh");
        complete_handshake_v18(&mut session, now);
        let get_effects = session.sync_time_zone(phone, now + 10);
        let set_effects =
            reply_to_timezone_cli(&mut session, &get_effects, "get tz.offset", before, now + 10);
        let verify_effects =
            reply_to_timezone_cli(&mut session, &set_effects, set, "OK", now + 20);
        assert!(!verify_effects.iter().any(|e| matches!(e, SessionEffect::Log { line } if line.contains("time zone set"))));
        let done = reply_to_timezone_cli(&mut session, &verify_effects, "get tz.offset", after, now + 30);
        assert!(done.iter().any(|e| matches!(e, SessionEffect::Log { line } if line.contains("time zone set"))));
    }
}

#[test]
fn sync_time_zone_does_not_write_when_already_correct_or_unrecognized() {
    for reported in ["> 6.0", "> +6", "> 6.01", "Unknown setting", "> NaN"] {
        let now = 1_730_000_500_000;
        let mut session = MeshSession::new("Ommesh");
        complete_handshake_v18(&mut session, now);
        let get_effects = session.sync_time_zone(360, now + 10);
        let done =
            reply_to_timezone_cli(&mut session, &get_effects, "get tz.offset", reported, now + 10);
        assert!(sent_frames(&done).is_empty(), "{reported}");
    }
}

#[test]
fn sync_time_zone_does_not_claim_success_on_rejection_or_wrong_readback() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    complete_handshake_v18(&mut session, now);
    let get = session.sync_time_zone(360, now + 10);
    let set = reply_to_timezone_cli(&mut session, &get, "get tz.offset", "> 0", now + 10);
    let rejected = reply_to_timezone_cli(&mut session, &set, "set tz.offset 6", "Error", now + 20);
    assert!(sent_frames(&rejected).is_empty());
    assert!(!rejected.iter().any(|e| matches!(e, SessionEffect::Log { line } if line.contains("time zone set"))));

    let get = session.sync_time_zone(360, now + 30);
    let set = reply_to_timezone_cli(&mut session, &get, "get tz.offset", "> 0.0", now + 30);
    let read = reply_to_timezone_cli(&mut session, &set, "set tz.offset 6", "OK", now + 40);
    let mismatch = reply_to_timezone_cli(&mut session, &read, "get tz.offset", "> 0.0", now + 50);
    assert!(sent_frames(&mismatch).is_empty());
    assert!(!mismatch.iter().any(|e| matches!(e, SessionEffect::Log { line } if line.contains("time zone set"))));
}

#[test]
fn ommesh_fw_without_rs_suffix_probes_mcep_v4_and_enables_peer_data() {
    use meshcore_protocol::codes::{
        CMD_MCRS, MCRS_SUB_INFO, MCRS_SUB_SEND_PEER_DATA, MCRS_SUB_SYNC_PEER_DATA, RESP_MCRS,
    };
    use meshcore_protocol::mcrs::{BOARD_HELTEC_V4, CAP_PEER_DATA, FEAT_PEER_DATA, ROLE_COMPANION};

    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    let eff = session.connect(now);
    ack_writes(&mut session, &eff, now);
    let mut si = ByteWriter::new();
    si.u8(RESP_SELF_INFO)
        .u8(ADV_TYPE_CHAT)
        .i8(20)
        .i8(22)
        .bytes(&[0x11; 32])
        .i32(55_000_000)
        .i32(73_000_000)
        .u8(0)
        .u8(0)
        .u8(0)
        .u8(0)
        .u32(868_731)
        .u32(62_500)
        .u8(7)
        .u8(7)
        .string("Me");
    let eff = session.on_frame(&si.into_bytes(), now + 10);
    ack_writes(&mut session, &eff, now + 10);

    // ommesh-fw D324+ dropped the legacy `-rs` suffix and reports "ommesh-fw D328" (14 bytes).
    let mut dev = ByteWriter::new();
    dev.u8(RESP_DEVICE_INFO)
        .u8(14)
        .u8(100)
        .u8(2)
        .u32(0)
        .fixed_string("2026-12-12", 12)
        .fixed_string("Heltec V4", 40)
        .fixed_string("ommesh-fw D328", 20);
    let eff = session.on_frame(&dev.into_bytes(), now + 20);
    ack_writes(&mut session, &eff, now + 20);

    let eff = session.on_frame(&[RESP_OK], now + 25);
    ack_writes(&mut session, &eff, now + 25);
    let eff = session.on_frame(&[RESP_CONTACTS_START, 0, 0, 0, 0], now + 30);
    ack_writes(&mut session, &eff, now + 30);
    let eff = session.on_frame(&[RESP_END_OF_CONTACTS, 0, 0, 0, 0], now + 35);
    ack_writes(&mut session, &eff, now + 35);
    let eff = session.on_frame(&[RESP_BATT_AND_STORAGE, 0x00, 0x0F, 1, 0, 0, 0, 10, 0, 0, 0], now + 40);
    ack_writes(&mut session, &eff, now + 40);
    let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0, 0], now + 45);
    // The next command in flight must be CMD_MCRS(SUB_INFO).
    assert!(
        sent_frames(&eff).iter().any(|(_, f)| f == &[CMD_MCRS, MCRS_SUB_INFO]),
        "ommesh-fw without -rs suffix must probe CMD_MCRS(SUB_INFO)"
    );
    ack_writes(&mut session, &eff, now + 45);

    // Reply with MCEP v4 SUB_INFO containing FEAT_PEER_DATA = 1.
    let ver = b"ommesh-fw D328";
    let mut info = ByteWriter::new();
    info.u8(RESP_MCRS)
        .u8(MCRS_SUB_INFO)
        .u8(4)
        .u8(BOARD_HELTEC_V4)
        .u8(ROLE_COMPANION)
        .u32(328)
        .u8(ver.len() as u8)
        .bytes(ver)
        .u8(1)
        .u8(FEAT_PEER_DATA)
        .u8(1);
    let eff = session.on_frame(&info.into_bytes(), now + 50);
    ack_writes(&mut session, &eff, now + 50);

    let snap = session.snapshot();
    let mcrs = snap.mcrs.as_ref().expect("mcrs info populated");
    assert_eq!(mcrs.version, 4);
    assert_eq!(mcrs.product_version, "ommesh-fw D328");
    assert!(mcrs.has_feature(FEAT_PEER_DATA, 1));
    assert_eq!(mcrs.caps & CAP_PEER_DATA, CAP_PEER_DATA);

    for idx in 0..2u8 {
        let mut ch = ByteWriter::new();
        ch.u8(RESP_CHANNEL_INFO).u8(idx).fixed_string("Public", 32).bytes(&[idx + 1; 16]);
        let eff = session.on_frame(&ch.into_bytes(), now + 55 + idx as i64);
        ack_writes(&mut session, &eff, now + 55 + idx as i64);
    }
    let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], now + 60);
    assert!(
        sent_frames(&eff).iter().any(|(_, f)| f == &[CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA]),
        "MCEP v4 PeerData feature triggers initial SUB_SYNC_PEER_DATA drain"
    );
    ack_writes(&mut session, &eff, now + 60);
    let eff = session.on_frame(&[RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA], now + 65);
    ack_writes(&mut session, &eff, now + 65);
    let eff = session.on_frame(&[RESP_OK], now + 66);
    ack_writes(&mut session, &eff, now + 66);
    assert_eq!(session.status(), SessionStatus::Ready);

    let (_pkt_id, eff) = session
        .send_peer_data("aaaaaaaaaaaa", 0x0100, &[1, 2, 3, 4], 0, now + 100)
        .expect("send_peer_data works on ommesh-fw");
    let frames = sent_frames(&eff);
    assert_eq!(frames.len(), 1);
    assert_eq!(frames[0].1[0], CMD_MCRS);
    assert_eq!(frames[0].1[1], MCRS_SUB_SEND_PEER_DATA);
}

#[test]
fn wifi_pending_clears_only_after_confirmed_reboot_and_rereads_wifi() {
    let mut session = MeshSession::new("Ommesh");
    let now = 1_750_000_000_000i64;
    let key = [0x8bu8; 16];

    let build_stats_core = |uptime_secs: u32| -> Vec<u8> {
        let mut w = ByteWriter::new();
        w.u8(RESP_STATS)
            .u8(STATS_TYPE_CORE)
            .u16(4100)
            .u32(uptime_secs)
            .u16(0)
            .u8(0);
        w.into_bytes()
    };

    let connect_v14_radio = |session: &mut MeshSession, t0: i64| -> Vec<SessionEffect> {
        let self_key = [0x11u8; 32];
        let eff = session.connect(t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&build_self_info("WiFiNode", &self_key), t0);
        ack_writes(session, &eff, t0);
        let mut dev = ByteWriter::new();
        dev.u8(RESP_DEVICE_INFO)
            .u8(14)
            .u8(50)
            .u8(2)
            .u32(123456)
            .fixed_string("15 Oct 2026", 12)
            .fixed_string("Heltec V4", 40)
            .fixed_string("v1.18.0", 20);
        let eff = session.on_frame(&dev.into_bytes(), t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&[RESP_OK], t0); // setDeviceTime
        ack_writes(session, &eff, t0);
        let mut cs = ByteWriter::new();
        cs.u8(RESP_CONTACTS_START).u32(0);
        session.on_frame(&cs.into_bytes(), t0);
        let mut end = ByteWriter::new();
        end.u8(RESP_END_OF_CONTACTS).u32(1_730_000_010);
        let eff = session.on_frame(&end.into_bytes(), t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&build_batt(4120), t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&[RESP_DEFAULT_FLOOD_SCOPE, 0], t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&build_channel_info(0, "Public", &key), t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&build_channel_info(1, "", &[0u8; 16]), t0);
        ack_writes(session, &eff, t0);
        let eff = session.on_frame(&[RESP_NO_MORE_MESSAGES], t0);
        ack_writes(session, &eff, t0);
        // Protocol >= 11 clears any temporary flood scope right after RESP_NO_MORE_MESSAGES.
        let eff_ok = session.on_frame(&[RESP_OK], t0);
        ack_writes(session, &eff_ok, t0);
        assert_eq!(session.status(), SessionStatus::Ready);
        let mut combined = eff;
        combined.extend(eff_ok);
        combined
    };

    connect_v14_radio(&mut session, now);
    assert_eq!(session.status(), SessionStatus::Ready);

    // Save Wi-Fi network -> sets wifi.pending = true and requests StatsCore baseline.
    let eff = session.set_wifi_network("HomeWiFi", "secret123", now + 1_000);
    let ssid_tag = std::str::from_utf8(&sent_frames(&eff)[0].1[1..3]).unwrap().to_string();
    ack_writes(&mut session, &eff, now + 1_000);
    let mut r1 = ByteWriter::new();
    r1.u8(RESP_CLI_REPLY).string(&format!("{ssid_tag}|> OK"));
    let eff = session.on_frame(&r1.into_bytes(), now + 1_050);
    let pwd_tag = std::str::from_utf8(&sent_frames(&eff)[0].1[1..3]).unwrap().to_string();
    ack_writes(&mut session, &eff, now + 1_050);
    let mut r2 = ByteWriter::new();
    r2.u8(RESP_CLI_REPLY).string(&format!("{pwd_tag}|> OK"));
    let eff = session.on_frame(&r2.into_bytes(), now + 1_100);
    ack_writes(&mut session, &eff, now + 1_100);
    assert!(session.meta_snapshot().wifi_state.as_ref().unwrap().pending);
    assert!(
        sent_frames(&eff).iter().any(|(_, f)| f == &[CMD_GET_STATS, STATS_TYPE_CORE]),
        "saving Wi-Fi captures pre-reboot uptime baseline"
    );
    // Radio reports pre-reboot uptime = 500s.
    session.on_frame(&build_stats_core(500), now + 1_150);
    assert!(session.meta_snapshot().wifi_state.as_ref().unwrap().pending);

    // Sending reboot_radio alone must NOT clear pending (#194).
    let eff = session.reboot_radio(now + 2_000);
    ack_writes(&mut session, &eff, now + 2_000);
    assert!(session.meta_snapshot().wifi_state.as_ref().unwrap().pending);

    // Ordinary BLE disconnect + reconnect WITHOUT reboot (uptime grew from 500s to 510s)
    // must keep pending = true so user can retry (#194).
    session.disconnect(Some("ble drop".into()), now + 3_000);
    let ready_eff = connect_v14_radio(&mut session, now + 11_000);
    assert!(
        sent_frames(&ready_eff).iter().any(|(_, f)| f == &[CMD_GET_STATS, STATS_TYPE_CORE]),
        "reconnect with pending Wi-Fi probes StatsCore"
    );
    ack_writes(&mut session, &ready_eff, now + 11_000);
    let eff = session.on_frame(&build_stats_core(510), now + 11_200);
    assert!(
        session.meta_snapshot().wifi_state.as_ref().unwrap().pending,
        "BLE drop without reboot must NOT clear wifi.pending"
    );
    assert!(
        !sent_frames(&eff).iter().any(|(_, f)| f[0] == CMD_RUN_CLI_COMMAND),
        "no post-reboot Wi-Fi re-read when reboot is not confirmed"
    );

    // Now the radio actually reboots: disconnect + reconnect with uptime = 4s (< 500s).
    session.disconnect(Some("rebooting".into()), now + 12_000);
    let ready_eff = connect_v14_radio(&mut session, now + 20_000);
    assert!(sent_frames(&ready_eff).iter().any(|(_, f)| f == &[CMD_GET_STATS, STATS_TYPE_CORE]));
    let eff = session.on_frame(&build_stats_core(4), now + 20_200);
    ack_writes(&mut session, &eff, now + 20_200);
    assert!(
        !session.meta_snapshot().wifi_state.as_ref().unwrap().pending,
        "confirmed reboot must clear wifi.pending"
    );
    let mut all_after = sent_frames(&eff);
    if all_after.iter().any(|(_, f)| f[0] == CMD_SET_FLOOD_SCOPE_KEY) {
        let eff2 = session.on_frame(&[RESP_OK], now + 20_250);
        all_after.extend(sent_frames(&eff2));
    }
    assert!(
        all_after.iter().any(|(_, f)| f[0] == CMD_RUN_CLI_COMMAND),
        "confirmed reboot immediately triggers Wi-Fi state re-read; got: {all_after:?}"
    );
}

// Keep these wire fixtures independent of client constants (ommesh-fw #62).
fn queue_info(role: u8, version: u8) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(RESP_MCRS).u8(MCRS_SUB_INFO).u8(4).u8(9).u8(role)
        .u32(336).u8(4).bytes(b"D336").u8(2).u8(0x01).u8(1).u8(0x17).u8(version);
    w.into_bytes()
}

fn queue_handshake(session: &mut MeshSession, now: i64) -> Vec<SessionEffect> {
    handshake_with_info(session, now, &[0x8b; 16], Some(&queue_info(2, 1)))
}

fn fire_queue_timer(session: &mut MeshSession, effects: &[SessionEffect], delay: u64, now: i64, token: &[u8]) {
    let id = effects.iter().find_map(|e| match e {
        SessionEffect::SetTimer { timer_id, millis } if *millis == delay => Some(*timer_id),
        _ => None,
    }).expect("queue status timer");
    let effects = session.on_timeout(id, now);
    let sends = sent_frames(&effects);
    assert_eq!(sends.len(), 1);
    assert_eq!(&sends[0].1[..4], &[CMD_MCRS, 9, 1, 0]);
    assert_eq!(&sends[0].1[4..8], token);
    ack_writes(session, &effects, now);
}

#[test]
fn tracked_radio_text_waits_past_four_seconds_before_ack_clock() {
    let now = 1_730_000_500_000;
    let mut session = MeshSession::new("Ommesh");
    queue_handshake(&mut session, now);
    let peer = "aa".repeat(32);
    let conv = contact_conversation(&peer);
    let eff = session.send_direct(&peer, "x".repeat(160).as_str(), now + 100);
    let bytes = &sent_frames(&eff)[0].1;
    assert_eq!(&bytes[..2], &[CMD_MCRS, 10]);
    assert_eq!(bytes[6], CMD_SEND_TXT_MSG);
    assert_eq!(bytes.len(), 179);
    let token = &bytes[2..6];
    ack_writes(&mut session, &eff, now + 100);

    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x1234_5678).u32(6000);
    let eff = session.on_frame(&sent.into_bytes(), now + 110);
    assert_eq!(session.messages_map()[&conv][0].status, MessageStatus::Sending);
    assert!(!eff.iter().any(|e| matches!(e, SessionEffect::SetTimer { millis: 9000, .. })));
    fire_queue_timer(&mut session, &eff, 600, now + 5000, token);

    let mut status = vec![RESP_MCRS, 9, 1, 0];
    status.extend_from_slice(token);
    status.push(1);
    let eff = session.on_frame(&status, now + 5010);
    assert_eq!(session.messages_map()[&conv][0].status, MessageStatus::Sending);
    fire_queue_timer(&mut session, &eff, 1000, now + 8500, token);
    *status.last_mut().unwrap() = 2;
    let eff = session.on_frame(&status, now + 8510);
    assert_eq!(session.messages_map()[&conv][0].status, MessageStatus::Sent);
    assert!(eff.iter().any(|e| matches!(e, SessionEffect::SetTimer { millis: 9000, .. })));

    let mut ack = ByteWriter::new();
    ack.u8(PUSH_SEND_CONFIRMED).u32(0x1234_5678).u32(400);
    session.on_frame(&ack.into_bytes(), now + 8900);
    assert_eq!(session.messages_map()[&conv][0].status, MessageStatus::Delivered);
}

#[test]
fn tracked_channel_echo_proves_tx_before_status_and_survives_disconnect() {
    use meshcore_protocol::group::group_text_payload;
    use meshcore_protocol::packet::{PAYLOAD_TYPE_GROUP_TEXT, ROUTE_TYPE_FLOOD};

    let now = 1_730_000_600_000;
    let mut session = MeshSession::new("Ommesh");
    queue_handshake(&mut session, now);
    let conv = channel_conversation(0);
    let send = session.send_channel(0, "echo", now + 100);
    let wire = &sent_frames(&send)[0].1;
    ack_writes(&mut session, &send, now + 100);
    let admitted = session.on_frame(&[RESP_OK], now + 110);
    let stamp = session.snapshot().messages[&conv][0].timestamp;
    let payload = group_text_payload(&[0x8b; 16], stamp, "MyRadio", "echo");
    let mut echo = ByteWriter::new();
    echo.u8(PUSH_LOG_RX_DATA).i8(32).i8(-82)
        .u8((PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD)
        .u8(1).u8(0x42).bytes(&payload);
    session.on_frame(&echo.into_bytes(), now + 200);
    let msg = &session.snapshot().messages[&conv][0];
    assert_eq!(msg.echoes.len(), 1);
    assert_eq!(msg.status, MessageStatus::Sent);
    fire_queue_timer(&mut session, &admitted, 600, now + 710, &wire[2..6]);
    session.disconnect(None, now + 800);
    let msg = &session.snapshot().messages[&conv][0];
    assert_eq!(msg.status, MessageStatus::Sent);
    assert_eq!(msg.error, None);
}

#[test]
fn queue60_channel_mirror_adopts_only_recent_relayed_echoes_heard_before_tx_status() {
    use meshcore_protocol::group::group_text_payload;
    use meshcore_protocol::packet::{PAYLOAD_TYPE_GROUP_TEXT, ROUTE_TYPE_FLOOD};

    let now = 1_730_000_600_000;
    let stamp = (now / 1000) as u32;
    let payload = group_text_payload(&[0x8b; 16], stamp, "MyRadio", "mirror");
    let mut cmd = ByteWriter::new();
    cmd.u8(CMD_SEND_CHANNEL_TXT_MSG).u8(TXT_TYPE_PLAIN).u8(0).u32(stamp).string("mirror");
    let cmd = cmd.into_bytes();
    let mut mirror = vec![PUSH_MIRROR, cmd.len() as u8];
    mirror.extend_from_slice(&cmd);
    mirror.push(RESP_OK);
    for (hops, delay, expected) in [(1, 600, 1), (0, 600, 0), (1, 31_000, 0)] {
        let mut session = MeshSession::new("Ommesh");
        queue_handshake(&mut session, now);
        let mut echo = ByteWriter::new();
        echo.u8(PUSH_LOG_RX_DATA).i8(32).i8(-82)
            .u8((PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD)
            .u8(hops);
        if hops != 0 { echo.u8(0x42); }
        echo.bytes(&payload);
        let heard = echo.into_bytes();
        session.on_frame(&heard, now + 100);
        session.on_frame(&heard, now + 101);
        let effects = session.on_frame(&mirror, now + 100 + delay);
        let msg = &session.messages_map()["ch:0"][0];
        assert_eq!(msg.echoes.len(), expected, "hops={hops}, delay={delay}");
        assert_eq!(msg.status, MessageStatus::Sent);
        assert_eq!(effects.iter().any(|e| matches!(e, SessionEffect::SetTimer { millis: 20_000, .. })), expected == 0);
    }
}

#[test]
fn tracked_channel_reports_expiry_and_queue_full() {
    let now = 1_730_000_600_000;
    let mut session = MeshSession::new("Ommesh");
    queue_handshake(&mut session, now);
    let conv = channel_conversation(0);
    let eff = session.send_channel(0, "still in queue", now + 100);
    let bytes = &sent_frames(&eff)[0].1;
    assert_eq!(&bytes[..2], &[CMD_MCRS, 10]);
    assert_eq!(bytes[6], CMD_SEND_CHANNEL_TXT_MSG);
    ack_writes(&mut session, &eff, now + 100);
    let eff = session.on_frame(&[RESP_OK], now + 110);
    assert_eq!(session.messages_map()[&conv][0].status, MessageStatus::Sending);
    fire_queue_timer(&mut session, &eff, 600, now + 60_100, &bytes[2..6]);
    let mut status = vec![RESP_MCRS, 9, 1, 0];
    status.extend_from_slice(&bytes[2..6]);
    status.push(3);
    session.on_frame(&status, now + 60_110);
    let msg = &session.messages_map()[&conv][0];
    assert_eq!(msg.status, MessageStatus::Failed);
    assert!(msg.error.as_deref().unwrap().contains("60 секунд"));

    let eff = session.send_channel(0, "no room", now + 60_200);
    ack_writes(&mut session, &eff, now + 60_200);
    session.on_frame(&[RESP_ERR, ERR_TABLE_FULL], now + 60_210);
    let msg = &session.messages_map()[&conv][1];
    assert_eq!(msg.status, MessageStatus::Failed);
    assert_eq!(msg.error.as_deref(), Some("Очередь радио заполнена"));
}

#[test]
fn tracked_text_requires_companion_queue_v1_not_legacy_capability_bits() {
    let now = 1_730_000_500_000;
    let mut legacy = ByteWriter::new();
    legacy.u8(RESP_MCRS).u8(MCRS_SUB_INFO).u8(3).u8(9).u8(2)
        .u32(320).u32(1 << 25).u8(4).bytes(b"D320");
    let mut no_queue = queue_info(2, 1);
    let id = no_queue.len() - 2;
    no_queue[id] = 0x05;
    for info in [legacy.into_bytes(), no_queue, queue_info(1, 1), queue_info(2, 0), queue_info(2, 2)] {
        let mut s = MeshSession::new("Ommesh");
        handshake_with_info(&mut s, now, &[0x8b; 16], Some(&info));
        let send = s.send_channel(0, "legacy", now + 1);
        assert_eq!(sent_frames(&send)[0].1[0], CMD_SEND_CHANNEL_TXT_MSG);
        ack_writes(&mut s, &send, now + 2);
        s.on_frame(&[RESP_OK], now + 3);
        assert_eq!(s.messages_map()[&channel_conversation(0)][0].status, MessageStatus::Sent);
    }
}

#[test]
fn queue60_requires_a_capable_phone_relay_on_this_connection_only() {
    let now = 1_730_000_500_000;
    for version in [1, 2, 3] {
        let mut session = MeshSession::new("Ommesh");
        queue_handshake(&mut session, now);
        let hello = session.on_frame(&[PEER, PEER_HELLO, version, 1], now + 1);
        ack_writes(&mut session, &hello, now + 1);
        let send = session.send_channel(0, "through phone", now + 2);
        let cmd = &sent_frames(&send)[0].1;
        if version < 3 {
            assert_eq!(cmd[0], CMD_SEND_CHANNEL_TXT_MSG);
        } else {
            assert_eq!(&cmd[..2], &[CMD_MCRS, 10]);
        }
        ack_writes(&mut session, &send, now + 2);
        session.on_frame(&[RESP_OK], now + 3);
        session.disconnect(None, now + 4);
        queue_handshake(&mut session, now + 5);
        assert_eq!(session.peer_side(), None);
        let send = session.send_channel(0, "direct connection", now + 6);
        assert_eq!(&sent_frames(&send)[0].1[..2], &[CMD_MCRS, 10]);
    }
}

#[test]
fn tracked_channel_disconnect_only_requeues_text_still_in_local_fifo() {
    let now = 1_730_000_500_000;
    let mut s = MeshSession::new("Ommesh");
    queue_handshake(&mut s, now);
    let first = s.send_channel(0, "accepted", now + 1);
    assert_eq!(&sent_frames(&first)[0].1[..2], &[CMD_MCRS, 10]);
    ack_writes(&mut s, &first, now + 2);
    s.on_frame(&[RESP_OK], now + 3);
    let second = s.send_channel(0, "uncertain", now + 4);
    assert_eq!(sent_frames(&second).len(), 1);
    assert!(sent_frames(&s.send_channel(0, "still local", now + 5)).is_empty());
    s.disconnect(None, now + 6);
    let rows = &s.messages_map()[&channel_conversation(0)];
    assert_eq!(rows[0].status, MessageStatus::Failed);
    assert_eq!(rows[1].status, MessageStatus::Failed);
    assert_eq!(rows[2].status, MessageStatus::Queued);
    let resumed = queue_handshake(&mut s, now + 7);
    let sends = sent_frames(&resumed);
    assert_eq!(sends.len(), 1);
    assert_eq!(&sends[0].1[..2], &[CMD_MCRS, 10]);
    assert!(sends[0].1[13..].starts_with(b"still local"));
}

#[test]
fn tracked_direct_confirmation_before_poll_survives_disconnect() {
    let now = 1_730_000_500_000;
    let mut s = MeshSession::new("Ommesh");
    queue_handshake(&mut s, now);
    let peer = "aa".repeat(32);
    let send = s.send_direct(&peer, "hello", now + 1);
    assert_eq!(&sent_frames(&send)[0].1[..2], &[CMD_MCRS, 10]);
    ack_writes(&mut s, &send, now + 2);
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x1234_5678).u32(6000);
    let poll = s.on_frame(&sent.into_bytes(), now + 3);
    fire_queue_timer(&mut s, &poll, 600, now + 603, &sent_frames(&send)[0].1[2..6]);
    let mut ack = ByteWriter::new();
    ack.u8(PUSH_SEND_CONFIRMED).u32(0x1234_5678).u32(605);
    s.on_frame(&ack.into_bytes(), now + 608);
    s.disconnect(None, now + 609);
    let msg = &s.messages_map()[&contact_conversation(&peer)][0];
    assert_eq!(msg.status, MessageStatus::Delivered);
    assert_eq!(msg.round_trip_ms, Some(605));
}

#[test]
fn tracked_direct_blocks_manual_retry_while_waiting_and_stops_retry_plan_on_expiry() {
    let now = 1_730_000_500_000;
    let mut s = MeshSession::new("Ommesh");
    s.set_send_tries(3);
    queue_handshake(&mut s, now);
    let peer = "aa".repeat(32);
    let conv = contact_conversation(&peer);
    let send = s.send_direct(&peer, "queued dm", now + 1);
    let wire = sent_frames(&send)[0].1.clone();
    ack_writes(&mut s, &send, now + 2);
    let mut sent = ByteWriter::new();
    sent.u8(RESP_SENT).u8(0).u32(0x1122_3344).u32(6000);
    let admitted = s.on_frame(&sent.into_bytes(), now + 3);
    let msg_id = s.messages_map()[&conv][0].id.clone();

    // Manual retry while waiting for radio TX must be ignored (no duplicate copy).
    let dup = s.retry_message(&conv, &msg_id, false, now + 100);
    assert!(sent_frames(&dup).is_empty());

    // Queue expiry fails the message and terminates its multi-try plan cleanly.
    fire_queue_timer(&mut s, &admitted, 600, now + 60_003, &wire[2..6]);
    let mut status = vec![RESP_MCRS, 9, 1, 0];
    status.extend_from_slice(&wire[2..6]);
    status.push(3);
    s.on_frame(&status, now + 60_010);
    let msg = &s.messages_map()[&conv][0];
    assert_eq!(msg.status, MessageStatus::Failed);
    assert_eq!(msg.next_retry_at, None);
    assert_eq!(msg.max_attempts, 1);
}

#[test]
fn companion_remote_cli_uses_cli_command_and_handles_refused_command() {
    let now = 1_730_000_600_000;
    let mut s = MeshSession::new("Ommesh");
    complete_handshake(&mut s, now);

    // 1. Companion (ADV_TYPE_CHAT) remote CLI must send TXT_TYPE_CLI_COMMAND (3), not TXT_TYPE_CLI_DATA (1).
    let peer_key = [0xAAu8; 32];
    let peer_hex = "aa".repeat(32);
    let eff = s.send_cli(&peer_hex, "ver", now + 100);
    let sent_cli = sent_frames(&eff)
        .into_iter()
        .find(|(_, b)| b[0] == CMD_SEND_TXT_MSG)
        .expect("companion CLI frame sent");
    assert_eq!(
        sent_cli.1[1], TXT_TYPE_CLI_COMMAND,
        "companion remote CLI must use TXT_TYPE_CLI_COMMAND (3)"
    );
    let raw_cmd = String::from_utf8(sent_cli.1[13..].to_vec()).unwrap();
    let tag = raw_cmd[..2].to_string();
    assert_eq!(&raw_cmd[2..], "|ver");
    ack_writes(&mut s, &eff, now + 100);
    let mut resp_sent = ByteWriter::new();
    resp_sent.u8(RESP_SENT).u8(1).u32(0).u32(3540);
    s.on_frame(&resp_sent.into_bytes(), now + 120);

    // Reply arrives as TXT_TYPE_CLI_DATA (1) with reflected tag and resolves the console entry.
    let mut reply_frame = ByteWriter::new();
    reply_frame
        .u8(RESP_CONTACT_MSG_RECV_V3)
        .i8(40)
        .u16(0)
        .bytes(&peer_key[..6])
        .u8(0)
        .u8(TXT_TYPE_CLI_DATA)
        .u32(1_730_000_602)
        .string(&format!("{tag}|ommesh-fw D339"));
    s.on_frame(&reply_frame.into_bytes(), now + 900);
    let entry = s.meta_snapshot().consoles[&peer_hex].last().unwrap().clone();
    assert_eq!(entry.status, "done");
    assert_eq!(entry.reply.as_deref(), Some("ommesh-fw D339"));
    assert!(s.messages_map().get(&contact_conversation(&peer_hex)).is_none());

    // 2. Repeater remote CLI continues using TXT_TYPE_CLI_DATA (1).
    let rep_key = [0x44u8; 32];
    let rep_hex = "44".repeat(32);
    s.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Rep44", &rep_key, ADV_TYPE_REPEATER),
        now + 1_000,
    );
    let rep_eff = s.send_cli(&rep_hex, "ver", now + 1_100);
    let rep_cli = sent_frames(&rep_eff)
        .into_iter()
        .find(|(_, b)| b[0] == CMD_SEND_TXT_MSG)
        .expect("repeater CLI frame sent");
    assert_eq!(
        rep_cli.1[1], TXT_TYPE_CLI_DATA,
        "repeater remote CLI must keep using TXT_TYPE_CLI_DATA (1)"
    );

    // 3. Incoming unauthorized TXT_TYPE_CLI_COMMAND (3) must NOT create a chat message or unread badge.
    let mut refused_frame = ByteWriter::new();
    refused_frame
        .u8(RESP_CONTACT_MSG_RECV_V3)
        .i8(32)
        .u16(0)
        .bytes(&peer_key[..6])
        .u8(0)
        .u8(TXT_TYPE_CLI_COMMAND)
        .u32(1_730_000_605)
        .string("12|reboot");
    let refused_eff = s.on_frame(&refused_frame.into_bytes(), now + 2_000);
    assert!(
        s.messages_map().get(&contact_conversation(&peer_hex)).is_none(),
        "refused CLI command must not appear as a plain chat message"
    );
    assert_eq!(s.snapshot().unread.get(&contact_conversation(&peer_hex)).copied().unwrap_or(0), 0);
    assert!(
        refused_eff.iter().any(|e| matches!(e, SessionEffect::Log { line } if line.contains("not run"))),
        "refused CLI command should be logged"
    );
}

#[test]
fn peer_syncs_channel_echoes_and_dm_delivery_across_offline_mirror() {
    use meshcore_protocol::codes::{
        CMD_SEND_CHANNEL_TXT_MSG, CMD_SEND_TXT_MSG, PEER, PEER_ENTRY, PEER_HELLO, PEER_SAVED,
        PUSH_LOG_RX_DATA, PUSH_MIRROR, PUSH_SEND_CONFIRMED, RESP_NO_MORE_MESSAGES, RESP_OK,
        RESP_SENT, TXT_TYPE_PLAIN,
    };
    use meshcore_protocol::group::group_text_payload;
    use meshcore_protocol::packet::{PAYLOAD_TYPE_GROUP_TEXT, ROUTE_TYPE_FLOOD};
    use meshcore_protocol::peer::{
        delivery_entry_key, delivery_entry_value, delivery_of, echo_entry_key, echo_entry_value,
        echoes_of, parse_delivery_key, parse_echo_key, peer_entry, text_hash, PeerDelivery,
        PeerEcho,
    };

    let now = 1_730_005_000_000i64;
    let rep_key = [0x42u8; 32];
    let bob_key = [0x11u8; 32];
    let bob_hex = "11".repeat(32);

    // --- Sender (Phone) side ---
    let mut phone = MeshSession::new("Ommesh Phone");
    complete_handshake_v18(&mut phone, now);
    phone.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Hill-42", &rep_key, ADV_TYPE_REPEATER),
        now + 10,
    );
    phone.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Bob", &bob_key, ADV_TYPE_CHAT),
        now + 15,
    );
    let eff = phone.on_frame(&[PEER, PEER_HELLO, 3, 0], now + 20);
    ack_writes(&mut phone, &eff, now + 20);

    // 1. Phone sends channel text and hears 2 repeater echoes -> debounces into ONE e: PEER_ENTRY.
    let eff = phone.send_channel(0, "Hello from phone", now + 1_000);
    ack_writes(&mut phone, &eff, now + 1_000);
    phone.on_frame(&[RESP_OK], now + 1_010);
    let msg = phone.messages_map()["ch:0"].last().unwrap().clone();
    let ch0 = phone
        .meta_snapshot()
        .channels
        .into_iter()
        .find(|c| c.index == 0)
        .unwrap();
    let secret = meshcore_protocol::bytes::from_hex(&ch0.secret).unwrap();
    let payload = group_text_payload(
        secret.as_slice().try_into().unwrap(),
        msg.timestamp,
        &phone.meta_snapshot().self_info.as_ref().unwrap().name,
        "Hello from phone",
    );
    let mut raw1 = vec![(PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD, 1, 0x42];
    raw1.extend_from_slice(&payload);
    let mut rx1 = ByteWriter::new();
    rx1.u8(PUSH_LOG_RX_DATA).i8(32).i8(-80).bytes(&raw1); // +8.0 dB via 42
    let eff1 = phone.on_frame(&rx1.into_bytes(), now + 1_200);
    let share_tid1 = eff1
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 1500 => Some(*timer_id),
            _ => None,
        })
        .expect("echo share debounce timer armed");

    let mut raw2 = vec![(PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD, 2, 0x42, 0x99];
    raw2.extend_from_slice(&payload);
    let mut rx2 = ByteWriter::new();
    rx2.u8(PUSH_LOG_RX_DATA).i8(12).i8(-92).bytes(&raw2); // +3.0 dB via 42 -> 99
    let eff2 = phone.on_frame(&rx2.into_bytes(), now + 1_400);
    let share_tid2 = eff2
        .iter()
        .find_map(|e| match e {
            SessionEffect::SetTimer { timer_id, millis } if *millis == 1500 => Some(*timer_id),
            _ => None,
        })
        .expect("echo share debounce timer re-armed");
    assert_ne!(share_tid1, share_tid2);

    let fired = phone.on_timeout(share_tid2, now + 2_900);
    let echo_frame = sent_frames(&fired)
        .into_iter()
        .map(|(_, b)| b)
        .find(|b| b.len() > 3 && b[0] == PEER && b[1] == PEER_ENTRY)
        .expect("phone emits e: PEER_ENTRY after debounce");
    let klen = echo_frame[2] as usize;
    let key_str = std::str::from_utf8(&echo_frame[3..3 + klen]).unwrap();
    let parsed_k = parse_echo_key(key_str).expect("valid e: key");
    assert!(parsed_k.outgoing);
    assert_eq!(parsed_k.conversation, "ch:0");
    assert_eq!(parsed_k.timestamp, msg.timestamp);
    assert_eq!(parsed_k.hash, text_hash("Hello from phone"));
    let decoded_echoes = echoes_of(&echo_frame[3 + klen..]).expect("valid echoes value");
    assert_eq!(decoded_echoes.len(), 2);
    assert_eq!(decoded_echoes[0].path, vec!["42"]);
    assert_eq!(decoded_echoes[1].path, vec!["42", "99"]);
    ack_writes(&mut phone, &fired, now + 2_900);

    // 2. Phone sends DM and gets PUSH_SEND_CONFIRMED -> emits d: PEER_ENTRY.
    let eff = phone.send_direct(&bob_hex, "Private ping", now + 4_000);
    ack_writes(&mut phone, &eff, now + 4_000);
    let mut sent_resp = ByteWriter::new();
    sent_resp.u8(RESP_SENT).u8(1).u32(0xdead_beef).u32(3_000);
    phone.on_frame(&sent_resp.into_bytes(), now + 4_010);
    let dm_msg = phone.messages_map()[&contact_conversation(&bob_hex)]
        .last()
        .unwrap()
        .clone();
    let mut ack_push = ByteWriter::new();
    ack_push.u8(PUSH_SEND_CONFIRMED).u32(0xdead_beef).u32(1_250);
    let ack_eff = phone.on_frame(&ack_push.into_bytes(), now + 5_260);
    let delivery_frame = sent_frames(&ack_eff)
        .into_iter()
        .map(|(_, b)| b)
        .find(|b| b.len() > 3 && b[0] == PEER && b[1] == PEER_ENTRY)
        .expect("phone emits d: PEER_ENTRY on SendConfirmed");
    let dklen = delivery_frame[2] as usize;
    let dkey_str = std::str::from_utf8(&delivery_frame[3..3 + dklen]).unwrap();
    let parsed_dk = parse_delivery_key(dkey_str).expect("valid d: key");
    assert_eq!(parsed_dk.timestamp, dm_msg.timestamp);
    assert_eq!(parsed_dk.hash, text_hash("Private ping"));
    let parsed_dv = delivery_of(&delivery_frame[3 + dklen..]).expect("valid delivery value");
    assert!(parsed_dv.delivered);
    assert!(parsed_dv.flood);
    assert_eq!(parsed_dv.round_trip_ms, Some(1_250));

    // --- Receiver (Desktop/Peer) side: offline catch-up sync ---
    let mut peer = MeshSession::new("Ommesh Peer");
    complete_handshake_v18(&mut peer, now + 60_000);
    peer.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Hill-42", &rep_key, ADV_TYPE_REPEATER),
        now + 60_010,
    );
    peer.on_frame(
        &build_contact_frame(PUSH_NEW_ADVERT, "Bob", &bob_key, ADV_TYPE_CHAT),
        now + 60_015,
    );
    let eff = peer.on_frame(&[PEER, PEER_HELLO, 3, 1], now + 60_020);
    ack_writes(&mut peer, &eff, now + 60_020);

    // Trigger sync (so mirrors arrive as `late = true` during inbox drain).
    let eff = peer.on_frame(&[PUSH_MSG_WAITING], now + 60_030);
    ack_writes(&mut peer, &eff, now + 60_030);

    // Outgoing channel mirror arrives first (late), followed by phone's e: frame.
    let mut ch_cmd = ByteWriter::new();
    ch_cmd
        .u8(CMD_SEND_CHANNEL_TXT_MSG)
        .u8(TXT_TYPE_PLAIN)
        .u8(0)
        .u32(msg.timestamp)
        .string("Hello from phone");
    let ch_cmd_bytes = ch_cmd.into_bytes();
    let mut ch_mirror = vec![PUSH_MIRROR, ch_cmd_bytes.len() as u8];
    ch_mirror.extend_from_slice(&ch_cmd_bytes);
    ch_mirror.push(RESP_OK);
    peer.on_frame(&ch_mirror, now + 60_040);
    let echo_rx_eff = peer.on_frame(&echo_frame, now + 60_050);
    // Must NOT arm an EchoShare timer back to sender (no ping-pong loop!).
    assert!(
        !echo_rx_eff
            .iter()
            .any(|e| matches!(e, SessionEffect::SetTimer { millis: 1500, .. })),
        "peer-synced echoes must not schedule another echo share"
    );

    // Outgoing DM d: arrives BEFORE its mirror (out-of-order test -> pending_deliveries).
    peer.on_frame(&delivery_frame, now + 60_055);
    let mut dm_cmd = ByteWriter::new();
    dm_cmd
        .u8(CMD_SEND_TXT_MSG)
        .u8(TXT_TYPE_PLAIN)
        .u8(0)
        .u32(dm_msg.timestamp)
        .bytes(&bob_key[..6])
        .string("Private ping");
    let dm_cmd_bytes = dm_cmd.into_bytes();
    let mut dm_mirror = vec![PUSH_MIRROR, dm_cmd_bytes.len() as u8];
    dm_mirror.extend_from_slice(&dm_cmd_bytes);
    dm_mirror.push(RESP_SENT);
    dm_mirror.push(1);
    dm_mirror.extend_from_slice(&0xdead_beefu32.to_le_bytes());
    dm_mirror.extend_from_slice(&3_000u32.to_le_bytes());
    peer.on_frame(&dm_mirror, now + 60_060);

    // Out-of-order incoming channel echo arrives BEFORE the incoming message itself.
    let in_ts = ((now + 10_000) / 1000) as u32;
    let in_key = echo_entry_key(false, "ch:0", in_ts, text_hash("From Alice"));
    let in_val = echo_entry_value(
        &[PeerEcho {
            path: vec!["42".into()],
            snr: 5.5,
        }],
        120,
    );
    peer.on_frame(&peer_entry(&in_key, &in_val).unwrap(), now + 60_065);
    let mut in_msg = ByteWriter::new();
    in_msg
        .u8(RESP_CHANNEL_MSG_RECV_V3)
        .i8(22)
        .u16(0)
        .u8(0)
        .u8(1)
        .u8(TXT_TYPE_PLAIN)
        .u32(in_ts)
        .string("Alice: From Alice");
    let eff = peer.on_frame(&in_msg.into_bytes(), now + 60_070);
    ack_writes(&mut peer, &eff, now + 60_070);
    peer.on_frame(&[RESP_NO_MORE_MESSAGES], now + 60_080);

    // Verify all 3 synced messages on the peer!
    let ch_rows = &peer.messages_map()["ch:0"];
    let synced_out = ch_rows
        .iter()
        .find(|m| m.text == "Hello from phone")
        .expect("synced outgoing channel message");
    assert_eq!(synced_out.echoes.len(), 2);
    assert_eq!(synced_out.echoes[0].path, vec!["42"]);
    assert_eq!(synced_out.echoes[0].by_name.as_deref(), Some("Hill-42"));
    assert!((synced_out.echoes[0].snr - 8.0).abs() < 0.01);
    assert_eq!(synced_out.echoes[1].path, vec!["42", "99"]);

    let synced_in = ch_rows
        .iter()
        .find(|m| m.text == "From Alice")
        .expect("synced incoming channel message");
    assert_eq!(synced_in.echoes.len(), 1);
    assert_eq!(synced_in.echoes[0].path, vec!["42"]);
    assert_eq!(synced_in.echoes[0].by_name.as_deref(), Some("Hill-42"));

    let dm_rows = &peer.messages_map()[&contact_conversation(&bob_hex)];
    let synced_dm = dm_rows
        .iter()
        .find(|m| m.text == "Private ping")
        .expect("synced outgoing DM");
    assert_eq!(synced_dm.status, MessageStatus::Delivered);
    assert_eq!(synced_dm.round_trip_ms, Some(1_250));
    assert!(synced_dm.flood);

    // Also verify a d: update with a learned route fills route_hex.
    let route_d = PeerDelivery {
        delivered: true,
        flood: true,
        round_trip_ms: Some(1_250),
        route: Some(vec!["42".into(), "99".into()]),
    };
    let dkey = delivery_entry_key(&contact_conversation(&bob_hex), dm_msg.timestamp, text_hash("Private ping"));
    peer.on_frame(
        &peer_entry(&dkey, &delivery_entry_value(&route_d)).unwrap(),
        now + 60_090,
    );
    let synced_dm_after = peer.messages_map()[&contact_conversation(&bob_hex)]
        .iter()
        .find(|m| m.text == "Private ping")
        .unwrap();
    assert_eq!(synced_dm_after.route_hex.as_deref(), Some("42 99"));

    // ack_peer_saved reports 1 message, 2 mirrors, 4 meta entries in 14-byte PEER_SAVED.
    let saved_eff = peer.ack_peer_saved(now + 60_100);
    let saved = sent_frames(&saved_eff)
        .into_iter()
        .map(|(_, b)| b)
        .find(|b| b.len() == 14 && b[0] == PEER && b[1] == PEER_SAVED)
        .expect("14-byte PEER_SAVED with meta count");
    assert_eq!(u32::from_le_bytes(saved[2..6].try_into().unwrap()), 1);
    assert_eq!(u32::from_le_bytes(saved[6..10].try_into().unwrap()), 2);
    assert_eq!(u32::from_le_bytes(saved[10..14].try_into().unwrap()), 4);
}
