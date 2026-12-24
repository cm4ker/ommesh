//! WebAssembly bindings exposing `meshcore-protocol`, `meshcore-domain`, and `meshcore-session`
//! to JavaScript/TypeScript (Web, Desktop, Capacitor, and Node tests).

mod domain;
mod protocol_cmds;
mod session;

pub use domain::*;
pub use protocol_cmds::*;
pub use session::*;

use meshcore_protocol::{
    airtime::{self, AirtimeRadio, ReplySize, ReplyWay},
    alerts, bytes, codes, frames, framing, group, identity, lpp, mcrs, mcsp, packet, peer, push,
    reaction, region,
};
use serde::Serialize;
use wasm_bindgen::prelude::*;

pub(crate) fn to_js<T: Serialize>(value: &T) -> Result<JsValue, JsError> {
    let serializer = serde_wasm_bindgen::Serializer::new()
        .serialize_bytes_as_arrays(false)
        .serialize_maps_as_objects(true)
        .serialize_missing_as_null(true);
    value
        .serialize(&serializer)
        .map_err(|e| JsError::new(&e.to_string()))
}

pub(crate) fn from_js<T: serde::de::DeserializeOwned>(value: JsValue) -> Result<T, JsError> {
    serde_wasm_bindgen::from_value(value).map_err(|e| JsError::new(&e.to_string()))
}

pub(crate) fn err(e: bytes::ProtocolError) -> JsError {
    JsError::new(&e.0)
}

#[wasm_bindgen(js_name = errorName)]
pub fn error_name(code: u8) -> String {
    codes::error_name(code)
}

#[wasm_bindgen(js_name = isPushCode)]
pub fn is_push_code(code: u8) -> bool {
    codes::is_push_code(code)
}

#[wasm_bindgen(js_name = decodeFrame)]
pub fn decode_frame(data: &[u8]) -> Result<JsValue, JsError> {
    to_js(&frames::decode_frame(data))
}

#[wasm_bindgen(js_name = decodeLpp)]
pub fn decode_lpp(data: &[u8]) -> Result<JsValue, JsError> {
    to_js(&lpp::decode_lpp(data))
}

#[wasm_bindgen(js_name = lppTypeName)]
pub fn lpp_type_name(code: u8) -> String {
    lpp::lpp_type_name(code).to_string()
}

#[wasm_bindgen(js_name = parseRawPacket)]
pub fn parse_raw_packet(raw: &[u8]) -> Result<JsValue, JsError> {
    match packet::parse_raw_packet(raw) {
        Some(pkt) => to_js(&pkt),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = parseAdvert)]
pub fn parse_advert(payload: &[u8]) -> Result<JsValue, JsError> {
    match packet::parse_advert(payload) {
        Some(adv) => to_js(&adv),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = frameForStream)]
pub fn frame_for_stream(payload: &[u8]) -> Result<Vec<u8>, JsError> {
    framing::frame_for_stream(payload).map_err(err)
}

#[wasm_bindgen]
pub struct WasmStreamFrameDecoder {
    inner: framing::StreamFrameDecoder,
}

#[wasm_bindgen]
impl WasmStreamFrameDecoder {
    #[wasm_bindgen(constructor)]
    pub fn new() -> Self {
        Self {
            inner: framing::StreamFrameDecoder::new(),
        }
    }

    pub fn push(&mut self, chunk: &[u8], now_ms: f64) -> Result<JsValue, JsError> {
        let frames = self.inner.push(chunk, now_ms as i64);
        to_js(&frames)
    }

    pub fn reset(&mut self) {
        self.inner.reset();
    }
}

#[wasm_bindgen(js_name = loraAirtimeMs)]
pub fn lora_airtime_ms(bytes_len: usize, radio: JsValue) -> Result<f64, JsError> {
    let radio: AirtimeRadio = from_js(radio)?;
    Ok(airtime::lora_airtime_ms(bytes_len, radio))
}

#[wasm_bindgen(js_name = traceBudgetMs)]
pub fn trace_budget_ms(hops: usize, hash_size: usize, radio: JsValue) -> Result<f64, JsError> {
    let radio: AirtimeRadio = from_js(radio)?;
    Ok(airtime::trace_budget_ms(hops, hash_size, radio))
}

#[wasm_bindgen(js_name = sealedBytes)]
pub fn sealed_bytes(plain: usize) -> usize {
    airtime::sealed_bytes(plain)
}

#[wasm_bindgen(js_name = replyBudgetMs)]
pub fn reply_budget_ms(way: JsValue, size: JsValue, radio: JsValue) -> Result<f64, JsError> {
    let way: ReplyWay = from_js(way)?;
    let size: ReplySize = from_js(size)?;
    let radio: AirtimeRadio = from_js(radio)?;
    Ok(airtime::reply_budget_ms(way, size, radio))
}

#[wasm_bindgen(js_name = neighbourSearchMs)]
pub fn neighbour_search_ms(radio: JsValue) -> Result<f64, JsError> {
    let radio: AirtimeRadio = from_js(radio)?;
    Ok(airtime::neighbour_search_ms(radio))
}

#[wasm_bindgen(js_name = publicKeyOf)]
pub fn public_key_of(private_key: &[u8]) -> Result<Vec<u8>, JsError> {
    identity::public_key_of(private_key)
        .map(|k| k.to_vec())
        .map_err(err)
}

#[wasm_bindgen(js_name = signWith)]
pub fn sign_with(private_key: &[u8], message: &[u8]) -> Result<Vec<u8>, JsError> {
    identity::sign_with(private_key, message)
        .map(|s| s.to_vec())
        .map_err(err)
}

#[wasm_bindgen(js_name = privateKeyFault)]
pub fn private_key_fault(private_key: &[u8]) -> Option<String> {
    identity::private_key_fault(private_key).map(|f| match f {
        identity::PrivateKeyFault::Shape => "shape".to_string(),
        identity::PrivateKeyFault::Prefix => "prefix".to_string(),
    })
}

#[wasm_bindgen(js_name = channelHash)]
pub fn channel_hash(secret: &[u8]) -> u8 {
    group::channel_hash(secret)
}

#[wasm_bindgen(js_name = hashtagSecret)]
pub fn hashtag_secret(name: &str) -> Vec<u8> {
    group::hashtag_secret(name).to_vec()
}

#[wasm_bindgen(js_name = groupPayload)]
pub fn group_payload(secret: &[u8], plain: &[u8]) -> Vec<u8> {
    group::group_payload(secret, plain)
}

#[wasm_bindgen(js_name = groupTextPayload)]
pub fn group_text_payload(secret: &[u8], timestamp: u32, sender_name: &str, text: &str) -> Vec<u8> {
    group::group_text_payload(secret, timestamp, sender_name, text)
}

#[wasm_bindgen(js_name = groupDataPayload)]
pub fn group_data_payload(secret: &[u8], data_type: u16, data: &[u8]) -> Vec<u8> {
    group::group_data_payload(secret, data_type, data)
}

#[wasm_bindgen(js_name = heardGroupTextPayload)]
pub fn heard_group_text_payload(secret: &[u8], timestamp: u32, txt_type: u8, text: &str) -> Vec<u8> {
    group::heard_group_text_payload(secret, timestamp, txt_type, text)
}

#[wasm_bindgen(js_name = decryptGroupTextPayload)]
pub fn decrypt_group_text_payload(secret: &[u8], raw: &[u8]) -> Result<JsValue, JsError> {
    match group::decrypt_group_text_payload(secret, raw) {
        Some(dec) => to_js(&dec),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = relaysAudible)]
pub fn relays_audible(sender_name: &str, text: &str) -> bool {
    group::relays_audible(sender_name, text)
}

#[wasm_bindgen(js_name = regionKey)]
pub fn region_key(name: &str) -> Vec<u8> {
    region::region_key(name).to_vec()
}

#[wasm_bindgen(js_name = regionName)]
pub fn region_name(text: &str) -> Option<String> {
    region::region_name(text)
}

#[wasm_bindgen(js_name = regionsRequest)]
pub fn regions_request() -> Vec<u8> {
    region::regions_request()
}

#[wasm_bindgen(js_name = readRegionList)]
pub fn read_region_list(data: &[u8]) -> Result<JsValue, JsError> {
    to_js(&region::read_region_list(data))
}

#[wasm_bindgen(js_name = messageHash)]
pub fn message_hash(text: &str, timestamp: u32) -> Vec<u8> {
    reaction::message_hash(text, timestamp).to_vec()
}

#[wasm_bindgen(js_name = encodeReaction)]
pub fn encode_reaction(value: JsValue) -> Result<Vec<u8>, JsError> {
    let r: reaction::Reaction = from_js(value)?;
    reaction::encode_reaction(&r).map_err(err)
}

#[wasm_bindgen(js_name = decodeReaction)]
pub fn decode_reaction(data: &[u8]) -> Result<JsValue, JsError> {
    match reaction::decode_reaction(data) {
        Some(r) => to_js(&r),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = crockford)]
pub fn crockford(bytes: &[u8]) -> String {
    reaction::crockford(bytes)
}

#[wasm_bindgen(js_name = fromCrockford)]
pub fn from_crockford(text: &str) -> Option<Vec<u8>> {
    reaction::from_crockford(text).map(|a| a.to_vec())
}

#[wasm_bindgen(js_name = parseTextReaction)]
pub fn parse_text_reaction(text: &str) -> Result<JsValue, JsError> {
    match reaction::parse_text_reaction(text) {
        Some(r) => to_js(&r),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = directReactionText)]
pub fn direct_reaction_text(emoji: &str, target: &[u8]) -> String {
    reaction::direct_reaction_text(emoji, target)
}

#[wasm_bindgen(js_name = parseDirectReaction)]
pub fn parse_direct_reaction(text: &str) -> Result<JsValue, JsError> {
    match reaction::parse_direct_reaction(text) {
        Some(r) => to_js(&r),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = looksLikeEmoji)]
pub fn looks_like_emoji(text: &str) -> bool {
    reaction::looks_like_emoji(text)
}

#[wasm_bindgen(js_name = peerKeep)]
pub fn peer_keep() -> Vec<u8> {
    peer::peer_keep()
}

#[wasm_bindgen(js_name = peerSaved)]
pub fn peer_saved(n: u32, m: u32, k: Option<u32>) -> Vec<u8> {
    peer::peer_saved_meta(n, m, k.unwrap_or(0))
}

#[wasm_bindgen(js_name = peerEntry)]
pub fn peer_entry(key: &str, value: &[u8]) -> Result<Vec<u8>, JsError> {
    peer::peer_entry(key, value).map_err(err)
}

#[wasm_bindgen(js_name = isMetaEntryKey)]
pub fn is_meta_entry_key(key: &str) -> bool {
    peer::is_meta_entry_key(key)
}

#[wasm_bindgen(js_name = echoEntryKey)]
pub fn echo_entry_key(outgoing: bool, conversation: &str, timestamp: u32, hash: u32) -> String {
    peer::echo_entry_key(outgoing, conversation, timestamp, hash)
}

#[wasm_bindgen(js_name = parseEchoKey)]
pub fn parse_echo_key(key: &str) -> Result<JsValue, JsError> {
    match peer::parse_echo_key(key) {
        Some(k) => to_js(&k),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = echoEntryValue)]
pub fn echo_entry_value(echoes: JsValue, max_bytes: usize) -> Result<Vec<u8>, JsError> {
    let list: Vec<peer::PeerEcho> = from_js(echoes)?;
    Ok(peer::echo_entry_value(&list, max_bytes))
}

#[wasm_bindgen(js_name = echoesOf)]
pub fn echoes_of(value: &[u8]) -> Result<JsValue, JsError> {
    match peer::echoes_of(value) {
        Some(e) => to_js(&e),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = deliveryEntryKey)]
pub fn delivery_entry_key(conversation: &str, timestamp: u32, hash: u32) -> String {
    peer::delivery_entry_key(conversation, timestamp, hash)
}

#[wasm_bindgen(js_name = parseDeliveryKey)]
pub fn parse_delivery_key(key: &str) -> Result<JsValue, JsError> {
    match peer::parse_delivery_key(key) {
        Some(k) => to_js(&k),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = deliveryEntryValue)]
pub fn delivery_entry_value(delivery: JsValue) -> Result<Vec<u8>, JsError> {
    let d: peer::PeerDelivery = from_js(delivery)?;
    Ok(peer::delivery_entry_value(&d))
}

#[wasm_bindgen(js_name = deliveryOf)]
pub fn delivery_of(value: &[u8]) -> Result<JsValue, JsError> {
    match peer::delivery_of(value) {
        Some(d) => to_js(&d),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = readMarkValue)]
pub fn read_mark_value(timestamp: u32, hash: u32) -> Vec<u8> {
    peer::read_mark_value(peer::ReadMark { timestamp, hash }).to_vec()
}

#[wasm_bindgen(js_name = readMarkOf)]
pub fn read_mark_of(value: &[u8]) -> Result<JsValue, JsError> {
    match peer::read_mark_of(value) {
        Some(m) => to_js(&m),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = textHash)]
pub fn text_hash(text: &str) -> u32 {
    peer::text_hash(text)
}

#[wasm_bindgen(js_name = isMeshcoreRsVersion)]
pub fn is_meshcore_rs_version(firmware_version: Option<String>) -> bool {
    mcrs::is_meshcore_rs_version(firmware_version.as_deref())
}

#[wasm_bindgen(js_name = hasMcrsVersion)]
pub fn has_mcrs_version(info: JsValue, min_version: u8) -> Result<bool, JsError> {
    let info: Option<mcrs::McrsInfo> = if info.is_null() || info.is_undefined() {
        None
    } else {
        Some(from_js(info)?)
    };
    Ok(mcrs::has_mcrs_version(info.as_ref(), min_version))
}

#[wasm_bindgen(js_name = hasMcrsCap)]
pub fn has_mcrs_cap(info: JsValue, mask: u32) -> Result<bool, JsError> {
    let info: Option<mcrs::McrsInfo> = if info.is_null() || info.is_undefined() {
        None
    } else {
        Some(from_js(info)?)
    };
    Ok(mcrs::has_mcrs_cap(info.as_ref(), mask))
}

#[wasm_bindgen(js_name = mcepFeatureVersion)]
pub fn mcep_feature_version(info: JsValue, feat_id: u8) -> Result<u8, JsError> {
    let info: Option<mcrs::McrsInfo> = if info.is_null() || info.is_undefined() {
        None
    } else {
        Some(from_js(info)?)
    };
    Ok(mcrs::feature_version(info.as_ref(), feat_id).unwrap_or(0))
}

#[wasm_bindgen(js_name = hasMcepFeature)]
pub fn has_mcep_feature(info: JsValue, feat_id: u8, min_version: u8) -> Result<bool, JsError> {
    let info: Option<mcrs::McrsInfo> = if info.is_null() || info.is_undefined() {
        None
    } else {
        Some(from_js(info)?)
    };
    Ok(mcrs::has_feature(info.as_ref(), feat_id, min_version))
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CliAlertStatusJs {
    outputs: u8,
    durable: bool,
    led: u8,
    tone: u8,
    pattern: u8,
    start: u16,
    end: u16,
    reminder_minutes: u16,
    reminder_durable: bool,
}

#[wasm_bindgen(js_name = parseCliAlertStatus)]
pub fn parse_cli_alert_status(raw: &str) -> Result<JsValue, JsError> {
    match alerts::parse_cli_alert_status(raw) {
        Some((rep, rem)) => {
            let start = u16::from_le_bytes([rep.profile[3], rep.profile[4]]);
            let end = u16::from_le_bytes([rep.profile[5], rep.profile[6]]);
            to_js(&CliAlertStatusJs {
                outputs: rep.outputs,
                durable: rep.durable,
                led: rep.profile[0],
                tone: rep.profile[1],
                pattern: rep.profile[2],
                start,
                end,
                reminder_minutes: rem.minutes,
                reminder_durable: rem.durable,
            })
        }
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = formatCliSetAlert)]
pub fn format_cli_set_alert(
    led: u8,
    tone: u8,
    pattern: u8,
    start: u16,
    end: u16,
    outputs: u8,
    reminder_minutes: Option<u16>,
) -> Option<String> {
    let s = start.to_le_bytes();
    let e = end.to_le_bytes();
    let profile = [led, tone, pattern, s[0], s[1], e[0], e[1]];
    alerts::format_cli_set_alert(&profile, outputs, reminder_minutes)
}

#[wasm_bindgen(js_name = formatCliAlertPreview)]
pub fn format_cli_alert_preview(led: u8, tone: u8, pattern: u8, outputs: u8) -> Option<String> {
    let profile = [led, tone, pattern, 0xFF, 0xFF, 0xFF, 0xFF];
    alerts::format_cli_preview(&profile, outputs)
}

#[wasm_bindgen(js_name = mcrsBoardName)]
pub fn mcrs_board_name(board: u8) -> Option<String> {
    mcrs::mcrs_board_name(board).map(str::to_string)
}

#[wasm_bindgen(js_name = mcrsRoleName)]
pub fn mcrs_role_name(role: u8) -> Option<String> {
    mcrs::mcrs_role_name(role).map(str::to_string)
}

#[wasm_bindgen(js_name = readMcrsInfo)]
pub fn read_mcrs_info(data: &[u8]) -> Result<JsValue, JsError> {
    match mcrs::read_mcrs_info(data) {
        Some(info) => to_js(&info),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = parseSpoolerStats)]
pub fn parse_spooler_stats(raw: &str) -> Result<JsValue, JsError> {
    match mcrs::parse_spooler_stats(raw) {
        Some(stats) => to_js(&stats),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = parseSpoolerState)]
pub fn parse_spooler_state(raw: &str) -> Result<JsValue, JsError> {
    match mcrs::parse_spooler_state(raw) {
        Some(state) => to_js(&state),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = parseSpoolerAcl)]
pub fn parse_spooler_acl(raw: &str) -> Result<JsValue, JsError> {
    match mcrs::parse_spooler_acl(raw) {
        Some(list) => to_js(&list),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = parseCatchupStatus)]
pub fn parse_catchup_status(raw: &str) -> Result<JsValue, JsError> {
    match mcrs::parse_catchup_status(raw) {
        Some(st) => to_js(&st),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = mcspPktHash5Hex)]
pub fn mcsp_pkt_hash5_hex(ptype: u8, raw: &[u8]) -> String {
    mcsp::mcsp_pkt_hash5_hex(ptype, raw)
}

#[wasm_bindgen(js_name = mcspGroupMsgHashes5Hex)]
pub fn mcsp_group_msg_hashes5_hex(
    secret: &[u8],
    timestamp: u32,
    sender_name: Option<String>,
    text: &str,
) -> Result<JsValue, JsError> {
    to_js(&mcsp::mcsp_group_msg_hashes5_hex(
        secret,
        timestamp,
        sender_name.as_deref(),
        text,
    ))
}

#[wasm_bindgen(js_name = encodeMcspReqPage)]
pub fn encode_mcsp_req_page(input: JsValue) -> Result<Vec<u8>, JsError> {
    let req: mcsp::McspReqPageInput = from_js(input)?;
    mcsp::encode_mcsp_req_page(&req).map_err(err)
}

#[wasm_bindgen(js_name = encodeMcspPageAck)]
pub fn encode_mcsp_page_ack(
    req_tag: u32,
    flags: u8,
    reason: u8,
    sess_id: u16,
    page_seq: u16,
    acked_seq: u32,
) -> Vec<u8> {
    mcsp::encode_mcsp_page_ack(req_tag, flags, reason, sess_id, page_seq, acked_seq)
}

#[wasm_bindgen(js_name = decodeMcspRespPage)]
pub fn decode_mcsp_resp_page(
    plain: &[u8],
    req_after_seq: u32,
    is_reverse: bool,
) -> Result<JsValue, JsError> {
    match mcsp::decode_mcsp_resp_page(plain, req_after_seq, is_reverse) {
        Some(resp) => to_js(&resp),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = encodeMcepMcspSendReq)]
pub fn encode_mcep_mcsp_send_req(
    peer_pub32: &[u8],
    use_anon: bool,
    force_flood: bool,
    mcsp_plain: &[u8],
) -> Result<Vec<u8>, JsError> {
    mcsp::encode_mcep_mcsp_send_req(peer_pub32, use_anon, force_flood, mcsp_plain).map_err(err)
}

#[wasm_bindgen(js_name = decodeMcepMcspSendReply)]
pub fn decode_mcep_mcsp_send_reply(reply: &[u8]) -> Result<JsValue, JsError> {
    match mcsp::decode_mcep_mcsp_send_reply(reply) {
        Some(r) => to_js(&r),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = encodeMcepMcspDecryptDmChunks)]
pub fn encode_mcep_mcsp_decrypt_dm_chunks(raw_dm: &[u8]) -> Result<JsValue, JsError> {
    let chunks = mcsp::encode_mcep_mcsp_decrypt_dm_chunks(raw_dm).map_err(err)?;
    to_js(&chunks)
}

#[wasm_bindgen(js_name = decodeMcepMcspDecryptDmReply)]
pub fn decode_mcep_mcsp_decrypt_dm_reply(reply: &[u8]) -> Result<JsValue, JsError> {
    match mcsp::decode_mcep_mcsp_decrypt_dm_reply(reply) {
        Some(r) => to_js(&r),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = encodeMcepMcspLiveHashesReq)]
pub fn encode_mcep_mcsp_live_hashes_req(since_seq: u32) -> Vec<u8> {
    mcsp::encode_mcep_mcsp_live_hashes_req(since_seq)
}

#[wasm_bindgen(js_name = decodeMcepMcspLiveHashesReply)]
pub fn decode_mcep_mcsp_live_hashes_reply(reply: &[u8]) -> Result<JsValue, JsError> {
    match mcsp::decode_mcep_mcsp_live_hashes_reply(reply) {
        Some(r) => to_js(&r),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = decodeMcepMcspPush)]
pub fn decode_mcep_mcsp_push(payload: &[u8]) -> Result<JsValue, JsError> {
    match mcsp::decode_mcep_mcsp_push(payload) {
        Some(p) => to_js(&p),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = encodeSendPeerDataBody)]
pub fn encode_send_peer_data_body(
    recipient_prefix: &[u8],
    app_id: u16,
    payload: &[u8],
    attempt: u8,
    timestamp: u32,
) -> Result<Vec<u8>, JsError> {
    mcrs::encode_send_peer_data_body(recipient_prefix, app_id, payload, attempt, timestamp)
        .map_err(err)
}

#[wasm_bindgen(js_name = readPeerDataSent)]
pub fn read_peer_data_sent(data: &[u8]) -> Result<JsValue, JsError> {
    match mcrs::read_peer_data_sent(data) {
        Some(sent) => to_js(&sent),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = readPeerDataFrame)]
pub fn read_peer_data_frame(data: &[u8]) -> Result<JsValue, JsError> {
    match mcrs::read_peer_data_frame(data) {
        Some(frame) => to_js(&frame),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = readNodeStats)]
pub fn read_node_stats(data: &[u8], is_room: bool) -> Result<JsValue, JsError> {
    match frames::read_node_stats(data, is_room) {
        Some(stats) => to_js(&stats),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = readNeighbours)]
pub fn read_neighbours(data: &[u8], prefix_length: usize) -> Result<JsValue, JsError> {
    let page = frames::read_neighbours(data, prefix_length).map_err(err)?;
    to_js(&page)
}

#[wasm_bindgen(js_name = readOwnerInfo)]
pub fn read_owner_info(data: &[u8]) -> Result<JsValue, JsError> {
    to_js(&frames::read_owner_info(data))
}

#[wasm_bindgen(js_name = readAccessList)]
pub fn read_access_list(data: &[u8]) -> Result<JsValue, JsError> {
    to_js(&frames::read_access_list(data))
}

#[wasm_bindgen(js_name = readAvgMinMax)]
pub fn read_avg_min_max(data: &[u8]) -> Result<JsValue, JsError> {
    let summary = frames::read_avg_min_max(data).map_err(err)?;
    to_js(&summary)
}

#[wasm_bindgen(js_name = readingValue)]
pub fn reading_value(reading: JsValue) -> Result<Option<f64>, JsError> {
    let r: lpp::LppReading = from_js(reading)?;
    Ok(push::reading_value(&r))
}

#[wasm_bindgen(js_name = encodeThresholds)]
pub fn encode_thresholds(thresholds: JsValue) -> Result<Vec<u8>, JsError> {
    let t: Vec<push::PushThreshold> = from_js(thresholds)?;
    push::encode_thresholds(&t).map_err(err)
}

#[wasm_bindgen(js_name = subscribeRequest)]
pub fn subscribe_request(
    tag: u32,
    timeout_secs: f64,
    thresholds: JsValue,
) -> Result<Vec<u8>, JsError> {
    let t: Vec<push::PushThreshold> = if thresholds.is_null() || thresholds.is_undefined() {
        Vec::new()
    } else {
        from_js(thresholds)?
    };
    push::subscribe_request(tag, timeout_secs, &t).map_err(err)
}

#[wasm_bindgen(js_name = unsubscribeRequest)]
pub fn unsubscribe_request() -> Vec<u8> {
    push::unsubscribe_request()
}

#[wasm_bindgen(js_name = readSubscribeAnswer)]
pub fn read_subscribe_answer(data: &[u8]) -> Result<JsValue, JsError> {
    to_js(&push::read_subscribe_answer(data))
}

#[wasm_bindgen(js_name = readPushed)]
pub fn read_pushed(data: &[u8]) -> Result<JsValue, JsError> {
    let pushed = push::read_pushed(data).map_err(err)?;
    to_js(&pushed)
}
