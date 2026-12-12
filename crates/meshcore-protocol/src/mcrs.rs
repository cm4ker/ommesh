//! The `meshcore-rs` extension protocol (`MCRS`, opcode `0x70`, push `0xE0`).

use serde::{Deserialize, Serialize};

use crate::bytes::{path_hash_count, ByteReader, ByteWriter, ProtocolError};
use crate::codes::{
    CMD_MCRS, MCRS_SUB_ACL_PAGE, MCRS_SUB_INFO, MCRS_SUB_PEER_DATA_WAITING,
    MCRS_SUB_SEND_PEER_DATA, MCRS_SUB_SYNC_PEER_DATA, PUB_KEY_PREFIX_SIZE, PUSH_MCRS,
};

pub const MCRS_VERSION: u8 = 3;
pub const MCRS_OPCODE: u8 = CMD_MCRS;
pub const MCRS_PUSH_OPCODE: u8 = PUSH_MCRS;
pub const MAX_PEER_DATA_LEN: usize = 150;

pub const SUB_INFO: u8 = MCRS_SUB_INFO;
pub const SUB_SEND_PEER_DATA: u8 = MCRS_SUB_SEND_PEER_DATA;
pub const SUB_SYNC_PEER_DATA: u8 = MCRS_SUB_SYNC_PEER_DATA;
pub const SUB_PEER_DATA_WAITING: u8 = MCRS_SUB_PEER_DATA_WAITING;
pub const SUB_ACL_PAGE: u8 = MCRS_SUB_ACL_PAGE;

// Capability bits.
pub const CAP_SCREEN: u32 = 1 << 0;
pub const CAP_LED: u32 = 1 << 1;
pub const CAP_BUZZER: u32 = 1 << 2;
pub const CAP_GPS: u32 = 1 << 3;
pub const CAP_WIFI: u32 = 1 << 4;
pub const CAP_FEM_LNA: u32 = 1 << 5;
pub const CAP_ADC_MULT: u32 = 1 << 6;
pub const CAP_OTA: u32 = 1 << 7;
pub const CAP_ROLLBACK: u32 = 1 << 8;
pub const CAP_TIME_SYNC: u32 = 1 << 9;
pub const CAP_SENSORS: u32 = 1 << 10;
pub const CAP_ROOM: u32 = 1 << 11;
pub const CAP_BLE_OTA: u32 = 1 << 12;
pub const CAP_WIFI_OTA: u32 = 1 << 13;
pub const CAP_POWERSAVING: u32 = 1 << 14;
pub const CAP_MQTT: u32 = 1 << 15;
pub const CAP_PEER_DATA: u32 = 1 << 16;
pub const CAP_ACL_PAGES: u32 = 1 << 17;

// Board identifiers.
pub const BOARD_HELTEC_V4: u8 = 1;
pub const BOARD_HELTEC_V3: u8 = 2;
pub const BOARD_XIAO_C6: u8 = 3;
pub const BOARD_T_ECHO: u8 = 4;
pub const BOARD_PRO_MICRO: u8 = 5;
pub const BOARD_HELTEC_PAPER: u8 = 6;
pub const BOARD_HELTEC_T114: u8 = 7;
pub const BOARD_T3S3: u8 = 8;
pub const BOARD_HELTEC_T096: u8 = 9;
pub const BOARD_HELTEC_MESH_POCKET: u8 = 10;

// Role identifiers.
pub const ROLE_REPEATER: u8 = 1;
pub const ROLE_COMPANION: u8 = 2;

const INFO_FIXED_LEN: usize = 13;
const MAX_PRODUCT_VERSION: usize = 31;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McrsInfo {
    pub version: u8,
    pub board: u8,
    pub role: u8,
    pub counter: u32,
    pub caps: u32,
    pub product_version: String,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerDataSent {
    pub flood: bool,
    pub ack_tag: u32,
    pub est_timeout_ms: u32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerDataFrame {
    pub snr: f64,
    pub sender_prefix: Vec<u8>,
    pub hops: Option<usize>,
    pub timestamp: u32,
    pub app_id: u16,
    pub payload: Vec<u8>,
}

pub fn is_meshcore_rs_version(firmware_version: Option<&str>) -> bool {
    firmware_version
        .map(|s| s.trim().ends_with("-rs"))
        .unwrap_or(false)
}

/// DEVICE_QUERY stores the product version in a fixed 20-byte field. Long
/// ommesh-fw local build names can fill it before the complete "-rs" marker.
/// This only permits a read-only INFO probe; the returned capabilities still
/// control which extension commands the client may use.
pub fn should_probe_mcrs_info(firmware_version: &str) -> bool {
    is_meshcore_rs_version(Some(firmware_version))
        || (firmware_version.len() == 20
            && firmware_version.strip_prefix("ommesh-fw ").is_some_and(|version| {
                version.as_bytes().first().is_some_and(u8::is_ascii_alphanumeric)
                    && version.bytes().all(|b| b.is_ascii_alphanumeric() || b"-_.+".contains(&b))
            }))
}

pub fn has_mcrs_version(info: Option<&McrsInfo>, min_version: u8) -> bool {
    info.map(|i| i.version >= min_version).unwrap_or(false)
}

pub fn has_mcrs_cap(info: Option<&McrsInfo>, mask: u32) -> bool {
    info.map(|i| (i.caps & mask) == mask).unwrap_or(false)
}

pub fn mcrs_board_name(board: u8) -> Option<&'static str> {
    Some(match board {
        BOARD_HELTEC_V4 => "heltec-v4",
        BOARD_HELTEC_V3 => "heltec-v3",
        BOARD_XIAO_C6 => "xiao-c6",
        BOARD_T_ECHO => "t-echo",
        BOARD_PRO_MICRO => "promicro",
        BOARD_HELTEC_PAPER => "heltec-paper",
        BOARD_HELTEC_T114 => "heltec-t114",
        BOARD_T3S3 => "t3s3",
        BOARD_HELTEC_T096 => "heltec-t096",
        BOARD_HELTEC_MESH_POCKET => "heltec-mesh-pocket",
        _ => return None,
    })
}

pub fn mcrs_role_name(role: u8) -> Option<&'static str> {
    Some(match role {
        ROLE_REPEATER => "repeater",
        ROLE_COMPANION => "companion",
        _ => return None,
    })
}

pub fn read_mcrs_info(data: &[u8]) -> Option<McrsInfo> {
    if data.len() < INFO_FIXED_LEN || data[0] != SUB_INFO {
        return None;
    }
    let mut r = ByteReader::new(data);
    r.skip(1).ok()?;
    let version = r.u8().ok()?;
    let board = r.u8().ok()?;
    let role = r.u8().ok()?;
    let counter = r.u32().ok()?;
    let caps = r.u32().ok()?;
    let vlen = r.u8().ok()? as usize;
    if vlen > MAX_PRODUCT_VERSION || r.remaining() < vlen {
        return None;
    }
    let raw_ver = r.take_slice(vlen).ok()?;
    let product_version = String::from_utf8_lossy(raw_ver).into_owned();
    Some(McrsInfo {
        version,
        board,
        role,
        counter,
        caps,
        product_version,
    })
}

pub fn encode_send_peer_data_body(
    recipient_prefix: &[u8],
    app_id: u16,
    payload: &[u8],
    attempt: u8,
    timestamp: u32,
) -> Result<Vec<u8>, ProtocolError> {
    if recipient_prefix.len() < PUB_KEY_PREFIX_SIZE {
        return Err(ProtocolError(format!(
            "recipient prefix must be at least {PUB_KEY_PREFIX_SIZE} bytes"
        )));
    }
    if app_id == 0 {
        return Err(ProtocolError(format!("appId must be 1..65535, got {app_id}")));
    }
    if payload.len() > MAX_PEER_DATA_LEN {
        return Err(ProtocolError(format!(
            "peer data payload is {} bytes; max is {MAX_PEER_DATA_LEN}",
            payload.len()
        )));
    }
    let mut w = ByteWriter::new();
    w.u8(attempt)
        .u32(timestamp)
        .bytes(&recipient_prefix[..PUB_KEY_PREFIX_SIZE])
        .u16(app_id)
        .bytes(payload);
    Ok(w.into_bytes())
}

pub fn read_peer_data_sent(data: &[u8]) -> Option<PeerDataSent> {
    if data.len() < 10 || data[0] != SUB_SEND_PEER_DATA {
        return None;
    }
    let mut r = ByteReader::new(data);
    r.skip(1).ok()?;
    Some(PeerDataSent {
        flood: r.u8().ok()? == 1,
        ack_tag: r.u32().ok()?,
        est_timeout_ms: r.u32().ok()?,
    })
}

pub fn read_peer_data_frame(data: &[u8]) -> Option<PeerDataFrame> {
    if data.len() < 16 || data[0] != SUB_SYNC_PEER_DATA {
        return None;
    }
    let mut r = ByteReader::new(data);
    r.skip(1).ok()?;
    let snr = r.i8().ok()? as f64 / 4.0;
    let sender_prefix = r.take(PUB_KEY_PREFIX_SIZE).ok()?;
    let raw_path_len = r.u8().ok()?;
    let hops = if raw_path_len == 0xff {
        None
    } else {
        Some(path_hash_count(raw_path_len))
    };
    let timestamp = r.u32().ok()?;
    let app_id = r.u16().ok()?;
    let length = r.u8().ok()? as usize;
    if app_id == 0 || length > MAX_PEER_DATA_LEN || r.remaining() < length {
        return None;
    }
    let payload = r.take(length).ok()?;
    Some(PeerDataFrame {
        snr,
        sender_prefix,
        hops,
        timestamp,
        app_id,
        payload,
    })
}
