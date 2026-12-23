//! Peer-to-peer relay frames between two apps sharing one radio through a phone.

use serde::{Deserialize, Serialize};

use crate::bytes::{from_hex, path_byte_length, path_hash_count, to_hex, ProtocolError};
use crate::codes::{
    KEEP_META, KEEP_MIRRORS, MAX_FRAME_SIZE, MAX_PATH_SIZE, PEER, PEER_ENTRY, PEER_KEEP,
    PEER_SAVED, PUB_KEY_PREFIX_SIZE,
};

pub const READ_MARK_PREFIX: &str = "r:";
pub const SETTING_PREFIX: &str = "s:";
pub const ECHO_PREFIX: &str = "e:";
pub const DELIVERY_PREFIX: &str = "d:";

const META_VALUE_VERSION: u8 = 1;
const DELIVERY_FLAG_FLOOD: u8 = 1 << 0;
const DELIVERY_FLAG_HAS_ROUTE: u8 = 1 << 1;
const DELIVERY_FLAG_DELIVERED: u8 = 1 << 2;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PeerSide {
    Phone,
    Computer,
}

pub fn peer_keep() -> Vec<u8> {
    vec![PEER, PEER_KEEP, KEEP_MIRRORS | KEEP_META]
}

pub fn peer_saved(n: u32, m: u32) -> Vec<u8> {
    peer_saved_meta(n, m, 0)
}

/// Reports durably saved messages (`n`), mirrors (`m`), and when non-zero, `e:`/`d:` meta entries (`k`).
/// Omitting `k` while it is zero keeps the 10-byte wire shape for older relays and idle sessions.
pub fn peer_saved_meta(n: u32, m: u32, k: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(if k > 0 { 14 } else { 10 });
    out.push(PEER);
    out.push(PEER_SAVED);
    out.extend_from_slice(&n.to_le_bytes());
    out.extend_from_slice(&m.to_le_bytes());
    if k > 0 {
        out.extend_from_slice(&k.to_le_bytes());
    }
    out
}

pub fn peer_entry(key: &str, value: &[u8]) -> Result<Vec<u8>, ProtocolError> {
    let name = key.as_bytes();
    if name.len() > 255 {
        return Err(ProtocolError(format!(
            "an entry's key is {} bytes, longer than 255",
            name.len()
        )));
    }
    let mut out = Vec::with_capacity(3 + name.len() + value.len());
    out.push(PEER);
    out.push(PEER_ENTRY);
    out.push(name.len() as u8);
    out.extend_from_slice(name);
    out.extend_from_slice(value);
    Ok(out)
}

/// Whether a `PEER_ENTRY` key carries per-message telemetry (`e:` echoes or `d:` DM delivery),
/// kept in its own relay bucket so busy chats never crowd out settings or read marks.
pub fn is_meta_entry_key(key: &str) -> bool {
    key.starts_with(ECHO_PREFIX) || key.starts_with(DELIVERY_PREFIX)
}

/// Maximum payload bytes available for a `PEER_ENTRY` with `key` inside `MAX_FRAME_SIZE`.
pub fn peer_entry_max_value_len(key: &str) -> usize {
    MAX_FRAME_SIZE.saturating_sub(3 + key.len())
}

/// Compacts a conversation id for per-message peer keys: `c:<64hex>` becomes `c:<12hex>` so
/// contact keys do not consume half of a 176-byte frame.
pub fn short_conversation(conversation: &str) -> String {
    let lower = conversation.to_ascii_lowercase();
    let max_contact_len = 2 + PUB_KEY_PREFIX_SIZE * 2;
    if lower.starts_with("c:") && lower.len() > max_contact_len {
        lower[..max_contact_len].to_string()
    } else {
        lower
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReadMark {
    pub timestamp: u32,
    pub hash: u32,
}

pub fn read_mark_value(mark: ReadMark) -> [u8; 8] {
    let mut out = [0u8; 8];
    out[..4].copy_from_slice(&mark.timestamp.to_le_bytes());
    out[4..8].copy_from_slice(&mark.hash.to_le_bytes());
    out
}

pub fn read_mark_of(value: &[u8]) -> Option<ReadMark> {
    if value.len() < 8 {
        return None;
    }
    Some(ReadMark {
        timestamp: u32::from_le_bytes([value[0], value[1], value[2], value[3]]),
        hash: u32::from_le_bytes([value[4], value[5], value[6], value[7]]),
    })
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerEchoKey {
    pub outgoing: bool,
    pub conversation: String,
    pub timestamp: u32,
    pub hash: u32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerEcho {
    pub path: Vec<String>,
    pub snr: f64,
}

pub fn echo_entry_key(outgoing: bool, conversation: &str, timestamp: u32, hash: u32) -> String {
    let dir = if outgoing { 'o' } else { 'i' };
    let conv = short_conversation(conversation);
    format!("{ECHO_PREFIX}{dir}:{conv}:{timestamp:x}:{hash:x}")
}

pub fn parse_echo_key(key: &str) -> Option<PeerEchoKey> {
    let rest = key.strip_prefix(ECHO_PREFIX)?;
    let (dir, rest) = rest.split_once(':')?;
    let outgoing = match dir {
        "o" => true,
        "i" => false,
        _ => return None,
    };
    let (rest, hash_hex) = rest.rsplit_once(':')?;
    let (conv, ts_hex) = rest.rsplit_once(':')?;
    if conv.is_empty() {
        return None;
    }
    Some(PeerEchoKey {
        outgoing,
        conversation: conv.to_string(),
        timestamp: u32::from_str_radix(ts_hex, 16).ok()?,
        hash: u32::from_str_radix(hash_hex, 16).ok()?,
    })
}

fn encode_path(path: &[String]) -> Option<(u8, Vec<u8>)> {
    if path.is_empty() {
        return Some((0, Vec::new()));
    }
    if path.len() > 63 {
        return None;
    }
    let hex_len = path[0].len();
    if !matches!(hex_len, 2 | 4 | 6 | 8) {
        return None;
    }
    let hash_size = hex_len / 2;
    let total_bytes = path.len() * hash_size;
    if total_bytes > MAX_PATH_SIZE {
        return None;
    }
    let mut bytes = Vec::with_capacity(total_bytes);
    for hop in path {
        if hop.len() != hex_len {
            return None;
        }
        bytes.extend_from_slice(&from_hex(hop).ok()?);
    }
    let path_len = (((hash_size - 1) as u8) << 6) | (path.len() as u8);
    Some((path_len, bytes))
}

fn decode_path(bytes: &[u8], pos: &mut usize) -> Option<Vec<String>> {
    let &path_len = bytes.get(*pos)?;
    *pos += 1;
    let count = path_hash_count(path_len);
    let size = ((path_len >> 6) as usize) + 1;
    let byte_len = path_byte_length(path_len);
    if byte_len > MAX_PATH_SIZE || *pos + byte_len > bytes.len() {
        return None;
    }
    let mut path = Vec::with_capacity(count);
    for i in 0..count {
        let start = *pos + i * size;
        path.push(to_hex(&bytes[start..start + size]));
    }
    *pos += byte_len;
    Some(path)
}

/// Packs message echoes into at most `max_bytes`, preserving arrival order when everything fits.
/// If a heavily repeated message overflows the budget, 1-hop direct repeaters are kept first so
/// "who heard you" stays intact.
pub fn echo_entry_value(echoes: &[PeerEcho], max_bytes: usize) -> Vec<u8> {
    if echoes.is_empty() || max_bytes < 3 {
        return Vec::new();
    }
    let mut encoded: Vec<(usize, u8, u8, Vec<u8>)> = Vec::with_capacity(echoes.len());
    let mut total_bytes = 1usize;
    for echo in echoes {
        let Some((path_len, path_bytes)) = encode_path(&echo.path) else {
            continue;
        };
        let snr_q4 = (echo.snr * 4.0).round().clamp(-128.0, 127.0) as i8 as u8;
        total_bytes += 2 + path_bytes.len();
        encoded.push((echo.path.len(), snr_q4, path_len, path_bytes));
    }
    if encoded.is_empty() {
        return Vec::new();
    }
    let mut out = Vec::with_capacity(total_bytes.min(max_bytes));
    out.push(META_VALUE_VERSION);
    if total_bytes <= max_bytes {
        for (_, snr_q4, path_len, path_bytes) in encoded {
            out.push(snr_q4);
            out.push(path_len);
            out.extend_from_slice(&path_bytes);
        }
    } else {
        for pass_direct in [true, false] {
            for (hops, snr_q4, path_len, path_bytes) in &encoded {
                if (*hops == 1) != pass_direct {
                    continue;
                }
                if out.len() + 2 + path_bytes.len() > max_bytes {
                    continue;
                }
                out.push(*snr_q4);
                out.push(*path_len);
                out.extend_from_slice(path_bytes);
            }
        }
    }
    if out.len() <= 1 {
        Vec::new()
    } else {
        out
    }
}

pub fn echoes_of(value: &[u8]) -> Option<Vec<PeerEcho>> {
    if value.len() < 3 || value[0] != META_VALUE_VERSION {
        return None;
    }
    let mut pos = 1;
    let mut out = Vec::new();
    while pos < value.len() {
        let snr_q4 = *value.get(pos)? as i8;
        pos += 1;
        let path = decode_path(value, &mut pos)?;
        out.push(PeerEcho {
            path,
            snr: f64::from(snr_q4) / 4.0,
        });
    }
    if out.is_empty() {
        None
    } else {
        Some(out)
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerDeliveryKey {
    pub conversation: String,
    pub timestamp: u32,
    pub hash: u32,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerDelivery {
    pub delivered: bool,
    pub flood: bool,
    pub round_trip_ms: Option<u32>,
    pub route: Option<Vec<String>>,
}

pub fn delivery_entry_key(conversation: &str, timestamp: u32, hash: u32) -> String {
    let conv = short_conversation(conversation);
    format!("{DELIVERY_PREFIX}{conv}:{timestamp:x}:{hash:x}")
}

pub fn parse_delivery_key(key: &str) -> Option<PeerDeliveryKey> {
    let rest = key.strip_prefix(DELIVERY_PREFIX)?;
    let (rest, hash_hex) = rest.rsplit_once(':')?;
    let (conv, ts_hex) = rest.rsplit_once(':')?;
    if conv.is_empty() {
        return None;
    }
    Some(PeerDeliveryKey {
        conversation: conv.to_string(),
        timestamp: u32::from_str_radix(ts_hex, 16).ok()?,
        hash: u32::from_str_radix(hash_hex, 16).ok()?,
    })
}

pub fn delivery_entry_value(delivery: &PeerDelivery) -> Vec<u8> {
    let encoded_route = delivery.route.as_deref().and_then(encode_path);
    let mut flags = 0u8;
    if delivery.flood {
        flags |= DELIVERY_FLAG_FLOOD;
    }
    if encoded_route.is_some() {
        flags |= DELIVERY_FLAG_HAS_ROUTE;
    }
    if delivery.delivered {
        flags |= DELIVERY_FLAG_DELIVERED;
    }
    let rtt = delivery.round_trip_ms.unwrap_or(0);
    let mut out = Vec::with_capacity(7 + encoded_route.as_ref().map_or(0, |(_, b)| b.len()));
    out.push(META_VALUE_VERSION);
    out.push(flags);
    out.extend_from_slice(&rtt.to_le_bytes());
    if let Some((path_len, path_bytes)) = encoded_route {
        out.push(path_len);
        out.extend_from_slice(&path_bytes);
    }
    out
}

pub fn delivery_of(value: &[u8]) -> Option<PeerDelivery> {
    if value.len() < 6 || value[0] != META_VALUE_VERSION {
        return None;
    }
    let flags = value[1];
    let flood = flags & DELIVERY_FLAG_FLOOD != 0;
    let has_route = flags & DELIVERY_FLAG_HAS_ROUTE != 0;
    let delivered = flags & DELIVERY_FLAG_DELIVERED != 0;
    let raw_rtt = u32::from_le_bytes([value[2], value[3], value[4], value[5]]);
    let round_trip_ms = if raw_rtt > 0 { Some(raw_rtt) } else { None };
    let mut pos = 6;
    let route = if has_route {
        Some(decode_path(value, &mut pos)?)
    } else {
        None
    };
    if pos != value.len() {
        return None;
    }
    Some(PeerDelivery {
        delivered,
        flood,
        round_trip_ms,
        route,
    })
}

/// FNV-1a 32-bit over UTF-8 bytes.
pub fn text_hash(text: &str) -> u32 {
    let mut hash: u32 = 0x811c_9dc5;
    for &byte in text.as_bytes() {
        hash ^= byte as u32;
        hash = hash.wrapping_mul(0x0100_0193);
    }
    hash
}
