//! MeshCore Extension Protocol (`MCEP` v4, formerly `MCRS` v1..v3; opcode `0x70`, push `0xE0`).

use serde::{Deserialize, Serialize};

use crate::bytes::{path_hash_count, ByteReader, ByteWriter, ProtocolError};
use crate::codes::{
    CMD_MCRS, MCRS_SUB_ACL_PAGE, MCRS_SUB_INFO, MCRS_SUB_PEER_DATA_WAITING,
    MCRS_SUB_SEND_PEER_DATA, MCRS_SUB_SYNC_PEER_DATA, PUB_KEY_PREFIX_SIZE, PUSH_MCRS,
};

pub const MCEP_VERSION: u8 = 4;
pub const MCRS_VERSION: u8 = MCEP_VERSION;
pub const MCEP_OPCODE: u8 = CMD_MCRS;
pub const MCRS_OPCODE: u8 = CMD_MCRS;
pub const MCEP_PUSH_OPCODE: u8 = PUSH_MCRS;
pub const MCRS_PUSH_OPCODE: u8 = PUSH_MCRS;
pub const MAX_PEER_DATA_LEN: usize = 150;

pub const SUB_INFO: u8 = MCRS_SUB_INFO;
pub const SUB_SEND_PEER_DATA: u8 = MCRS_SUB_SEND_PEER_DATA;
pub const SUB_SYNC_PEER_DATA: u8 = MCRS_SUB_SYNC_PEER_DATA;
pub const SUB_PEER_DATA_WAITING: u8 = MCRS_SUB_PEER_DATA_WAITING;
pub const SUB_ACL_PAGE: u8 = MCRS_SUB_ACL_PAGE;
pub const SUB_ALERT_FOCUS: u8 = 0x07;

pub const SUB_TX_QUEUE: u8 = 0x09;
pub const SUB_TX_QUEUE_SEND: u8 = 0x0A;
pub const SUB_MCSP: u8 = 0x0B;
pub const TX_QUEUE_WAITING: u8 = 1;
pub const TX_QUEUE_SENT: u8 = 2;
pub const TX_QUEUE_EXPIRED: u8 = 3;
pub const TX_QUEUE_FAILED: u8 = 4;

// MCEP v4 versioned feature IDs: (u8 id, u8 version) pairs in SUB_INFO.
pub const FEAT_SCREEN: u8 = 0x01;
pub const FEAT_LED: u8 = 0x02;
pub const FEAT_GPS: u8 = 0x03;
pub const FEAT_WIFI: u8 = 0x04;
pub const FEAT_FEM_LNA: u8 = 0x05;
pub const FEAT_ADC_MULT: u8 = 0x06;
pub const FEAT_OTA: u8 = 0x07;
pub const FEAT_ROLLBACK: u8 = 0x08;
pub const FEAT_TIME_SYNC: u8 = 0x09;
pub const FEAT_SENSORS: u8 = 0x0A;
pub const FEAT_ROOM: u8 = 0x0B;
pub const FEAT_BLE_OTA: u8 = 0x0C;
pub const FEAT_WIFI_OTA: u8 = 0x0D;
pub const FEAT_POWERSAVING: u8 = 0x0E;
pub const FEAT_MQTT: u8 = 0x0F;
pub const FEAT_PEER_DATA: u8 = 0x10;
pub const FEAT_ACL_PAGES: u8 = 0x11;
pub const FEAT_ALERTS: u8 = 0x12;
pub const FEAT_ALERT_PIEZO: u8 = 0x13;
pub const FEAT_ALERT_EXT_LED: u8 = 0x14;
pub const FEAT_ALERT_FOCUS: u8 = 0x15;
pub const FEAT_ALERT_REMINDER: u8 = 0x16;
pub const FEAT_TX_QUEUE: u8 = 0x17;
pub const FEAT_SPOOLER: u8 = 0x18;
pub const FEAT_SPOOLER_CLIENT: u8 = 0x19;

// Legacy MCRS v1..v3 capability bits (synthesized from MCEP v4 features for old callers).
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

const INFO_V3_FIXED_LEN: usize = 13;
const INFO_V4_FIXED_LEN: usize = 10;
const MAX_PRODUCT_VERSION: usize = 31;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McepFeature {
    pub id: u8,
    pub version: u8,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McrsInfo {
    pub version: u8,
    pub board: u8,
    pub role: u8,
    pub counter: u32,
    pub caps: u32,
    pub product_version: String,
    #[serde(default)]
    pub features: Vec<McepFeature>,
}

pub type McepInfo = McrsInfo;

impl McrsInfo {
    pub fn feature_version(&self, id: u8) -> Option<u8> {
        self.features.iter().find(|f| f.id == id).map(|f| f.version)
    }

    pub fn has_feature(&self, id: u8, min_version: u8) -> bool {
        self.feature_version(id).is_some_and(|v| v >= min_version)
    }
}

pub fn features_from_legacy_caps(caps: u32) -> Vec<McepFeature> {
    const MAP: &[(u32, u8)] = &[
        (CAP_SCREEN, FEAT_SCREEN),
        (CAP_LED, FEAT_LED),
        (CAP_GPS, FEAT_GPS),
        (CAP_WIFI, FEAT_WIFI),
        (CAP_FEM_LNA, FEAT_FEM_LNA),
        (CAP_ADC_MULT, FEAT_ADC_MULT),
        (CAP_OTA, FEAT_OTA),
        (CAP_ROLLBACK, FEAT_ROLLBACK),
        (CAP_TIME_SYNC, FEAT_TIME_SYNC),
        (CAP_SENSORS, FEAT_SENSORS),
        (CAP_ROOM, FEAT_ROOM),
        (CAP_BLE_OTA, FEAT_BLE_OTA),
        (CAP_WIFI_OTA, FEAT_WIFI_OTA),
        (CAP_POWERSAVING, FEAT_POWERSAVING),
        (CAP_MQTT, FEAT_MQTT),
        (CAP_PEER_DATA, FEAT_PEER_DATA),
        (CAP_ACL_PAGES, FEAT_ACL_PAGES),
        (1 << 18, FEAT_ALERTS),
        (1 << 20, FEAT_ALERT_PIEZO),
        (1 << 19, FEAT_ALERT_EXT_LED),
        (1 << 21, FEAT_ALERT_FOCUS),
        (1 << 24, FEAT_ALERT_REMINDER),
    ];
    let mut out = Vec::new();
    for &(bit, id) in MAP {
        if caps & bit != 0 {
            out.push(McepFeature { id, version: 1 });
        }
    }
    out
}

pub fn legacy_caps_from_features(features: &[McepFeature]) -> u32 {
    let mut caps = 0u32;
    for f in features {
        if f.version == 0 {
            continue;
        }
        caps |= match f.id {
            FEAT_SCREEN => CAP_SCREEN,
            FEAT_LED => CAP_LED,
            FEAT_GPS => CAP_GPS,
            FEAT_WIFI => CAP_WIFI,
            FEAT_FEM_LNA => CAP_FEM_LNA,
            FEAT_ADC_MULT => CAP_ADC_MULT,
            FEAT_OTA => CAP_OTA,
            FEAT_ROLLBACK => CAP_ROLLBACK,
            FEAT_TIME_SYNC => CAP_TIME_SYNC,
            FEAT_SENSORS => CAP_SENSORS,
            FEAT_ROOM => CAP_ROOM,
            FEAT_BLE_OTA => CAP_BLE_OTA,
            FEAT_WIFI_OTA => CAP_WIFI_OTA,
            FEAT_POWERSAVING => CAP_POWERSAVING,
            FEAT_MQTT => CAP_MQTT,
            FEAT_PEER_DATA => CAP_PEER_DATA,
            FEAT_ACL_PAGES => CAP_ACL_PAGES,
            FEAT_ALERTS => 1 << 18,
            FEAT_ALERT_EXT_LED => 1 << 19,
            FEAT_ALERT_PIEZO => 1 << 20,
            FEAT_ALERT_FOCUS => 1 << 21,
            FEAT_ALERT_REMINDER => 1 << 24,
            _ => 0,
        };
    }
    caps
}

pub fn feature_version(info: Option<&McrsInfo>, id: u8) -> Option<u8> {
    info.and_then(|i| i.feature_version(id))
}

pub fn has_feature(info: Option<&McrsInfo>, id: u8, min_version: u8) -> bool {
    info.is_some_and(|i| i.has_feature(id, min_version))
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

/// Recognizes firmware version strings from `ommesh-fw` (`ommesh-fw ...`)
/// and legacy `meshcore-rs` (`...-rs`) builds that speak the MCEP/MCRS
/// extension protocol (`0x70`).
pub fn is_meshcore_rs_version(firmware_version: Option<&str>) -> bool {
    firmware_version
        .map(|s| {
            let trimmed = s.trim();
            if trimmed.ends_with("-rs") {
                return true;
            }
            let lower = trimmed.to_ascii_lowercase();
            lower == "ommesh-fw"
                || lower.starts_with("ommesh-fw ")
                || lower.starts_with("ommesh-fw-")
        })
        .unwrap_or(false)
}

/// Returns whether a `DEVICE_QUERY` firmware version string warrants a
/// read-only MCEP/MCRS `SUB_INFO` (`0x70 0x00`) probe. Upstream C++ MeshCore
/// firmware is never probed; the returned capabilities/features still control
/// which extension commands the client may use.
pub fn should_probe_mcrs_info(firmware_version: &str) -> bool {
    is_meshcore_rs_version(Some(firmware_version))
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
    if data.len() < INFO_V4_FIXED_LEN || data[0] != SUB_INFO {
        return None;
    }
    let mut r = ByteReader::new(data);
    r.skip(1).ok()?;
    let version = r.u8().ok()?;
    let board = r.u8().ok()?;
    let role = r.u8().ok()?;
    let counter = r.u32().ok()?;
    if version >= 4 {
        let vlen = r.u8().ok()? as usize;
        if vlen > MAX_PRODUCT_VERSION || r.remaining() < vlen + 1 {
            return None;
        }
        let raw_ver = r.take_slice(vlen).ok()?;
        let product_version = String::from_utf8_lossy(raw_ver).into_owned();
        let fcnt = r.u8().ok()? as usize;
        if r.remaining() < fcnt * 2 {
            return None;
        }
        let mut features = Vec::with_capacity(fcnt);
        for _ in 0..fcnt {
            let id = r.u8().ok()?;
            let fver = r.u8().ok()?;
            features.push(McepFeature { id, version: fver });
        }
        let caps = legacy_caps_from_features(&features);
        return Some(McrsInfo {
            version,
            board,
            role,
            counter,
            caps,
            product_version,
            features,
        });
    }
    if data.len() < INFO_V3_FIXED_LEN {
        return None;
    }
    let caps = r.u32().ok()?;
    let vlen = r.u8().ok()? as usize;
    if vlen > MAX_PRODUCT_VERSION || r.remaining() < vlen {
        return None;
    }
    let raw_ver = r.take_slice(vlen).ok()?;
    let product_version = String::from_utf8_lossy(raw_ver).into_owned();
    let features = features_from_legacy_caps(caps);
    Some(McrsInfo {
        version,
        board,
        role,
        counter,
        caps,
        product_version,
        features,
    })
}

pub fn read_mcep_info(data: &[u8]) -> Option<McepInfo> {
    read_mcrs_info(data)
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

/// Repeater offline message archive (`MCSP` v2.1 Spooler) snapshot from `spooler stats`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SpoolerStats {
    pub enabled: bool,
    pub mode: String,
    pub epoch: u32,
    pub dm: u32,
    pub grp: u32,
    pub served: u32,
    pub ttl_h: u32,
    pub fill_pct: u32,
    pub needs_format: bool,
    pub timesync: bool,
}

/// Repeater `get spooler` reply (`> on (public)`, `> off (acl)`, `> off (needs_format)`).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SpoolerState {
    pub enabled: bool,
    pub mode: String,
    pub needs_format: bool,
}

/// Companion `catchup status` reply (`> act=1 pg=2 ram=10 fl=10 gap=0 def=0 rx=7 rem=5`).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CatchupStatus {
    pub active: bool,
    pub page: u32,
    pub ram: u32,
    pub flash: u32,
    pub gap: bool,
    pub deferred: u32,
    pub rx_items: u32,
    pub remaining: u32,
}

fn strip_cli_prefix(raw: &str) -> &str {
    let trimmed = raw.trim();
    trimmed.strip_prefix('>').map(str::trim).unwrap_or(trimmed)
}

/// Parses a repeater's `spooler stats` output.
pub fn parse_spooler_stats(raw: &str) -> Option<SpoolerStats> {
    let body = strip_cli_prefix(raw);
    let mut enabled: Option<bool> = None;
    let mut mode = "public".to_string();
    let mut epoch = 0u32;
    let mut dm = 0u32;
    let mut grp = 0u32;
    let mut served = 0u32;
    let mut ttl_h = 72u32;
    let mut fill_pct = 0u32;
    let mut needs_format = false;
    let mut timesync = false;
    for tok in body.split_whitespace() {
        let Some((k, v)) = tok.split_once('=') else {
            continue;
        };
        match k {
            "en" => enabled = Some(v == "1" || v.eq_ignore_ascii_case("true")),
            "mode" => {
                mode = if v.eq_ignore_ascii_case("acl") {
                    "acl".to_string()
                } else {
                    "public".to_string()
                };
            }
            "ep" => epoch = v.parse().ok()?,
            "dm" => dm = v.parse().ok()?,
            "grp" => grp = v.parse().ok()?,
            "srv" => served = v.parse().ok()?,
            "ttl" => ttl_h = v.parse().unwrap_or(ttl_h),
            "fill" => fill_pct = v.parse::<u32>().unwrap_or(0).min(100),
            "nf" => needs_format = v == "1" || v.eq_ignore_ascii_case("true"),
            "ts" => timesync = v == "1" || v.eq_ignore_ascii_case("true"),
            _ => {}
        }
    }
    Some(SpoolerStats {
        enabled: enabled?,
        mode,
        epoch,
        dm,
        grp,
        served,
        ttl_h,
        fill_pct,
        needs_format,
        timesync,
    })
}

/// Parses a repeater's `get spooler` output.
pub fn parse_spooler_state(raw: &str) -> Option<SpoolerState> {
    let body = strip_cli_prefix(raw);
    let lower = body.to_ascii_lowercase();
    let enabled = if lower.starts_with("on") {
        true
    } else if lower.starts_with("off") {
        false
    } else {
        return None;
    };
    let needs_format = lower.contains("needs_format");
    let mode = if lower.contains("acl") {
        "acl".to_string()
    } else {
        "public".to_string()
    };
    Some(SpoolerState {
        enabled,
        mode,
        needs_format,
    })
}

/// Parses a repeater's `spooler acl list` output (`> acl=2 aabbccddeeff 112233445566`).
pub fn parse_spooler_acl(raw: &str) -> Option<Vec<String>> {
    let body = strip_cli_prefix(raw);
    let mut tokens = body.split_whitespace();
    let first = tokens.next()?;
    let count_str = first.strip_prefix("acl=")?;
    let _count: usize = count_str.parse().ok()?;
    let mut out = Vec::new();
    for tok in tokens {
        let low = tok.to_ascii_lowercase();
        if low.len() >= 12 && low.bytes().all(|b| b.is_ascii_hexdigit()) {
            out.push(low);
        }
    }
    Some(out)
}

/// Parses a companion's `catchup status` output.
pub fn parse_catchup_status(raw: &str) -> Option<CatchupStatus> {
    let body = strip_cli_prefix(raw);
    let mut active: Option<bool> = None;
    let mut page = 0u32;
    let mut ram = 0u32;
    let mut flash = 0u32;
    let mut gap = false;
    let mut deferred = 0u32;
    let mut rx_items = 0u32;
    let mut remaining = 0u32;
    for tok in body.split_whitespace() {
        let Some((k, v)) = tok.split_once('=') else {
            continue;
        };
        match k {
            "act" => active = Some(v == "1" || v.eq_ignore_ascii_case("true")),
            "pg" => page = v.parse().unwrap_or(0),
            "ram" => ram = v.parse().unwrap_or(0),
            "fl" => flash = v.parse().unwrap_or(0),
            "gap" => gap = v != "0" && !v.eq_ignore_ascii_case("false"),
            "def" => deferred = v.parse().unwrap_or(0),
            "rx" => rx_items = v.parse().unwrap_or(0),
            "rem" => remaining = v.parse().unwrap_or(0),
            _ => {}
        }
    }
    Some(CatchupStatus {
        active: active?,
        page,
        ram,
        flash,
        gap,
        deferred,
        rx_items,
        remaining,
    })
}

#[cfg(test)]
mod spooler_tests {
    use super::*;

    #[test]
    fn parses_spooler_stats_full_and_legacy() {
        let full = parse_spooler_stats("> en=1 mode=acl ep=3 dm=31 grp=11 srv=94 ttl=48 fill=18 nf=0 ts=1").unwrap();
        assert_eq!(
            full,
            SpoolerStats {
                enabled: true,
                mode: "acl".to_string(),
                epoch: 3,
                dm: 31,
                grp: 11,
                served: 94,
                ttl_h: 48,
                fill_pct: 18,
                needs_format: false,
                timesync: true,
            }
        );
        let legacy = parse_spooler_stats("> en=0 mode=pub ep=1 dm=0 grp=0 srv=0").unwrap();
        assert!(!legacy.enabled);
        assert_eq!(legacy.mode, "public");
        assert_eq!(legacy.ttl_h, 72);
        assert!(parse_spooler_stats("ERR: unknown").is_none());
    }

    #[test]
    fn parses_spooler_state_and_acl() {
        assert_eq!(
            parse_spooler_state("> off (needs_format)").unwrap(),
            SpoolerState { enabled: false, mode: "public".to_string(), needs_format: true }
        );
        assert_eq!(
            parse_spooler_state("> on (acl)").unwrap(),
            SpoolerState { enabled: true, mode: "acl".to_string(), needs_format: false }
        );
        assert_eq!(
            parse_spooler_acl("> acl=2 AABBCCDDEEFF 112233445566").unwrap(),
            vec!["aabbccddeeff".to_string(), "112233445566".to_string()]
        );
        assert_eq!(parse_spooler_acl("> acl=0").unwrap(), Vec::<String>::new());
    }

    #[test]
    fn parses_catchup_status() {
        let st = parse_catchup_status("> act=1 pg=2 ram=10 fl=10 gap=1 def=2 rx=7 rem=5").unwrap();
        assert_eq!(
            st,
            CatchupStatus {
                active: true,
                page: 2,
                ram: 10,
                flash: 10,
                gap: true,
                deferred: 2,
                rx_items: 7,
                remaining: 5,
            }
        );
        assert!(parse_catchup_status("Unknown command").is_none());
    }
}
