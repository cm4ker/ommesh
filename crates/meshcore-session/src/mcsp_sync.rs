//! MCSP v2.3 Direct-to-App Archive Sync State Machine for `MeshSession` (Android / Rust).
//!
//! Sans-IO event-driven engine running over Companion MCEP `0x0B`:
//! - Drains Companion `LIVE_HASHES` (`OP 0x03`) on connect & before every sync.
//! - Builds full App-DB dedup set (`known_hashes` + retroactive deterministic `GRP_TXT` hashes).
//! - Scans newest-first via `REVERSE | INDEX_ONLY | MAX_AGE` (v2.3) with automatic fallback to
//!   forward `INDEX_ONLY` (v2.2) and forward `OK_DATA` (v2.1) on `BAD_REQ`.
//! - Fetches only missing `seq_id`s in ascending `FETCH_LIST` batches (up to 16/req) with
//!   `FRAG_DATA` / `RESUME_FRAG` reassembly.
//! - Decrypts `GRP_TXT` locally and `TXT_MSG` via read-only Companion `OP 0x02 DECRYPT_DM`
//!   (auto 2-chunk for >171 B payloads), ingesting directly into `MeshSession` with chronological
//!   `received_at` placement (bypassing Companion `msgq` and Flash).

use super::*;
use meshcore_protocol::bytes::from_hex;
use meshcore_protocol::group::{channel_hash, decrypt_group_text_payload};
use meshcore_protocol::mcrs::{has_feature, FEAT_SPOOLER_CLIENT, SUB_MCSP};
use meshcore_protocol::mcsp::{
    decode_mcep_mcsp_decrypt_dm_reply, decode_mcep_mcsp_live_hashes_reply, decode_mcep_mcsp_push,
    decode_mcep_mcsp_send_reply, decode_mcsp_resp_page, encode_mcep_mcsp_decrypt_dm_chunks,
    encode_mcep_mcsp_live_hashes_req, encode_mcep_mcsp_send_req, encode_mcsp_page_ack,
    encode_mcsp_req_page, mcsp_group_msg_hashes5_hex, mcsp_pkt_hash5_hex, McepMcspDecryptDmReply,
    McspDataItem, McspReqPageInput, McspRespPage, MCSP_ACK_FLAG_DONE, MCSP_ACK_FLAG_PAUSED,
    MCSP_FETCH_MAX_SEQS, MCSP_FLAG_FETCH_LIST, MCSP_FLAG_INDEX_ONLY, MCSP_FLAG_MAX_AGE,
    MCSP_FLAG_RESUME_FRAG, MCSP_FLAG_REVERSE, MCSP_FLAG_ZONE_DM, MCSP_FLAG_ZONE_GRP,
    MCSP_INGEST_NO_KEY, MCSP_MAX_CHANNELS, MCSP_STATUS_BAD_REQ, MCSP_STATUS_BUSY,
    MCSP_STATUS_EMPTY, MCSP_STATUS_FORBIDDEN, MCSP_STATUS_FRAG_DATA, MCSP_STATUS_INDEX_DATA,
    MCSP_STATUS_OK_DATA, MCSP_STATUS_STALE_EPOCH, PT_GRP_TXT, PT_TXT_MSG,
};

const MCSP_KNOWN_HASH_CAP: usize = 4000;
const MCSP_DEFAULT_COLD_WINDOW_S: u32 = 2 * 3600;
const MCSP_OLDER_STEP_S: u32 = 6 * 3600;
const MCSP_RETRO_MAX_AGE_S: u32 = 31 * 86400;
const MCSP_OLDER_FALLBACK_MAX_PAGES: u32 = 6;
const MCSP_MIN_TIMEOUT_MS: u64 = 4000;
const MCSP_RETRY_DELAY_MS: u64 = 500;

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspSpoolerCursor {
    pub epoch_id: u32,
    #[serde(default)]
    pub covered: Vec<(u32, u32)>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub oldest_ts: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub newest_ts: Option<u32>,
    #[serde(default)]
    pub has_older: bool,
    #[serde(default)]
    pub last_sync_at: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspPersistedState {
    #[serde(default)]
    pub live_hash_seq: u32,
    #[serde(default)]
    pub known_hashes: Vec<String>,
    #[serde(default)]
    pub spoolers: BTreeMap<String, McspSpoolerCursor>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct McspSyncStatus {
    pub active: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_key: Option<String>,
    pub peer_name: String,
    pub phase: String,
    pub pages: u32,
    pub scanned_items: u32,
    pub missing_total: u32,
    pub fetched_items: u32,
    pub ingested_count: u32,
    pub skipped_known: u32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub oldest_ts: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub newest_ts: Option<u32>,
    pub history_gap: bool,
    pub has_older: bool,
    pub proto: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub finished_at: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum McspProto {
    V23,
    V22,
    V21,
}

impl McspProto {
    fn as_str(self) -> &'static str {
        match self {
            McspProto::V23 => "v2.3",
            McspProto::V22 => "v2.2",
            McspProto::V21 => "v2.1",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum McspMode {
    Auto,
    Window,
    Older,
}

#[derive(Clone, Debug)]
struct ChannelLookup {
    index: u8,
    secret: Vec<u8>,
}

#[derive(Clone, Debug)]
struct InFlightMcspReq {
    req_tag: u32,
    plain: Vec<u8>,
    req_after_seq: u32,
    is_reverse: bool,
    attempt: u8,
    timer_id: Option<u64>,
}

#[derive(Clone, Debug)]
struct FragAssembly {
    seq_id: u32,
    ptype: u8,
    total_len: usize,
    buf: Vec<u8>,
    for_fetch: bool,
}

#[derive(Clone, Debug)]
struct PendingDmWork {
    hash5: String,
    chunks: Vec<Vec<u8>>,
    next_chunk: usize,
}

#[derive(Clone, Debug)]
pub(super) struct ActiveMcspSync {
    gen: u32,
    peer_key: String,
    peer_pub32: [u8; 32],
    mode: McspMode,
    requested_max_age_s: u32,
    proto: McspProto,
    sess_id: u16,
    page_seq: u16,
    tag_counter: u16,
    first_exchange: bool,
    ch_hashes: Vec<u8>,
    by_hash: HashMap<u8, Vec<ChannelLookup>>,
    base_zone_flags: u8,
    known_set: HashSet<String>,
    cursor: McspSpoolerCursor,
    epoch_id: u32,
    high_seq: u32,
    low_seq: u32,
    stop_at_seq: u32,
    cursor_seq: u32,
    max_age_s: u32,
    older_pages_limit: u32,
    scan_pages: u32,
    scan_top_seq: u32,
    scan_bot_seq: u32,
    reached_stop: bool,
    scan_completed: bool,
    in_fetch_phase: bool,
    missing_seqs: Vec<u32>,
    missing_set: HashSet<u32>,
    fetch_remaining: Vec<u32>,
    current_fetch_batch: Vec<u32>,
    busy_retries: u8,
    stale_retries: u8,
    live_hash_iters: u8,
    in_flight: Option<InFlightMcspReq>,
    frag: Option<FragAssembly>,
    dm_queue: VecDeque<PendingDmWork>,
    dm_in_flight: Option<PendingDmWork>,
    retry_timer_id: Option<u64>,
}

pub(super) fn merge_intervals(raw: &[(u32, u32)]) -> Vec<(u32, u32)> {
    let mut clean: Vec<(u32, u32)> = raw
        .iter()
        .copied()
        .filter(|&(lo, hi)| lo >= 1 && hi >= lo)
        .collect();
    if clean.len() <= 1 {
        return clean;
    }
    clean.sort_unstable();
    let mut out: Vec<(u32, u32)> = Vec::with_capacity(clean.len());
    out.push(clean[0]);
    for &(lo, hi) in &clean[1..] {
        let last = out.last_mut().unwrap();
        if lo <= last.1.saturating_add(1) {
            if hi > last.1 {
                last.1 = hi;
            }
        } else {
            out.push((lo, hi));
        }
    }
    out
}

fn is_seq_covered(intervals: &[(u32, u32)], seq: u32) -> bool {
    for &(lo, hi) in intervals {
        if seq >= lo && seq <= hi {
            return true;
        }
        if seq < lo {
            return false;
        }
    }
    false
}

fn highest_covered(intervals: &[(u32, u32)]) -> u32 {
    intervals.last().map(|&(_, hi)| hi).unwrap_or(0)
}

fn lowest_covered(intervals: &[(u32, u32)]) -> u32 {
    intervals.first().map(|&(lo, _)| lo).unwrap_or(0)
}

fn trim_known_hashes(hashes: &mut Vec<String>) {
    let mut seen = HashSet::new();
    let mut rev = Vec::with_capacity(hashes.len().min(MCSP_KNOWN_HASH_CAP));
    for h in hashes.iter().rev() {
        if h.len() != 10 {
            continue;
        }
        let lower = h.to_ascii_lowercase();
        if seen.insert(lower.clone()) {
            rev.push(lower);
            if rev.len() >= MCSP_KNOWN_HASH_CAP {
                break;
            }
        }
    }
    rev.reverse();
    *hashes = rev;
}

impl ActiveMcspSync {
    fn next_req_tag(&mut self) -> u32 {
        self.tag_counter = self.tag_counter.wrapping_add(1);
        if self.tag_counter == 0 {
            self.tag_counter = 1;
        }
        ((self.sess_id as u32) << 16) | (self.tag_counter as u32)
    }

    fn configure_scan(&mut self, proto: McspProto, now_ms: i64) {
        self.proto = proto;
        let now_sec = (now_ms / 1000).max(0) as u32;
        if proto == McspProto::V23 {
            match self.mode {
                McspMode::Older if self.low_seq > 1 => {
                    self.cursor_seq = self.low_seq;
                    self.stop_at_seq = 0;
                    let step = if self.requested_max_age_s > 0 {
                        self.requested_max_age_s
                    } else {
                        MCSP_OLDER_STEP_S
                    };
                    if let Some(ots) = self.cursor.oldest_ts.filter(|&t| t > 0 && now_sec > t) {
                        self.max_age_s = (now_sec - ots).saturating_add(step);
                        self.older_pages_limit = 0;
                    } else {
                        self.max_age_s = 0;
                        self.older_pages_limit = MCSP_OLDER_FALLBACK_MAX_PAGES;
                    }
                }
                McspMode::Window => {
                    self.cursor_seq = 0;
                    self.stop_at_seq = 0;
                    self.max_age_s = if self.requested_max_age_s > 0 {
                        self.requested_max_age_s
                    } else {
                        MCSP_DEFAULT_COLD_WINDOW_S
                    };
                    self.older_pages_limit = 0;
                }
                _ if self.high_seq > 0 => {
                    self.cursor_seq = 0;
                    self.stop_at_seq = self.high_seq;
                    let stale_ms = if self.cursor.last_sync_at > 0 {
                        now_ms.saturating_sub(self.cursor.last_sync_at)
                    } else {
                        0
                    };
                    self.max_age_s = if stale_ms >= 86_400_000 { 86_400 } else { 0 };
                    self.older_pages_limit = 0;
                }
                _ => {
                    self.cursor_seq = 0;
                    self.stop_at_seq = 0;
                    self.max_age_s = if self.requested_max_age_s > 0 {
                        self.requested_max_age_s
                    } else {
                        MCSP_DEFAULT_COLD_WINDOW_S
                    };
                    self.older_pages_limit = 0;
                }
            }
        } else {
            self.cursor_seq = self.high_seq;
            self.stop_at_seq = 0;
            self.max_age_s = 0;
            self.older_pages_limit = 0;
        }
    }
}

impl MeshSession {
    pub(super) fn mcsp_direct_supported(&self) -> bool {
        has_feature(self.mcrs.as_ref(), FEAT_SPOOLER_CLIENT, 2)
    }

    pub(super) fn mcsp_on_disconnect(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if let Some(active) = self.active_mcsp.take() {
            if let Some(tid) = active.in_flight.as_ref().and_then(|f| f.timer_id) {
                self.cancel_timer_id(tid, out);
            }
            if let Some(tid) = active.retry_timer_id {
                self.cancel_timer_id(tid, out);
            }
            trim_known_hashes(&mut self.mcsp_state.known_hashes);
            self.mcsp_sync.active = false;
            self.mcsp_sync.phase = "error".into();
            self.mcsp_sync.error = Some("disconnected".into());
            self.mcsp_sync.finished_at = Some(now_ms);
            out.push(SessionEffect::PersistRequired);
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
    }

    pub(super) fn enqueue_mcsp_live_hashes(
        &mut self,
        for_sync: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if !self.mcsp_direct_supported() {
            return;
        }
        let body = encode_mcep_mcsp_live_hashes_req(self.mcsp_state.live_hash_seq);
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let (req_id, eff) = client.enqueue_mcrs(SUB_MCSP, Some(&body));
        self.pending
            .insert(req_id, PendingOp::McspLiveHashes { for_sync });
        self.translate_client_effects(eff, now_ms, out);
    }

    /// Starts an MCSP v2.3 direct archive sync against `peer_key_hex` over Companion MCEP `0x0B`.
    /// `mode`: `"auto"`, `"window"`, or `"older"`.
    pub fn start_mcsp_sync(
        &mut self,
        peer_key_hex: &str,
        mode: &str,
        max_age_s: u32,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if self.status != SessionStatus::Ready || self.client.is_none() {
            return out;
        }
        if !self.mcsp_direct_supported() {
            self.mcsp_sync = McspSyncStatus {
                active: false,
                phase: "error".into(),
                error: Some("Companion does not support direct MCSP v2.3".into()),
                ..Default::default()
            };
            out.push(SessionEffect::MetaChanged);
            return out;
        }

        let peer_key = peer_key_hex.trim().to_ascii_lowercase();
        let Ok(raw_pub) = from_hex(&peer_key) else {
            return out;
        };
        if raw_pub.len() != 32 {
            return out;
        }
        let mut peer_pub32 = [0u8; 32];
        peer_pub32.copy_from_slice(&raw_pub);

        // Cancel any previous active sync cleanly.
        if let Some(prev) = self.active_mcsp.take() {
            if let Some(tid) = prev.in_flight.as_ref().and_then(|f| f.timer_id) {
                self.cancel_timer_id(tid, &mut out);
            }
            if let Some(tid) = prev.retry_timer_id {
                self.cancel_timer_id(tid, &mut out);
            }
        }

        let peer_name = self
            .contacts
            .get(&peer_key)
            .map(|c| {
                if !c.name.is_empty() {
                    c.name.clone()
                } else {
                    c.public_key.chars().take(12).collect()
                }
            })
            .unwrap_or_else(|| peer_key.chars().take(12).collect());

        let parsed_mode = match mode {
            "window" => McspMode::Window,
            "older" => McspMode::Older,
            _ => McspMode::Auto,
        };

        // Build subscribed channel lookup table.
        let mut ch_hashes = Vec::new();
        let mut ch_seen = HashSet::new();
        let mut by_hash: HashMap<u8, Vec<ChannelLookup>> = HashMap::new();
        let mut by_index: HashMap<u8, Vec<u8>> = HashMap::new();
        for ch in self.channels.values() {
            if ch.secret.is_empty()
                || (ch.name.is_empty() && ch.secret.bytes().all(|b| b == b'0'))
            {
                continue;
            }
            if let Ok(secret) = from_hex(&ch.secret) {
                if secret.len() != 16 {
                    continue;
                }
                let h = channel_hash(&secret);
                by_index.insert(ch.index, secret.clone());
                by_hash.entry(h).or_default().push(ChannelLookup {
                    index: ch.index,
                    secret,
                });
                if ch_seen.insert(h) && ch_hashes.len() < MCSP_MAX_CHANNELS {
                    ch_hashes.push(h);
                }
            }
        }

        let base_zone_flags =
            MCSP_FLAG_ZONE_DM | if !ch_hashes.is_empty() { MCSP_FLAG_ZONE_GRP } else { 0 };

        // Build known_set from persisted known_hashes + retroactive App-DB GRP_TXT hashes.
        let mut known_set: HashSet<String> = self
            .mcsp_state
            .known_hashes
            .iter()
            .map(|s| s.to_ascii_lowercase())
            .collect();
        let now_sec = (now_ms / 1000).max(0) as u32;
        let cutoff_sec = now_sec.saturating_sub(MCSP_RETRO_MAX_AGE_S);
        let self_name = self.self_info.as_ref().map(|s| s.name.as_str());
        let mut retro_cnt = 0usize;
        for (conv, list) in &self.messages {
            let Some(idx_str) = conv.strip_prefix("ch:") else {
                continue;
            };
            let Ok(ch_idx) = idx_str.parse::<u8>() else {
                continue;
            };
            let Some(secret) = by_index.get(&ch_idx) else {
                continue;
            };
            for m in list.iter().rev() {
                if retro_cnt >= 4000 {
                    break;
                }
                if m.timestamp == 0 || m.timestamp < cutoff_sec {
                    continue;
                }
                let sender = if m.direction == MessageDirection::Out {
                    self_name
                } else {
                    m.sender_name.as_deref()
                };
                for h in mcsp_group_msg_hashes5_hex(secret, m.timestamp, sender, &m.text) {
                    known_set.insert(h);
                }
                retro_cnt += 1;
            }
        }

        let mut cursor = self
            .mcsp_state
            .spoolers
            .get(&peer_key)
            .cloned()
            .unwrap_or_default();
        cursor.covered = merge_intervals(&cursor.covered);
        let high_seq = highest_covered(&cursor.covered);
        let low_seq = lowest_covered(&cursor.covered);
        let epoch_id = cursor.epoch_id;

        self.mcsp_gen = self.mcsp_gen.wrapping_add(1);
        let gen = self.mcsp_gen;
        let sess_id = (((now_ms as u32) ^ (gen.wrapping_mul(2654435761))) & 0xFFFF) as u16;
        let sess_id = if sess_id == 0 { 1 } else { sess_id };

        let mut active = ActiveMcspSync {
            gen,
            peer_key: peer_key.clone(),
            peer_pub32,
            mode: parsed_mode,
            requested_max_age_s: max_age_s,
            proto: McspProto::V23,
            sess_id,
            page_seq: 0,
            tag_counter: 0,
            first_exchange: true,
            ch_hashes,
            by_hash,
            base_zone_flags,
            known_set,
            cursor,
            epoch_id,
            high_seq,
            low_seq,
            stop_at_seq: 0,
            cursor_seq: 0,
            max_age_s: 0,
            older_pages_limit: 0,
            scan_pages: 0,
            scan_top_seq: 0,
            scan_bot_seq: 0,
            reached_stop: false,
            scan_completed: false,
            in_fetch_phase: false,
            missing_seqs: Vec::new(),
            missing_set: HashSet::new(),
            fetch_remaining: Vec::new(),
            current_fetch_batch: Vec::new(),
            busy_retries: 0,
            stale_retries: 0,
            live_hash_iters: 0,
            in_flight: None,
            frag: None,
            dm_queue: VecDeque::new(),
            dm_in_flight: None,
            retry_timer_id: None,
        };
        active.configure_scan(McspProto::V23, now_ms);

        self.mcsp_sync = McspSyncStatus {
            active: true,
            peer_key: Some(peer_key),
            peer_name,
            phase: "liveHashes".into(),
            proto: active.proto.as_str().into(),
            ..Default::default()
        };
        self.active_mcsp = Some(active);

        // Step 1: drain Companion LIVE_HASHES before first LoRa scan request.
        self.enqueue_mcsp_live_hashes(true, now_ms, &mut out);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn stop_mcsp_sync(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(mut active) = self.active_mcsp.take() else {
            return out;
        };
        if let Some(tid) = active.in_flight.as_ref().and_then(|f| f.timer_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        if let Some(tid) = active.retry_timer_id {
            self.cancel_timer_id(tid, &mut out);
        }
        // Best-effort PAUSED ACK so repeater frees session slot promptly.
        let ack_plain = encode_mcsp_page_ack(
            active.next_req_tag(),
            MCSP_ACK_FLAG_PAUSED,
            2,
            active.sess_id,
            active.page_seq,
            0,
        );
        if let Ok(body) = encode_mcep_mcsp_send_req(&active.peer_pub32, false, false, &ack_plain) {
            if let Some(client) = self.client.as_mut() {
                let (req_id, eff) = client.enqueue_mcrs(SUB_MCSP, Some(&body));
                self.pending.insert(
                    req_id,
                    PendingOp::McspSendReq {
                        seq_gen: active.gen,
                        is_ack: true,
                    },
                );
                self.translate_client_effects(eff, now_ms, &mut out);
            }
        }
        trim_known_hashes(&mut self.mcsp_state.known_hashes);
        let ingested = self.mcsp_sync.ingested_count;
        if ingested > 0 {
            self.mcsp_sync.active = false;
            self.mcsp_sync.phase = "aborted".into();
            self.mcsp_sync.finished_at = Some(now_ms);
        } else {
            self.mcsp_sync = McspSyncStatus::default();
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn dismiss_mcsp_sync(&mut self) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if !self.mcsp_sync.active {
            self.mcsp_sync = McspSyncStatus::default();
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    pub fn reset_mcsp_cursor(&mut self, peer_key_hex: Option<&str>) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        match peer_key_hex {
            Some(k) => {
                self.mcsp_state.spoolers.remove(&k.trim().to_ascii_lowercase());
            }
            None => {
                self.mcsp_state.spoolers.clear();
            }
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub(super) fn on_mcsp_live_hashes_reply(
        &mut self,
        for_sync: bool,
        payload: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        let mut persist = false;
        if let Some(reply) = decode_mcep_mcsp_live_hashes_reply(payload) {
            let mut known: HashSet<String> = self
                .mcsp_state
                .known_hashes
                .iter()
                .map(|s| s.to_ascii_lowercase())
                .collect();
            for h in &reply.hashes5 {
                let lower = h.to_ascii_lowercase();
                if known.insert(lower.clone()) {
                    self.mcsp_state.known_hashes.push(lower.clone());
                    persist = true;
                }
                if let Some(active) = self.active_mcsp.as_mut() {
                    active.known_set.insert(lower);
                }
            }
            let next_seq = if reply.hashes5.is_empty() {
                reply.head_seq
            } else {
                let n = reply.first_seq.saturating_add(reply.hashes5.len() as u32);
                n.min(reply.head_seq)
            };
            let next_seq = if reply.has_more { next_seq } else { reply.head_seq };
            if next_seq != self.mcsp_state.live_hash_seq || reply.truncated {
                self.mcsp_state.live_hash_seq = next_seq;
                persist = true;
            }
            trim_known_hashes(&mut self.mcsp_state.known_hashes);

            if reply.has_more && !reply.hashes5.is_empty() {
                let allow_more = self
                    .active_mcsp
                    .as_mut()
                    .map(|a| {
                        a.live_hash_iters += 1;
                        a.live_hash_iters < 16
                    })
                    .unwrap_or(!for_sync);
                if allow_more {
                    self.enqueue_mcsp_live_hashes(for_sync, now_ms, out);
                    return (persist, persist);
                }
            }
        }
        if for_sync && self.active_mcsp.is_some() {
            self.mcsp_sync.phase = "scanning".into();
            self.mcsp_send_next_scan_page(now_ms, out);
            return (true, persist);
        }
        (persist, persist)
    }

    pub(super) fn on_mcsp_live_hashes_failed(
        &mut self,
        for_sync: bool,
        msg: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if for_sync && self.active_mcsp.is_some() {
            self.mcsp_fail(msg.to_string(), now_ms, out);
            return (true, false);
        }
        (false, false)
    }

    pub(super) fn on_mcsp_send_req_reply(
        &mut self,
        seq_gen: u32,
        is_ack: bool,
        payload: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if is_ack {
            return (false, false);
        }
        let Some(active) = self.active_mcsp.as_mut() else {
            return (false, false);
        };
        if active.gen != seq_gen {
            return (false, false);
        }
        let Some(reply) = decode_mcep_mcsp_send_reply(payload) else {
            self.mcsp_fail("Companion rejected MCSP send request".into(), now_ms, out);
            return (true, false);
        };
        let Some(req_tag) = active.in_flight.as_ref().map(|f| f.req_tag) else {
            return (false, false);
        };
        let wait_ms = (u64::from(reply.est_timeout_ms) + 1500).max(MCSP_MIN_TIMEOUT_MS);
        let tid = self.alloc_timer(
            TimerTarget::McspRespTimeout { seq_gen, req_tag },
            wait_ms,
            out,
        );
        if let Some(f) = self
            .active_mcsp
            .as_mut()
            .and_then(|a| a.in_flight.as_mut())
        {
            if f.req_tag == req_tag {
                f.timer_id = Some(tid);
            }
        }
        (false, false)
    }

    pub(super) fn on_mcsp_send_req_failed(
        &mut self,
        seq_gen: u32,
        is_ack: bool,
        msg: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if is_ack {
            return (false, false);
        }
        if self.active_mcsp.as_ref().is_none_or(|a| a.gen != seq_gen) {
            return (false, false);
        }
        self.mcsp_handle_req_error(msg, now_ms, out);
        (true, false)
    }

    pub(super) fn on_mcsp_resp_timeout(
        &mut self,
        seq_gen: u32,
        req_tag: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let matches = self
            .active_mcsp
            .as_ref()
            .is_some_and(|a| a.gen == seq_gen && a.in_flight.as_ref().is_some_and(|f| f.req_tag == req_tag));
        if !matches {
            return;
        }
        if let Some(f) = self
            .active_mcsp
            .as_mut()
            .and_then(|a| a.in_flight.as_mut())
        {
            f.timer_id = None;
        }
        self.mcsp_handle_req_error("Spooler reply timeout", now_ms, out);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
    }

    pub(super) fn on_mcsp_retry_backoff(
        &mut self,
        seq_gen: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.active_mcsp.as_ref().is_none_or(|a| a.gen != seq_gen) {
            return;
        }
        if let Some(a) = self.active_mcsp.as_mut() {
            a.retry_timer_id = None;
        }
        let has_in_flight = self
            .active_mcsp
            .as_ref()
            .is_some_and(|a| a.in_flight.is_some());
        if has_in_flight {
            self.mcsp_transmit_in_flight(now_ms, out);
        } else if self.active_mcsp.as_ref().is_some_and(|a| a.in_fetch_phase) {
            self.mcsp_send_next_fetch_batch(now_ms, out);
        } else {
            self.mcsp_send_next_scan_page(now_ms, out);
        }
    }

    fn mcsp_handle_req_error(&mut self, msg: &str, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let (old_tid, retry_gen) = {
            let Some(active) = self.active_mcsp.as_mut() else {
                return;
            };
            let Some(in_flight) = active.in_flight.as_mut() else {
                return;
            };
            let old_tid = in_flight.timer_id.take();
            let retry_gen = if in_flight.attempt < 2 {
                in_flight.attempt += 1;
                Some(active.gen)
            } else {
                None
            };
            (old_tid, retry_gen)
        };
        if let Some(tid) = old_tid {
            self.cancel_timer_id(tid, out);
        }
        if let Some(seq_gen) = retry_gen {
            let tid = self.alloc_timer(
                TimerTarget::McspRetryBackoff { seq_gen },
                MCSP_RETRY_DELAY_MS,
                out,
            );
            if let Some(a) = self.active_mcsp.as_mut() {
                a.retry_timer_id = Some(tid);
            }
        } else {
            self.mcsp_fail(msg.to_string(), now_ms, out);
        }
    }

    pub(super) fn on_mcsp_push(
        &mut self,
        payload: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        let Some(push) = decode_mcep_mcsp_push(payload) else {
            return (false, false);
        };
        let Some(active) = self.active_mcsp.as_ref() else {
            return (false, false);
        };
        if push.peer_pub0 != active.peer_pub32[0] || push.plain.len() < 22 {
            return (false, false);
        }
        let resp_tag = u32::from_le_bytes([
            push.plain[0],
            push.plain[1],
            push.plain[2],
            push.plain[3],
        ]);
        let Some(in_flight) = active.in_flight.as_ref() else {
            return (false, false);
        };
        if resp_tag != in_flight.req_tag {
            return (false, false);
        }
        let Some(resp) = decode_mcsp_resp_page(
            &push.plain,
            in_flight.req_after_seq,
            in_flight.is_reverse,
        ) else {
            return (false, false);
        };

        // Cancel response timeout and clear in-flight request.
        if let Some(tid) = self
            .active_mcsp
            .as_mut()
            .and_then(|a| a.in_flight.take())
            .and_then(|f| f.timer_id)
        {
            self.cancel_timer_id(tid, out);
        }
        if let Some(a) = self.active_mcsp.as_mut() {
            a.first_exchange = false;
        }
        if resp.history_gap {
            self.mcsp_sync.history_gap = true;
        }
        self.mcsp_handle_resp(resp, now_ms, out);
        (true, true)
    }

    fn mcsp_transmit_in_flight(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_mcsp.as_ref() else {
            return;
        };
        let Some(f) = active.in_flight.as_ref() else {
            return;
        };
        let use_anon = active.first_exchange || f.attempt >= 2;
        let force_flood = f.attempt >= 2;
        let Ok(body) = encode_mcep_mcsp_send_req(&active.peer_pub32, use_anon, force_flood, &f.plain)
        else {
            self.mcsp_fail("Failed to encode MCSP send request".into(), now_ms, out);
            return;
        };
        let seq_gen = active.gen;
        let Some(client) = self.client.as_mut() else {
            self.mcsp_fail("Disconnected".into(), now_ms, out);
            return;
        };
        let (req_id, eff) = client.enqueue_mcrs(SUB_MCSP, Some(&body));
        self.pending
            .insert(req_id, PendingOp::McspSendReq { seq_gen, is_ack: false });
        self.translate_client_effects(eff, now_ms, out);
    }

    fn mcsp_send_next_scan_page(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_mcsp.as_mut() else {
            return;
        };
        active.page_seq = active.page_seq.wrapping_add(1);
        active.scan_pages += 1;
        self.mcsp_sync.pages += 1;
        self.mcsp_sync.phase = "scanning".into();
        self.mcsp_sync.proto = active.proto.as_str().into();

        let is_reverse = active.proto == McspProto::V23;
        let req_flags = match active.proto {
            McspProto::V23 => {
                active.base_zone_flags
                    | MCSP_FLAG_INDEX_ONLY
                    | MCSP_FLAG_REVERSE
                    | if active.max_age_s > 0 { MCSP_FLAG_MAX_AGE } else { 0 }
            }
            McspProto::V22 => active.base_zone_flags | MCSP_FLAG_INDEX_ONLY,
            McspProto::V21 => active.base_zone_flags,
        };
        let max_items = match active.proto {
            McspProto::V23 => 23,
            McspProto::V22 => 25,
            McspProto::V21 => 16,
        };
        let req_tag = active.next_req_tag();
        let req = McspReqPageInput {
            req_tag,
            flags: req_flags,
            max_items,
            sess_id: active.sess_id,
            page_seq: active.page_seq,
            epoch_id: active.epoch_id,
            after_seq: active.cursor_seq,
            sub_ver: 0,
            frag_want: 0,
            ch_hashes: active.ch_hashes.clone(),
            max_age_s: if is_reverse { active.max_age_s } else { 0 },
            fetch_seqs: Vec::new(),
        };
        let Ok(plain) = encode_mcsp_req_page(&req) else {
            self.mcsp_fail("Failed to encode MCSP scan page".into(), now_ms, out);
            return;
        };
        active.in_flight = Some(InFlightMcspReq {
            req_tag,
            plain,
            req_after_seq: active.cursor_seq,
            is_reverse,
            attempt: 0,
            timer_id: None,
        });
        self.mcsp_transmit_in_flight(now_ms, out);
    }

    fn mcsp_send_resume_frag(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_mcsp.as_mut() else {
            return;
        };
        let Some(frag) = active.frag.as_ref() else {
            return;
        };
        let seq_id = frag.seq_id;
        let received = frag.buf.len() as u16;
        active.page_seq = active.page_seq.wrapping_add(1);
        self.mcsp_sync.pages += 1;
        let req_tag = active.next_req_tag();
        let req = McspReqPageInput {
            req_tag,
            flags: active.base_zone_flags | MCSP_FLAG_RESUME_FRAG,
            max_items: 1,
            sess_id: active.sess_id,
            page_seq: active.page_seq,
            epoch_id: active.epoch_id,
            after_seq: seq_id,
            sub_ver: 0,
            frag_want: received,
            ch_hashes: active.ch_hashes.clone(),
            max_age_s: 0,
            fetch_seqs: Vec::new(),
        };
        let Ok(plain) = encode_mcsp_req_page(&req) else {
            self.mcsp_fail("Failed to encode RESUME_FRAG".into(), now_ms, out);
            return;
        };
        active.in_flight = Some(InFlightMcspReq {
            req_tag,
            plain,
            req_after_seq: seq_id,
            is_reverse: false,
            attempt: 0,
            timer_id: None,
        });
        self.mcsp_transmit_in_flight(now_ms, out);
    }

    fn mcsp_send_next_fetch_batch(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_mcsp.as_mut() else {
            return;
        };
        if active.fetch_remaining.is_empty() {
            self.mcsp_finish(now_ms, out);
            return;
        }
        let take = active.fetch_remaining.len().min(MCSP_FETCH_MAX_SEQS);
        let batch: Vec<u32> = active.fetch_remaining[..take].to_vec();
        let batch_after_seq = batch[0].saturating_sub(1);
        active.current_fetch_batch = batch.clone();
        active.page_seq = active.page_seq.wrapping_add(1);
        self.mcsp_sync.pages += 1;
        self.mcsp_sync.phase = "fetching".into();

        let req_tag = active.next_req_tag();
        let req = McspReqPageInput {
            req_tag,
            flags: active.base_zone_flags | MCSP_FLAG_FETCH_LIST,
            max_items: batch.len() as u8,
            sess_id: active.sess_id,
            page_seq: active.page_seq,
            epoch_id: active.epoch_id,
            after_seq: batch_after_seq,
            sub_ver: 0,
            frag_want: 0,
            ch_hashes: active.ch_hashes.clone(),
            max_age_s: 0,
            fetch_seqs: batch,
        };
        let Ok(plain) = encode_mcsp_req_page(&req) else {
            self.mcsp_fail("Failed to encode FETCH_LIST".into(), now_ms, out);
            return;
        };
        active.in_flight = Some(InFlightMcspReq {
            req_tag,
            plain,
            req_after_seq: batch_after_seq,
            is_reverse: false,
            attempt: 0,
            timer_id: None,
        });
        self.mcsp_transmit_in_flight(now_ms, out);
    }

    fn mcsp_handle_resp(&mut self, resp: McspRespPage, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_mcsp.as_mut() else {
            return;
        };

        // Handle active fragment reassembly first.
        if active.frag.is_some() {
            let mut finished_item: Option<(McspDataItem, bool, u32, u16)> = None;
            if resp.status == MCSP_STATUS_FRAG_DATA {
                if let Some(fr) = resp.frag {
                    if let Some(asm) = active.frag.as_mut() {
                        if fr.seq_id == asm.seq_id && fr.frag_off as usize == asm.buf.len() {
                            let need = asm.total_len.saturating_sub(asm.buf.len());
                            let copy = need.min(fr.frag_bytes.len());
                            if copy > 0 {
                                asm.buf.extend_from_slice(&fr.frag_bytes[..copy]);
                            }
                            if asm.buf.len() >= asm.total_len {
                                let asm = active.frag.take().unwrap();
                                finished_item = Some((
                                    McspDataItem {
                                        seq_id: asm.seq_id,
                                        ptype: asm.ptype,
                                        raw: asm.buf,
                                    },
                                    asm.for_fetch,
                                    resp.scan_end_seq,
                                    resp.snap_rem,
                                ));
                            } else {
                                self.mcsp_send_resume_frag(now_ms, out);
                                return;
                            }
                        }
                    }
                }
            }
            if let Some((item, for_fetch, scan_end, snap_rem)) = finished_item {
                if !for_fetch {
                    self.mcsp_sync.scanned_items += 1;
                    if let Some(a) = self.active_mcsp.as_mut() {
                        if item.seq_id > a.scan_top_seq {
                            a.scan_top_seq = item.seq_id;
                        }
                        if a.scan_bot_seq == 0 || item.seq_id < a.scan_bot_seq {
                            a.scan_bot_seq = item.seq_id;
                        }
                    }
                }
                self.mcsp_sync.fetched_items += 1;
                let seq_id = item.seq_id;
                self.mcsp_ingest_item(item, now_ms, out);
                if let Some(a) = self.active_mcsp.as_mut() {
                    if for_fetch {
                        let cut = if scan_end > 0 { scan_end } else { seq_id };
                        a.fetch_remaining.retain(|&s| s > cut);
                    } else if snap_rem == 0 || scan_end <= a.cursor_seq {
                        self.mcsp_sync.has_older = false;
                        a.scan_completed = true;
                        a.in_fetch_phase = true;
                    } else {
                        a.cursor_seq = scan_end;
                    }
                }
                self.mcsp_pump_after_ingest(now_ms, out);
                return;
            }
            // Corrupted/evicted fragment: skip single seq in fetch mode or fail in v2.1 scan.
            let was_fetch = active.frag.take().map(|f| f.for_fetch).unwrap_or(false);
            if was_fetch {
                if !active.fetch_remaining.is_empty() {
                    active.fetch_remaining.remove(0);
                }
                self.mcsp_send_next_fetch_batch(now_ms, out);
            } else {
                self.mcsp_fail("Failed to reassemble fragmented record".into(), now_ms, out);
            }
            return;
        }

        // Common error/control statuses
        if resp.status == MCSP_STATUS_FORBIDDEN {
            self.mcsp_fail("Spooler access denied (ACL)".into(), now_ms, out);
            return;
        }
        if resp.status == MCSP_STATUS_BUSY {
            let can_retry = active.busy_retries < 2;
            let seq_gen = active.gen;
            if can_retry {
                active.busy_retries += 1;
                let tid = self.alloc_timer(
                    TimerTarget::McspRetryBackoff { seq_gen },
                    MCSP_RETRY_DELAY_MS * 2,
                    out,
                );
                if let Some(a) = self.active_mcsp.as_mut() {
                    a.retry_timer_id = Some(tid);
                }
                return;
            }
            self.mcsp_fail("Spooler is busy".into(), now_ms, out);
            return;
        }

        // FETCH_LIST phase responses
        if active.in_fetch_phase {
            match resp.status {
                MCSP_STATUS_EMPTY => {
                    let last = active.current_fetch_batch.last().copied().unwrap_or(0);
                    active.fetch_remaining.retain(|&s| s > last);
                    self.mcsp_send_next_fetch_batch(now_ms, out);
                }
                MCSP_STATUS_OK_DATA => {
                    let batch_after = active
                        .current_fetch_batch
                        .first()
                        .copied()
                        .unwrap_or(1)
                        .saturating_sub(1);
                    let batch_last = active.current_fetch_batch.last().copied().unwrap_or(0);
                    let cut = if resp.scan_end_seq > batch_after {
                        resp.scan_end_seq
                    } else {
                        batch_last
                    };
                    active.fetch_remaining.retain(|&s| s > cut);
                    let items = resp.items;
                    for it in items {
                        self.mcsp_ingest_item(it, now_ms, out);
                        self.mcsp_sync.fetched_items += 1;
                    }
                    self.mcsp_pump_after_ingest(now_ms, out);
                }
                MCSP_STATUS_FRAG_DATA => {
                    let Some(fr) = resp.frag else {
                        if !active.fetch_remaining.is_empty() {
                            active.fetch_remaining.remove(0);
                        }
                        self.mcsp_send_next_fetch_batch(now_ms, out);
                        return;
                    };
                    if fr.total_len == 0 || fr.frag_off != 0 {
                        if !active.fetch_remaining.is_empty() {
                            active.fetch_remaining.remove(0);
                        }
                        self.mcsp_send_next_fetch_batch(now_ms, out);
                        return;
                    }
                    let mut buf = Vec::with_capacity(fr.total_len as usize);
                    let copy = (fr.total_len as usize).min(fr.frag_bytes.len());
                    buf.extend_from_slice(&fr.frag_bytes[..copy]);
                    if buf.len() >= fr.total_len as usize {
                        let seq_id = fr.seq_id;
                        active.fetch_remaining.retain(|&s| s > seq_id);
                        self.mcsp_ingest_item(
                            McspDataItem {
                                seq_id,
                                ptype: fr.ptype,
                                raw: buf,
                            },
                            now_ms,
                            out,
                        );
                        self.mcsp_sync.fetched_items += 1;
                        self.mcsp_pump_after_ingest(now_ms, out);
                    } else {
                        active.frag = Some(FragAssembly {
                            seq_id: fr.seq_id,
                            ptype: fr.ptype,
                            total_len: fr.total_len as usize,
                            buf,
                            for_fetch: true,
                        });
                        self.mcsp_send_resume_frag(now_ms, out);
                    }
                }
                MCSP_STATUS_STALE_EPOCH => {
                    active.scan_completed = false;
                    self.mcsp_finish(now_ms, out);
                }
                other => {
                    self.mcsp_fail(format!("Unexpected MCSP fetch status: {other}"), now_ms, out);
                }
            }
            return;
        }

        // SCAN phase responses
        if resp.status == MCSP_STATUS_BAD_REQ {
            let next_proto = match active.proto {
                McspProto::V23 => Some(McspProto::V22),
                McspProto::V22 => Some(McspProto::V21),
                McspProto::V21 => None,
            };
            if let Some(np) = next_proto {
                active.sess_id = active.sess_id.wrapping_add(1).max(1);
                active.page_seq = 0;
                active.scan_pages = 0;
                active.configure_scan(np, now_ms);
                self.mcsp_send_next_scan_page(now_ms, out);
            } else {
                self.mcsp_fail("Spooler rejected MCSP request (BAD_REQ)".into(), now_ms, out);
            }
            return;
        }

        if resp.status == MCSP_STATUS_STALE_EPOCH {
            if active.stale_retries >= 1 {
                self.mcsp_fail("Spooler epoch rotated repeatedly".into(), now_ms, out);
                return;
            }
            active.stale_retries += 1;
            active.cursor = McspSpoolerCursor {
                epoch_id: resp.epoch_id,
                ..Default::default()
            };
            active.epoch_id = resp.epoch_id;
            active.high_seq = 0;
            active.low_seq = 0;
            active.missing_seqs.clear();
            active.missing_set.clear();
            active.scan_top_seq = 0;
            active.scan_bot_seq = 0;
            active.sess_id = active.sess_id.wrapping_add(1).max(1);
            active.page_seq = 0;
            active.scan_pages = 0;
            let proto = active.proto;
            active.configure_scan(proto, now_ms);
            self.mcsp_send_next_scan_page(now_ms, out);
            return;
        }

        if resp.epoch_id > 0 {
            active.epoch_id = resp.epoch_id;
        }

        let is_reverse = active.proto == McspProto::V23;

        match resp.status {
            MCSP_STATUS_EMPTY => {
                if is_reverse && active.max_age_s > 0 && resp.scan_end_seq > 1 {
                    self.mcsp_sync.has_older = true;
                } else if is_reverse && active.mode == McspMode::Older && active.low_seq > 1 {
                    self.mcsp_sync.has_older = false;
                }
                if is_reverse && resp.scan_end_seq > 0 {
                    if active.scan_top_seq == 0 && active.cursor_seq > 1 {
                        active.scan_top_seq = active.cursor_seq - 1;
                    }
                    if active.scan_bot_seq == 0 || resp.scan_end_seq < active.scan_bot_seq {
                        active.scan_bot_seq = resp.scan_end_seq;
                    }
                }
                active.scan_completed = true;
                self.mcsp_begin_fetch_or_finish(now_ms, out);
            }
            MCSP_STATUS_INDEX_DATA => {
                if let Some(nt) = resp.newest_ts.filter(|&t| t > 0) {
                    self.mcsp_sync.newest_ts =
                        Some(self.mcsp_sync.newest_ts.map_or(nt, |cur| cur.max(nt)));
                }
                if let Some(ot) = resp.oldest_ts.filter(|&t| t > 0) {
                    self.mcsp_sync.oldest_ts =
                        Some(self.mcsp_sync.oldest_ts.map_or(ot, |cur| cur.min(ot)));
                }
                if is_reverse {
                    if let Some(a) = resp.anchor_seq {
                        if a > active.scan_top_seq {
                            active.scan_top_seq = a;
                        }
                    }
                }

                for it in &resp.index_items {
                    if is_reverse && active.stop_at_seq > 0 && it.seq_id <= active.stop_at_seq {
                        active.reached_stop = true;
                        break;
                    }
                    if it.seq_id > active.scan_top_seq {
                        active.scan_top_seq = it.seq_id;
                    }
                    if active.scan_bot_seq == 0 || it.seq_id < active.scan_bot_seq {
                        active.scan_bot_seq = it.seq_id;
                    }
                    self.mcsp_sync.scanned_items += 1;
                    let lh = it.hash5.to_ascii_lowercase();
                    if is_seq_covered(&active.cursor.covered, it.seq_id)
                        || active.known_set.contains(&lh)
                    {
                        self.mcsp_sync.skipped_known += 1;
                    } else if active.missing_set.insert(it.seq_id) {
                        active.missing_seqs.push(it.seq_id);
                        self.mcsp_sync.missing_total = active.missing_seqs.len() as u32;
                    }
                }

                if is_reverse {
                    if active.reached_stop {
                        self.mcsp_sync.has_older = active.cursor.has_older || active.low_seq > 1;
                        active.scan_completed = true;
                        self.mcsp_begin_fetch_or_finish(now_ms, out);
                        return;
                    }
                    if active.older_pages_limit > 0 && active.scan_pages >= active.older_pages_limit
                    {
                        self.mcsp_sync.has_older = resp.snap_rem > 0 || resp.scan_end_seq > 1;
                        active.scan_completed = true;
                        self.mcsp_begin_fetch_or_finish(now_ms, out);
                        return;
                    }
                    if resp.snap_rem == 0
                        || resp.scan_end_seq <= 1
                        || resp.index_items.is_empty()
                    {
                        self.mcsp_sync.has_older = if active.max_age_s > 0 {
                            resp.scan_end_seq > 1 || active.scan_bot_seq > 1
                        } else {
                            false
                        };
                        active.scan_completed = true;
                        self.mcsp_begin_fetch_or_finish(now_ms, out);
                        return;
                    }
                    active.cursor_seq = resp.scan_end_seq;
                    self.mcsp_send_next_scan_page(now_ms, out);
                } else {
                    if resp.scan_end_seq > active.scan_top_seq {
                        active.scan_top_seq = resp.scan_end_seq;
                    }
                    if active.scan_bot_seq == 0 {
                        if active.cursor_seq > 0 {
                            active.scan_bot_seq = active.cursor_seq + 1;
                        } else if let Some(first) = resp.index_items.first() {
                            active.scan_bot_seq = first.seq_id;
                        }
                    }
                    if resp.snap_rem == 0
                        || resp.index_items.is_empty()
                        || resp.scan_end_seq <= active.cursor_seq
                    {
                        self.mcsp_sync.has_older = false;
                        active.scan_completed = true;
                        self.mcsp_begin_fetch_or_finish(now_ms, out);
                        return;
                    }
                    active.cursor_seq = resp.scan_end_seq;
                    self.mcsp_send_next_scan_page(now_ms, out);
                }
            }
            MCSP_STATUS_OK_DATA => {
                // v2.1 forward full-data fallback
                let done_scan = resp.snap_rem == 0 || resp.scan_end_seq <= active.cursor_seq;
                if done_scan {
                    self.mcsp_sync.has_older = false;
                    active.scan_completed = true;
                    active.in_fetch_phase = true; // signal no more scan pages after DM decrypt
                } else {
                    active.cursor_seq = resp.scan_end_seq;
                }
                let items = resp.items;
                for it in items {
                    if let Some(a) = self.active_mcsp.as_mut() {
                        if it.seq_id > a.scan_top_seq {
                            a.scan_top_seq = it.seq_id;
                        }
                        if a.scan_bot_seq == 0 || it.seq_id < a.scan_bot_seq {
                            a.scan_bot_seq = it.seq_id;
                        }
                    }
                    self.mcsp_sync.scanned_items += 1;
                    self.mcsp_sync.fetched_items += 1;
                    self.mcsp_ingest_item(it, now_ms, out);
                }
                self.mcsp_pump_after_ingest(now_ms, out);
            }
            MCSP_STATUS_FRAG_DATA => {
                let Some(fr) = resp.frag else {
                    self.mcsp_fail("Malformed FRAG_DATA".into(), now_ms, out);
                    return;
                };
                if fr.total_len == 0 || fr.frag_off != 0 {
                    self.mcsp_fail("Invalid FRAG_DATA header".into(), now_ms, out);
                    return;
                }
                let mut buf = Vec::with_capacity(fr.total_len as usize);
                let copy = (fr.total_len as usize).min(fr.frag_bytes.len());
                buf.extend_from_slice(&fr.frag_bytes[..copy]);
                if buf.len() >= fr.total_len as usize {
                    let item = McspDataItem {
                        seq_id: fr.seq_id,
                        ptype: fr.ptype,
                        raw: buf,
                    };
                    if item.seq_id > active.scan_top_seq {
                        active.scan_top_seq = item.seq_id;
                    }
                    if active.scan_bot_seq == 0 || item.seq_id < active.scan_bot_seq {
                        active.scan_bot_seq = item.seq_id;
                    }
                    let done_scan = resp.snap_rem == 0 || resp.scan_end_seq <= active.cursor_seq;
                    if done_scan {
                        self.mcsp_sync.has_older = false;
                        active.scan_completed = true;
                        active.in_fetch_phase = true;
                    } else {
                        active.cursor_seq = resp.scan_end_seq;
                    }
                    self.mcsp_sync.scanned_items += 1;
                    self.mcsp_sync.fetched_items += 1;
                    self.mcsp_ingest_item(item, now_ms, out);
                    self.mcsp_pump_after_ingest(now_ms, out);
                } else {
                    active.frag = Some(FragAssembly {
                        seq_id: fr.seq_id,
                        ptype: fr.ptype,
                        total_len: fr.total_len as usize,
                        buf,
                        for_fetch: false,
                    });
                    self.mcsp_send_resume_frag(now_ms, out);
                }
            }
            other => {
                self.mcsp_fail(format!("Unexpected MCSP scan status: {other}"), now_ms, out);
            }
        }
    }

    fn mcsp_begin_fetch_or_finish(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_mcsp.as_mut() else {
            return;
        };
        active.in_fetch_phase = true;
        if active.missing_seqs.is_empty() {
            self.mcsp_finish(now_ms, out);
            return;
        }
        active.missing_seqs.sort_unstable();
        active.fetch_remaining = active.missing_seqs.clone();
        self.mcsp_send_next_fetch_batch(now_ms, out);
    }

    fn mcsp_ingest_item(&mut self, item: McspDataItem, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let h5 = mcsp_pkt_hash5_hex(item.ptype, &item.raw);
        let already = self
            .active_mcsp
            .as_ref()
            .is_some_and(|a| a.known_set.contains(&h5));
        if already {
            return;
        }

        if item.ptype == PT_GRP_TXT {
            if item.raw.len() < 19 {
                return;
            }
            let ch_hash = item.raw[0];
            let candidates = self
                .active_mcsp
                .as_ref()
                .and_then(|a| a.by_hash.get(&ch_hash))
                .cloned()
                .unwrap_or_default();
            for ch in candidates {
                let Some(dec) = decrypt_group_text_payload(&ch.secret, &item.raw) else {
                    continue;
                };
                // Skip echo of our own sent message if already present.
                let (sender, body) = match dec.text.split_once(": ") {
                    Some((s, b)) if !s.is_empty() => (Some(s), b),
                    _ => (None, dec.text.as_str()),
                };
                let conv = channel_conversation(ch.index);
                let self_name = self.self_info.as_ref().map(|s| s.name.as_str());
                let is_own_echo = self_name.is_some()
                    && sender == self_name
                    && self.messages.get(&conv).is_some_and(|list| {
                        list.iter().rev().any(|m| {
                            m.direction == MessageDirection::Out
                                && m.text == body
                                && m.timestamp.abs_diff(dec.timestamp) <= 60
                        })
                    });
                if !is_own_echo {
                    let eff_ms = archived_received_at_ms(dec.timestamp, now_ms);
                    let before_len = self.messages.get(&conv).map_or(0, Vec::len);
                    self.ingest_channel_message(
                        ch.index,
                        dec.text,
                        dec.timestamp,
                        None,
                        None,
                        eff_ms,
                        out,
                    );
                    if self.messages.get(&conv).map_or(0, Vec::len) > before_len {
                        self.mcsp_sync.ingested_count += 1;
                    }
                }
                if let Some(a) = self.active_mcsp.as_mut() {
                    a.known_set.insert(h5.clone());
                }
                self.mcsp_state.known_hashes.push(h5);
                return;
            }
            return;
        }

        if item.ptype == PT_TXT_MSG {
            if item.raw.len() < 20 {
                return;
            }
            let self_key0 = self
                .self_info
                .as_ref()
                .and_then(|s| s.public_key.get(..2))
                .and_then(|hex| u8::from_str_radix(hex, 16).ok());
            if let Some(sk0) = self_key0 {
                if item.raw[0] != sk0 {
                    if let Some(a) = self.active_mcsp.as_mut() {
                        a.known_set.insert(h5.clone());
                    }
                    self.mcsp_state.known_hashes.push(h5);
                    return;
                }
            }
            if let Ok(chunks) = encode_mcep_mcsp_decrypt_dm_chunks(&item.raw) {
                if let Some(a) = self.active_mcsp.as_mut() {
                    a.dm_queue.push_back(PendingDmWork {
                        hash5: h5,
                        chunks,
                        next_chunk: 0,
                    });
                }
            }
        }
    }

    fn mcsp_pump_after_ingest(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        // First decrypt any queued DMs via Companion OP 0x02 before issuing next LoRa request.
        if self.mcsp_pump_next_dm(now_ms, out) {
            return;
        }
        let Some(active) = self.active_mcsp.as_ref() else {
            return;
        };
        if active.in_fetch_phase {
            if active.fetch_remaining.is_empty() {
                self.mcsp_finish(now_ms, out);
            } else {
                self.mcsp_send_next_fetch_batch(now_ms, out);
            }
        } else {
            self.mcsp_send_next_scan_page(now_ms, out);
        }
    }

    fn mcsp_pump_next_dm(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) -> bool {
        let Some(active) = self.active_mcsp.as_mut() else {
            return false;
        };
        if active.dm_in_flight.is_none() {
            active.dm_in_flight = active.dm_queue.pop_front();
        }
        let Some(work) = active.dm_in_flight.as_mut() else {
            return false;
        };
        if work.next_chunk >= work.chunks.len() {
            active.dm_in_flight = None;
            return self.mcsp_pump_next_dm(now_ms, out);
        }
        let body = work.chunks[work.next_chunk].clone();
        work.next_chunk += 1;
        let seq_gen = active.gen;
        let Some(client) = self.client.as_mut() else {
            return false;
        };
        let (req_id, eff) = client.enqueue_mcrs(SUB_MCSP, Some(&body));
        self.pending
            .insert(req_id, PendingOp::McspDecryptDm { seq_gen });
        self.translate_client_effects(eff, now_ms, out);
        true
    }

    pub(super) fn on_mcsp_decrypt_dm_reply(
        &mut self,
        seq_gen: u32,
        payload: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if self.active_mcsp.as_ref().is_none_or(|a| a.gen != seq_gen) {
            return (false, false);
        }
        let mut persist = false;
        if let Some(reply) = decode_mcep_mcsp_decrypt_dm_reply(payload) {
            match reply {
                McepMcspDecryptDmReply::NeedMore => {
                    // Send chunk 2 of current DM.
                    self.mcsp_pump_next_dm(now_ms, out);
                    return (false, false);
                }
                McepMcspDecryptDmReply::Accepted {
                    sender_prefix,
                    txt_type: _,
                    timestamp,
                    text,
                } => {
                    if let Some(work) = self.active_mcsp.as_mut().and_then(|a| a.dm_in_flight.take())
                    {
                        if let Ok(pfx_bytes) = from_hex(&sender_prefix) {
                            let eff_ms = archived_received_at_ms(timestamp, now_ms);
                            let before_total: usize = self.messages.values().map(Vec::len).sum();
                            self.ingest_contact_message(
                                pfx_bytes,
                                None,
                                text,
                                timestamp,
                                None,
                                None,
                                eff_ms,
                                out,
                            );
                            let after_total: usize = self.messages.values().map(Vec::len).sum();
                            if after_total > before_total {
                                self.mcsp_sync.ingested_count += 1;
                            }
                        }
                        if let Some(a) = self.active_mcsp.as_mut() {
                            a.known_set.insert(work.hash5.clone());
                        }
                        self.mcsp_state.known_hashes.push(work.hash5);
                        persist = true;
                    }
                }
                McepMcspDecryptDmReply::Rejected { status } => {
                    if let Some(work) = self.active_mcsp.as_mut().and_then(|a| a.dm_in_flight.take())
                    {
                        if status != MCSP_INGEST_NO_KEY {
                            if let Some(a) = self.active_mcsp.as_mut() {
                                a.known_set.insert(work.hash5.clone());
                            }
                            self.mcsp_state.known_hashes.push(work.hash5);
                            persist = true;
                        }
                    }
                }
            }
        } else if let Some(a) = self.active_mcsp.as_mut() {
            a.dm_in_flight = None;
        }
        self.mcsp_pump_after_ingest(now_ms, out);
        (true, persist)
    }

    pub(super) fn on_mcsp_decrypt_dm_failed(
        &mut self,
        seq_gen: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if let Some(a) = self.active_mcsp.as_mut() {
            if a.gen != seq_gen {
                return (false, false);
            }
            a.dm_in_flight = None;
        }
        self.mcsp_pump_after_ingest(now_ms, out);
        (true, false)
    }

    fn mcsp_finish(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(mut active) = self.active_mcsp.take() else {
            return;
        };
        if let Some(tid) = active.in_flight.as_ref().and_then(|f| f.timer_id) {
            self.cancel_timer_id(tid, out);
        }
        if let Some(tid) = active.retry_timer_id {
            self.cancel_timer_id(tid, out);
        }

        // Fire-and-forget final MCSP_PAGE_ACK (DONE).
        let acked_seq = if active.scan_top_seq > 0 {
            active.scan_top_seq
        } else {
            active.high_seq
        };
        let ack_plain = encode_mcsp_page_ack(
            active.next_req_tag(),
            MCSP_ACK_FLAG_DONE,
            0,
            active.sess_id,
            active.page_seq,
            acked_seq,
        );
        if let Ok(body) = encode_mcep_mcsp_send_req(&active.peer_pub32, false, false, &ack_plain) {
            if let Some(client) = self.client.as_mut() {
                let (req_id, eff) = client.enqueue_mcrs(SUB_MCSP, Some(&body));
                self.pending.insert(
                    req_id,
                    PendingOp::McspSendReq {
                        seq_gen: active.gen,
                        is_ack: true,
                    },
                );
                self.translate_client_effects(eff, now_ms, out);
            }
        }

        trim_known_hashes(&mut self.mcsp_state.known_hashes);

        if active.scan_completed && active.epoch_id > 0 {
            let mut next_covered = active.cursor.covered.clone();
            if active.scan_top_seq > 0 {
                let lo = if active.reached_stop && active.stop_at_seq > 0 {
                    active.stop_at_seq
                } else if active.scan_bot_seq > 0 {
                    active.scan_bot_seq
                } else {
                    active.scan_top_seq
                };
                let hi = active.scan_top_seq;
                if hi >= lo && lo >= 1 {
                    next_covered.push((lo, hi));
                    next_covered = merge_intervals(&next_covered);
                }
            }
            let next_oldest_ts = match (self.mcsp_sync.oldest_ts, active.cursor.oldest_ts) {
                (Some(a), Some(b)) => Some(a.min(b)),
                (Some(a), None) => Some(a),
                (None, Some(b)) => Some(b),
                (None, None) => None,
            };
            let next_newest_ts = match (self.mcsp_sync.newest_ts, active.cursor.newest_ts) {
                (Some(a), Some(b)) => Some(a.max(b)),
                (Some(a), None) => Some(a),
                (None, Some(b)) => Some(b),
                (None, None) => None,
            };
            self.mcsp_state.spoolers.insert(
                active.peer_key,
                McspSpoolerCursor {
                    epoch_id: active.epoch_id,
                    covered: next_covered,
                    oldest_ts: next_oldest_ts,
                    newest_ts: next_newest_ts,
                    has_older: self.mcsp_sync.has_older,
                    last_sync_at: now_ms,
                },
            );
        }

        self.mcsp_sync.active = false;
        self.mcsp_sync.phase = "done".into();
        self.mcsp_sync.finished_at = Some(now_ms);
        self.mcsp_sync.error = None;
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
    }

    fn mcsp_fail(&mut self, err_msg: String, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if let Some(active) = self.active_mcsp.take() {
            if let Some(tid) = active.in_flight.as_ref().and_then(|f| f.timer_id) {
                self.cancel_timer_id(tid, out);
            }
            if let Some(tid) = active.retry_timer_id {
                self.cancel_timer_id(tid, out);
            }
        }
        trim_known_hashes(&mut self.mcsp_state.known_hashes);
        self.mcsp_sync.active = false;
        self.mcsp_sync.phase = "error".into();
        self.mcsp_sync.finished_at = Some(now_ms);
        self.mcsp_sync.error = Some(err_msg);
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
    }
}

fn archived_received_at_ms(timestamp: u32, now_ms: i64) -> i64 {
    let now_sec = (now_ms / 1000).max(0) as u32;
    if timestamp >= 1_700_000_000 && timestamp <= now_sec.saturating_add(600) {
        (i64::from(timestamp) * 1000).min(now_ms)
    } else {
        now_ms
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_protocol::codes::{PUSH_MCRS, RESP_MCRS};
    use meshcore_protocol::group::group_text_payload;
    use meshcore_protocol::mcrs::{McepFeature, McrsInfo, ROLE_COMPANION};
    use meshcore_protocol::mcsp::{
        MCEP_MCSP_OP_DECRYPT_DM, MCEP_MCSP_OP_LIVE_HASHES, MCEP_MCSP_OP_SEND_REQ, RESP_MCSP_PAGE,
    };

    #[test]
    fn rust_session_mcsp_v23_direct_sync_e2e() {
        let now_sec: u32 = 1_770_500_000;
        let now_ms: i64 = i64::from(now_sec) * 1000;
        let peer_hex = "aa".repeat(32);
        let self_hex = "11".repeat(32);
        let ch_secret = from_hex("00112233445566778899aabbccddeeff").unwrap();

        let mut sess = MeshSession::new("Test");
        let mut snap = SessionSnapshot::default();
        snap.self_info = Some(SelfInfoRecord {
            adv_type: 1,
            tx_power: 20,
            max_tx_power: 22,
            public_key: self_hex.clone(),
            lat: 0.0,
            lon: 0.0,
            multi_acks: 0,
            advert_loc_policy: 0,
            telemetry_mode_base: 0,
            telemetry_mode_location: 0,
            telemetry_mode_environment: 0,
            manual_add_contacts: 0,
            frequency_khz: 869618,
            bandwidth_hz: 62500,
            spreading_factor: 8,
            coding_rate: 8,
            name: "Me".into(),
        });
        snap.mcrs = Some(McrsInfo {
            version: 4,
            board: 1,
            role: ROLE_COMPANION,
            counter: 1,
            caps: 0,
            product_version: "ommesh-fw".into(),
            features: vec![McepFeature {
                id: FEAT_SPOOLER_CLIENT,
                version: 2,
            }],
        });
        snap.channels = vec![ChannelRecord {
            index: 0,
            name: "#test".into(),
            secret: "00112233445566778899aabbccddeeff".into(),
        }];
        sess.restore(snap);
        sess.status = SessionStatus::Ready;
        sess.client = Some(MeshCoreClient::new(now_ms, ClientConfig::default()));

        let raw1 = group_text_payload(&ch_secret, now_sec - 120, "Alice", "already-heard");
        let h1 = mcsp_pkt_hash5_hex(PT_GRP_TXT, &raw1);
        let raw2 = group_text_payload(&ch_secret, now_sec - 60, "Alice", "missed-msg");
        let h2 = mcsp_pkt_hash5_hex(PT_GRP_TXT, &raw2);

        // Start sync -> should enqueue OP 0x03 LIVE_HASHES
        let eff = sess.start_mcsp_sync(&peer_hex, "auto", 0, now_ms);
        let tx0 = eff
            .iter()
            .find_map(|e| match e {
                SessionEffect::SendFrame { bytes, .. } => Some(bytes.clone()),
                _ => None,
            })
            .expect("LIVE_HASHES frame");
        assert_eq!(tx0[0], 0x70);
        assert_eq!(tx0[1], SUB_MCSP);
        assert_eq!(tx0[2], MCEP_MCSP_OP_LIVE_HASHES);

        // Reply with 1 live hash (h1) -> should immediately send OP 0x01 SEND_REQ (REVERSE|INDEX_ONLY|MAX_AGE)
        let mut lh_reply = vec![RESP_MCRS, SUB_MCSP, MCEP_MCSP_OP_LIVE_HASHES, 0];
        lh_reply.extend_from_slice(&1u32.to_le_bytes()); // head_seq
        lh_reply.extend_from_slice(&0u32.to_le_bytes()); // first_seq
        lh_reply.push(1);
        lh_reply.extend_from_slice(&from_hex(&h1).unwrap());
        let eff = sess.on_frame(&lh_reply, now_ms + 10);
        let tx1 = eff
            .iter()
            .find_map(|e| match e {
                SessionEffect::SendFrame { bytes, .. } => Some(bytes.clone()),
                _ => None,
            })
            .expect("SEND_REQ scan frame");
        assert_eq!(tx1[2], MCEP_MCSP_OP_SEND_REQ);
        let plain1 = &tx1[36..];
        let req_tag1 = u32::from_le_bytes(plain1[0..4].try_into().unwrap());
        let sess_id = u16::from_le_bytes(plain1[8..10].try_into().unwrap());
        let page_seq1 = u16::from_le_bytes(plain1[10..12].try_into().unwrap());
        assert_ne!(plain1[6] & MCSP_FLAG_REVERSE, 0);
        assert_ne!(plain1[6] & MCSP_FLAG_INDEX_ONLY, 0);
        assert_ne!(plain1[6] & MCSP_FLAG_MAX_AGE, 0);

        // Acknowledge SEND_REQ
        let mut send_ok = vec![RESP_MCRS, SUB_MCSP, MCEP_MCSP_OP_SEND_REQ, 0, 2];
        send_ok.extend_from_slice(&1500u32.to_le_bytes());
        let _ = sess.on_frame(&send_ok, now_ms + 20);

        // Push REVERSE INDEX_DATA containing seq=2 (h2, missed) and seq=1 (h1, known!)
        let mut push1 = vec![PUSH_MCRS, SUB_MCSP, 0xAA];
        push1.extend_from_slice(&req_tag1.to_le_bytes());
        push1.extend_from_slice(&[RESP_MCSP_PAGE, 2, MCSP_STATUS_INDEX_DATA, 2]);
        push1.extend_from_slice(&sess_id.to_le_bytes());
        push1.extend_from_slice(&page_seq1.to_le_bytes());
        push1.extend_from_slice(&7u32.to_le_bytes()); // epoch
        push1.extend_from_slice(&1u32.to_le_bytes()); // scan_end
        push1.extend_from_slice(&0u16.to_le_bytes()); // snap_rem
        push1.extend_from_slice(&2u32.to_le_bytes()); // anchor
        push1.extend_from_slice(&(now_sec - 60).to_le_bytes());
        push1.extend_from_slice(&(now_sec - 120).to_le_bytes());
        push1.push(0); // delta 0 -> seq 2
        push1.extend_from_slice(&from_hex(&h2).unwrap());
        push1.push(1); // delta 1 -> seq 1
        push1.extend_from_slice(&from_hex(&h1).unwrap());

        let eff = sess.on_frame(&push1, now_ms + 50);
        // Should automatically enqueue FETCH_LIST for seq=2 ONLY!
        let tx2 = eff
            .iter()
            .find_map(|e| match e {
                SessionEffect::SendFrame { bytes, .. } => Some(bytes.clone()),
                _ => None,
            })
            .expect("SEND_REQ FETCH_LIST frame");
        let plain2 = &tx2[36..];
        let req_tag2 = u32::from_le_bytes(plain2[0..4].try_into().unwrap());
        let page_seq2 = u16::from_le_bytes(plain2[10..12].try_into().unwrap());
        assert_ne!(plain2[6] & MCSP_FLAG_FETCH_LIST, 0);

        let _ = sess.on_frame(&send_ok, now_ms + 60);

        // Push OK_DATA with seq=2 (raw2)
        let mut push2 = vec![PUSH_MCRS, SUB_MCSP, 0xAA];
        push2.extend_from_slice(&req_tag2.to_le_bytes());
        push2.extend_from_slice(&[RESP_MCSP_PAGE, 2, MCSP_STATUS_OK_DATA, 1]);
        push2.extend_from_slice(&sess_id.to_le_bytes());
        push2.extend_from_slice(&page_seq2.to_le_bytes());
        push2.extend_from_slice(&7u32.to_le_bytes());
        push2.extend_from_slice(&2u32.to_le_bytes());
        push2.extend_from_slice(&0u16.to_le_bytes());
        push2.extend_from_slice(&2u32.to_le_bytes());
        push2.push(PT_GRP_TXT);
        push2.push(raw2.len() as u8);
        push2.extend_from_slice(&raw2);

        let _ = sess.on_frame(&push2, now_ms + 100);

        let meta = sess.meta_snapshot();
        assert!(!meta.mcsp_sync.active);
        assert_eq!(meta.mcsp_sync.phase, "done");
        assert_eq!(meta.mcsp_sync.skipped_known, 1);
        assert_eq!(meta.mcsp_sync.missing_total, 1);
        assert_eq!(meta.mcsp_sync.ingested_count, 1);
        let cur = meta.mcsp_state.spoolers.get(&peer_hex).expect("cursor saved");
        assert_eq!(cur.covered, vec![(1, 2)]);
        let msgs = sess.messages_map().get("ch:0").expect("channel 0 msgs");
        assert_eq!(msgs.len(), 1);
        assert_eq!(msgs[0].text, "missed-msg");
        assert_eq!(msgs[0].received_at, i64::from(now_sec - 60) * 1000);
        // Keep OP 0x02 constant referenced for completeness
        assert_eq!(MCEP_MCSP_OP_DECRYPT_DM, 0x02);
    }
}
