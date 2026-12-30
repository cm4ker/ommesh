//! MCSP v2.3 Offline Catch-Up Wire Codec & Companion MCEP `0x0B` Direct-to-App Proxy.
//!
//! Matches `ommesh-fw` (`src/proto/spooler.c` & `src/proto/mcsp_proxy.c`) byte-for-byte:
//! - `MCSP_REQ_PAGE (0x0A)`, `MCSP_PAGE_ACK (0x0C)`, `MCSP_RESP_PAGE (0x8A)` (`ver = 2`)
//! - v2.3 flags: `MCSP_FLAG_REVERSE (0x20)` + `MCSP_FLAG_MAX_AGE (0x40)` + timestamps
//! - Companion MCEP `0x0B` ops: `SEND_REQ (0x01)`, `DECRYPT_DM (0x02)`, `LIVE_HASHES (0x03)`
//! - `mcsp_pkt_hash5` & retroactive `mcsp_group_msg_hashes5` for full App-DB dedup

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::bytes::{to_hex, ByteReader, ByteWriter, ProtocolError};
use crate::codes::PUB_KEY_SIZE;
use crate::group::group_payload;

pub const MCSP_PROTO_VER: u8 = 2;
pub const REQ_TYPE_MCSP_PAGE: u8 = 0x0A;
pub const REQ_TYPE_MCSP_ACK: u8 = 0x0C;
pub const RESP_MCSP_PAGE: u8 = 0x8A;

pub const MCSP_FLAG_ZONE_DM: u8 = 0x01;
pub const MCSP_FLAG_ZONE_GRP: u8 = 0x02;
pub const MCSP_FLAG_RESUME_FRAG: u8 = 0x04;
pub const MCSP_FLAG_INDEX_ONLY: u8 = 0x08;
pub const MCSP_FLAG_FETCH_LIST: u8 = 0x10;
pub const MCSP_FLAG_REVERSE: u8 = 0x20;
pub const MCSP_FLAG_MAX_AGE: u8 = 0x40;

pub const MCSP_STATUS_OK_DATA: u8 = 0x00;
pub const MCSP_STATUS_EMPTY: u8 = 0x01;
pub const MCSP_STATUS_FRAG_DATA: u8 = 0x02;
pub const MCSP_STATUS_STALE_EPOCH: u8 = 0x03;
pub const MCSP_STATUS_BUSY: u8 = 0x04;
pub const MCSP_STATUS_BAD_REQ: u8 = 0x05;
pub const MCSP_STATUS_FORBIDDEN: u8 = 0x06;
pub const MCSP_STATUS_INDEX_DATA: u8 = 0x07;
pub const MCSP_STATUS_HISTORY_GAP: u8 = 0x80;

pub const MCSP_ACK_FLAG_DONE: u8 = 0x01;
pub const MCSP_ACK_FLAG_PAUSED: u8 = 0x02;

pub const MCSP_MAX_CHANNELS: usize = 16;
pub const MCSP_FETCH_MAX_SEQS: usize = 16;
pub const MCSP_PLAIN_MAX: usize = 176;
pub const MCSP_INDEX_HASH_LEN: usize = 5;

pub const MCEP_SUB_MCSP: u8 = 0x0B;
pub const MCEP_MCSP_OP_SEND_REQ: u8 = 0x01;
pub const MCEP_MCSP_OP_DECRYPT_DM: u8 = 0x02;
pub const MCEP_MCSP_OP_LIVE_HASHES: u8 = 0x03;
pub const MCEP_MCSP_DECRYPT_NEED_MORE: u8 = 0xFF;

pub const MCEP_MCSP_TX_ANON: u8 = 0x01;
pub const MCEP_MCSP_TX_FORCE_FLOOD: u8 = 0x02;

pub const MCSP_INGEST_ACCEPTED: u8 = 0;
pub const MCSP_INGEST_DUP: u8 = 1;
pub const MCSP_INGEST_IGNORED: u8 = 2;
pub const MCSP_INGEST_NO_KEY: u8 = 3;
pub const MCSP_INGEST_FOREIGN_TAG: u8 = 4;
pub const MCSP_INGEST_QUEUE_FULL: u8 = 5;
pub const MCSP_INGEST_CORRUPT: u8 = 6;

pub const PT_TXT_MSG: u8 = 0x02;
pub const PT_GRP_TXT: u8 = 0x05;

/// 5-byte SHA-256 prefix matching `ommesh-fw` `mc_spool_pkt_hash8(ptype, raw)[0..5]`.
pub fn mcsp_pkt_hash5(ptype: u8, raw_payload: &[u8]) -> [u8; MCSP_INDEX_HASH_LEN] {
    let mut h = Sha256::new();
    h.update([ptype]);
    h.update(raw_payload);
    let d = h.finalize();
    [d[0], d[1], d[2], d[3], d[4]]
}

/// Computes lowercase 10-hex-char `pkt_hash5` for `(ptype, raw_payload)`.
pub fn mcsp_pkt_hash5_hex(ptype: u8, raw_payload: &[u8]) -> String {
    to_hex(&mcsp_pkt_hash5(ptype, raw_payload))
}

/// Retroactively computes `pkt_hash5` hex candidate(s) for a stored channel text message.
///
/// Channel encryption (`GRP_TXT`) is deterministic AES-128-ECB + HMAC-SHA256.
/// When `5 + body.len()` is a multiple of 16, emits both unpadded and NUL-padded block variants
/// so messages originating from both NUL-counting and non-NUL-counting senders match 100%.
pub fn mcsp_group_msg_hashes5_hex(
    secret: &[u8],
    timestamp: u32,
    sender_name: Option<&str>,
    text: &str,
) -> Vec<String> {
    let full = match sender_name {
        Some(s) if !s.is_empty() => format!("{s}: {text}"),
        _ => text.to_string(),
    };
    let bytes = full.as_bytes();
    let body = &bytes[..bytes.len().min(160)];

    let mut plain = Vec::with_capacity(5 + body.len() + 1);
    plain.extend_from_slice(&timestamp.to_le_bytes());
    plain.push(0u8);
    plain.extend_from_slice(body);

    let mut out = Vec::with_capacity(2);
    let raw1 = group_payload(secret, &plain);
    out.push(mcsp_pkt_hash5_hex(PT_GRP_TXT, &raw1));

    if plain.len() % 16 == 0 {
        plain.push(0u8);
        let raw2 = group_payload(secret, &plain);
        let h2 = mcsp_pkt_hash5_hex(PT_GRP_TXT, &raw2);
        if h2 != out[0] {
            out.push(h2);
        }
    }
    out
}

fn write_varint_u32(out: &mut Vec<u8>, mut v: u32) {
    while v >= 0x80 {
        out.push(((v as u8) & 0x7F) | 0x80);
        v >>= 7;
    }
    out.push(v as u8);
}

fn read_varint_u32(data: &[u8], pos: &mut usize) -> Option<u32> {
    let mut val: u32 = 0;
    let mut shift: u32 = 0;
    for i in 0..5 {
        let &b = data.get(*pos)?;
        *pos += 1;
        if i == 4 && (b & 0xF0) != 0 {
            return None;
        }
        if i > 0 && b == 0 {
            return None;
        }
        val |= ((b & 0x7F) as u32) << shift;
        if (b & 0x80) == 0 {
            return Some(val);
        }
        shift += 7;
    }
    None
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspReqPageInput {
    pub req_tag: u32,
    pub flags: u8,
    pub max_items: u8,
    pub sess_id: u16,
    pub page_seq: u16,
    pub epoch_id: u32,
    /// `REVERSE=0`: strictly `> after_seq`; `REVERSE=1`: `before_seq` (`0` = start at `snap_head`).
    pub after_seq: u32,
    #[serde(default)]
    pub sub_ver: u8,
    #[serde(default)]
    pub frag_want: u16,
    #[serde(default)]
    pub ch_hashes: Vec<u8>,
    #[serde(default)]
    pub max_age_s: u32,
    #[serde(default)]
    pub fetch_seqs: Vec<u32>,
}

/// Encodes an `MCSP_REQ_PAGE (0x0A, ver=2)` plaintext frame (`24..140 B`).
pub fn encode_mcsp_req_page(req: &McspReqPageInput) -> Result<Vec<u8>, ProtocolError> {
    if req.max_items == 0 {
        return Err(ProtocolError("max_items must be > 0".into()));
    }
    if req.ch_hashes.len() > MCSP_MAX_CHANNELS {
        return Err(ProtocolError(format!(
            "ch_hashes exceeds max {MCSP_MAX_CHANNELS}"
        )));
    }
    let is_resume = (req.flags & MCSP_FLAG_RESUME_FRAG) != 0;
    let is_index = (req.flags & MCSP_FLAG_INDEX_ONLY) != 0;
    let is_fetch = (req.flags & MCSP_FLAG_FETCH_LIST) != 0;
    let is_rev = (req.flags & MCSP_FLAG_REVERSE) != 0;
    let has_age = (req.flags & MCSP_FLAG_MAX_AGE) != 0;

    let modes = (is_resume as u8) + (is_index as u8) + (is_fetch as u8);
    if modes > 1 {
        return Err(ProtocolError("mutually exclusive MCSP flags".into()));
    }
    if (is_rev || has_age) && (is_resume || is_fetch) {
        return Err(ProtocolError(
            "REVERSE/MAX_AGE invalid with RESUME_FRAG/FETCH_LIST".into(),
        ));
    }
    if is_fetch && (req.fetch_seqs.is_empty() || req.fetch_seqs.len() > MCSP_FETCH_MAX_SEQS) {
        return Err(ProtocolError("fetch_seqs must be 1..16".into()));
    }

    let mut w = ByteWriter::new();
    w.u32(req.req_tag)
        .u8(REQ_TYPE_MCSP_PAGE)
        .u8(MCSP_PROTO_VER)
        .u8(req.flags)
        .u8(req.max_items)
        .u16(req.sess_id)
        .u16(req.page_seq)
        .u32(req.epoch_id)
        .u32(req.after_seq)
        .u8(req.sub_ver)
        .u8(req.ch_hashes.len() as u8)
        .u16(req.frag_want)
        .bytes(&req.ch_hashes);
    if has_age {
        w.u32(req.max_age_s);
    }
    let mut out = w.into_bytes();
    if is_fetch {
        out.push(req.fetch_seqs.len() as u8);
        let mut prev = req.after_seq;
        for &s in &req.fetch_seqs {
            if s <= prev {
                return Err(ProtocolError(
                    "fetch_seqs must be strictly ascending > after_seq".into(),
                ));
            }
            write_varint_u32(&mut out, s - prev);
            prev = s;
        }
    }
    if out.len() > 140 {
        return Err(ProtocolError("mcsp_req_plain exceeds 140 bytes".into()));
    }
    Ok(out)
}

/// Encodes an `MCSP_PAGE_ACK (0x0C, ver=2)` plaintext frame (exact 16 bytes).
pub fn encode_mcsp_page_ack(
    req_tag: u32,
    flags: u8,
    reason: u8,
    sess_id: u16,
    page_seq: u16,
    acked_seq: u32,
) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u32(req_tag)
        .u8(REQ_TYPE_MCSP_ACK)
        .u8(MCSP_PROTO_VER)
        .u8(flags)
        .u8(reason)
        .u16(sess_id)
        .u16(page_seq)
        .u32(acked_seq);
    w.into_bytes()
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspDataItem {
    pub seq_id: u32,
    pub ptype: u8,
    pub raw: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspFragItem {
    pub seq_id: u32,
    pub ptype: u8,
    pub total_len: u8,
    pub frag_off: u8,
    pub frag_bytes: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspIndexItem {
    pub seq_id: u32,
    pub hash5: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McspRespPage {
    pub req_tag: u32,
    pub status: u8,
    pub history_gap: bool,
    pub item_cnt: u8,
    pub sess_id: u16,
    pub page_seq: u16,
    pub epoch_id: u32,
    pub scan_end_seq: u32,
    pub snap_rem: u16,
    /// Populated on `REVERSE | INDEX_ONLY`: `anchor_seq` (`snap_head` on page 1).
    pub anchor_seq: Option<u32>,
    /// Populated on `REVERSE | INDEX_ONLY`: newest record UTC sec (0 if clock unsynced).
    pub newest_ts: Option<u32>,
    /// Populated on `REVERSE | INDEX_ONLY`: oldest record UTC sec (0 if clock unsynced).
    pub oldest_ts: Option<u32>,
    #[serde(default)]
    pub items: Vec<McspDataItem>,
    pub frag: Option<McspFragItem>,
    #[serde(default)]
    pub index_items: Vec<McspIndexItem>,
}

/// Decodes an `MCSP_RESP_PAGE (0x8A, ver=2)` plaintext payload (`22..176 B`).
///
/// `req_after_seq` is the `after_seq` sent in the matching request (used as the delta anchor for
/// forward `INDEX_ONLY`); `is_reverse` must match whether `MCSP_FLAG_REVERSE` was set on the request.
pub fn decode_mcsp_resp_page(
    plain: &[u8],
    req_after_seq: u32,
    is_reverse: bool,
) -> Option<McspRespPage> {
    if plain.len() < 22 || plain.len() > MCSP_PLAIN_MAX {
        return None;
    }
    if plain[4] != RESP_MCSP_PAGE || plain[5] != MCSP_PROTO_VER {
        return None;
    }
    let raw_status = plain[6];
    let status = raw_status & 0x7F;
    if status > MCSP_STATUS_INDEX_DATA {
        return None;
    }
    let history_gap = (raw_status & MCSP_STATUS_HISTORY_GAP) != 0;
    let item_cnt = plain[7];
    let req_tag = u32::from_le_bytes([plain[0], plain[1], plain[2], plain[3]]);
    let sess_id = u16::from_le_bytes([plain[8], plain[9]]);
    let page_seq = u16::from_le_bytes([plain[10], plain[11]]);
    let epoch_id = u32::from_le_bytes([plain[12], plain[13], plain[14], plain[15]]);
    let scan_end_seq = u32::from_le_bytes([plain[16], plain[17], plain[18], plain[19]]);
    let snap_rem = u16::from_le_bytes([plain[20], plain[21]]);

    let mut resp = McspRespPage {
        req_tag,
        status,
        history_gap,
        item_cnt,
        sess_id,
        page_seq,
        epoch_id,
        scan_end_seq,
        snap_rem,
        anchor_seq: None,
        newest_ts: None,
        oldest_ts: None,
        items: Vec::new(),
        frag: None,
        index_items: Vec::new(),
    };

    match status {
        MCSP_STATUS_OK_DATA => {
            let mut pos = 22usize;
            for _ in 0..item_cnt {
                if pos + 6 > plain.len() {
                    return None;
                }
                let seq_id =
                    u32::from_le_bytes([plain[pos], plain[pos + 1], plain[pos + 2], plain[pos + 3]]);
                let ptype = plain[pos + 4];
                let rlen = plain[pos + 5] as usize;
                pos += 6;
                if rlen == 0 || pos + rlen > plain.len() {
                    return None;
                }
                resp.items.push(McspDataItem {
                    seq_id,
                    ptype,
                    raw: plain[pos..pos + rlen].to_vec(),
                });
                pos += rlen;
            }
        }
        MCSP_STATUS_FRAG_DATA => {
            if item_cnt != 1 || plain.len() < 30 {
                return None;
            }
            let seq_id = u32::from_le_bytes([plain[22], plain[23], plain[24], plain[25]]);
            let ptype = plain[26];
            let total_len = plain[27];
            let frag_off = plain[28];
            let frag_len = plain[29] as usize;
            if frag_len == 0 || 30 + frag_len > plain.len() {
                return None;
            }
            resp.frag = Some(McspFragItem {
                seq_id,
                ptype,
                total_len,
                frag_off,
                frag_bytes: plain[30..30 + frag_len].to_vec(),
            });
        }
        MCSP_STATUS_INDEX_DATA => {
            if is_reverse {
                if item_cnt > 0 {
                    if plain.len() < 34 {
                        return None;
                    }
                    let anchor_seq =
                        u32::from_le_bytes([plain[22], plain[23], plain[24], plain[25]]);
                    let newest_ts =
                        u32::from_le_bytes([plain[26], plain[27], plain[28], plain[29]]);
                    let oldest_ts =
                        u32::from_le_bytes([plain[30], plain[31], plain[32], plain[33]]);
                    resp.anchor_seq = Some(anchor_seq);
                    resp.newest_ts = Some(newest_ts);
                    resp.oldest_ts = Some(oldest_ts);
                    let mut pos = 34usize;
                    let mut prev = anchor_seq;
                    for i in 0..item_cnt {
                        let delta = read_varint_u32(plain, &mut pos)?;
                        if i > 0 && delta == 0 {
                            return None;
                        }
                        if delta > prev {
                            return None;
                        }
                        let seq_id = prev - delta;
                        if seq_id == 0 || pos + MCSP_INDEX_HASH_LEN > plain.len() {
                            return None;
                        }
                        let hash5 = to_hex(&plain[pos..pos + MCSP_INDEX_HASH_LEN]);
                        pos += MCSP_INDEX_HASH_LEN;
                        resp.index_items.push(McspIndexItem { seq_id, hash5 });
                        prev = seq_id;
                    }
                }
            } else {
                let mut pos = 22usize;
                let mut prev = req_after_seq;
                for _ in 0..item_cnt {
                    let delta = read_varint_u32(plain, &mut pos)?;
                    if delta == 0 {
                        return None;
                    }
                    let seq_id = prev.checked_add(delta)?;
                    if pos + MCSP_INDEX_HASH_LEN > plain.len() {
                        return None;
                    }
                    let hash5 = to_hex(&plain[pos..pos + MCSP_INDEX_HASH_LEN]);
                    pos += MCSP_INDEX_HASH_LEN;
                    resp.index_items.push(McspIndexItem { seq_id, hash5 });
                    prev = seq_id;
                }
            }
        }
        _ => {}
    }

    Some(resp)
}

/* ============================================================================
 * Companion MCEP 0x0B Framing Helpers (body after [0x70, 0x0B] / push [0xE0, 0x0B])
 * ============================================================================ */

/// Builds body for `client.mcrs(McrsSub.Mcsp, body)` -> `OP 0x01 SEND_REQ`.
pub fn encode_mcep_mcsp_send_req(
    peer_pub32: &[u8],
    use_anon: bool,
    force_flood: bool,
    mcsp_plain: &[u8],
) -> Result<Vec<u8>, ProtocolError> {
    if peer_pub32.len() != PUB_KEY_SIZE {
        return Err(ProtocolError(format!(
            "peer_pub32 must be {PUB_KEY_SIZE} bytes, got {}",
            peer_pub32.len()
        )));
    }
    if mcsp_plain.len() < 16 || mcsp_plain.len() > 140 {
        return Err(ProtocolError("mcsp_plain must be 16..140 bytes".into()));
    }
    let mut tx_flags = 0u8;
    if use_anon {
        tx_flags |= MCEP_MCSP_TX_ANON;
    }
    if force_flood {
        tx_flags |= MCEP_MCSP_TX_FORCE_FLOOD;
    }
    let mut out = Vec::with_capacity(1 + PUB_KEY_SIZE + 1 + mcsp_plain.len());
    out.push(MCEP_MCSP_OP_SEND_REQ);
    out.extend_from_slice(peer_pub32);
    out.push(tx_flags);
    out.extend_from_slice(mcsp_plain);
    Ok(out)
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McepMcspSendReply {
    pub flood: bool,
    pub hops: u8,
    pub est_timeout_ms: u32,
}

/// Decodes reply payload of `client.mcrs(McrsSub.Mcsp, ...)` for `OP 0x01 SEND_REQ`.
/// `reply` begins with `sub = 0x0B` (`[0x0B, 0x01, status, route_info, est_timeout_ms(4)]`).
pub fn decode_mcep_mcsp_send_reply(reply: &[u8]) -> Option<McepMcspSendReply> {
    if reply.len() < 8 || reply[0] != MCEP_SUB_MCSP || reply[1] != MCEP_MCSP_OP_SEND_REQ {
        return None;
    }
    if reply[2] != 0 {
        return None;
    }
    let route = reply[3];
    let flood = (route & 1) != 0;
    let hops = route >> 1;
    let est_timeout_ms = u32::from_le_bytes([reply[4], reply[5], reply[6], reply[7]]);
    Some(McepMcspSendReply {
        flood,
        hops,
        est_timeout_ms,
    })
}

/// Builds 1 or 2 bodies for `client.mcrs(McrsSub.Mcsp, body)` -> `OP 0x02 DECRYPT_DM`.
pub fn encode_mcep_mcsp_decrypt_dm_chunks(raw_dm: &[u8]) -> Result<Vec<Vec<u8>>, ProtocolError> {
    if raw_dm.len() < 20 || raw_dm.len() > 184 {
        return Err(ProtocolError("raw_dm must be 20..184 bytes".into()));
    }
    let total = raw_dm.len() as u8;
    if raw_dm.len() <= 171 {
        let mut b = Vec::with_capacity(3 + raw_dm.len());
        b.push(MCEP_MCSP_OP_DECRYPT_DM);
        b.push(0);
        b.push(total);
        b.extend_from_slice(raw_dm);
        Ok(vec![b])
    } else {
        let mut c1 = Vec::with_capacity(3 + 160);
        c1.push(MCEP_MCSP_OP_DECRYPT_DM);
        c1.push(0);
        c1.push(total);
        c1.extend_from_slice(&raw_dm[..160]);

        let mut c2 = Vec::with_capacity(3 + raw_dm.len() - 160);
        c2.push(MCEP_MCSP_OP_DECRYPT_DM);
        c2.push(160);
        c2.push(total);
        c2.extend_from_slice(&raw_dm[160..]);
        Ok(vec![c1, c2])
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum McepMcspDecryptDmReply {
    NeedMore,
    Accepted {
        sender_prefix: String,
        txt_type: u8,
        timestamp: u32,
        text: String,
    },
    Rejected {
        status: u8,
    },
}

/// Decodes reply payload of `OP 0x02 DECRYPT_DM` (`reply[0] == 0x0B`).
pub fn decode_mcep_mcsp_decrypt_dm_reply(reply: &[u8]) -> Option<McepMcspDecryptDmReply> {
    if reply.len() < 3 || reply[0] != MCEP_SUB_MCSP || reply[1] != MCEP_MCSP_OP_DECRYPT_DM {
        return None;
    }
    let status = reply[2];
    if status == MCEP_MCSP_DECRYPT_NEED_MORE {
        return Some(McepMcspDecryptDmReply::NeedMore);
    }
    if status != MCSP_INGEST_ACCEPTED {
        return Some(McepMcspDecryptDmReply::Rejected { status });
    }
    if reply.len() < 14 {
        return None;
    }
    let sender_prefix = to_hex(&reply[3..9]);
    let txt_type = reply[9];
    let timestamp = u32::from_le_bytes([reply[10], reply[11], reply[12], reply[13]]);
    let text = String::from_utf8_lossy(&reply[14..]).into_owned();
    Some(McepMcspDecryptDmReply::Accepted {
        sender_prefix,
        txt_type,
        timestamp,
        text,
    })
}

/// Builds body for `OP 0x03 LIVE_HASHES` (`[0x03, since_seq(4)]`).
pub fn encode_mcep_mcsp_live_hashes_req(since_seq: u32) -> Vec<u8> {
    let mut w = ByteWriter::new();
    w.u8(MCEP_MCSP_OP_LIVE_HASHES).u32(since_seq);
    w.into_bytes()
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McepMcspLiveHashesReply {
    pub truncated: bool,
    pub has_more: bool,
    pub head_seq: u32,
    pub first_seq: u32,
    pub hashes5: Vec<String>,
}

/// Decodes reply payload of `OP 0x03 LIVE_HASHES` (`reply[0] == 0x0B`).
pub fn decode_mcep_mcsp_live_hashes_reply(reply: &[u8]) -> Option<McepMcspLiveHashesReply> {
    if reply.len() < 12 || reply[0] != MCEP_SUB_MCSP || reply[1] != MCEP_MCSP_OP_LIVE_HASHES {
        return None;
    }
    let mut r = ByteReader::new(&reply[2..]);
    let flags = r.u8().ok()?;
    let head_seq = r.u32().ok()?;
    let first_seq = r.u32().ok()?;
    let count = r.u8().ok()? as usize;
    if r.remaining() < count * MCSP_INDEX_HASH_LEN {
        return None;
    }
    let mut hashes5 = Vec::with_capacity(count);
    for _ in 0..count {
        let slice = r.take_slice(MCSP_INDEX_HASH_LEN).ok()?;
        hashes5.push(to_hex(slice));
    }
    Some(McepMcspLiveHashesReply {
        truncated: (flags & 1) != 0,
        has_more: (flags & 2) != 0,
        head_seq,
        first_seq,
        hashes5,
    })
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McepMcspPush {
    pub peer_pub0: u8,
    pub plain: Vec<u8>,
}

/// Decodes an incoming `Frame::McrsPush { sub: 0x0B, payload }` (`payload = [0x0B, pub0, plain...]`).
pub fn decode_mcep_mcsp_push(payload: &[u8]) -> Option<McepMcspPush> {
    if payload.len() < 8 || payload[0] != MCEP_SUB_MCSP {
        return None;
    }
    Some(McepMcspPush {
        peer_pub0: payload[1],
        plain: payload[2..].to_vec(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::group::{decrypt_group_text_payload, group_text_payload, hashtag_secret};

    #[test]
    fn req_page_matches_rfc_vector_and_v23_reverse_max_age() {
        let req = McspReqPageInput {
            req_tag: 0xD4C3B2A1,
            flags: MCSP_FLAG_ZONE_DM | MCSP_FLAG_ZONE_GRP,
            max_items: 20,
            sess_id: 0x0042,
            page_seq: 1,
            epoch_id: 0x11223344,
            after_seq: 100,
            sub_ver: 1,
            frag_want: 0,
            ch_hashes: vec![0x11, 0x9C],
            max_age_s: 0,
            fetch_seqs: vec![],
        };
        let bytes = encode_mcsp_req_page(&req).unwrap();
        assert_eq!(
            bytes,
            vec![
                0xA1, 0xB2, 0xC3, 0xD4, 0x0A, 0x02, 0x03, 0x14, 0x42, 0x00, 0x01, 0x00, 0x44, 0x33,
                0x22, 0x11, 0x64, 0x00, 0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x11, 0x9C
            ]
        );

        let rev_req = McspReqPageInput {
            req_tag: 0x11223344,
            flags: MCSP_FLAG_ZONE_DM
                | MCSP_FLAG_ZONE_GRP
                | MCSP_FLAG_INDEX_ONLY
                | MCSP_FLAG_REVERSE
                | MCSP_FLAG_MAX_AGE,
            max_items: 23,
            sess_id: 0x0099,
            page_seq: 1,
            epoch_id: 0,
            after_seq: 0,
            sub_ver: 0,
            frag_want: 0,
            ch_hashes: vec![0x11, 0x22],
            max_age_s: 7200,
            fetch_seqs: vec![],
        };
        let rbytes = encode_mcsp_req_page(&rev_req).unwrap();
        assert_eq!(rbytes.len(), 30);
        assert_eq!(u32::from_le_bytes(rbytes[26..30].try_into().unwrap()), 7200);
    }

    #[test]
    fn decode_reverse_index_data_with_timestamps() {
        let mut plain = vec![0u8; 34];
        plain[0..4].copy_from_slice(&0x1201u32.to_le_bytes());
        plain[4] = RESP_MCSP_PAGE;
        plain[5] = MCSP_PROTO_VER;
        plain[6] = MCSP_STATUS_INDEX_DATA;
        plain[7] = 2; // 2 items
        plain[8..10].copy_from_slice(&0x1201u16.to_le_bytes());
        plain[10..12].copy_from_slice(&1u16.to_le_bytes());
        plain[12..16].copy_from_slice(&7u32.to_le_bytes());
        plain[16..20].copy_from_slice(&58u32.to_le_bytes()); // scan_end_seq
        plain[20..22].copy_from_slice(&10u16.to_le_bytes()); // snap_rem
        plain[22..26].copy_from_slice(&60u32.to_le_bytes()); // anchor_seq
        plain[26..30].copy_from_slice(&1770003600u32.to_le_bytes()); // newest_ts
        plain[30..34].copy_from_slice(&1770000000u32.to_le_bytes()); // oldest_ts
        // Item 0: delta=0 -> seq 60, hash AA BB CC DD EE
        plain.push(0);
        plain.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0xDD, 0xEE]);
        // Item 1: delta=2 -> seq 58, hash 11 22 33 44 55
        plain.push(2);
        plain.extend_from_slice(&[0x11, 0x22, 0x33, 0x44, 0x55]);

        let resp = decode_mcsp_resp_page(&plain, 0, true).unwrap();
        assert_eq!(resp.anchor_seq, Some(60));
        assert_eq!(resp.newest_ts, Some(1770003600));
        assert_eq!(resp.oldest_ts, Some(1770000000));
        assert_eq!(resp.snap_rem, 10);
        assert_eq!(resp.index_items.len(), 2);
        assert_eq!(resp.index_items[0].seq_id, 60);
        assert_eq!(resp.index_items[0].hash5, "aabbccddee");
        assert_eq!(resp.index_items[1].seq_id, 58);
        assert_eq!(resp.index_items[1].hash5, "1122334455");
    }

    #[test]
    fn group_decrypt_and_retroactive_hash5_roundtrip() {
        let secret = hashtag_secret("#test");
        let raw = group_text_payload(&secret, 1770500000, "Wan6", "Привет мир!");
        let dec = decrypt_group_text_payload(&secret, &raw).unwrap();
        assert_eq!(dec.timestamp, 1770500000);
        assert_eq!(dec.txt_type, 0);
        assert_eq!(dec.text, "Wan6: Привет мир!");

        let actual_h5 = mcsp_pkt_hash5_hex(PT_GRP_TXT, &raw);
        let retro = mcsp_group_msg_hashes5_hex(&secret, 1770500000, Some("Wan6"), "Привет мир!");
        assert!(retro.contains(&actual_h5));

        // Exact multiple of 16 bytes case: 5 + "A: " (3) + 8 = 16 bytes
        let raw16 = group_text_payload(&secret, 1770500001, "A", "12345678");
        let h16 = mcsp_pkt_hash5_hex(PT_GRP_TXT, &raw16);
        let retro16 = mcsp_group_msg_hashes5_hex(&secret, 1770500001, Some("A"), "12345678");
        assert!(retro16.contains(&h16));
        assert_eq!(retro16.len(), 2);
    }

    #[test]
    fn mcep_decrypt_dm_chunks_and_live_hashes() {
        let short_dm = vec![0x42u8; 68];
        let c_short = encode_mcep_mcsp_decrypt_dm_chunks(&short_dm).unwrap();
        assert_eq!(c_short.len(), 1);
        assert_eq!(c_short[0].len(), 3 + 68);

        let long_dm = vec![0x42u8; 180];
        let c_long = encode_mcep_mcsp_decrypt_dm_chunks(&long_dm).unwrap();
        assert_eq!(c_long.len(), 2);
        assert_eq!(c_long[0][1], 0);
        assert_eq!(c_long[0][2], 180);
        assert_eq!(c_long[0].len(), 163);
        assert_eq!(c_long[1][1], 160);
        assert_eq!(c_long[1][2], 180);
        assert_eq!(c_long[1].len(), 23);

        let mut lh_reply = vec![MCEP_SUB_MCSP, MCEP_MCSP_OP_LIVE_HASHES, 0x03];
        lh_reply.extend_from_slice(&50u32.to_le_bytes());
        lh_reply.extend_from_slice(&0u32.to_le_bytes());
        lh_reply.push(1);
        lh_reply.extend_from_slice(&[0xDE, 0xAD, 0xBE, 0xEF, 0x01]);
        let dec = decode_mcep_mcsp_live_hashes_reply(&lh_reply).unwrap();
        assert!(dec.truncated && dec.has_more);
        assert_eq!(dec.head_seq, 50);
        assert_eq!(dec.hashes5, vec!["deadbeef01".to_string()]);

        assert_eq!(
            decode_mcep_mcsp_decrypt_dm_reply(&[MCEP_SUB_MCSP, MCEP_MCSP_OP_DECRYPT_DM, MCEP_MCSP_DECRYPT_NEED_MORE]),
            Some(McepMcspDecryptDmReply::NeedMore)
        );
        assert_eq!(
            decode_mcep_mcsp_decrypt_dm_reply(&[MCEP_SUB_MCSP, MCEP_MCSP_OP_DECRYPT_DM, MCSP_INGEST_NO_KEY]),
            Some(McepMcspDecryptDmReply::Rejected { status: MCSP_INGEST_NO_KEY })
        );
        let mut dm_reply = vec![
            MCEP_SUB_MCSP,
            MCEP_MCSP_OP_DECRYPT_DM,
            MCSP_INGEST_ACCEPTED,
            0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
            0x00,
        ];
        dm_reply.extend_from_slice(&1770500000u32.to_le_bytes());
        dm_reply.extend_from_slice(b"hello");
        assert_eq!(
            decode_mcep_mcsp_decrypt_dm_reply(&dm_reply),
            Some(McepMcspDecryptDmReply::Accepted {
                sender_prefix: "223344556677".to_string(),
                txt_type: 0,
                timestamp: 1770500000,
                text: "hello".to_string(),
            })
        );
    }
}
