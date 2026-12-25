//! Sans-IO MeshCore companion session state machine.
//!
//! Coordinates the handshake (`appStart` -> `deviceQuery` -> `setDeviceTime` ->
//! `getContacts` -> `getChannel` -> `syncNextMessage` -> `getBattAndStorage`),
//! incoming pushes (`MsgWaiting`, `SendConfirmed`, `NewAdvert`, `Advert`),
//! outgoing direct and channel messages, unread counters, and persistence
//! notifications. Zero I/O, zero threads, zero system clock.

use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};

use meshcore_protocol::{
    airtime::{reply_budget_ms, sealed_bytes, AirtimeRadio, ReplySize, ReplyWay},
    bytes::{from_hex, from_utf8_nul, path_byte_length, to_hex, ByteReader},
    codes::{
        ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM, CMD_MCRS, CMD_SEND_CHANNEL_DATA,
        CMD_SEND_CHANNEL_TXT_MSG, CMD_SEND_TXT_MSG, CMD_SET_CHANNEL, CONTACT_FLAG_REMOTE_CLI,
        CONTACT_FLAG_TELEMETRY_BASE, CONTACT_FLAG_TELEMETRY_ENVIRONMENT,
        CONTACT_FLAG_TELEMETRY_LOCATION, CTL_NODE_DISCOVER_RESP, MAX_FRAME_SIZE,
        OUT_PATH_UNKNOWN, PUB_KEY_PREFIX_SIZE, REACTION_DATA_TYPE, STATS_TYPE_CORE,
        STATS_TYPE_PACKETS, STATS_TYPE_RADIO, TXT_TYPE_CLI_COMMAND, TXT_TYPE_CLI_DATA,
        TXT_TYPE_PLAIN, TX_QUEUE_RELAY_VERSION,
    },
    commands,
    frames::{
        decode_frame, read_access_list, read_avg_min_max, read_neighbours, read_node_stats,
        read_owner_info, Contact, DeviceInfo, Frame, FreqRange, NodeStats, SelfInfo, SeriesSummary,
    },
    group::{group_data_payload, group_text_payload, heard_group_text_payload, relays_audible},
    lpp::{LppReading, LPP_CHANNEL_SELF},
    mcrs::{
        encode_send_peer_data_body, has_mcrs_cap, read_mcrs_info, should_probe_mcrs_info,
        read_peer_data_frame, read_peer_data_sent, McepFeature, McrsInfo, CAP_PEER_DATA, SUB_INFO,
        SUB_PEER_DATA_WAITING, SUB_SEND_PEER_DATA, SUB_SYNC_PEER_DATA,
        FEAT_TX_QUEUE, ROLE_COMPANION, SUB_TX_QUEUE, SUB_TX_QUEUE_SEND,
        TX_QUEUE_WAITING, TX_QUEUE_SENT, TX_QUEUE_EXPIRED, TX_QUEUE_FAILED,
    },
    packet::{
        parse_raw_packet, PAYLOAD_TYPE_ADVERT, PAYLOAD_TYPE_GROUP_DATA, PAYLOAD_TYPE_GROUP_TEXT,
        PAYLOAD_TYPE_TXT_MSG,
    },
    peer::{
        delivery_entry_key, delivery_entry_value, delivery_of, echo_entry_key, echo_entry_value,
        echoes_of, is_meta_entry_key, parse_delivery_key, parse_echo_key, peer_entry,
        peer_entry_max_value_len, peer_keep, peer_saved_meta, read_mark_of, read_mark_value,
        text_hash, PeerDelivery, PeerDeliveryKey, PeerEcho, PeerEchoKey, PeerSide, ReadMark,
        DELIVERY_PREFIX, ECHO_PREFIX, READ_MARK_PREFIX,
    },
    push::{
        read_pushed, read_subscribe_answer, subscribe_request, unsubscribe_request, PushThreshold,
        PUSH_MAX_SECS,
    },
    reaction::{
        decode_reaction, direct_reaction_text, encode_reaction, message_hash,
        parse_direct_reaction, parse_text_reaction, Reaction,
    },
    region::{read_region_list, region_key, regions_request, REGION_NAME_MAX, UNSCOPED},
};
use meshcore_domain::routing::{
    contact_route, MapOverlay, NeighbourFilter, NeighbourRow, NeighbourSort, PingWay, RelayChoices,
    RoutingUiSnapshot,
};
use serde::{Deserialize, Serialize};

use crate::client::{ClientConfig, ClientEffect, ClientError, FrameKind, MeshCoreClient, RequestId, RequestSpec};
use crate::peer_data_guard::{
    peer_data_airtime_ms, PeerDataDeferReason, PeerDataGuard, PeerDataPolicy, PeerDataRouteStatus,
    PeerDataSendOptions, PeerDataSendResult, FALLBACK_AIRTIME_RADIO,
};
use crate::routing_engine::{
    RoutingCmd, RoutingCtx, RoutingEngine, RoutingStats, RoutingTimerToken,
};

#[path = "companion_alerts.rs"]
mod companion_alerts;
pub use companion_alerts::AlertStatus;

#[path = "mcsp_sync.rs"]
mod mcsp_sync;
pub use mcsp_sync::{McspPersistedState, McspSpoolerCursor, McspSyncStatus};

pub fn contact_conversation(key_hex: &str) -> String {
    format!("c:{}", key_hex.to_ascii_lowercase())
}

pub fn channel_conversation(index: u8) -> String {
    format!("ch:{index}")
}

pub fn prefix_conversation(prefix_hex: &str) -> String {
    format!("p:{}", prefix_hex.to_ascii_lowercase())
}

fn is_empty_channel(name: &str, secret: &[u8]) -> bool {
    name.is_empty() && secret.iter().all(|&b| b == 0)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum SessionStatus {
    Disconnected,
    Connecting,
    Syncing,
    Ready,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SelfInfoRecord {
    pub adv_type: u8,
    pub tx_power: i8,
    pub max_tx_power: i8,
    pub public_key: String,
    pub lat: f64,
    pub lon: f64,
    #[serde(default)]
    pub multi_acks: u8,
    #[serde(default)]
    pub advert_loc_policy: u8,
    #[serde(default)]
    pub telemetry_mode_base: u8,
    #[serde(default)]
    pub telemetry_mode_location: u8,
    #[serde(default)]
    pub telemetry_mode_environment: u8,
    #[serde(default)]
    pub manual_add_contacts: u8,
    pub frequency_khz: u32,
    pub bandwidth_hz: u32,
    pub spreading_factor: u8,
    pub coding_rate: u8,
    pub name: String,
}

impl From<&SelfInfo> for SelfInfoRecord {
    fn from(info: &SelfInfo) -> Self {
        Self {
            adv_type: info.adv_type,
            tx_power: info.tx_power,
            max_tx_power: info.max_tx_power,
            public_key: to_hex(&info.public_key),
            lat: info.lat,
            lon: info.lon,
            multi_acks: info.multi_acks,
            advert_loc_policy: info.advert_loc_policy,
            telemetry_mode_base: info.telemetry_mode_base,
            telemetry_mode_location: info.telemetry_mode_location,
            telemetry_mode_environment: info.telemetry_mode_environment,
            manual_add_contacts: info.manual_add_contacts,
            frequency_khz: info.frequency_khz,
            bandwidth_hz: info.bandwidth_hz,
            spreading_factor: info.spreading_factor,
            coding_rate: info.coding_rate,
            name: info.name.clone(),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatteryInfo {
    pub battery_mv: u16,
    pub storage_used_kb: u32,
    pub storage_total_kb: u32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContactRecord {
    pub public_key: String,
    #[serde(rename = "type")]
    pub kind: u8,
    pub flags: u8,
    pub out_path_len: u8,
    pub out_path: String,
    pub name: String,
    pub last_advert: u32,
    pub lat: f64,
    pub lon: f64,
    pub last_mod: u32,
    /// When this radio or app last heard directly from this contact (local ms):
    /// raw advert in `LogRxData`, advert/path push, incoming DM/CLI reply, ACK, or
    /// login/status/telemetry/binary response. Overrides slow or reset remote clocks.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub last_heard_at: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub path_since: Option<i64>,
}

impl From<&Contact> for ContactRecord {
    fn from(c: &Contact) -> Self {
        Self {
            public_key: to_hex(&c.public_key),
            kind: c.kind,
            flags: c.flags,
            out_path_len: c.out_path_len,
            out_path: to_hex(&c.out_path),
            name: c.name.clone(),
            last_advert: c.last_advert,
            lat: c.lat,
            lon: c.lon,
            last_mod: c.last_mod,
            last_heard_at: None,
            path_since: None,
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RoutePolicyRecord {
    #[serde(default)]
    pub flood: bool,
    /// Encoded `"outPathLen:outPathHex"` of the last route written by hand.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub manual: Option<String>,
    /// Per-contact learned route expiration in minutes: `None` = follow default, `Some(0)` = never, `Some(m)` = m min.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reset_after_min: Option<u32>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RoutingConfigRecord {
    /// Default auto-reset in minutes for learned routes (conversations); `None` = never.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reset_after_min: Option<u32>,
    /// Whether the default limit applies to repeaters and sensors too.
    #[serde(default)]
    pub nodes_too: bool,
    #[serde(default)]
    pub contacts: BTreeMap<String, RoutePolicyRecord>,
}

fn route_signature(out_path_len: u8, out_path_hex: &str) -> String {
    if out_path_len == 0xFF {
        return "none".to_string();
    }
    let hops = (out_path_len & 0x3F) as usize;
    if hops == 0 {
        return "0:".to_string();
    }
    let hash_bytes = (((out_path_len >> 6) & 0x03) as usize) + 1;
    let hex_len = hops * hash_bytes * 2;
    let prefix: String = out_path_hex
        .chars()
        .take(hex_len)
        .map(|c| c.to_ascii_lowercase())
        .collect();
    format!("{out_path_len}:{prefix}")
}

fn is_conversation_kind(kind: u8) -> bool {
    kind == 1 || kind == 3
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChannelRecord {
    pub index: u8,
    pub name: String,
    pub secret: String,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum MessageDirection {
    In,
    Out,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum MessageStatus {
    Sending,
    Sent,
    Delivered,
    Failed,
    Queued,
    Unheard,
    Unconfirmed,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageEchoRecord {
    pub snr: f64,
    pub hops: usize,
    pub path_hex: String,
    #[serde(default)]
    pub path: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub by_name: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReactionRecord {
    pub emoji: String,
    pub by: String,
    #[serde(default)]
    pub stamp: u32,
    #[serde(default)]
    pub mine: bool,
    #[serde(default)]
    pub relays: u32,
    #[serde(default)]
    pub unheard: bool,
    #[serde(default)]
    pub unread: bool,
    #[serde(default)]
    pub at: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageRecord {
    /// Four-byte author prefix reported by the radio for a room post, not a verified identity.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub room_author_prefix: Option<String>,
    pub id: String,
    pub conversation: String,
    pub direction: MessageDirection,
    pub text: String,
    pub sender_name: Option<String>,
    pub timestamp: u32,
    pub received_at: i64,
    pub snr: Option<f64>,
    pub hops: Option<usize>,
    pub status: MessageStatus,
    pub ack_tag: Option<u32>,
    pub round_trip_ms: Option<u32>,
    pub error: Option<String>,
    #[serde(default)]
    pub reactions: Vec<ReactionRecord>,
    #[serde(default)]
    pub attempt: u8,
    #[serde(default)]
    pub echoes: Vec<MessageEchoRecord>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub route_hex: Option<String>,
    #[serde(default)]
    pub flood: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub original: Option<String>,
    #[serde(default)]
    pub sent_at: i64,
    #[serde(default)]
    pub max_attempts: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub next_retry_at: Option<i64>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub past_ack_tags: Vec<u32>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub past_stamps: Vec<u32>,
    /// Intended channel at compose time. Never persist its encryption key in the message.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub channel_fingerprint: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AutoAddConfigRecord {
    pub config: u8,
    pub max_hops: u8,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TuningParamsRecord {
    pub rx_delay_base: f64,
    pub airtime_factor: f64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemovedContactRecord {
    pub contact: ContactRecord,
    pub at_ms: i64,
    /// `"you"` | `"tidy"` | `"radio"`
    pub by: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RadioWifiRecord {
    pub ssid: Option<String>,
    pub enabled: bool,
    pub connected: bool,
    pub ip: Option<String>,
    pub pending: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub password: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SensorSeriesRecord {
    pub window_secs: u32,
    pub time: u32,
    pub series: Vec<SeriesSummary>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SensorWatchRecord {
    pub tag: u32,
    pub thresholds: Vec<PushThreshold>,
    /// `"asking"` | `"on"` | `"refused"` | `"silent"`
    pub state: String,
    pub until_ms: Option<i64>,
    pub region: Option<String>,
    pub asked_at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResyncProgressRecord {
    /// `"device"` | `"self"` | `"clock"` | `"contacts"` | `"channels"` | `"autoAdd"` | `"messages"` | `"battery"` | `"done"`
    pub step: String,
    pub done: u8,
    pub total: u8,
    pub running: bool,
    pub new_contacts: u32,
    pub new_messages: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecordedFrameRecord {
    pub at_ms: i64,
    /// `"in"` | `"out"`
    pub direction: String,
    pub hex: String,
    pub kind: String,
}

fn default_send_tries() -> u8 {
    DEFAULT_SEND_TRIES
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ClockReading {
    /// Seconds the node's clock was behind ours; negative when ahead.
    pub drift: i64,
    pub at_ms: i64,
    #[serde(default)]
    pub reset: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LoginRecord {
    pub ok: bool,
    pub role: Option<u8>,
    #[serde(default)]
    pub firmware_level: Option<u8>,
    #[serde(default)]
    pub server_time: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub clock: Option<ClockReading>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StatusSampleRecord {
    pub at_ms: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub battery_mv: Option<u16>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub noise_floor: Option<i16>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatterySampleRecord {
    pub at_ms: i64,
    pub mv: u16,
    #[serde(default = "default_sample_n")]
    pub n: u32,
}

fn default_sample_n() -> u32 {
    1
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReadingSampleRecord {
    pub at_ms: i64,
    pub value: f64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OwnerInfoRecord {
    pub firmware: String,
    pub name: String,
    pub owner: String,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NodeMcrsRecord {
    pub version: u8,
    pub board: u8,
    pub role: u8,
    pub counter: u32,
    pub caps: u32,
    pub product_version: String,
    #[serde(default)]
    pub features: Vec<McepFeature>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AccessEntryRecord {
    pub prefix: String,
    pub permissions: u8,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AccessListRecord {
    pub entries: Vec<AccessEntryRecord>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NodeSettingRecord {
    pub value: String,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NodeRawStatusRecord {
    pub raw_len: usize,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteJobRecord {
    pub id: String,
    pub key: String,
    pub label: String,
    pub started_at_ms: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub until_ms: Option<i64>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KeptReadingsBackup {
    pub key: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub battery: Option<Vec<BatterySampleRecord>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub status: Option<Vec<StatusSampleRecord>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub readings: Option<BTreeMap<String, Vec<ReadingSampleRecord>>>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConsoleEntryRecord {
    pub id: String,
    pub command: String,
    #[serde(default)]
    pub tag: String,
    pub reply: Option<String>,
    pub status: String,
    #[serde(default)]
    pub error: Option<String>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RegionSurveyEntry {
    pub name: String,
    pub repeaters: u32,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RegionSurveySnapshot {
    /// `"listening"` | `"asking"` | `"done"` | `"error"`
    pub phase: String,
    pub done: u32,
    pub total: u32,
    pub asked: u32,
    pub answered: u32,
    #[serde(default)]
    pub regions: Vec<RegionSurveyEntry>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MetaSnapshot {
    #[serde(default, skip_deserializing)]
    pub alerts: AlertStatus,
    #[serde(default, skip_deserializing)]
    pub mcsp_sync: McspSyncStatus,
    #[serde(default)]
    pub mcsp_state: McspPersistedState,
    /// Live response generations, not saved acknowledgements or device capabilities.
    #[serde(default, skip_deserializing)]
    pub radio_self_reads: u64,
    #[serde(default, skip_deserializing)]
    pub radio_device_reads: u64,
    pub status: SessionStatus,
    pub self_info: Option<SelfInfoRecord>,
    pub device_info: Option<DeviceInfo>,
    #[serde(default)]
    pub mcrs: Option<McrsInfo>,
    pub battery: Option<BatteryInfo>,
    pub contacts: Vec<ContactRecord>,
    pub channels: Vec<ChannelRecord>,
    pub unread: BTreeMap<String, u32>,
    #[serde(default)]
    pub unread_reactions: BTreeMap<String, String>,
    pub focused: Option<String>,
    /// Connection-only protocol result. Callers must not parse localized transport errors.
    #[serde(default, skip_deserializing, skip_serializing_if = "Option::is_none")]
    pub app_start_error_code: Option<u8>,
    pub error: Option<String>,
    #[serde(default)]
    pub logins: BTreeMap<String, LoginRecord>,
    #[serde(default)]
    pub consoles: BTreeMap<String, Vec<ConsoleEntryRecord>>,
    #[serde(default)]
    pub own_console: Vec<ConsoleEntryRecord>,
    #[serde(default)]
    pub telemetry: BTreeMap<String, TelemetryRecord>,
    #[serde(default)]
    pub node_stats: BTreeMap<String, NodeStatsRecord>,
    #[serde(default)]
    pub node_stats_raw: BTreeMap<String, NodeRawStatusRecord>,
    #[serde(default)]
    pub status_history: BTreeMap<String, Vec<StatusSampleRecord>>,
    #[serde(default)]
    pub battery_history: BTreeMap<String, Vec<BatterySampleRecord>>,
    #[serde(default)]
    pub reading_history: BTreeMap<String, BTreeMap<String, Vec<ReadingSampleRecord>>>,
    #[serde(default)]
    pub owner_info: BTreeMap<String, OwnerInfoRecord>,
    #[serde(default)]
    pub node_mcrs: BTreeMap<String, NodeMcrsRecord>,
    #[serde(default)]
    pub access_lists: BTreeMap<String, AccessListRecord>,
    #[serde(default)]
    pub node_settings: BTreeMap<String, BTreeMap<String, NodeSettingRecord>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub remote_active: Option<RemoteJobRecord>,
    #[serde(default)]
    pub node_neighbours: BTreeMap<String, Vec<NeighbourRecord>>,
    #[serde(default)]
    pub node_neighbours_meta: BTreeMap<String, NodeNeighboursMeta>,
    #[serde(default)]
    pub last_trace: Option<TraceRecord>,
    #[serde(default)]
    pub last_path_discovery: Option<PathDiscoveryRecord>,
    #[serde(default)]
    pub advert_paths: BTreeMap<String, AdvertPathRecord>,
    #[serde(default)]
    pub routing: RoutingConfigRecord,
    #[serde(default)]
    pub discovered_nodes: Vec<DiscoverHitRecord>,
    #[serde(default)]
    pub who_hears: WhoHearsSnapshot,
    #[serde(default)]
    pub air_packets: Vec<AirPacketRecord>,
    #[serde(default)]
    pub own_stats: OwnStatsRecord,
    #[serde(default)]
    pub flood_region: Option<String>,
    #[serde(default)]
    pub flood_region_loaded: bool,
    #[serde(default)]
    pub channel_regions: BTreeMap<String, String>,
    #[serde(default)]
    pub region_survey: Option<RegionSurveySnapshot>,
    #[serde(default)]
    pub exported_private_key: Option<String>,
    #[serde(default)]
    pub auto_add_config: Option<AutoAddConfigRecord>,
    #[serde(default)]
    pub allowed_repeat_freqs: Option<Vec<FreqRange>>,
    #[serde(default)]
    pub custom_vars: BTreeMap<String, String>,
    #[serde(default)]
    pub tuning: Option<TuningParamsRecord>,
    #[serde(default = "default_send_tries")]
    pub send_tries: u8,
    #[serde(default)]
    pub shared_at: Option<i64>,
    #[serde(default)]
    pub resync_progress: Option<ResyncProgressRecord>,
    #[serde(default)]
    pub removed_contacts: BTreeMap<String, RemovedContactRecord>,
    #[serde(default)]
    pub wifi_state: Option<RadioWifiRecord>,
    #[serde(default)]
    pub sensor_series: BTreeMap<String, SensorSeriesRecord>,
    #[serde(default)]
    pub sensor_watches: BTreeMap<String, SensorWatchRecord>,
    #[serde(default)]
    pub unread_reaction_counts: BTreeMap<String, u32>,
    #[serde(default)]
    pub unread_reaction_msg_ids: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    pub contacts_cursor: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub peer: Option<PeerSide>,
}

impl Default for MetaSnapshot {
    fn default() -> Self {
        Self {
            alerts: Default::default(),
            mcsp_sync: Default::default(),
            mcsp_state: Default::default(),
            radio_self_reads: 0,
            radio_device_reads: 0,
            status: SessionStatus::Disconnected,
            self_info: None,
            device_info: None,
            mcrs: None,
            battery: None,
            contacts: Vec::new(),
            channels: Vec::new(),
            unread: BTreeMap::new(),
            unread_reactions: BTreeMap::new(),
            focused: None,
            app_start_error_code: None,
            error: None,
            logins: BTreeMap::new(),
            consoles: BTreeMap::new(),
            own_console: Vec::new(),
            telemetry: BTreeMap::new(),
            node_stats: BTreeMap::new(),
            node_stats_raw: BTreeMap::new(),
            status_history: BTreeMap::new(),
            battery_history: BTreeMap::new(),
            reading_history: BTreeMap::new(),
            owner_info: BTreeMap::new(),
            node_mcrs: BTreeMap::new(),
            access_lists: BTreeMap::new(),
            node_settings: BTreeMap::new(),
            remote_active: None,
            node_neighbours: BTreeMap::new(),
            node_neighbours_meta: BTreeMap::new(),
            last_trace: None,
            last_path_discovery: None,
            advert_paths: BTreeMap::new(),
            routing: RoutingConfigRecord::default(),
            discovered_nodes: Vec::new(),
            who_hears: WhoHearsSnapshot::default(),
            air_packets: Vec::new(),
            own_stats: OwnStatsRecord::default(),
            flood_region: None,
            flood_region_loaded: false,
            channel_regions: BTreeMap::new(),
            region_survey: None,
            exported_private_key: None,
            auto_add_config: None,
            allowed_repeat_freqs: None,
            custom_vars: BTreeMap::new(),
            tuning: None,
            send_tries: DEFAULT_SEND_TRIES,
            shared_at: None,
            resync_progress: None,
            removed_contacts: BTreeMap::new(),
            wifi_state: None,
            sensor_series: BTreeMap::new(),
            sensor_watches: BTreeMap::new(),
            unread_reaction_counts: BTreeMap::new(),
            unread_reaction_msg_ids: BTreeMap::new(),
            contacts_cursor: 0,
            peer: None,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TelemetryRecord {
    pub readings: Vec<LppReading>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NodeStatsRecord {
    pub stats: NodeStats,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NeighbourRecord {
    pub prefix_hex: String,
    pub heard_secs_ago: u32,
    pub snr: f64,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NodeNeighboursMeta {
    pub total: u16,
    #[serde(default)]
    pub order: u8,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TraceRecord {
    pub tag: u32,
    pub path_hex: String,
    pub hashes_hex: String,
    pub snrs: Vec<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rtt_ms: Option<u32>,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PathDiscoveryRecord {
    pub key: String,
    pub out_path_len: u8,
    pub out_path: String,
    pub in_path_len: u8,
    pub in_path: String,
    pub changed: bool,
    pub kept: bool,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdvertPathRecord {
    pub key: String,
    pub received_at: u32,
    pub path_len: u8,
    pub path: String,
    pub at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscoverHitRecord {
    pub key_hex: String,
    pub node_type: u8,
    pub snr_in: f64,
    pub snr_out: f64,
    pub rssi: i8,
    pub at_ms: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WhoHearsSnapshot {
    pub listening: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub started_at_ms: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub at_ms: Option<i64>,
    #[serde(default)]
    pub asks: Vec<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AirPacketRecord {
    pub at_ms: i64,
    pub snr: f64,
    pub rssi: i8,
    pub route_type: u8,
    pub payload_type: u8,
    pub hops: usize,
    pub size: usize,
    pub raw_hex: String,
    #[serde(default)]
    pub flood: bool,
    #[serde(default)]
    pub path_hashes: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub origin_key: Option<String>,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OwnStatsRecord {
    pub uptime_secs: Option<u32>,
    pub noise_floor: Option<i16>,
    pub last_rssi: Option<i8>,
    pub last_snr: Option<f64>,
    pub tx_air_secs: Option<u32>,
    pub rx_air_secs: Option<u32>,
    pub packets_recv: Option<u32>,
    pub packets_sent: Option<u32>,
    pub recv_errors: Option<u32>,
    pub at_ms: i64,
    /// Timestamp of the last `StatsRadio` reply (noise floor, RSSI/SNR, airtime).
    /// Kept separate from `at_ms` so battery, core, or packet replies never mark noise fresh.
    #[serde(default)]
    pub radio_at_ms: i64,
    /// Timestamp of the latest `GetStatsRadio` attempt that got no `StatsRadio` reply.
    /// Cleared to `0` as soon as a new `StatsRadio` reply arrives.
    #[serde(default)]
    pub radio_failed_at_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionSnapshot {
    pub status: SessionStatus,
    pub self_info: Option<SelfInfoRecord>,
    pub device_info: Option<DeviceInfo>,
    #[serde(default)]
    pub mcrs: Option<McrsInfo>,
    pub battery: Option<BatteryInfo>,
    pub contacts: Vec<ContactRecord>,
    pub channels: Vec<ChannelRecord>,
    pub messages: BTreeMap<String, Vec<MessageRecord>>,
    pub unread: BTreeMap<String, u32>,
    #[serde(default)]
    pub unread_reactions: BTreeMap<String, String>,
    pub focused: Option<String>,
    pub error: Option<String>,
    #[serde(default)]
    pub logins: BTreeMap<String, LoginRecord>,
    #[serde(default)]
    pub consoles: BTreeMap<String, Vec<ConsoleEntryRecord>>,
    #[serde(default)]
    pub own_console: Vec<ConsoleEntryRecord>,
    #[serde(default)]
    pub telemetry: BTreeMap<String, TelemetryRecord>,
    #[serde(default)]
    pub node_stats: BTreeMap<String, NodeStatsRecord>,
    #[serde(default)]
    pub node_stats_raw: BTreeMap<String, NodeRawStatusRecord>,
    #[serde(default)]
    pub status_history: BTreeMap<String, Vec<StatusSampleRecord>>,
    #[serde(default)]
    pub battery_history: BTreeMap<String, Vec<BatterySampleRecord>>,
    #[serde(default)]
    pub reading_history: BTreeMap<String, BTreeMap<String, Vec<ReadingSampleRecord>>>,
    #[serde(default)]
    pub owner_info: BTreeMap<String, OwnerInfoRecord>,
    #[serde(default)]
    pub node_mcrs: BTreeMap<String, NodeMcrsRecord>,
    #[serde(default)]
    pub access_lists: BTreeMap<String, AccessListRecord>,
    #[serde(default)]
    pub node_settings: BTreeMap<String, BTreeMap<String, NodeSettingRecord>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub remote_active: Option<RemoteJobRecord>,
    #[serde(default)]
    pub node_neighbours: BTreeMap<String, Vec<NeighbourRecord>>,
    #[serde(default)]
    pub node_neighbours_meta: BTreeMap<String, NodeNeighboursMeta>,
    #[serde(default)]
    pub last_trace: Option<TraceRecord>,
    #[serde(default)]
    pub last_path_discovery: Option<PathDiscoveryRecord>,
    #[serde(default)]
    pub advert_paths: BTreeMap<String, AdvertPathRecord>,
    #[serde(default)]
    pub routing: RoutingConfigRecord,
    #[serde(default)]
    pub discovered_nodes: Vec<DiscoverHitRecord>,
    #[serde(default)]
    pub who_hears: WhoHearsSnapshot,
    #[serde(default)]
    pub air_packets: Vec<AirPacketRecord>,
    #[serde(default)]
    pub own_stats: OwnStatsRecord,
    #[serde(default)]
    pub flood_region: Option<String>,
    #[serde(default)]
    pub flood_region_loaded: bool,
    #[serde(default)]
    pub channel_regions: BTreeMap<String, String>,
    #[serde(default)]
    pub region_survey: Option<RegionSurveySnapshot>,
    #[serde(default)]
    pub exported_private_key: Option<String>,
    #[serde(default)]
    pub auto_add_config: Option<AutoAddConfigRecord>,
    #[serde(default)]
    pub allowed_repeat_freqs: Option<Vec<FreqRange>>,
    #[serde(default)]
    pub custom_vars: BTreeMap<String, String>,
    #[serde(default)]
    pub tuning: Option<TuningParamsRecord>,
    #[serde(default = "default_send_tries")]
    pub send_tries: u8,
    #[serde(default)]
    pub shared_at: Option<i64>,
    #[serde(default)]
    pub resync_progress: Option<ResyncProgressRecord>,
    #[serde(default)]
    pub removed_contacts: BTreeMap<String, RemovedContactRecord>,
    #[serde(default)]
    pub wifi_state: Option<RadioWifiRecord>,
    #[serde(default)]
    pub sensor_series: BTreeMap<String, SensorSeriesRecord>,
    #[serde(default)]
    pub sensor_watches: BTreeMap<String, SensorWatchRecord>,
    #[serde(default)]
    pub unread_reaction_counts: BTreeMap<String, u32>,
    #[serde(default)]
    pub unread_reaction_msg_ids: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    pub contacts_cursor: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub peer: Option<PeerSide>,
}

impl Default for SessionSnapshot {
    fn default() -> Self {
        Self {
            status: SessionStatus::Disconnected,
            self_info: None,
            device_info: None,
            mcrs: None,
            battery: None,
            contacts: Vec::new(),
            channels: Vec::new(),
            messages: BTreeMap::new(),
            unread: BTreeMap::new(),
            unread_reactions: BTreeMap::new(),
            focused: None,
            error: None,
            logins: BTreeMap::new(),
            consoles: BTreeMap::new(),
            own_console: Vec::new(),
            telemetry: BTreeMap::new(),
            node_stats: BTreeMap::new(),
            node_stats_raw: BTreeMap::new(),
            status_history: BTreeMap::new(),
            battery_history: BTreeMap::new(),
            reading_history: BTreeMap::new(),
            owner_info: BTreeMap::new(),
            node_mcrs: BTreeMap::new(),
            access_lists: BTreeMap::new(),
            node_settings: BTreeMap::new(),
            remote_active: None,
            node_neighbours: BTreeMap::new(),
            node_neighbours_meta: BTreeMap::new(),
            last_trace: None,
            last_path_discovery: None,
            advert_paths: BTreeMap::new(),
            routing: RoutingConfigRecord::default(),
            discovered_nodes: Vec::new(),
            who_hears: WhoHearsSnapshot::default(),
            air_packets: Vec::new(),
            own_stats: OwnStatsRecord::default(),
            flood_region: None,
            flood_region_loaded: false,
            channel_regions: BTreeMap::new(),
            region_survey: None,
            exported_private_key: None,
            auto_add_config: None,
            allowed_repeat_freqs: None,
            custom_vars: BTreeMap::new(),
            tuning: None,
            send_tries: DEFAULT_SEND_TRIES,
            shared_at: None,
            resync_progress: None,
            removed_contacts: BTreeMap::new(),
            wifi_state: None,
            sensor_series: BTreeMap::new(),
            sensor_watches: BTreeMap::new(),
            unread_reaction_counts: BTreeMap::new(),
            unread_reaction_msg_ids: BTreeMap::new(),
            contacts_cursor: 0,
            peer: None,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerDataPacketRecord {
    pub sender_prefix: String,
    pub app_id: u16,
    pub payload: Vec<u8>,
    pub timestamp: u32,
    pub snr: f64,
    pub hops: Option<usize>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerDataDeliveryRecord {
    pub packet_id: String,
    pub app_id: u16,
    pub peer_prefix: String,
    pub status: String,
    pub attempt: u8,
    pub flood: Option<bool>,
    pub est_timeout_ms: Option<u32>,
    pub rtt_ms: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub retry_after_ms: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    pub error: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "effect", rename_all = "camelCase")]
pub enum SessionEffect {
    SendFrame { write_id: u64, bytes: Vec<u8> },
    SetTimer { timer_id: u64, millis: u64 },
    CancelTimer { timer_id: u64 },
    StateChanged,
    MetaChanged,
    PersistRequired,
    MessageAdded { message: MessageRecord },
    MessageUpdated { message: MessageRecord },
    MessageDeleted { conversation: String, message_id: String },
    ConversationCleared { conversation: String },
    UnreadChanged { conversation: String, count: u32 },
    PeerDataReceived { packet: PeerDataPacketRecord },
    PeerDataDelivery { update: PeerDataDeliveryRecord },
    PeerEntry { key: String, value: Vec<u8> },
    PeerReady,
    RoutingChanged,
    LinkBookLoadRequired { radio_key: String },
    LinkBookPersist { radio_key: String },
    SurveyAskResult {
        ok: bool,
        replies: Vec<DiscoverHitRecord>,
    },
    SurveyCheckResult {
        key: String,
        ok: bool,
        refused: bool,
        snrs: Vec<f64>,
    },
    SignResult {
        request_id: u64,
        signature: Option<Vec<u8>>,
        error: Option<String>,
    },
    Log { line: String },
}

#[derive(Clone, Debug)]
enum QuietCliKind {
    WifiSsid,
    WifiEnabled { ssid: Option<String> },
    WifiStatus { ssid: Option<String>, enabled: bool },
    WifiIp { ssid: Option<String>, enabled: bool, connected: bool },
    WifiPassword,
    WifiSetSsid { ssid: String, password: String },
    WifiSetPwd { ssid: String },
    WifiSetEnabled { on: bool },
    TzGet { phone_offset_min: i32 },
    TzSet { target_min: i32 },
    TzVerify { target_min: i32 },
    AlertGet { link: u32 },
    AlertSet {
        link: u32,
        expected_profile: Option<[u8; 7]>,
        expected_reminder: Option<u16>,
    },
    AlertPreview { link: u32 },
    AlertStop { link: u32 },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum ResyncStage {
    Device,
    SelfInfo,
    Clock,
    Contacts,
    Channels,
    AutoAdd,
    Messages,
    Battery,
}

impl ResyncStage {
    fn name(self) -> &'static str {
        match self {
            Self::Device => "device",
            Self::SelfInfo => "self",
            Self::Clock => "clock",
            Self::Contacts => "contacts",
            Self::Channels => "channels",
            Self::AutoAdd => "autoAdd",
            Self::Messages => "messages",
            Self::Battery => "battery",
        }
    }

    fn index(self) -> u8 {
        match self {
            Self::Device => 0,
            Self::SelfInfo => 1,
            Self::Clock => 2,
            Self::Contacts => 3,
            Self::Channels => 4,
            Self::AutoAdd => 5,
            Self::Messages => 6,
            Self::Battery => 7,
        }
    }
}

#[derive(Clone, Debug)]
struct ActiveResync {
    stage: ResyncStage,
    contacts_before: HashSet<String>,
    in_messages_before: HashSet<String>,
    channels_remaining: u8,
}

#[derive(Clone, Debug)]
struct EchoWatchEntry {
    conversation: String,
    message_id: String,
    at_ms: i64,
    incoming: bool,
}

#[derive(Clone, Debug)]
struct HeardPacket {
    at_ms: i64,
    snr: f64,
    payload_type: u8,
    path: Vec<String>,
    payload: Vec<u8>,
    payload_hex: String,
}

#[derive(Clone, Debug)]
struct ReactionWatchEntry {
    conversation: String,
    message_id: String,
    emoji: String,
    at_ms: i64,
    paths: Vec<String>,
}

#[derive(Clone, Debug)]
enum PendingOp {
    AppStart,
    DeviceQuery,
    SetTime,
    SyncOwnClock { slack_secs: u32 },
    GetContacts { full: bool },
    GetChannel(u8),
    FetchChannel(u8),
    SyncNextMessage,
    GetBattery,
    SendDirect { message_id: String, conversation: String, route_hex: Option<String> },
    SendChannel { message_id: String, conversation: String },
    RadioQueueStatus { message_id: String, token: u32 },
    SendReaction {
        conversation: String,
        message_id: String,
        prev_own: Option<ReactionRecord>,
        sent_emoji: String,
        watch_channel: Option<(u8, String, Vec<u8>)>,
    },
    SendAdvert,
    SetAdvertName(String),
    SetRadioParams { has_repeat: bool },
    SetTxPower,
    ReadRadioSelf,
    ReadRadioDevice,
    SetAdvertLatLon { lat: f64, lon: f64 },
    SetPathHashMode,
    SetOtherParams(commands::OtherParams),
    SetAutoAddConfig { config: u8, max_hops: u8 },
    GetAutoAddConfig,
    GetAllowedRepeatFreq,
    GetTuningParams,
    SetTuningParams { rx_delay_base: f64, airtime_factor: f64 },
    GetCustomVars,
    SetCustomVar { name: String, value: String },
    SetDefaultFloodScope(Option<String>),
    SetDevicePin { pin: u32, reboot: bool },
    ExportPrivateKey,
    ImportPrivateKey { name: Option<String>, reboot: bool },
    FactoryReset,
    PowerOff,
    QuietCli { kind: QuietCliKind, tag: String },
    AddUpdateContact(ContactRecord),
    ShareContact(String),
    ResetPath(String),
    RemoveContact(String),
    SetChannel { index: u8, name: String, secret_hex: String },
    Reboot,
    SendLogin { key: String },
    RelearnTempRoute,
    RelearnRestoreRoute,
    Logout { key: String },
    SendCli { key: String, entry_id: String },
    RunOwnCli { key: Option<String>, entry_id: String, tag: String },
    SendTelemetryReq { target: String },
    SendStatusReq { key: String },
    SendNeighboursReq { key: String, prefix_len: usize, offset: u16, order: u8 },
    SendBinaryAccessList { key: String },
    SendBinaryOwnerInfo { key: String },
    SendBinaryNodeMcrs { key: String },
    SendBinaryAvgMinMax { key: String, window_secs: u32 },
    SendBinarySubscribe { key: String, tag: u32 },
    SendBinaryUnsubscribe { key: String },
    SendTracePath { tag: u32, path_hex: String },
    SurveyCheck { tag: u32, key: String },
    SignStart { request_id: u64 },
    SignData { request_id: u64 },
    SignFinish { request_id: u64 },
    SendPathDiscovery { key: String },
    GetAdvertPath { key: String },
    SendNodeDiscover { tag: u32 },
    GetStatsCore,
    GetStatsRadio,
    GetStatsPackets,
    GetDefaultFloodScope,
    SetTempFloodScope,
    ClearTempFloodScope,
    RegionSurveyDiscover { tag: u32, listen_ms: u64 },
    RegionSurveyTempRoute,
    RegionSurveyAnonReq { key: String },
    RegionSurveyRestoreRoute,
    GetMcrsInfo,
    SyncPeerData,
    SendPeerData {
        packet_id: String,
        app_id: u16,
        peer_prefix: String,
        attempt: u8,
    },
    McspLiveHashes { for_sync: bool },
    McspSendReq { seq_gen: u32, is_ack: bool },
    McspDecryptDm { seq_gen: u32 },
    ResyncDevice,
    ResyncSelf,
    ResyncClock,
    ResyncClockSet,
    ResyncContacts,
    ResyncChannel(u8),
    ResyncAutoAdd,
    ResyncMessage,
    ResyncBattery,
}

const DEFAULT_APP_NAME: &str = "Ommesh";
const DEFAULT_MAX_CHANNELS: u8 = 8;
const DEFAULT_SEND_TRIES: u8 = 5;
const DIRECT_LADDER_MS: [u64; 6] = [0, 0, 45_000, 120_000, 300_000, 720_000];
const SILENCE_MS: u64 = 20_000;
const ECHO_WINDOW_MS: i64 = 15 * 60_000;
const IN_ECHO_WINDOW_MS: i64 = 60_000;
const HEARD_WINDOW_MS: i64 = 30_000;
const DM_MATCH_MS: i64 = 5_000;
const HEARD_LIMIT: usize = 64;
const MAX_ECHO_WATCH: usize = 256;
const MAX_REACTION_WATCH: usize = 128;
const REMOVED_KEEP_MS: i64 = 90 * 24 * 3600 * 1000;
const MAX_RECORDED_FRAMES: usize = 300;
const WIFI_SSID_MAX: usize = 32;
const WIFI_PASSWORD_MAX: usize = 63;
const TRUSTED_FLAGS: u8 = CONTACT_FLAG_TELEMETRY_BASE
    | CONTACT_FLAG_TELEMETRY_LOCATION
    | CONTACT_FLAG_TELEMETRY_ENVIRONMENT;
const MAX_AIR_PACKETS: usize = 80;
const CONSOLE_LIMIT: usize = 200;
const REACTION_WAIT_MS: i64 = 60_000;
const MAX_PENDING_REACTIONS: usize = 64;
const REACTION_REACH: usize = 2000;
const MAX_SEEN_PEER_DATA: usize = 256;
const MAX_PEER_DATA_DEFERS: u8 = 6;
const PEER_DATA_REPLY_RECHECK_MS: u64 = 250;
const REGION_ANSWER_BYTES: usize = 48;
const REGION_ANSWER_HOLD_MS: f64 = 300.0;
const REGION_LISTEN_MS: u64 = 10_000;
const REGION_ASK_MAX: usize = 6;
const WHO_HEARS_LISTEN_MS: u64 = 10_000;
const WHO_HEARS_LIMIT: usize = 4;
const WHO_HEARS_WINDOW_MS: i64 = 120_000;
const HISTORY_MS: i64 = 7 * 24 * 3600 * 1000;
const DAY_MS: i64 = 24 * 3600 * 1000;
const MAX_HISTORY_SAMPLES: usize = 256;
const CLOCK_RESET_TIME: i64 = 1_715_770_351;
const REMOTE_JOB_TIMEOUT_MS: u64 = 15_000;
const CLI_REPLY_TIMEOUT_MS: u64 = 18_000;

#[derive(Clone, Debug)]
enum PendingBinaryOp {
    Neighbours {
        key: String,
        prefix_len: usize,
        offset: u16,
        order: u8,
    },
    AccessList {
        key: String,
    },
    OwnerInfo {
        key: String,
    },
    NodeMcrs {
        key: String,
    },
    AvgMinMax {
        key: String,
        window_secs: u32,
    },
    Subscribe {
        key: String,
        tag: u32,
    },
    Unsubscribe {
        key: String,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum ChannelFloodOverride {
    None,
    Unscoped,
    Scoped([u8; 16]),
}

#[derive(Clone, Debug)]
struct ActiveRegionSurvey {
    discover_tag: Option<u32>,
    /// `key_hex -> (node_type, known, heard_them_snr)`
    heard: HashMap<String, (u8, bool, f64)>,
    queue: Vec<String>,
    cursor: usize,
    answered: u32,
    counts: BTreeMap<String, u32>,
    awaiting_tag: Option<u32>,
    reset_path_key: Option<String>,
    timer_id: Option<u64>,
}

#[derive(Clone, Debug)]
enum TimerTarget {
    Client { req_id: RequestId, generation: u64 },
    PeerDataPump { peer_prefix: String },
    PeerDataRetry { peer_prefix: String, packet_id: String },
    Routing { token: RoutingTimerToken },
    RegionSurveyListen,
    RegionSurveyWait { tag: u32 },
    NodeDiscover { tag: u32 },
    SurveyCheck { tag: u32 },
    RemoteActivity { id: String },
    CliReplyTimeout { key: String, entry_id: String },
    MessageAck { conversation: String, message_id: String },
    RadioQueuePoll { message_id: String, token: u32 },
    MessageRetry { conversation: String, message_id: String },
    ChannelSilence { conversation: String, message_id: String },
    ReactionSilence { conversation: String, message_id: String, emoji: String },
    ReadMark { conversation: String },
    EchoShare { conversation: String, message_id: String },
    McspRespTimeout { seq_gen: u32, req_tag: u32 },
    McspRetryBackoff { seq_gen: u32 },
}

const KEEP_VERSION: u8 = 2;
const MARK_DELAY_MS: u64 = 500;
const ECHO_SHARE_DELAY_MS: u64 = 1500;
const PENDING_MARK_MS: i64 = 60 * 60 * 1000;
const PENDING_META_LIMIT: usize = 256;
const MIRRORED_RETRY_S: u32 = 60 * 60;

#[derive(Clone, Copy, Debug, Default)]
struct PeerKeeping {
    taken: u32,
    told: u32,
    mirrors: u32,
    mirrors_told: u32,
    meta: u32,
    meta_told: u32,
}

#[derive(Clone, Copy, Debug)]
struct PendingReadMark {
    mark: ReadMark,
    until_ms: i64,
}

#[derive(Clone, Debug)]
struct PendingPeerEcho {
    key: PeerEchoKey,
    echoes: Vec<PeerEcho>,
    until_ms: i64,
}

#[derive(Clone, Debug)]
struct PendingPeerDelivery {
    key: PeerDeliveryKey,
    delivery: PeerDelivery,
    until_ms: i64,
}

#[derive(Clone, Debug)]
struct ActiveSurveyCheck {
    tag: u32,
    key: String,
    timer_id: Option<u64>,
}

#[derive(Clone, Debug)]
struct ActiveSign {
    request_id: u64,
    data: Vec<u8>,
    offset: usize,
}

#[derive(Clone, Debug)]
struct OutboundPeerData {
    packet_id: String,
    app_id: u16,
    peer_prefix: String,
    prefix_bytes: [u8; PUB_KEY_PREFIX_SIZE],
    payload: Vec<u8>,
    payload_hex: String,
    replace_key: Option<String>,
    direct_only: bool,
    timestamp: u32,
    attempt: u8,
    max_attempts: u8,
    ack_tags: HashSet<u32>,
    last_flood: bool,
    last_ack_tag: u32,
    last_est_timeout_ms: u32,
    last_defer_reason: Option<PeerDataDeferReason>,
    defer_count: u8,
    retry_timer_id: Option<u64>,
    awaiting_send_reply: bool,
}

#[derive(Clone, Debug)]
struct PendingReaction {
    conversation: String,
    target: Vec<u8>,
    emoji: String,
    by: String,
    to: Option<String>,
    stamp: u32,
    replaces: bool,
    at_ms: i64,
}

#[derive(Clone, Debug)]
struct RadioQueuedText {
    conversation: String,
    token: u32,
    deadline: i64,
    completion: Option<(PendingOp, Vec<Frame>)>,
}

// A radio confirmation contains only a short tag, not a contact or message ID.
// None is a known ambiguity, not an available tag. Keep delivered owners while
// their history is retained so a duplicate/late ACK cannot confirm another text.
type AckOwners = HashMap<u32, Option<(String, String)>>;

fn record_ack_owner(owners: &mut AckOwners, tag: u32, conv: &str, id: &str) {
    use std::collections::hash_map::Entry;
    if tag == 0 { return; }
    match owners.entry(tag) {
        Entry::Vacant(slot) => { slot.insert(Some((conv.into(), id.into()))); }
        Entry::Occupied(mut slot) => {
            if slot.get().as_ref().is_some_and(|(c, i)| c != conv || i != id) {
                slot.insert(None);
            }
        }
    }
}

fn index_message_acks(owners: &mut AckOwners, conv: &str, msg: &MessageRecord) {
    if msg.direction == MessageDirection::Out {
        for tag in msg.ack_tag.into_iter().chain(msg.past_ack_tags.iter().copied()) {
            record_ack_owner(owners, tag, conv, &msg.id);
        }
    }
}

#[derive(Debug, PartialEq)]
enum AckRecipient {
    Message(String, String),
    PeerData,
    Ignore,
}

fn claim_ack(owners: &mut AckOwners, tag: u32, active_peer_matches: usize) -> AckRecipient {
    if tag == 0 { return AckRecipient::Ignore; }
    if active_peer_matches > 1 || (active_peer_matches != 0 && owners.contains_key(&tag)) {
        // Once ambiguous, a later retry/timeout cannot establish which recipient answered.
        owners.insert(tag, None);
        return AckRecipient::Ignore;
    }
    match (owners.get(&tag), active_peer_matches) {
        (Some(Some((conv, id))), 0) => AckRecipient::Message(conv.clone(), id.clone()),
        (None, 1) => AckRecipient::PeerData,
        _ => AckRecipient::Ignore,
    }
}

pub struct MeshSession {
    alerts: AlertStatus,
    mcsp_sync: McspSyncStatus,
    mcsp_state: McspPersistedState,
    active_mcsp: Option<mcsp_sync::ActiveMcspSync>,
    mcsp_gen: u32,
    radio_self_reads: u64,
    radio_device_reads: u64,
    app_name: String,
    client: Option<MeshCoreClient>,
    status: SessionStatus,
    self_info: Option<SelfInfoRecord>,
    device_info: Option<DeviceInfo>,
    mcrs: Option<McrsInfo>,
    battery: Option<BatteryInfo>,
    contacts: BTreeMap<String, ContactRecord>,
    channels: BTreeMap<u8, ChannelRecord>,
    messages: BTreeMap<String, Vec<MessageRecord>>,
    unread: BTreeMap<String, u32>,
    unread_reactions: BTreeMap<String, String>,
    logins: BTreeMap<String, LoginRecord>,
    consoles: BTreeMap<String, Vec<ConsoleEntryRecord>>,
    own_console: Vec<ConsoleEntryRecord>,
    telemetry: BTreeMap<String, TelemetryRecord>,
    node_stats: BTreeMap<String, NodeStatsRecord>,
    node_stats_raw: BTreeMap<String, NodeRawStatusRecord>,
    status_history: BTreeMap<String, Vec<StatusSampleRecord>>,
    battery_history: BTreeMap<String, Vec<BatterySampleRecord>>,
    reading_history: BTreeMap<String, BTreeMap<String, Vec<ReadingSampleRecord>>>,
    owner_info: BTreeMap<String, OwnerInfoRecord>,
    node_mcrs: BTreeMap<String, NodeMcrsRecord>,
    access_lists: BTreeMap<String, AccessListRecord>,
    node_settings: BTreeMap<String, BTreeMap<String, NodeSettingRecord>>,
    remote_active: Option<RemoteJobRecord>,
    remote_timer_id: Option<u64>,
    node_neighbours: BTreeMap<String, Vec<NeighbourRecord>>,
    node_neighbours_meta: BTreeMap<String, NodeNeighboursMeta>,
    last_trace: Option<TraceRecord>,
    last_path_discovery: Option<PathDiscoveryRecord>,
    advert_paths: BTreeMap<String, AdvertPathRecord>,
    routing: RoutingConfigRecord,
    discovered_nodes: Vec<DiscoverHitRecord>,
    who_hears: WhoHearsSnapshot,
    air_packets: Vec<AirPacketRecord>,
    own_stats: OwnStatsRecord,
    flood_region: Option<String>,
    flood_region_loaded: bool,
    cleared_temp_flood_scope: bool,
    channel_regions: BTreeMap<String, String>,
    region_survey: Option<RegionSurveySnapshot>,
    active_region_survey: Option<ActiveRegionSurvey>,
    exported_private_key: Option<String>,
    auto_add_config: Option<AutoAddConfigRecord>,
    allowed_repeat_freqs: Option<Vec<FreqRange>>,
    custom_vars: BTreeMap<String, String>,
    tuning: Option<TuningParamsRecord>,
    send_tries: u8,
    shared_at: Option<i64>,
    resync_progress: Option<ResyncProgressRecord>,
    active_resync: Option<ActiveResync>,
    removed_contacts: BTreeMap<String, RemovedContactRecord>,
    wifi_state: Option<RadioWifiRecord>,
    wifi_pending_since_ms: Option<i64>,
    wifi_pending_uptime: Option<(i64, u32)>,
    wifi_pending_disconnected: bool,
    sensor_series: BTreeMap<String, SensorSeriesRecord>,
    sensor_watches: BTreeMap<String, SensorWatchRecord>,
    contacts_cursor: u32,
    pending_heard_at: HashMap<String, i64>,
    record_frames: bool,
    recent_frames: VecDeque<RecordedFrameRecord>,
    echo_watch: HashMap<String, EchoWatchEntry>,
    echo_watch_order: VecDeque<String>,
    heard_packets: VecDeque<HeardPacket>,
    claimed_heard: HashSet<String>,
    reaction_watch: HashMap<String, ReactionWatchEntry>,
    reaction_watch_order: VecDeque<String>,
    radio_queued_text: HashMap<String, RadioQueuedText>,
    radio_queue_sequence: u32,
    msg_ack_timers: HashMap<String, u64>,
    msg_retry_timers: HashMap<String, u64>,
    msg_silence_timers: HashMap<String, u64>,
    reaction_silence_timers: HashMap<String, u64>,
    pending_binary: HashMap<u32, PendingBinaryOp>,
    cli_stamps: HashMap<String, u32>,
    active_discover_tag: Option<u32>,
    active_discover_timer_id: Option<u64>,
    active_discover_is_survey: bool,
    active_survey_check: Option<ActiveSurveyCheck>,
    active_sign: Option<ActiveSign>,
    pending_trace_path: HashMap<u32, (String, i64)>,
    focused: Option<String>,
    focused_scroll_read: bool,
    focused_at_bottom: bool,
    error: Option<String>,
    app_start_error_code: Option<u8>,
    pending: HashMap<RequestId, PendingOp>,
    ack_owners: AckOwners,
    incoming_fingerprints: HashMap<String, HashSet<(u32, u64)>>,
    peer_data_guard: PeerDataGuard,
    peer_data_in_flight: HashMap<String, OutboundPeerData>,
    peer_data_queues: HashMap<String, VecDeque<OutboundPeerData>>,
    peer_data_pump_timers: HashMap<String, u64>,
    seen_peer_data: VecDeque<String>,
    pending_reactions: Vec<PendingReaction>,
    reaction_stamp: u32,
    timers: HashMap<u64, TimerTarget>,
    timer_by_req_gen: HashMap<(RequestId, u64), u64>,
    routing_engine: RoutingEngine,
    routing_timers: HashMap<RoutingTimerToken, u64>,
    next_timer_id: u64,
    next_msg_seq: u64,
    next_tag: u32,
    cli_tag: u8,
    draining_messages: bool,
    message_check_pending: bool,
    draining_peer_data: bool,
    peer_data_check_pending: bool,
    sync_channels_remaining: u8,
    probed_empty_channels: HashSet<u8>,
    verified_channels: HashSet<u8>, // queried on this link, never restored from storage
    peer: Option<PeerSide>,
    peer_version: u8,
    peer_keeping: Option<PeerKeeping>,
    peer_ready_emitted: bool,
    peer_backlog: Vec<(String, Vec<u8>)>,
    mark_timers: HashMap<String, u64>,
    marks_told: HashMap<String, String>,
    pending_marks: HashMap<String, PendingReadMark>,
    echo_share_timers: HashMap<String, u64>,
    pending_echoes: HashMap<String, PendingPeerEcho>,
    pending_deliveries: HashMap<String, PendingPeerDelivery>,
}

impl MeshSession {
    pub fn new(app_name: impl Into<String>) -> Self {
        Self {
            alerts: Default::default(),
            mcsp_sync: Default::default(),
            mcsp_state: Default::default(),
            active_mcsp: None,
            mcsp_gen: 0,
            radio_self_reads: 0,
            radio_device_reads: 0,
            app_name: app_name.into(),
            client: None,
            status: SessionStatus::Disconnected,
            self_info: None,
            device_info: None,
            mcrs: None,
            battery: None,
            contacts: BTreeMap::new(),
            channels: BTreeMap::new(),
            messages: BTreeMap::new(),
            unread: BTreeMap::new(),
            unread_reactions: BTreeMap::new(),
            logins: BTreeMap::new(),
            consoles: BTreeMap::new(),
            own_console: Vec::new(),
            telemetry: BTreeMap::new(),
            node_stats: BTreeMap::new(),
            node_stats_raw: BTreeMap::new(),
            status_history: BTreeMap::new(),
            battery_history: BTreeMap::new(),
            reading_history: BTreeMap::new(),
            owner_info: BTreeMap::new(),
            node_mcrs: BTreeMap::new(),
            access_lists: BTreeMap::new(),
            node_settings: BTreeMap::new(),
            remote_active: None,
            remote_timer_id: None,
            node_neighbours: BTreeMap::new(),
            node_neighbours_meta: BTreeMap::new(),
            last_trace: None,
            last_path_discovery: None,
            advert_paths: BTreeMap::new(),
            routing: RoutingConfigRecord::default(),
            discovered_nodes: Vec::new(),
            who_hears: WhoHearsSnapshot::default(),
            air_packets: Vec::new(),
            own_stats: OwnStatsRecord::default(),
            flood_region: None,
            flood_region_loaded: false,
            cleared_temp_flood_scope: false,
            channel_regions: BTreeMap::new(),
            region_survey: None,
            active_region_survey: None,
            exported_private_key: None,
            auto_add_config: None,
            allowed_repeat_freqs: None,
            custom_vars: BTreeMap::new(),
            tuning: None,
            send_tries: DEFAULT_SEND_TRIES,
            shared_at: None,
            resync_progress: None,
            active_resync: None,
            removed_contacts: BTreeMap::new(),
            wifi_state: None,
            wifi_pending_since_ms: None,
            wifi_pending_uptime: None,
            wifi_pending_disconnected: false,
            sensor_series: BTreeMap::new(),
            sensor_watches: BTreeMap::new(),
            contacts_cursor: 0,
            pending_heard_at: HashMap::new(),
            record_frames: false,
            recent_frames: VecDeque::new(),
            echo_watch: HashMap::new(),
            echo_watch_order: VecDeque::new(),
            heard_packets: VecDeque::new(),
            claimed_heard: HashSet::new(),
            reaction_watch: HashMap::new(),
            reaction_watch_order: VecDeque::new(),
            radio_queued_text: HashMap::new(),
            radio_queue_sequence: 0,
            msg_ack_timers: HashMap::new(),
            msg_retry_timers: HashMap::new(),
            msg_silence_timers: HashMap::new(),
            reaction_silence_timers: HashMap::new(),
            pending_binary: HashMap::new(),
            cli_stamps: HashMap::new(),
            active_discover_tag: None,
            active_discover_timer_id: None,
            active_discover_is_survey: false,
            active_survey_check: None,
            active_sign: None,
            pending_trace_path: HashMap::new(),
            focused: None,
            focused_scroll_read: false,
            focused_at_bottom: false,
            error: None,
            app_start_error_code: None,
            pending: HashMap::new(),
            ack_owners: AckOwners::new(),
            incoming_fingerprints: HashMap::new(),
            peer_data_guard: PeerDataGuard::default(),
            peer_data_in_flight: HashMap::new(),
            peer_data_queues: HashMap::new(),
            peer_data_pump_timers: HashMap::new(),
            seen_peer_data: VecDeque::new(),
            pending_reactions: Vec::new(),
            reaction_stamp: 0,
            timers: HashMap::new(),
            timer_by_req_gen: HashMap::new(),
            routing_engine: RoutingEngine::new(),
            routing_timers: HashMap::new(),
            next_timer_id: 1,
            next_msg_seq: 1,
            next_tag: 1,
            cli_tag: 0x42,
            draining_messages: false,
            message_check_pending: false,
            draining_peer_data: false,
            peer_data_check_pending: false,
            sync_channels_remaining: 0,
            probed_empty_channels: HashSet::new(),
            verified_channels: HashSet::new(),
            peer: None,
            peer_version: 0,
            peer_keeping: None,
            peer_ready_emitted: false,
            peer_backlog: Vec::new(),
            mark_timers: HashMap::new(),
            marks_told: HashMap::new(),
            pending_marks: HashMap::new(),
            echo_share_timers: HashMap::new(),
            pending_echoes: HashMap::new(),
            pending_deliveries: HashMap::new(),
        }
    }

    pub fn restore_parts(
        &mut self,
        meta: MetaSnapshot,
        messages: BTreeMap<String, Vec<MessageRecord>>,
    ) {
        let mcsp_state = meta.mcsp_state.clone();
        self.restore(SessionSnapshot {
            status: meta.status,
            self_info: meta.self_info,
            device_info: meta.device_info,
            mcrs: meta.mcrs,
            battery: meta.battery,
            contacts: meta.contacts,
            channels: meta.channels,
            messages,
            unread: meta.unread,
            unread_reactions: meta.unread_reactions,
            focused: meta.focused,
            error: meta.error,
            logins: meta.logins,
            consoles: meta.consoles,
            own_console: meta.own_console,
            telemetry: meta.telemetry,
            node_stats: meta.node_stats,
            node_stats_raw: meta.node_stats_raw,
            status_history: meta.status_history,
            battery_history: meta.battery_history,
            reading_history: meta.reading_history,
            owner_info: meta.owner_info,
            node_mcrs: meta.node_mcrs,
            access_lists: meta.access_lists,
            node_settings: meta.node_settings,
            remote_active: None,
            node_neighbours: meta.node_neighbours,
            node_neighbours_meta: meta.node_neighbours_meta,
            last_trace: meta.last_trace,
            last_path_discovery: meta.last_path_discovery,
            advert_paths: meta.advert_paths,
            routing: meta.routing,
            discovered_nodes: meta.discovered_nodes,
            who_hears: WhoHearsSnapshot::default(),
            air_packets: meta.air_packets,
            own_stats: OwnStatsRecord {
                radio_failed_at_ms: 0,
                ..meta.own_stats
            },
            flood_region: meta.flood_region,
            flood_region_loaded: false,
            channel_regions: meta.channel_regions,
            region_survey: None,
            exported_private_key: meta.exported_private_key,
            auto_add_config: meta.auto_add_config,
            allowed_repeat_freqs: meta.allowed_repeat_freqs,
            custom_vars: meta.custom_vars,
            tuning: meta.tuning,
            send_tries: meta.send_tries,
            shared_at: None,
            resync_progress: None,
            removed_contacts: meta.removed_contacts,
            wifi_state: meta.wifi_state,
            sensor_series: meta.sensor_series,
            sensor_watches: meta.sensor_watches,
            unread_reaction_counts: meta.unread_reaction_counts,
            unread_reaction_msg_ids: meta.unread_reaction_msg_ids,
            contacts_cursor: meta.contacts_cursor,
            peer: None,
        });
        self.mcsp_state = mcsp_state;
    }

    pub fn restore(&mut self, snapshot: SessionSnapshot) {
        self.alerts = Default::default();
        self.verified_channels.clear();
        self.self_info = snapshot.self_info;
        if let Some(ref si) = self.self_info {
            self.routing_engine.on_self_key(&si.public_key);
        }
        self.device_info = snapshot.device_info;
        self.mcrs = snapshot.mcrs;
        self.battery = snapshot.battery;
        self.contacts.clear();
        for c in snapshot.contacts {
            self.contacts.insert(c.public_key.to_ascii_lowercase(), c);
        }
        self.channels.clear();
        for ch in snapshot.channels {
            self.channels.insert(ch.index, ch);
        }
        self.messages = snapshot.messages;
        self.ack_owners.clear();
        self.incoming_fingerprints.clear();
        for (conv, list) in self.messages.iter_mut() {
            for msg in list.iter_mut() {
                if msg.status == MessageStatus::Sending {
                    msg.status = MessageStatus::Failed;
                    if msg.error.is_none() {
                        msg.error = Some("Interrupted before send completed".into());
                    }
                }
                index_message_acks(&mut self.ack_owners, conv, msg);
                if let Some(fp) = incoming_message_fingerprint(conv, msg) {
                    self.incoming_fingerprints
                        .entry(conv.clone())
                        .or_default()
                        .insert(fp);
                }
                msg.next_retry_at = None;
            }
        }
        self.unread = snapshot.unread;
        self.unread_reactions = snapshot.unread_reactions;
        self.logins = snapshot.logins;
        self.consoles = snapshot.consoles;
        for list in self.consoles.values_mut() {
            for entry in list.iter_mut() {
                if entry.status == "queued" || entry.status == "waiting" || entry.status == "sent" {
                    entry.status = "timeout".into();
                }
            }
        }
        self.own_console = snapshot.own_console;
        for entry in self.own_console.iter_mut() {
            if entry.status == "queued" || entry.status == "waiting" || entry.status == "sent" {
                entry.status = "timeout".into();
            }
        }
        self.telemetry = snapshot.telemetry;
        self.node_stats = snapshot.node_stats;
        self.node_stats_raw = snapshot.node_stats_raw;
        self.status_history = snapshot.status_history;
        self.battery_history = snapshot.battery_history;
        self.reading_history = snapshot.reading_history;
        self.migrate_self_prefix_telemetry();
        self.owner_info = snapshot.owner_info;
        self.node_mcrs = snapshot.node_mcrs;
        self.access_lists = snapshot.access_lists;
        self.node_settings = snapshot.node_settings;
        self.remote_active = None;
        self.remote_timer_id = None;
        self.node_neighbours = snapshot.node_neighbours;
        self.node_neighbours_meta = snapshot.node_neighbours_meta;
        self.last_path_discovery = snapshot.last_path_discovery;
        self.advert_paths = snapshot.advert_paths;
        self.routing = snapshot.routing;
        self.flood_region = snapshot.flood_region;
        self.flood_region_loaded = false;
        self.cleared_temp_flood_scope = false;
        self.channel_regions = snapshot.channel_regions;
        self.region_survey = None;
        self.active_region_survey = None;
        self.exported_private_key = snapshot.exported_private_key;
        self.auto_add_config = snapshot.auto_add_config;
        self.allowed_repeat_freqs = snapshot.allowed_repeat_freqs;
        self.custom_vars = snapshot.custom_vars;
        self.tuning = snapshot.tuning;
        self.send_tries = snapshot.send_tries.clamp(1, 8);
        self.shared_at = None;
        self.resync_progress = None;
        self.active_resync = None;
        self.removed_contacts = snapshot.removed_contacts;
        self.wifi_state = snapshot.wifi_state;
        self.sensor_series = snapshot.sensor_series;
        self.sensor_watches = snapshot.sensor_watches;
        self.contacts_cursor = snapshot.contacts_cursor;
        self.who_hears = WhoHearsSnapshot::default();
        self.active_discover_tag = None;
        self.active_discover_timer_id = None;
        self.active_discover_is_survey = false;
        self.active_survey_check = None;
        self.active_sign = None;
        // On restart no conversation is open yet until the UI explicitly focuses one.
        self.focused = None;
        self.next_msg_seq = self
            .messages
            .values()
            .map(|v| v.len() as u64)
            .sum::<u64>()
            + 1;
    }

    /// Merges a backup snapshot into the current session (preserving live connection status).
    pub fn restore_backup(&mut self, snapshot: SessionSnapshot) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        for c in snapshot.contacts {
            let key = c.public_key.to_ascii_lowercase();
            self.contacts.entry(key).or_insert(c);
        }
        for ch in snapshot.channels {
            self.channels.entry(ch.index).or_insert(ch);
        }
        for (conv, msgs) in snapshot.messages {
            let dst = self.messages.entry(conv.clone()).or_default();
            for m in msgs {
                if !dst.iter().any(|existing| existing.id == m.id) {
                    out.push(SessionEffect::MessageAdded { message: m.clone() });
                    index_message_acks(&mut self.ack_owners, &conv, &m);
                    if let Some(fp) = incoming_message_fingerprint(&conv, &m) {
                        self.incoming_fingerprints
                            .entry(conv.clone())
                            .or_default()
                            .insert(fp);
                    }
                    dst.push(m);
                }
            }
            dst.sort_by_key(|m| (m.received_at, m.timestamp));
        }
        for (k, v) in snapshot.logins {
            self.logins.entry(k).or_insert(v);
        }
        for (secret, region) in snapshot.channel_regions {
            self.channel_regions
                .entry(secret.to_ascii_lowercase())
                .or_insert(region);
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    fn compute_unread_reactions(&self) -> (BTreeMap<String, u32>, BTreeMap<String, Vec<String>>) {
        let mut counts = BTreeMap::new();
        let mut msg_ids = BTreeMap::new();
        for (conv, list) in &self.messages {
            let mut found: Vec<(String, i64, usize)> = Vec::new();
            let mut total = 0u32;
            for (order, msg) in list.iter().enumerate() {
                let mut msg_unread = 0u32;
                let mut latest = i64::MIN;
                for r in &msg.reactions {
                    if r.unread {
                        msg_unread += 1;
                        if r.at > latest {
                            latest = r.at;
                        }
                    }
                }
                if msg_unread > 0 {
                    total += msg_unread;
                    found.push((msg.id.clone(), latest, order));
                }
            }
            if total > 0 {
                found.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| b.2.cmp(&a.2)));
                counts.insert(conv.clone(), total);
                msg_ids.insert(conv.clone(), found.into_iter().map(|f| f.0).collect());
            }
        }
        (counts, msg_ids)
    }

    pub fn meta_snapshot(&self) -> MetaSnapshot {
        let mut contacts: Vec<ContactRecord> = self.contacts.values().cloned().collect();
        contacts.sort_by(|a, b| {
            let ha = meshcore_domain::tidy::contact_heard_at_ms(
                a.last_advert,
                a.last_mod,
                a.last_heard_at,
            );
            let hb = meshcore_domain::tidy::contact_heard_at_ms(
                b.last_advert,
                b.last_mod,
                b.last_heard_at,
            );
            hb.cmp(&ha).then_with(|| a.name.cmp(&b.name))
        });
        let channels: Vec<ChannelRecord> = self.channels.values().cloned().collect();
        let (unread_reaction_counts, unread_reaction_msg_ids) = self.compute_unread_reactions();
        MetaSnapshot {
            alerts: self.alerts.clone(),
            mcsp_sync: self.mcsp_sync.clone(),
            mcsp_state: self.mcsp_state.clone(),
            radio_self_reads: self.radio_self_reads,
            radio_device_reads: self.radio_device_reads,
            status: self.status,
            self_info: self.self_info.clone(),
            device_info: self.device_info.clone(),
            mcrs: self.mcrs.clone(),
            battery: self.battery,
            contacts,
            channels,
            unread: self.unread.clone(),
            unread_reactions: self.unread_reactions.clone(),
            focused: self.focused.clone(),
            error: self.error.clone(),
            app_start_error_code: self.app_start_error_code,
            logins: self.logins.clone(),
            consoles: self.consoles.clone(),
            own_console: self.own_console.clone(),
            telemetry: self.telemetry.clone(),
            node_stats: self.node_stats.clone(),
            node_stats_raw: self.node_stats_raw.clone(),
            status_history: self.status_history.clone(),
            battery_history: self.battery_history.clone(),
            reading_history: self.reading_history.clone(),
            owner_info: self.owner_info.clone(),
            node_mcrs: self.node_mcrs.clone(),
            access_lists: self.access_lists.clone(),
            node_settings: self.node_settings.clone(),
            remote_active: self.remote_active.clone(),
            node_neighbours: self.node_neighbours.clone(),
            node_neighbours_meta: self.node_neighbours_meta.clone(),
            last_trace: self.last_trace.clone(),
            last_path_discovery: self.last_path_discovery.clone(),
            advert_paths: self.advert_paths.clone(),
            routing: self.routing.clone(),
            discovered_nodes: self.discovered_nodes.clone(),
            who_hears: self.who_hears.clone(),
            air_packets: self.air_packets.clone(),
            own_stats: self.own_stats.clone(),
            flood_region: self.flood_region.clone(),
            flood_region_loaded: self.flood_region_loaded,
            channel_regions: self.channel_regions.clone(),
            region_survey: self.region_survey.clone(),
            exported_private_key: self.exported_private_key.clone(),
            auto_add_config: self.auto_add_config,
            allowed_repeat_freqs: self.allowed_repeat_freqs.clone(),
            custom_vars: self.custom_vars.clone(),
            tuning: self.tuning,
            send_tries: self.send_tries,
            shared_at: self.shared_at,
            resync_progress: self.resync_progress.clone(),
            removed_contacts: self.removed_contacts.clone(),
            wifi_state: self.wifi_state.clone(),
            sensor_series: self.sensor_series.clone(),
            sensor_watches: self.sensor_watches.clone(),
            unread_reaction_counts,
            unread_reaction_msg_ids,
            contacts_cursor: self.contacts_cursor,
            peer: self.peer,
        }
    }

    pub fn messages_map(&self) -> &BTreeMap<String, Vec<MessageRecord>> {
        &self.messages
    }

    pub fn snapshot(&self) -> SessionSnapshot {
        let meta = self.meta_snapshot();
        SessionSnapshot {
            status: meta.status,
            self_info: meta.self_info,
            device_info: meta.device_info,
            mcrs: meta.mcrs,
            battery: meta.battery,
            contacts: meta.contacts,
            channels: meta.channels,
            messages: self.messages.clone(),
            unread: meta.unread,
            unread_reactions: meta.unread_reactions,
            focused: meta.focused,
            error: meta.error,
            logins: meta.logins,
            consoles: meta.consoles,
            own_console: meta.own_console,
            telemetry: meta.telemetry,
            node_stats: meta.node_stats,
            node_stats_raw: meta.node_stats_raw,
            status_history: meta.status_history,
            battery_history: meta.battery_history,
            reading_history: meta.reading_history,
            owner_info: meta.owner_info,
            node_mcrs: meta.node_mcrs,
            access_lists: meta.access_lists,
            node_settings: meta.node_settings,
            remote_active: meta.remote_active,
            node_neighbours: meta.node_neighbours,
            node_neighbours_meta: meta.node_neighbours_meta,
            last_trace: meta.last_trace,
            last_path_discovery: meta.last_path_discovery,
            advert_paths: meta.advert_paths,
            routing: meta.routing,
            discovered_nodes: meta.discovered_nodes,
            who_hears: meta.who_hears,
            air_packets: meta.air_packets,
            own_stats: meta.own_stats,
            flood_region: meta.flood_region,
            flood_region_loaded: meta.flood_region_loaded,
            channel_regions: meta.channel_regions,
            region_survey: meta.region_survey,
            exported_private_key: meta.exported_private_key,
            auto_add_config: meta.auto_add_config,
            allowed_repeat_freqs: meta.allowed_repeat_freqs,
            custom_vars: meta.custom_vars,
            tuning: meta.tuning,
            send_tries: meta.send_tries,
            shared_at: meta.shared_at,
            resync_progress: meta.resync_progress,
            removed_contacts: meta.removed_contacts,
            wifi_state: meta.wifi_state,
            sensor_series: meta.sensor_series,
            sensor_watches: meta.sensor_watches,
            unread_reaction_counts: meta.unread_reaction_counts,
            unread_reaction_msg_ids: meta.unread_reaction_msg_ids,
            contacts_cursor: meta.contacts_cursor,
            peer: meta.peer,
        }
    }

    pub fn status(&self) -> SessionStatus {
        self.status
    }

    pub fn connect(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        self.drop_peer_data_queues("reconnecting", &mut out);
        self.cancel_all_timers(&mut out);
        self.resolve_disconnected_radio_queue(now_ms, &mut out);
        self.pending.clear();
        self.pending_binary.clear();
        self.remote_active = None;
        self.remote_timer_id = None;
        self.mcrs = None;
        self.alerts = Default::default();
        self.mcsp_on_disconnect(now_ms, &mut out);
        self.flood_region_loaded = false;
        self.cleared_temp_flood_scope = false;
        self.active_region_survey = None;
        self.region_survey = None;
        self.active_discover_tag = None;
        self.active_discover_timer_id = None;
        if self.active_discover_is_survey {
            self.active_discover_is_survey = false;
            out.push(SessionEffect::SurveyAskResult {
                ok: false,
                replies: Vec::new(),
            });
        }
        if let Some(check) = self.active_survey_check.take() {
            out.push(SessionEffect::SurveyCheckResult {
                key: check.key,
                ok: false,
                refused: true,
                snrs: Vec::new(),
            });
        }
        if let Some(sign) = self.active_sign.take() {
            out.push(SessionEffect::SignResult {
                request_id: sign.request_id,
                signature: None,
                error: Some("reconnecting".into()),
            });
        }
        self.who_hears.listening = false;
        self.draining_messages = false;
        self.message_check_pending = false;
        self.draining_peer_data = false;
        self.peer_data_check_pending = false;
        self.sync_channels_remaining = 0;
        self.probed_empty_channels.clear();
        self.verified_channels.clear();
        if self.wifi_state.as_ref().is_some_and(|w| w.pending) {
            self.wifi_pending_disconnected = true;
        }
        self.peer = None;
        self.peer_version = 0;
        self.peer_keeping = None;
        self.peer_ready_emitted = false;
        self.peer_backlog.clear();
        self.mark_timers.clear();
        self.marks_told.clear();
        self.pending_marks.clear();
        self.echo_share_timers.clear();
        self.pending_echoes.clear();
        self.pending_deliveries.clear();
        self.shared_at = None;
        self.active_resync = None;
        self.resync_progress = None;
        self.error = None;
        self.app_start_error_code = None;
        self.status = SessionStatus::Connecting;

        let mut client = MeshCoreClient::new(now_ms, ClientConfig::default());
        let app_name = if self.app_name.is_empty() {
            DEFAULT_APP_NAME.to_string()
        } else {
            self.app_name.clone()
        };
        let (id, client_effects) = client.enqueue_app_start(&app_name);
        self.pending.insert(id, PendingOp::AppStart);
        self.client = Some(client);

        self.translate_client_effects(client_effects, now_ms, &mut out);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    // on_close fails both the in-flight request and everything behind it.
    // Only first attempts still inside the FIFO can safely return to the
    // outbox. The next link must verify the original channel key again.
    fn requeue_unsent_channels(&mut self, client: &MeshCoreClient, out: &mut Vec<SessionEffect>) {
        let mut unsent = HashSet::new();
        for id in client.unsent_ids() {
            let Some(PendingOp::SendChannel { conversation, message_id }) = self.pending.get(&id) else {
                continue;
            };
            let Some(row) = self.messages.get_mut(conversation)
                .and_then(|rows| rows.iter_mut().rev().find(|row| row.id == *message_id))
            else {
                continue;
            };
            if row.direction != MessageDirection::Out || row.status != MessageStatus::Sending
                || row.attempt != 0 || row.channel_fingerprint.is_none() || !row.echoes.is_empty()
            {
                continue;
            }
            row.status = MessageStatus::Queued;
            row.error = Some("Waiting for the radio to confirm the channel.".into());
            // The local FIFO never handed this request to the radio. A new
            // token is assigned only after the next link verifies the channel.
            self.radio_queued_text.remove(message_id);
            unsent.insert(row.id.clone());
            out.push(SessionEffect::MessageUpdated { message: row.clone() });
            self.pending.remove(&id);
        }
        if !unsent.is_empty() {
            self.echo_watch.retain(|_, entry| !unsent.contains(&entry.message_id));
            self.echo_watch_order.retain(|key| self.echo_watch.contains_key(key));
            out.push(SessionEffect::PersistRequired);
        }
    }

    pub fn disconnect(&mut self, reason: Option<String>, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if let Some(mut client) = self.client.take() {
            self.requeue_unsent_channels(&client, &mut out);
            let client_effects = client.on_close(reason.clone());
            self.translate_client_effects(client_effects, now_ms, &mut out);
        }
        let drop_msg = reason
            .as_deref()
            .map(|r| format!("link dropped: {r}"))
            .unwrap_or_else(|| "disconnected".into());
        self.drop_peer_data_queues(&drop_msg, &mut out);
        self.cancel_all_timers(&mut out);
        self.resolve_disconnected_radio_queue(now_ms, &mut out);
        self.pending.clear();
        self.pending_binary.clear();
        self.remote_active = None;
        self.remote_timer_id = None;
        self.mcrs = None;
        self.alerts = Default::default();
        self.mcsp_on_disconnect(now_ms, &mut out);
        self.flood_region_loaded = false;
        self.cleared_temp_flood_scope = false;
        self.active_region_survey = None;
        self.region_survey = None;
        self.active_resync = None;
        if let Some(rp) = self.resync_progress.as_mut() {
            if rp.running {
                rp.running = false;
                rp.error = Some(drop_msg.clone());
            }
        }
        self.active_discover_tag = None;
        self.active_discover_timer_id = None;
        if self.active_discover_is_survey {
            self.active_discover_is_survey = false;
            out.push(SessionEffect::SurveyAskResult {
                ok: false,
                replies: Vec::new(),
            });
        }
        if let Some(check) = self.active_survey_check.take() {
            out.push(SessionEffect::SurveyCheckResult {
                key: check.key,
                ok: false,
                refused: true,
                snrs: Vec::new(),
            });
        }
        if let Some(sign) = self.active_sign.take() {
            out.push(SessionEffect::SignResult {
                request_id: sign.request_id,
                signature: None,
                error: Some(drop_msg),
            });
        }
        self.who_hears.listening = false;
        self.draining_messages = false;
        self.message_check_pending = false;
        self.draining_peer_data = false;
        self.peer_data_check_pending = false;
        self.sync_channels_remaining = 0;
        self.probed_empty_channels.clear();
        self.verified_channels.clear();
        if self.wifi_state.as_ref().is_some_and(|w| w.pending) {
            self.wifi_pending_disconnected = true;
        }
        self.peer = None;
        self.peer_version = 0;
        self.peer_keeping = None;
        self.peer_ready_emitted = false;
        self.peer_backlog.clear();
        self.mark_timers.clear();
        self.marks_told.clear();
        self.pending_marks.clear();
        self.echo_share_timers.clear();
        self.pending_echoes.clear();
        self.pending_deliveries.clear();
        self.shared_at = None;
        // Hold any active DM auto-retry countdowns while offline; reconnect resumes them.
        for list in self.messages.values_mut() {
            for msg in list.iter_mut() {
                if msg.next_retry_at.is_some() {
                    msg.next_retry_at = None;
                    out.push(SessionEffect::MessageUpdated {
                        message: msg.clone(),
                    });
                }
            }
        }
        self.status = SessionStatus::Disconnected;
        self.app_start_error_code = None;
        if reason.is_some() {
            self.error = reason;
        }
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Loads cached radio identity into the session while remaining disconnected so the UI
    /// can open the workspace immediately offline and queue outgoing messages.
    pub fn resume_cached(
        &mut self,
        self_info: Option<SelfInfoRecord>,
        device_info: Option<DeviceInfo>,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if self.status != SessionStatus::Disconnected {
            return out;
        }
        if let Some(si) = self_info {
            let pk = si.public_key.clone();
            self.self_info = Some(si);
            if let Some(radio_key) = self.routing_engine.on_self_key(&pk) {
                out.push(SessionEffect::LinkBookLoadRequired { radio_key });
            }
        }
        if let Some(di) = device_info {
            self.device_info = Some(di);
        }
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Wipes all state for the current radio in memory (caller flushes `StorageOp::ForgetRadio`).
    pub fn forget_radio(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = self.disconnect(None, now_ms);
        self.self_info = None;
        self.device_info = None;
        self.mcrs = None;
        self.alerts = Default::default();
        self.mcsp_sync = Default::default();
        self.mcsp_state = Default::default();
        self.active_mcsp = None;
        self.battery = None;
        self.contacts.clear();
        self.channels.clear();
        self.messages.clear();
        self.unread.clear();
        self.unread_reactions.clear();
        self.logins.clear();
        self.consoles.clear();
        self.own_console.clear();
        self.telemetry.clear();
        self.node_stats.clear();
        self.node_stats_raw.clear();
        self.status_history.clear();
        self.battery_history.clear();
        self.reading_history.clear();
        self.owner_info.clear();
        self.node_mcrs.clear();
        self.access_lists.clear();
        self.node_settings.clear();
        self.node_neighbours.clear();
        self.node_neighbours_meta.clear();
        self.last_trace = None;
        self.last_path_discovery = None;
        self.advert_paths.clear();
        self.routing = RoutingConfigRecord::default();
        self.discovered_nodes.clear();
        self.air_packets.clear();
        self.own_stats = OwnStatsRecord::default();
        self.flood_region = None;
        self.flood_region_loaded = false;
        self.channel_regions.clear();
        self.exported_private_key = None;
        self.auto_add_config = None;
        self.allowed_repeat_freqs = None;
        self.custom_vars.clear();
        self.tuning = None;
        self.shared_at = None;
        self.resync_progress = None;
        self.active_resync = None;
        self.removed_contacts.clear();
        self.wifi_state = None;
        self.wifi_pending_since_ms = None;
        self.wifi_pending_uptime = None;
        self.wifi_pending_disconnected = false;
        self.sensor_series.clear();
        self.sensor_watches.clear();
        self.contacts_cursor = 0;
        self.pending_heard_at.clear();
        self.echo_watch.clear();
        self.echo_watch_order.clear();
        self.heard_packets.clear();
        self.claimed_heard.clear();
        self.reaction_watch.clear();
        self.reaction_watch_order.clear();
        self.ack_owners.clear();
        self.incoming_fingerprints.clear();
        self.pending_reactions.clear();
        self.focused = None;
        self.error = None;
        self.app_start_error_code = None;
        self.routing_engine = RoutingEngine::new();
        out.push(SessionEffect::RoutingChanged);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn set_record_frames(&mut self, enabled: bool) {
        self.record_frames = enabled;
        if !enabled {
            self.recent_frames.clear();
        }
    }

    pub fn is_recording_frames(&self) -> bool {
        self.record_frames
    }

    pub fn recent_frames(&self) -> Vec<RecordedFrameRecord> {
        self.recent_frames.iter().cloned().collect()
    }

    fn record_frame_entry(&mut self, direction: &str, bytes: &[u8], now_ms: i64) {
        if !self.record_frames {
            return;
        }
        let kind = if direction == "in" {
            let f = decode_frame(bytes);
            format!("{:?}", FrameKind::of(&f))
        } else {
            format!("cmd 0x{:02x}", bytes.first().copied().unwrap_or(0))
        };
        if self.recent_frames.len() >= MAX_RECORDED_FRAMES {
            self.recent_frames.pop_front();
        }
        self.recent_frames.push_back(RecordedFrameRecord {
            at_ms: now_ms,
            direction: direction.to_string(),
            hex: to_hex(bytes),
            kind,
        });
    }

    pub fn set_send_tries(&mut self, tries: u8) -> Vec<SessionEffect> {
        let clamped = tries.clamp(1, 8);
        if self.send_tries != clamped {
            self.send_tries = clamped;
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    pub fn on_frame(&mut self, bytes: &[u8], now_ms: i64) -> Vec<SessionEffect> {
        self.record_frame_entry("in", bytes, now_ms);
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let client_effects = client.on_frame(bytes, now_ms);
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn on_frames_batch(&mut self, frames: &[Vec<u8>], now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::with_capacity(frames.len() * 2);
        for frame in frames {
            self.record_frame_entry("in", frame, now_ms);
            let Some(client) = self.client.as_mut() else {
                break;
            };
            let client_effects = client.on_frame(frame, now_ms);
            self.translate_client_effects(client_effects, now_ms, &mut out);
        }
        out
    }

    pub fn on_write_done(
        &mut self,
        write_id: u64,
        ok: bool,
        error: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let client_effects = if ok {
            client.on_write_done(RequestId(write_id))
        } else {
            client.on_write_error(
                RequestId(write_id),
                error.unwrap_or_else(|| "write failed".into()),
            )
        };
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn on_timeout(&mut self, timer_id: u64, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(target) = self.timers.remove(&timer_id) else {
            return out;
        };
        match target {
            TimerTarget::Client { req_id, generation } => {
                self.timer_by_req_gen.remove(&(req_id, generation));
                let Some(client) = self.client.as_mut() else {
                    return out;
                };
                let client_effects = client.on_timeout(req_id, generation, now_ms);
                self.translate_client_effects(client_effects, now_ms, &mut out);
            }
            TimerTarget::PeerDataPump { peer_prefix } => {
                if self.peer_data_pump_timers.get(&peer_prefix) == Some(&timer_id) {
                    self.peer_data_pump_timers.remove(&peer_prefix);
                }
                self.pump_peer_data_queue(&peer_prefix, now_ms, &mut out);
            }
            TimerTarget::PeerDataRetry {
                peer_prefix,
                packet_id,
            } => {
                self.on_peer_data_retry_timer(&peer_prefix, &packet_id, timer_id, now_ms, &mut out);
            }
            TimerTarget::Routing { token } => {
                if self.routing_timers.get(&token) == Some(&timer_id) {
                    self.routing_timers.remove(&token);
                }
                let cmds = self.with_routing_engine(|eng, ctx, cmds| {
                    eng.on_timer(ctx, token, now_ms, cmds);
                });
                self.apply_routing_cmds(cmds, now_ms, &mut out);
            }
            TimerTarget::RegionSurveyListen => {
                self.on_region_survey_listen_done(timer_id, now_ms, &mut out);
            }
            TimerTarget::RegionSurveyWait { tag } => {
                self.on_region_survey_wait_timeout(timer_id, tag, now_ms, &mut out);
            }
            TimerTarget::NodeDiscover { tag } => {
                if self.active_discover_tag == Some(tag)
                    && self.active_discover_timer_id == Some(timer_id)
                {
                    self.active_discover_tag = None;
                    self.active_discover_timer_id = None;
                    self.who_hears.listening = false;
                    let is_survey = std::mem::take(&mut self.active_discover_is_survey);
                    out.push(SessionEffect::Log {
                        line: format!("{} repeater(s) answered", self.discovered_nodes.len()),
                    });
                    if is_survey {
                        let replies = self
                            .discovered_nodes
                            .iter()
                            .filter(|h| h.node_type == ADV_TYPE_REPEATER)
                            .cloned()
                            .collect();
                        out.push(SessionEffect::SurveyAskResult { ok: true, replies });
                    }
                    out.push(SessionEffect::MetaChanged);
                    out.push(SessionEffect::StateChanged);
                }
            }
            TimerTarget::SurveyCheck { tag } => {
                if self
                    .active_survey_check
                    .as_ref()
                    .is_some_and(|c| c.tag == tag && c.timer_id == Some(timer_id))
                {
                    if let Some(check) = self.active_survey_check.take() {
                        out.push(SessionEffect::SurveyCheckResult {
                            key: check.key,
                            ok: false,
                            refused: false,
                            snrs: Vec::new(),
                        });
                    }
                }
            }
            TimerTarget::RemoteActivity { id } => {
                if self.remote_active.as_ref().is_some_and(|j| j.id == id) {
                    self.remote_active = None;
                    self.remote_timer_id = None;
                    out.push(SessionEffect::MetaChanged);
                    out.push(SessionEffect::StateChanged);
                }
            }
            TimerTarget::CliReplyTimeout { key, entry_id } => {
                let mut timed_out = false;
                if let Some(list) = self.consoles.get_mut(&key) {
                    if let Some(entry) = list.iter_mut().rev().find(|e| e.id == entry_id) {
                        if entry.status == "waiting" || entry.status == "sent" {
                            entry.status = "timeout".into();
                            timed_out = true;
                        }
                    }
                }
                if timed_out {
                    self.clear_remote_activity_for(&key, &mut out);
                    out.push(SessionEffect::PersistRequired);
                    out.push(SessionEffect::MetaChanged);
                    out.push(SessionEffect::StateChanged);
                }
            }
            TimerTarget::RadioQueuePoll { message_id, token } => {
                if let Some(wait) = self.radio_queued_text.get(&message_id) {
                    if wait.token == token {
                        if now_ms >= wait.deadline || self.client.is_none() {
                            self.fail_radio_queue(&message_id, "Статус передачи неизвестен", now_ms, &mut out);
                        } else if let Some(client) = self.client.as_mut() {
                            let mut body = vec![1, 0];
                            body.extend_from_slice(&token.to_le_bytes());
                            let (id, effs) = client.enqueue_mcrs(SUB_TX_QUEUE, Some(&body));
                            self.pending.insert(id, PendingOp::RadioQueueStatus { message_id, token });
                            self.translate_client_effects(effs, now_ms, &mut out);
                        }
                    }
                }
            }
            TimerTarget::MessageAck {
                conversation,
                message_id,
            } => {
                if self.msg_ack_timers.get(&message_id) == Some(&timer_id) {
                    self.msg_ack_timers.remove(&message_id);
                    self.on_message_ack_timeout(&conversation, &message_id, now_ms, &mut out);
                }
            }
            TimerTarget::MessageRetry {
                conversation,
                message_id,
            } => {
                if self.msg_retry_timers.get(&message_id) == Some(&timer_id) {
                    self.msg_retry_timers.remove(&message_id);
                    self.execute_auto_retry(&conversation, &message_id, now_ms, &mut out);
                }
            }
            TimerTarget::ChannelSilence {
                conversation,
                message_id,
            } => {
                if self.msg_silence_timers.get(&message_id) == Some(&timer_id) {
                    self.msg_silence_timers.remove(&message_id);
                    if let Some(list) = self.messages.get_mut(&conversation) {
                        if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                            if msg.status == MessageStatus::Sent && msg.echoes.is_empty() {
                                msg.status = MessageStatus::Unheard;
                                out.push(SessionEffect::MessageUpdated {
                                    message: msg.clone(),
                                });
                                out.push(SessionEffect::StateChanged);
                            }
                        }
                    }
                }
            }
            TimerTarget::ReactionSilence {
                conversation,
                message_id,
                emoji,
            } => {
                if self.reaction_silence_timers.get(&message_id) == Some(&timer_id) {
                    self.reaction_silence_timers.remove(&message_id);
                    if let Some(list) = self.messages.get_mut(&conversation) {
                        if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                            if let Some(r) = msg
                                .reactions
                                .iter_mut()
                                .find(|r| r.mine && r.emoji == emoji)
                            {
                                if r.relays == 0 && !r.unheard {
                                    r.unheard = true;
                                    out.push(SessionEffect::MessageUpdated {
                                        message: msg.clone(),
                                    });
                                    out.push(SessionEffect::StateChanged);
                                }
                            }
                        }
                    }
                }
            }
            TimerTarget::ReadMark { conversation } => {
                if self.mark_timers.get(&conversation) == Some(&timer_id) {
                    self.mark_timers.remove(&conversation);
                    self.tell_mark(&conversation, now_ms, &mut out);
                }
            }
            TimerTarget::EchoShare {
                conversation,
                message_id,
            } => {
                if self.echo_share_timers.get(&message_id) == Some(&timer_id) {
                    self.echo_share_timers.remove(&message_id);
                    self.tell_echoes(&conversation, &message_id, now_ms, &mut out);
                }
            }
            TimerTarget::McspRespTimeout { seq_gen, req_tag } => {
                self.on_mcsp_resp_timeout(seq_gen, req_tag, now_ms, &mut out);
            }
            TimerTarget::McspRetryBackoff { seq_gen } => {
                self.on_mcsp_retry_backoff(seq_gen, now_ms, &mut out);
            }
        }
        out
    }

    pub fn focus(&mut self, conversation: Option<String>) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let changed = self.focused != conversation;
        self.focused = conversation.clone();
        self.focused_scroll_read = false;
        self.focused_at_bottom = conversation.is_some();
        let mut cleared_conv: Option<String> = None;
        let mut cleared_react = false;
        if let Some(ref conv) = conversation {
            if self.unread.remove(conv).is_some() {
                cleared_conv = Some(conv.clone());
            }
            if self.unread_reactions.remove(conv).is_some() {
                cleared_react = true;
            }
            self.mark_later(conv, &mut out);
        }
        if let Some(conv) = cleared_conv {
            out.push(SessionEffect::UnreadChanged {
                conversation: conv,
                count: 0,
            });
            if cleared_react {
                out.push(SessionEffect::PersistRequired);
            }
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        } else if cleared_react {
            out.push(SessionEffect::PersistRequired);
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        } else if changed {
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    /// Sets the conversation currently visible on screen in scroll-based read mode.
    ///
    /// Unlike [`Self::focus`], this does not clear `unread` on entry: the UI advances
    /// the read watermark via [`Self::mark_read_up_to`] as messages scroll into view.
    /// While `at_bottom` is true and no unread backlog remains, newly arriving messages
    /// stay read immediately without badge flicker; otherwise they increment `unread`
    /// until scrolled into sight.
    pub fn set_viewing(
        &mut self,
        conversation: Option<String>,
        at_bottom: bool,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let next_at_bottom = conversation.is_some() && at_bottom;
        let changed = self.focused != conversation;
        self.focused = conversation;
        self.focused_scroll_read = true;
        self.focused_at_bottom = next_at_bottom;
        if changed {
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    /// Advances the read watermark of `conversation` through `message_id` (inclusive).
    ///
    /// Strictly monotonic: scrolling back up to an older message never re-adds unread
    /// messages. Schedules a debounced peer `ReadMark` reflecting the new watermark.
    pub fn mark_read_up_to(
        &mut self,
        conversation: &str,
        message_id: &str,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cur = *self.unread.get(conversation).unwrap_or(&0);
        if cur == 0 {
            return out;
        }
        let Some(list) = self.messages.get(conversation) else {
            return out;
        };
        let Some(pos) = list.iter().rposition(|m| m.id == message_id) else {
            return out;
        };
        let remaining = list[pos + 1..]
            .iter()
            .filter(|m| m.direction == MessageDirection::In)
            .count() as u32;
        if remaining >= cur {
            return out;
        }
        if remaining > 0 {
            self.unread.insert(conversation.to_string(), remaining);
        } else {
            self.unread.remove(conversation);
        }
        self.mark_later(conversation, &mut out);
        out.push(SessionEffect::UnreadChanged {
            conversation: conversation.to_string(),
            count: remaining,
        });
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Explicitly marks an entire conversation read: clears unread messages and
    /// unread reactions together, and schedules a peer `ReadMark`.
    pub fn mark_read(&mut self, conversation: &str) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let had_unread = self.unread.remove(conversation).is_some();
        if had_unread {
            self.mark_later(conversation, &mut out);
            out.push(SessionEffect::UnreadChanged {
                conversation: conversation.to_string(),
                count: 0,
            });
        }
        let react_effects = self.mark_reactions_read(conversation, &[]);
        let react_emitted_meta = !react_effects.is_empty();
        out.extend(react_effects);
        if had_unread && !react_emitted_meta {
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    fn record_incoming_unread(&mut self, conversation: &str, out: &mut Vec<SessionEffect>) {
        let auto_read = self.focused.as_deref() == Some(conversation)
            && (!self.focused_scroll_read
                || (self.focused_at_bottom && *self.unread.get(conversation).unwrap_or(&0) == 0));
        if !auto_read {
            let count = {
                let entry = self.unread.entry(conversation.to_string()).or_insert(0);
                *entry += 1;
                *entry
            };
            out.push(SessionEffect::UnreadChanged {
                conversation: conversation.to_string(),
                count,
            });
        } else {
            self.mark_later(conversation, out);
        }
    }

    pub fn send_direct(
        &mut self,
        contact_pub_key_hex: &str,
        text: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.send_direct_options(contact_pub_key_hex, text, false, None, now_ms)
    }

    /// Sends a direct message with explicit `flood` override and optional pre-packed `original` text.
    /// When disconnected from a known/cached radio, queues the message as `MessageStatus::Queued`
    /// and transmits it automatically when the link returns to `Ready`.
    pub fn send_direct_options(
        &mut self,
        contact_pub_key_hex: &str,
        text: &str,
        flood: bool,
        original: Option<&str>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let trimmed = text.trim();
        if trimmed.is_empty() {
            return out;
        }
        let key_hex = contact_pub_key_hex.to_ascii_lowercase();
        let Ok(key_bytes) = from_hex(&key_hex) else {
            out.push(SessionEffect::Log {
                line: format!("send_direct: invalid hex key {key_hex}"),
            });
            return out;
        };
        if key_bytes.len() < PUB_KEY_PREFIX_SIZE {
            out.push(SessionEffect::Log {
                line: "send_direct: key shorter than 6 bytes".into(),
            });
            return out;
        }
        let timestamp = (now_ms / 1000).max(0) as u32;
        let cmd = match commands::send_text_message(
            &key_bytes[..PUB_KEY_PREFIX_SIZE],
            trimmed,
            TXT_TYPE_PLAIN,
            0,
            timestamp,
        ) {
            Ok(bytes) => bytes,
            Err(err) => {
                out.push(SessionEffect::Log {
                    line: format!("send_direct: {err}"),
                });
                return out;
            }
        };

        let is_room = self
            .contacts
            .get(&key_hex)
            .is_some_and(|c| c.kind == ADV_TYPE_ROOM);
        let max_attempts = if is_room {
            1
        } else {
            u32::from(self.send_tries.clamp(1, 8))
        };
        let conversation = contact_conversation(&key_hex);
        let msg_id = self.alloc_msg_id(now_ms);
        let sender_name = self.self_info.as_ref().map(|s| s.name.clone());
        let orig_opt = original
            .map(str::trim)
            .filter(|o| !o.is_empty() && *o != trimmed)
            .map(str::to_string);

        let has_client = self.client.is_some();
        let (initial_status, initial_error) = if has_client {
            (MessageStatus::Sending, None)
        } else if self.self_info.is_some() {
            (MessageStatus::Queued, None)
        } else {
            (MessageStatus::Failed, Some("Radio disconnected".into()))
        };

        let record = MessageRecord {
            room_author_prefix: None,
            id: msg_id.clone(),
            conversation: conversation.clone(),
            direction: MessageDirection::Out,
            text: trimmed.to_string(),
            sender_name,
            timestamp,
            received_at: now_ms,
            snr: None,
            hops: None,
            status: initial_status,
            ack_tag: None,
            round_trip_ms: None,
            error: initial_error,
            reactions: Vec::new(),
            attempt: 0,
            echoes: Vec::new(),
            route_hex: None,
            flood: !has_client && flood,
            original: orig_opt,
            sent_at: i64::from(timestamp),
            max_attempts,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: None,
        };
        self.messages
            .entry(conversation.clone())
            .or_default()
            .push(record.clone());
        out.push(SessionEffect::MessageAdded { message: record });

        if has_client {
            if flood
                && self
                    .contacts
                    .get(&key_hex)
                    .is_some_and(|c| c.out_path_len != OUT_PATH_UNKNOWN)
            {
                out.extend(self.reset_contact_path(&key_hex, now_ms));
            } else {
                out.extend(self.ensure_fresh_route_for(&key_hex, now_ms));
            }
            let route_hex = if flood {
                None
            } else {
                self.current_route_hex_for(&key_hex)
            };
            let cmd = self.track_radio_text(&msg_id, &conversation, cmd, now_ms);
            if let Some(client) = self.client.as_mut() {
                let (id, client_effects) = client.enqueue_send_text_message(cmd, now_ms);
                self.pending.insert(
                    id,
                    PendingOp::SendDirect {
                        message_id: msg_id,
                        conversation,
                        route_hex,
                    },
                );
                self.translate_client_effects(client_effects, now_ms, &mut out);
            }
        }

        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn send_channel(
        &mut self,
        channel_index: u8,
        text: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.send_channel_options(channel_index, text, None, now_ms)
    }

    /// Sends a channel message with optional pre-packed `original` text.
    /// When disconnected from a known/cached radio, queues as `MessageStatus::Queued`
    /// and transmits automatically upon reconnect.
    pub fn send_channel_options(
        &mut self,
        channel_index: u8,
        text: &str,
        original: Option<&str>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let trimmed = text.trim();
        if trimmed.is_empty() {
            return out;
        }
        let timestamp = (now_ms / 1000).max(0) as u32;
        let sender_name = self.self_info.as_ref().map(|s| s.name.clone());
        let cmd = match commands::send_channel_text_message(
            channel_index,
            trimmed,
            timestamp,
            sender_name.as_deref(),
        ) {
            Ok(bytes) => bytes,
            Err(err) => {
                out.push(SessionEffect::Log {
                    line: format!("send_channel: {err}"),
                });
                return out;
            }
        };

        let conversation = channel_conversation(channel_index);
        let msg_id = self.alloc_msg_id(now_ms);
        let orig_opt = original
            .map(str::trim)
            .filter(|o| !o.is_empty() && *o != trimmed)
            .map(str::to_string);
        let fingerprint = self.channel_fingerprint(channel_index);
        let hold = self.channel_hold_reason(channel_index, fingerprint.as_deref());
        let has_client = self.client.is_some() && hold.is_none();
        let (initial_status, initial_error) = if has_client {
            (MessageStatus::Sending, None)
        } else if self.self_info.is_some() {
            (MessageStatus::Queued, hold.map(str::to_owned))
        } else {
            (MessageStatus::Failed, Some("Radio disconnected".into()))
        };

        let record = MessageRecord {
            room_author_prefix: None,
            id: msg_id.clone(),
            conversation: conversation.clone(),
            direction: MessageDirection::Out,
            text: trimmed.to_string(),
            sender_name,
            timestamp,
            received_at: now_ms,
            snr: None,
            hops: None,
            status: initial_status,
            ack_tag: None,
            round_trip_ms: None,
            error: initial_error,
            reactions: Vec::new(),
            attempt: 0,
            echoes: Vec::new(),
            route_hex: None,
            flood: true,
            original: orig_opt,
            sent_at: i64::from(timestamp),
            max_attempts: 1,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: fingerprint,
        };
        self.messages
            .entry(conversation.clone())
            .or_default()
            .push(record.clone());
        out.push(SessionEffect::MessageAdded { message: record });

        if has_client {
            self.register_channel_echo_watch(channel_index, &conversation, &msg_id, timestamp, trimmed, now_ms);
            self.enqueue_channel_scoped_request(
                channel_index,
                RequestSpec::ok("sendChannelTextMessage", cmd),
                PendingOp::SendChannel {
                    message_id: msg_id,
                    conversation,
                },
                now_ms,
                &mut out,
            );
        }

        if self.client.is_some() && self.status == SessionStatus::Ready
            && !self.verified_channels.contains(&channel_index) {
            self.request_channel_read(channel_index, now_ms, &mut out);
        }
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Cancels and removes a `Queued` outgoing message that has not yet been transmitted.
    pub fn discard_queued_message(
        &mut self,
        conversation: &str,
        message_id: &str,
    ) -> Vec<SessionEffect> {
        let Some(list) = self.messages.get_mut(conversation) else {
            return Vec::new();
        };
        let before = list.len();
        list.retain(|m| !(m.id == message_id && m.status == MessageStatus::Queued));
        if list.len() != before {
            vec![
                SessionEffect::MessageDeleted {
                    conversation: conversation.to_string(),
                    message_id: message_id.to_string(),
                },
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    /// Cancels automatic retry scheduling for an outgoing message without deleting it.
    pub fn cancel_message_retry(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if let Some(tid) = self.msg_retry_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        let mut updated_status = None;
        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                msg.next_retry_at = None;
                msg.max_attempts = u32::from(msg.attempt) + 1;
                updated_status = Some(msg.status);
                out.push(SessionEffect::MessageUpdated {
                    message: msg.clone(),
                });
                out.push(SessionEffect::StateChanged);
            }
        }
        if let Some(status) = updated_status {
            let mut rcmds = Vec::new();
            self.routing_engine.on_message_status(
                conversation,
                message_id,
                status,
                false,
                now_ms,
                &mut rcmds,
            );
            self.apply_routing_cmds(rcmds, now_ms, &mut out);
        }
        out
    }

    fn current_route_hex_for(&self, key_hex: &str) -> Option<String> {
        let c = self.contacts.get(&key_hex.to_ascii_lowercase())?;
        let relays = contact_route(c.out_path_len as i32, &c.out_path)?;
        Some(relays.join(" "))
    }

    fn channel_echo_key(&self, channel_index: u8, timestamp: u32, text: &str) -> Option<String> {
        let channel = self.channels.get(&channel_index)?;
        let sender = &self.self_info.as_ref()?.name;
        let secret: [u8; 16] = from_hex(&channel.secret).ok()?.try_into().ok()?;
        Some(to_hex(&group_text_payload(&secret, timestamp, sender, text)))
    }

    fn register_channel_echo_watch(
        &mut self,
        channel_index: u8,
        conversation: &str,
        msg_id: &str,
        timestamp: u32,
        text: &str,
        now_ms: i64,
    ) {
        let Some(key) = self.channel_echo_key(channel_index, timestamp, text) else {
            return;
        };
        self.insert_echo_watch(
            key,
            EchoWatchEntry {
                conversation: conversation.to_string(),
                message_id: msg_id.to_string(),
                at_ms: now_ms,
                incoming: false,
            },
            now_ms,
        );
    }

    fn insert_echo_watch(&mut self, key: String, entry: EchoWatchEntry, now_ms: i64) {
        // O(1) amortized FIFO eviction & expiry check so message bursts stay strictly linear.
        while let Some(front) = self.echo_watch_order.front() {
            let expired = self.echo_watch.get(front).is_none_or(|w| {
                let max_age = if w.incoming {
                    IN_ECHO_WINDOW_MS
                } else {
                    ECHO_WINDOW_MS
                };
                now_ms - w.at_ms > max_age
            });
            if expired || self.echo_watch.len() >= MAX_ECHO_WATCH {
                if let Some(old_k) = self.echo_watch_order.pop_front() {
                    self.echo_watch.remove(&old_k);
                }
            } else {
                break;
            }
        }
        if !self.echo_watch.contains_key(&key) {
            self.echo_watch_order.push_back(key.clone());
        }
        self.echo_watch.insert(key, entry);
    }

    fn on_became_ready(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        // Apply any peer entries buffered before the session became ready.
        let backlog = std::mem::take(&mut self.peer_backlog);
        for (key, value) in backlog {
            self.take_peer_entry(&key, &value, now_ms, out);
        }
        if !self.draining_messages {
            self.maybe_emit_peer_ready(now_ms, out);
        }
        // Flush queued offline messages (oldest first) and resume held DM auto-retries.
        let mut queued: Vec<(i64, String, String)> = Vec::new();
        let mut held_retries: Vec<(String, String)> = Vec::new();
        for (conv, list) in &self.messages {
            for msg in list {
                if msg.direction != MessageDirection::Out {
                    continue;
                }
                if msg.status == MessageStatus::Queued {
                    queued.push((msg.received_at, conv.clone(), msg.id.clone()));
                } else if msg.status == MessageStatus::Unconfirmed
                    && conv.starts_with("c:")
                    && msg.next_retry_at.is_none()
                    && !self.msg_retry_timers.contains_key(&msg.id)
                    && !self.msg_ack_timers.contains_key(&msg.id)
                    && u32::from(msg.attempt) + 1 < msg.max_attempts
                {
                    let key_hex = conv.trim_start_matches("c:");
                    let is_room = self
                        .contacts
                        .get(key_hex)
                        .is_some_and(|c| c.kind == ADV_TYPE_ROOM);
                    if !is_room {
                        held_retries.push((conv.clone(), msg.id.clone()));
                    }
                }
            }
        }
        queued.sort_by_key(|q| q.0);
        let mut last_ts = 0u32;
        for (_, conv, msg_id) in queued {
            self.transmit_queued_message(&conv, &msg_id, &mut last_ts, now_ms, out);
        }
        for (conv, msg_id) in held_retries {
            self.execute_auto_retry(&conv, &msg_id, now_ms, out);
        }
        if self.wifi_state.as_ref().is_some_and(|w| w.pending) {
            self.enqueue_stats_core_if_idle(now_ms, out);
        }
    }

    fn channel_fingerprint(&self, index: u8) -> Option<String> {
        use sha2::{Digest, Sha256};
        let secret = from_hex(&self.channels.get(&index)?.secret).ok()?;
        (secret.len() == 16).then(|| to_hex(&Sha256::digest(&secret)))
    }

    fn channel_hold_reason(&self, index: u8, expected: Option<&str>) -> Option<&'static str> {
        let Some(expected) = expected else {
            return Some("Original channel unknown. Copy the text into the intended channel to send.");
        };
        let being_changed = self.pending.values().any(
            |op| matches!(op, PendingOp::SetChannel { index: slot, .. } if *slot == index),
        );
        if !self.verified_channels.contains(&index) || being_changed {
            return Some("Waiting for the radio to confirm the channel.");
        }
        if self.channel_fingerprint(index).as_deref() != Some(expected) {
            return Some("The original channel is not in this slot. Message not sent.");
        }
        None
    }

    /// Check before touching timestamps, attempt counters or timers. An ambiguous legacy
    /// row stays in the outbox, inspectable and cancellable, without guessing its audience.
    fn hold_channel_message(
        &mut self,
        conversation: &str,
        message_id: &str,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let Some(index) = conversation.strip_prefix("ch:").and_then(|s| s.parse().ok()) else {
            return false;
        };
        let Some((pos, msg)) = self.messages.get(conversation)
            .and_then(|list| list.iter().enumerate().find(|(_, m)| m.id == message_id)) else {
            return true;
        };
        let Some(reason) = self.channel_hold_reason(index, msg.channel_fingerprint.as_deref()) else {
            return false;
        };
        if msg.error.as_deref() != Some(reason) {
            if let Some(row) = self.messages.get_mut(conversation).and_then(|list| list.get_mut(pos)) {
                row.error = Some(reason.into());
                out.push(SessionEffect::MessageUpdated { message: row.clone() });
                out.push(SessionEffect::StateChanged);
            }
        }
        true
    }

    fn channel_confirmed(&mut self, index: u8, now_ms: i64, out: &mut Vec<SessionEffect>) {
        self.verified_channels.insert(index);
        if self.status != SessionStatus::Ready {
            return;
        }
        let conv = channel_conversation(index);
        let mut queued: Vec<_> = self.messages.get(&conv).into_iter().flatten()
            .filter(|m| m.status == MessageStatus::Queued && m.direction == MessageDirection::Out)
            .map(|m| (m.received_at, m.id.clone()))
            .collect();
        queued.sort_by_key(|e| e.0);
        let mut last_ts = 0;
        for (_, id) in queued {
            self.transmit_queued_message(&conv, &id, &mut last_ts, now_ms, out);
        }
    }

    fn transmit_queued_message(
        &mut self,
        conversation: &str,
        message_id: &str,
        last_ts: &mut u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.client.is_none() || self.hold_channel_message(conversation, message_id, out) {
            return;
        }
        let Some((text, attempt, old_ts, want_flood)) = self
            .messages
            .get(conversation)
            .and_then(|list| list.iter().find(|m| m.id == message_id && m.status == MessageStatus::Queued))
            .map(|m| (m.text.clone(), m.attempt, m.timestamp, m.flood))
        else {
            return;
        };
        let is_channel = conversation.starts_with("ch:");
        let keep_stamp = attempt > 0 && !is_channel;
        let now_sec = (now_ms / 1000).max(0) as u32;
        let timestamp = if keep_stamp {
            old_ts
        } else {
            let min_next = if attempt > 0 { old_ts.saturating_add(1) } else { old_ts };
            now_sec.max(last_ts.saturating_add(1)).max(min_next)
        };
        *last_ts = timestamp;
        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.iter_mut().find(|m| m.id == message_id) {
                if attempt > 0 && timestamp != old_ts && !msg.past_stamps.contains(&old_ts) {
                    msg.past_stamps.push(old_ts);
                }
                msg.status = MessageStatus::Sending;
                msg.timestamp = timestamp;
                msg.sent_at = i64::from(now_sec.max(timestamp));
                msg.error = None;
                out.push(SessionEffect::MessageUpdated {
                    message: msg.clone(),
                });
            }
        }
        if let Some(key_hex) = conversation.strip_prefix("c:") {
            if want_flood
                && self
                    .contacts
                    .get(key_hex)
                    .is_some_and(|c| c.out_path_len != OUT_PATH_UNKNOWN)
            {
                out.extend(self.reset_contact_path(key_hex, now_ms));
            } else {
                out.extend(self.ensure_fresh_route_for(key_hex, now_ms));
            }
            let route_hex = if want_flood {
                None
            } else {
                self.current_route_hex_for(key_hex)
            };
            if let Ok(key_bytes) = from_hex(key_hex) {
                if key_bytes.len() >= PUB_KEY_PREFIX_SIZE {
                    let wire_attempt = if text.len() > 158 && attempt > 3 {
                        attempt & 3
                    } else {
                        attempt
                    };
                    if let Ok(cmd) = commands::send_text_message(
                        &key_bytes[..PUB_KEY_PREFIX_SIZE],
                        &text,
                        TXT_TYPE_PLAIN,
                        wire_attempt,
                        timestamp,
                    ) {
                        let cmd = self.track_radio_text(message_id, conversation, cmd, now_ms);
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue_send_text_message(cmd, now_ms);
                            self.pending.insert(
                                id,
                                PendingOp::SendDirect {
                                    message_id: message_id.to_string(),
                                    conversation: conversation.to_string(),
                                    route_hex,
                                },
                            );
                            self.translate_client_effects(effs, now_ms, out);
                        }
                    }
                }
            }
        } else if let Some(ch_str) = conversation.strip_prefix("ch:") {
            if let Ok(ch_idx) = ch_str.parse::<u8>() {
                let sender_name = self.self_info.as_ref().map(|s| s.name.clone());
                if let Ok(cmd) = commands::send_channel_text_message(
                    ch_idx,
                    &text,
                    timestamp,
                    sender_name.as_deref(),
                ) {
                    self.register_channel_echo_watch(
                        ch_idx,
                        conversation,
                        message_id,
                        timestamp,
                        &text,
                        now_ms,
                    );
                    self.enqueue_channel_scoped_request(
                        ch_idx,
                        RequestSpec::ok("sendChannelTextMessage", cmd),
                        PendingOp::SendChannel {
                            message_id: message_id.to_string(),
                            conversation: conversation.to_string(),
                        },
                        now_ms,
                        out,
                    );
                }
            }
        }
        out.push(SessionEffect::StateChanged);
    }

    fn on_message_ack_timeout(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let is_direct = conversation.starts_with("c:");
        let is_room = conversation
            .strip_prefix("c:")
            .and_then(|k| self.contacts.get(k))
            .is_some_and(|c| c.kind == ADV_TYPE_ROOM);

        let Some((made, _max_att, should_retry)) = self
            .messages
            .get_mut(conversation)
            .and_then(|list| list.iter_mut().rev().find(|m| m.id == message_id))
            .and_then(|msg| {
                if msg.status != MessageStatus::Sent {
                    return None;
                }
                msg.status = MessageStatus::Unconfirmed;
                let made = u32::from(msg.attempt) + 1;
                let max_att = if is_room {
                    made
                } else if msg.max_attempts == 0 {
                    u32::from(self.send_tries.clamp(1, 8))
                } else {
                    msg.max_attempts
                };
                msg.max_attempts = max_att;
                let more = is_direct && !is_room && made < max_att;
                if !more {
                    msg.next_retry_at = None;
                }
                out.push(SessionEffect::MessageUpdated {
                    message: msg.clone(),
                });
                Some((made, max_att, more))
            })
        else {
            return;
        };

        out.push(SessionEffect::StateChanged);
        let mut rcmds = Vec::new();
        self.routing_engine.on_message_status(
            conversation,
            message_id,
            MessageStatus::Unconfirmed,
            should_retry,
            now_ms,
            &mut rcmds,
        );
        self.apply_routing_cmds(rcmds, now_ms, out);

        if should_retry && self.client.is_some() {
            let delay_ms = *DIRECT_LADDER_MS
                .get(made as usize)
                .unwrap_or(DIRECT_LADDER_MS.last().unwrap());
            if delay_ms == 0 {
                self.execute_auto_retry(conversation, message_id, now_ms, out);
            } else {
                let next_at = now_ms + delay_ms as i64;
                if let Some(list) = self.messages.get_mut(conversation) {
                    if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                        msg.next_retry_at = Some(next_at);
                        out.push(SessionEffect::MessageUpdated {
                            message: msg.clone(),
                        });
                    }
                }
                if let Some(prev) = self.msg_retry_timers.remove(message_id) {
                    self.cancel_timer_id(prev, out);
                }
                let tid = self.alloc_timer(
                    TimerTarget::MessageRetry {
                        conversation: conversation.to_string(),
                        message_id: message_id.to_string(),
                    },
                    delay_ms,
                    out,
                );
                self.msg_retry_timers.insert(message_id.to_string(), tid);
            }
        }
    }

    fn execute_auto_retry(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.client.is_none() {
            return;
        }
        let Some(key_hex) = conversation.strip_prefix("c:") else {
            return;
        };
        let is_room = self
            .contacts
            .get(key_hex)
            .is_some_and(|c| c.kind == ADV_TYPE_ROOM);
        if is_room {
            return;
        }
        let should_flood = !self.is_route_manual(key_hex);
        let Some((text, timestamp, next_attempt, max_att, drop_route)) = self
            .messages
            .get_mut(conversation)
            .and_then(|list| list.iter_mut().rev().find(|m| m.id == message_id))
            .and_then(|msg| {
                if !matches!(msg.status, MessageStatus::Unconfirmed | MessageStatus::Failed) {
                    return None;
                }
                let next_attempt = msg.attempt.saturating_add(1);
                let max_att = if msg.max_attempts == 0 {
                    u32::from(self.send_tries.clamp(1, 8))
                } else {
                    msg.max_attempts
                };
                if u32::from(next_attempt) >= max_att {
                    msg.next_retry_at = None;
                    return None;
                }
                let drop = !msg.flood && should_flood;
                if let Some(old_tag) = msg.ack_tag.take() {
                    if !msg.past_ack_tags.contains(&old_tag) {
                        msg.past_ack_tags.push(old_tag);
                    }
                }
                msg.attempt = next_attempt;
                msg.status = MessageStatus::Sending;
                msg.error = None;
                msg.next_retry_at = None;
                msg.route_hex = None;
                let now_sec = (now_ms / 1000).max(0) as u32;
                msg.sent_at = i64::from(now_sec.max(msg.timestamp));
                let updated = msg.clone();
                out.push(SessionEffect::MessageUpdated { message: updated });
                Some((msg.text.clone(), msg.timestamp, next_attempt, max_att, drop))
            })
        else {
            return;
        };

        let mut rcmds = Vec::new();
        self.routing_engine.on_message_retry_progress(
            conversation,
            message_id,
            u32::from(next_attempt) + 1,
            max_att,
            &mut rcmds,
        );
        self.apply_routing_cmds(rcmds, now_ms, out);

        if drop_route
            && self
                .contacts
                .get(key_hex)
                .is_some_and(|c| c.out_path_len != OUT_PATH_UNKNOWN)
        {
            out.extend(self.reset_contact_path(key_hex, now_ms));
        }
        let route_hex = if drop_route {
            None
        } else {
            self.current_route_hex_for(key_hex)
        };
        if let Ok(key_bytes) = from_hex(key_hex) {
            if key_bytes.len() >= PUB_KEY_PREFIX_SIZE {
                let wire_attempt = if text.len() > 158 && next_attempt > 3 {
                    next_attempt & 3
                } else {
                    next_attempt
                };
                if let Ok(cmd) = commands::send_text_message(
                    &key_bytes[..PUB_KEY_PREFIX_SIZE],
                    &text,
                    TXT_TYPE_PLAIN,
                    wire_attempt,
                    timestamp,
                ) {
                    let cmd = self.track_radio_text(message_id, conversation, cmd, now_ms);
                    if let Some(client) = self.client.as_mut() {
                        let (id, effs) = client.enqueue_send_text_message(cmd, now_ms);
                        self.pending.insert(
                            id,
                            PendingOp::SendDirect {
                                message_id: message_id.to_string(),
                                conversation: conversation.to_string(),
                                route_hex,
                            },
                        );
                        self.translate_client_effects(effs, now_ms, out);
                    }
                }
            }
        }
        out.push(SessionEffect::StateChanged);
    }

    pub fn send_advert(&mut self, flood: bool, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::ok(
            "sendSelfAdvert",
            commands::send_self_advert(flood),
        ));
        self.pending.insert(id, PendingOp::SendAdvert);
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn refresh_battery(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::one(
            "getBattAndStorage",
            commands::get_batt_and_storage(),
            FrameKind::BattAndStorage,
        ));
        self.pending.insert(id, PendingOp::GetBattery);
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn set_advert_name(&mut self, name: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return out;
        }
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::ok(
            "setAdvertName",
            commands::set_advert_name(trimmed),
        ));
        self.pending.insert(id, PendingOp::SetAdvertName(trimmed.to_string()));
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn set_radio_params(
        &mut self,
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.set_radio_params_ext(
            frequency_khz,
            bandwidth_hz,
            spreading_factor,
            coding_rate,
            None,
            now_ms,
        )
    }

    pub fn set_radio_params_ext(
        &mut self,
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
        repeat: Option<bool>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let params = commands::RadioParams {
            frequency_khz: frequency_khz as f64,
            bandwidth_hz: bandwidth_hz as f64,
            spreading_factor,
            coding_rate,
            repeat,
        };
        let (id, client_effects) = client.enqueue(RequestSpec::ok(
            "setRadioParams",
            commands::set_radio_params(&params),
        ));
        self.pending.insert(
            id,
            PendingOp::SetRadioParams {
                has_repeat: repeat.is_some(),
            },
        );
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    // Send at most one read of each kind for a batch of acknowledged writes. These
    // are serialized with contact iteration; do not run the full app-start handshake.
    fn enqueue_radio_readback(
        &mut self,
        self_info: bool,
        device_info: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some(client) = self.client.as_mut() else { return };
        let mut effects = Vec::new();
        if self_info && !self.pending.values().any(|op| matches!(op, PendingOp::ReadRadioSelf)) {
            let name = if self.app_name.is_empty() { DEFAULT_APP_NAME } else { &self.app_name };
            let (id, eff) = client.enqueue_app_start(name);
            self.pending.insert(id, PendingOp::ReadRadioSelf);
            effects.extend(eff);
        }
        if device_info && !self.pending.values().any(|op| matches!(op, PendingOp::ReadRadioDevice)) {
            let (id, eff) = client.enqueue_device_query();
            self.pending.insert(id, PendingOp::ReadRadioDevice);
            effects.extend(eff);
        }
        self.translate_client_effects(effects, now_ms, out);
    }

    pub fn set_tx_power(&mut self, dbm: i8, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::ok(
            "setRadioTxPower",
            commands::set_radio_tx_power(dbm),
        ));
        self.pending.insert(id, PendingOp::SetTxPower);
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn set_advert_lat_lon(&mut self, lat: f64, lon: f64, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::ok(
            "setAdvertLatLon",
            commands::set_advert_lat_lon(lat, lon),
        ));
        self.pending.insert(id, PendingOp::SetAdvertLatLon { lat, lon });
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn reset_contact_path(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Ok(key_bytes) = from_hex(public_key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::reset_path(&key_bytes) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue_saving_ok("resetPath", cmd);
        self.pending
            .insert(id, PendingOp::ResetPath(public_key_hex.to_ascii_lowercase()));
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn remove_contact(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Ok(key_bytes) = from_hex(public_key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::remove_contact(&key_bytes) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue_saving_ok("removeContact", cmd);
        self.pending
            .insert(id, PendingOp::RemoveContact(public_key_hex.to_ascii_lowercase()));
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn set_channel(
        &mut self,
        index: u8,
        name: &str,
        secret_hex: Option<&str>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let trimmed = name.trim();
        let secret: [u8; 16] = if let Some(hex_str) = secret_hex.filter(|s| !s.trim().is_empty()) {
            let Ok(bytes) = from_hex(hex_str.trim()) else {
                return out;
            };
            if bytes.len() != 16 {
                return out;
            }
            let mut arr = [0u8; 16];
            arr.copy_from_slice(&bytes);
            arr
        } else if trimmed.is_empty() {
            [0u8; 16]
        } else {
            meshcore_protocol::group::hashtag_secret(trimmed)
        };
        let Ok(cmd) = commands::set_channel(index, trimmed, &secret) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::ok("setChannel", cmd));
        self.pending.insert(
            id,
            PendingOp::SetChannel {
                index,
                name: trimmed.to_string(),
                secret_hex: to_hex(&secret),
            },
        );
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn reboot_radio(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) =
            client.enqueue(RequestSpec::fire_and_forget("reboot", commands::reboot(), 1500));
        self.pending.insert(id, PendingOp::Reboot);
        self.translate_client_effects(client_effects, now_ms, &mut out);
        out
    }

    pub fn delete_conversation(&mut self, conversation: &str) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let removed_msgs = self.messages.remove(conversation).is_some();
        self.incoming_fingerprints.remove(conversation);
        let removed_unread = self.unread.remove(conversation).is_some();
        self.marks_told.remove(conversation);
        self.pending_marks.remove(conversation);
        if let Some(tid) = self.mark_timers.remove(conversation) {
            self.cancel_timer_id(tid, &mut out);
        }
        self.pending_echoes
            .retain(|_, p| !conv_matches_short(conversation, &p.key.conversation));
        self.pending_deliveries
            .retain(|_, p| !conv_matches_short(conversation, &p.key.conversation));
        if removed_msgs {
            self.ack_owners.retain(|_, owner| !matches!(owner, Some((conv, _)) if conv == conversation));
            out.push(SessionEffect::ConversationCleared {
                conversation: conversation.to_string(),
            });
        }
        if removed_unread {
            out.push(SessionEffect::UnreadChanged {
                conversation: conversation.to_string(),
                count: 0,
            });
            out.push(SessionEffect::MetaChanged);
        }
        if removed_msgs || removed_unread {
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    fn start_remote_activity(
        &mut self,
        key: &str,
        label: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if let Some(prev) = self.remote_timer_id.take() {
            self.cancel_timer_id(prev, out);
        }
        let job_id = self.alloc_msg_id(now_ms);
        self.remote_active = Some(RemoteJobRecord {
            id: job_id.clone(),
            key: key.to_ascii_lowercase(),
            label: label.to_string(),
            started_at_ms: now_ms,
            until_ms: Some(now_ms + REMOTE_JOB_TIMEOUT_MS as i64),
        });
        let tid = self.alloc_timer(
            TimerTarget::RemoteActivity { id: job_id },
            REMOTE_JOB_TIMEOUT_MS,
            out,
        );
        self.remote_timer_id = Some(tid);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
    }

    fn clear_remote_activity_for(
        &mut self,
        key: &str,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let matches = self
            .remote_active
            .as_ref()
            .is_some_and(|j| j.key.eq_ignore_ascii_case(key));
        if matches {
            self.remote_active = None;
            if let Some(tid) = self.remote_timer_id.take() {
                self.cancel_timer_id(tid, out);
            }
            true
        } else {
            false
        }
    }

    fn next_cli_stamp(&mut self, key: &str, now_ms: i64) -> u32 {
        let base = (now_ms / 1000).max(0) as u32;
        let prev = self.cli_stamps.get(key).copied().unwrap_or(0);
        let stamp = base.max(prev.saturating_add(1));
        self.cli_stamps.insert(key.to_string(), stamp);
        stamp
    }

    pub fn send_login(
        &mut self,
        public_key_hex: &str,
        password: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(key_bytes) = from_hex(&key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::send_login(&key_bytes, password) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, client_effects) = client.enqueue(RequestSpec::one("sendLogin", cmd, FrameKind::Sent));
        self.pending.insert(id, PendingOp::SendLogin { key: key_hex.clone() });
        self.translate_client_effects(client_effects, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "sign in", now_ms, &mut out);
        out
    }

    /// Sends a login by flood so a remote node forgets a stale return path and learns a fresh one,
    /// then restores our outgoing path to the node immediately afterwards.
    pub fn relearn_return_path(
        &mut self,
        public_key_hex: &str,
        password: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(key_bytes) = from_hex(&key_hex) else {
            return out;
        };
        let Ok(login_cmd) = commands::send_login(&key_bytes, password) else {
            return out;
        };
        let saved_contact = self.contacts.get(&key_hex).cloned();
        let needs_temp_flood = saved_contact
            .as_ref()
            .is_some_and(|c| c.out_path_len != OUT_PATH_UNKNOWN);
        let reset_cmd = if needs_temp_flood {
            commands::reset_path(&key_bytes).ok()
        } else {
            None
        };
        let restore_cmd = if needs_temp_flood {
            saved_contact.as_ref().and_then(|c| {
                let path_bytes = from_hex(&c.out_path).ok()?;
                commands::add_update_contact(&commands::ContactRecordInput {
                    public_key: key_bytes.clone(),
                    kind: c.kind,
                    flags: c.flags,
                    out_path_len: c.out_path_len,
                    out_path: path_bytes,
                    name: c.name.clone(),
                    last_advert: c.last_advert,
                    lat: c.lat,
                    lon: c.lon,
                    last_mod: Some(c.last_mod),
                })
                .ok()
            })
        } else {
            None
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let mut all_effs = Vec::new();
        if let Some(rcmd) = reset_cmd {
            let (id, effs) = client.enqueue(RequestSpec::ok("relearnTempReset", rcmd));
            self.pending.insert(id, PendingOp::RelearnTempRoute);
            all_effs.extend(effs);
        }
        let (login_id, login_effs) =
            client.enqueue(RequestSpec::one("sendLogin", login_cmd, FrameKind::Sent));
        self.pending
            .insert(login_id, PendingOp::SendLogin { key: key_hex.clone() });
        all_effs.extend(login_effs);
        if let Some(rcmd) = restore_cmd {
            let (id, effs) = client.enqueue(RequestSpec::ok("relearnRestoreRoute", rcmd));
            self.pending.insert(id, PendingOp::RelearnRestoreRoute);
            all_effs.extend(effs);
        }
        self.translate_client_effects(all_effs, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "sign in by flood", now_ms, &mut out);
        out
    }

    pub fn send_cli(
        &mut self,
        public_key_hex: &str,
        command: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let prepared = prepare_cli_command(command);
        if prepared.is_empty() {
            return out;
        }
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(key_bytes) = from_hex(&key_hex) else {
            return out;
        };
        if key_bytes.len() < PUB_KEY_PREFIX_SIZE {
            return out;
        }
        let tag = self.alloc_cli_tag();
        let wire_cmd = format!("{tag}|{prepared}");
        let timestamp = self.next_cli_stamp(&key_hex, now_ms);
        let is_chat = self
            .contacts
            .get(&key_hex)
            .is_some_and(|c| c.kind == ADV_TYPE_CHAT);
        let cmd_res = if is_chat {
            commands::send_text_message(
                &key_bytes[..PUB_KEY_PREFIX_SIZE],
                &wire_cmd,
                TXT_TYPE_CLI_COMMAND,
                0,
                timestamp,
            )
        } else {
            commands::send_cli_command(&key_bytes[..PUB_KEY_PREFIX_SIZE], &wire_cmd, timestamp)
        };
        let Ok(cmd) = cmd_res else {
            return out;
        };
        let entry_id = self.alloc_msg_id(now_ms);
        let display_cmd = mask_cli_command(&prepared);
        let list = self.consoles.entry(key_hex.clone()).or_default();
        if list.len() >= CONSOLE_LIMIT {
            let drop_n = list.len() - CONSOLE_LIMIT + 1;
            list.drain(0..drop_n);
        }
        list.push(ConsoleEntryRecord {
            id: entry_id.clone(),
            command: display_cmd.clone(),
            tag,
            reply: None,
            status: if self.client.is_some() { "waiting" } else { "failed" }.into(),
            error: if self.client.is_some() { None } else { Some("Не подключено".into()) },
            at_ms: now_ms,
        });
        if let Some(client) = self.client.as_mut() {
            let (id, client_effects) = client.enqueue(RequestSpec::one("sendCli", cmd, FrameKind::Sent));
            self.pending.insert(id, PendingOp::SendCli { key: key_hex.clone(), entry_id });
            self.translate_client_effects(client_effects, now_ms, &mut out);
            self.start_remote_activity(&key_hex, &display_cmd, now_ms, &mut out);
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Sends `clkreboot` to reset a remote node's ahead clock back to 15 May 2024 and reboot it.
    pub fn reset_node_clock(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let mut out = self.send_cli(&key_hex, "clkreboot", now_ms);
        if let Some(login) = self.logins.get_mut(&key_hex) {
            if login.ok {
                login.clock = Some(ClockReading {
                    drift: (now_ms / 1000) - CLOCK_RESET_TIME,
                    at_ms: now_ms,
                    reset: true,
                });
            }
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn clear_console(&mut self, public_key_hex: &str) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let removed_remote = self.consoles.remove(&key_hex).is_some();
        let is_self = self
            .self_info
            .as_ref()
            .is_some_and(|s| s.public_key.eq_ignore_ascii_case(&key_hex));
        let removed_own = if is_self && !self.own_console.is_empty() {
            self.own_console.clear();
            true
        } else {
            false
        };
        if removed_remote || removed_own {
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    pub fn clear_unread_reactions(&mut self, conversation: &str) -> Vec<SessionEffect> {
        self.mark_reactions_read(conversation, &[])
    }

    /// Marks unread reactions in `conversation` as read (on specific `message_ids`,
    /// or across the whole conversation when `message_ids` is empty).
    pub fn mark_reactions_read(
        &mut self,
        conversation: &str,
        message_ids: &[String],
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let all = message_ids.is_empty();
        let id_set: HashSet<&str> = message_ids.iter().map(String::as_str).collect();
        let mut touched_any = false;
        let mut remaining_unread = false;
        if let Some(list) = self.messages.get_mut(conversation) {
            for msg in list.iter_mut() {
                let target = all || id_set.contains(msg.id.as_str());
                let mut msg_changed = false;
                if target {
                    for r in &mut msg.reactions {
                        if r.unread {
                            r.unread = false;
                            msg_changed = true;
                        }
                    }
                }
                if msg.reactions.iter().any(|r| r.unread) {
                    remaining_unread = true;
                }
                if msg_changed {
                    touched_any = true;
                    out.push(SessionEffect::MessageUpdated {
                        message: msg.clone(),
                    });
                }
            }
        }
        let legacy_removed = if !remaining_unread {
            self.unread_reactions.remove(conversation).is_some()
        } else {
            false
        };
        if touched_any || legacy_removed {
            out.push(SessionEffect::PersistRequired);
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    /// Whether a message can take a reaction: channel on the radio or DM with a chat contact,
    /// and already gone out if it is ours.
    fn can_react_to(&self, conversation: &str, msg: &MessageRecord) -> bool {
        let open = if let Some(ch_str) = conversation.strip_prefix("ch:") {
            ch_str
                .parse::<u8>()
                .ok()
                .is_some_and(|idx| self.channels.contains_key(&idx))
        } else if let Some(key_hex) = conversation.strip_prefix("c:") {
            self.contacts
                .get(&key_hex.to_ascii_lowercase())
                .is_some_and(|c| c.kind == ADV_TYPE_CHAT)
        } else {
            false
        };
        if !open {
            return false;
        }
        msg.direction == MessageDirection::In
            || matches!(
                msg.status,
                MessageStatus::Sent | MessageStatus::Delivered | MessageStatus::Unheard | MessageStatus::Unconfirmed
            )
    }

    /// Toggles or replaces our emoji reaction and transmits it over LoRa
    /// (`CMD_SEND_CHANNEL_DATA` datagram for channels, `TXT_TYPE_CLI_DATA` for direct chats).
    pub fn send_reaction(
        &mut self,
        conversation: &str,
        message_id: &str,
        emoji: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.send_reaction_inner(conversation, message_id, emoji, false, now_ms)
    }

    /// Re-transmits our existing reaction without toggling it off (e.g. after going unheard).
    pub fn retry_reaction(
        &mut self,
        conversation: &str,
        message_id: &str,
        emoji: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.send_reaction_inner(conversation, message_id, emoji, true, now_ms)
    }

    fn send_reaction_inner(
        &mut self,
        conversation: &str,
        message_id: &str,
        emoji: &str,
        force_send: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if self.client.is_none() {
            out.push(SessionEffect::Log {
                line: "send_reaction: radio disconnected".into(),
            });
            return out;
        }
        let Some(me) = self
            .self_info
            .as_ref()
            .map(|s| s.name.clone())
            .filter(|s| !s.is_empty())
        else {
            out.push(SessionEffect::Log {
                line: "send_reaction: node name not loaded".into(),
            });
            return out;
        };

        let Some((target_hash, can_react, prev_own, existing_same)) = self
            .messages
            .get(conversation)
            .and_then(|list| list.iter().find(|m| m.id == message_id))
            .map(|msg| {
                let prev_own = msg
                    .reactions
                    .iter()
                    .find(|r| r.mine || r.by == me)
                    .cloned();
                let same = prev_own.as_ref().is_some_and(|r| r.emoji == emoji);
                (
                    message_hash(&msg.text, msg.timestamp),
                    self.can_react_to(conversation, msg),
                    prev_own,
                    same,
                )
            })
        else {
            return out;
        };
        if !can_react {
            out.push(SessionEffect::Log {
                line: "send_reaction: this message cannot take a reaction".into(),
            });
            return out;
        }

        let now_sec = (now_ms / 1000).max(0) as u32;
        let stamp = now_sec.max(self.reaction_stamp.saturating_add(1));
        self.reaction_stamp = stamp;

        let wire_emoji = if (!force_send && existing_same) || emoji.is_empty() {
            ""
        } else {
            emoji
        };

        let mut watch_channel: Option<(u8, String, Vec<u8>)> = None;
        let send_plan = if let Some(ch_str) = conversation.strip_prefix("ch:") {
            let Ok(ch_idx) = ch_str.parse::<u8>() else {
                return out;
            };
            let reaction = Reaction {
                target: target_hash.to_vec(),
                emoji: wire_emoji.to_string(),
                by: me.clone(),
                stamp,
            };
            let payload = match encode_reaction(&reaction) {
                Ok(p) => p,
                Err(err) => {
                    out.push(SessionEffect::Log {
                        line: format!("send_reaction: {err}"),
                    });
                    return out;
                }
            };
            let cmd = match commands::send_channel_data(
                ch_idx,
                REACTION_DATA_TYPE,
                &payload,
                None,
                1,
            ) {
                Ok(c) => c,
                Err(err) => {
                    out.push(SessionEffect::Log {
                        line: format!("send_reaction: {err}"),
                    });
                    return out;
                }
            };
            if !wire_emoji.is_empty() {
                watch_channel = Some((ch_idx, wire_emoji.to_string(), payload));
            }
            Some((Some(ch_idx), cmd))
        } else if let Some(key_hex) = conversation.strip_prefix("c:") {
            let Ok(key_bytes) = from_hex(key_hex) else {
                return out;
            };
            if key_bytes.len() < PUB_KEY_PREFIX_SIZE {
                return out;
            }
            let body = direct_reaction_text(wire_emoji, &target_hash);
            let cmd = match commands::send_cli_command(
                &key_bytes[..PUB_KEY_PREFIX_SIZE],
                &body,
                stamp,
            ) {
                Ok(c) => c,
                Err(err) => {
                    out.push(SessionEffect::Log {
                        line: format!("send_reaction: {err}"),
                    });
                    return out;
                }
            };
            Some((None, cmd))
        } else {
            None
        };

        let Some((channel_idx, cmd)) = send_plan else {
            return out;
        };

        if let Some(prev_tid) = self.reaction_silence_timers.remove(message_id) {
            self.cancel_timer_id(prev_tid, &mut out);
        }

        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.iter_mut().find(|m| m.id == message_id) {
                msg.reactions.retain(|r| !(r.mine || r.by == me));
                if !wire_emoji.is_empty() {
                    msg.reactions.push(ReactionRecord {
                        emoji: wire_emoji.to_string(),
                        by: me,
                        stamp,
                        mine: true,
                        relays: 0,
                        unheard: false,
                        unread: false,
                        at: now_ms,
                    });
                }
                out.push(SessionEffect::MessageUpdated {
                    message: msg.clone(),
                });
            }
        }

        if let Some(ch_idx) = channel_idx {
            if let Some((idx, ref em, ref raw_payload)) = watch_channel {
                self.register_reaction_watch(idx, conversation, message_id, em, raw_payload, now_ms);
            }
            if self.client.is_some() {
                self.enqueue_channel_scoped_request(
                    ch_idx,
                    RequestSpec::ok("sendChannelReaction", cmd),
                    PendingOp::SendReaction {
                        conversation: conversation.to_string(),
                        message_id: message_id.to_string(),
                        prev_own,
                        sent_emoji: wire_emoji.to_string(),
                        watch_channel,
                    },
                    now_ms,
                    &mut out,
                );
            }
        } else if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue_sent("sendDirectReaction", cmd, Some(0), now_ms);
            self.pending.insert(
                id,
                PendingOp::SendReaction {
                    conversation: conversation.to_string(),
                    message_id: message_id.to_string(),
                    prev_own,
                    sent_emoji: wire_emoji.to_string(),
                    watch_channel: None,
                },
            );
            self.translate_client_effects(effs, now_ms, &mut out);
        }

        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::StateChanged);
        out
    }

    fn register_reaction_watch(
        &mut self,
        channel_index: u8,
        conversation: &str,
        message_id: &str,
        emoji: &str,
        raw_payload: &[u8],
        now_ms: i64,
    ) {
        let Some(ch) = self.channels.get(&channel_index) else {
            return;
        };
        let Ok(secret_bytes) = from_hex(&ch.secret) else {
            return;
        };
        if secret_bytes.len() != 16 {
            return;
        }
        let mut secret = [0u8; 16];
        secret.copy_from_slice(&secret_bytes);
        let encrypted = group_data_payload(&secret, REACTION_DATA_TYPE, raw_payload);
        let key = to_hex(&encrypted);
        while let Some(front) = self.reaction_watch_order.front() {
            let expired = self
                .reaction_watch
                .get(front)
                .is_none_or(|w| now_ms - w.at_ms > ECHO_WINDOW_MS);
            if expired || self.reaction_watch.len() >= MAX_REACTION_WATCH {
                if let Some(old_k) = self.reaction_watch_order.pop_front() {
                    self.reaction_watch.remove(&old_k);
                }
            } else {
                break;
            }
        }
        if !self.reaction_watch.contains_key(&key) {
            self.reaction_watch_order.push_back(key.clone());
        }
        self.reaction_watch.insert(
            key,
            ReactionWatchEntry {
                conversation: conversation.to_string(),
                message_id: message_id.to_string(),
                emoji: emoji.to_string(),
                at_ms: now_ms,
                paths: Vec::new(),
            },
        );
    }

    pub fn delete_message(&mut self, conversation: &str, message_id: &str) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if let Some(tid) = self.msg_ack_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        if let Some(tid) = self.msg_retry_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        if let Some(tid) = self.msg_silence_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        if let Some(tid) = self.reaction_silence_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        let Some(list) = self.messages.get_mut(conversation) else {
            return out;
        };
        let before = list.len();
        list.retain(|m| m.id != message_id);
        if list.len() != before {
            self.ack_owners.retain(|_, owner| !matches!(owner, Some((conv, id)) if conv == conversation && id == message_id));
            out.push(SessionEffect::MessageDeleted {
                conversation: conversation.to_string(),
                message_id: message_id.to_string(),
            });
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    pub fn retry_message(
        &mut self,
        conversation: &str,
        message_id: &str,
        flood: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if self.radio_queued_text.contains_key(message_id) {
            return out;
        }
        if self.hold_channel_message(conversation, message_id, &mut out) {
            return out;
        }
        if let Some(tid) = self.msg_ack_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        if let Some(tid) = self.msg_retry_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        if let Some(tid) = self.msg_silence_timers.remove(message_id) {
            self.cancel_timer_id(tid, &mut out);
        }
        let is_channel = conversation.starts_with("ch:");
        let is_room = conversation
            .strip_prefix("c:")
            .and_then(|k| self.contacts.get(k))
            .is_some_and(|c| c.kind == ADV_TYPE_ROOM);
        let send_tries = u32::from(self.send_tries.clamp(1, 8));
        let Some((text, next_attempt, timestamp)) = self
            .messages
            .get_mut(conversation)
            .and_then(|list| list.iter_mut().find(|m| m.id == message_id))
            .map(|msg| {
                let next_attempt = msg.attempt.saturating_add(1).min(3);
                if let Some(old_tag) = msg.ack_tag.take() {
                    if !msg.past_ack_tags.contains(&old_tag) {
                        msg.past_ack_tags.push(old_tag);
                    }
                }
                let now_sec = (now_ms / 1000).max(0) as u32;
                let old_ts = msg.timestamp;
                let timestamp = if is_channel {
                    now_sec.max(old_ts.saturating_add(1))
                } else {
                    now_sec
                };
                if timestamp != old_ts && !msg.past_stamps.contains(&old_ts) {
                    msg.past_stamps.push(old_ts);
                }
                msg.attempt = next_attempt;
                msg.status = MessageStatus::Sending;
                msg.error = None;
                msg.timestamp = timestamp;
                msg.sent_at = i64::from(now_sec.max(timestamp));
                msg.next_retry_at = None;
                msg.route_hex = None;
                if !is_channel && !is_room {
                    msg.max_attempts = (u32::from(next_attempt) + send_tries).max(send_tries);
                }
                let updated = msg.clone();
                out.push(SessionEffect::MessageUpdated { message: updated });
                (msg.text.clone(), next_attempt, timestamp)
            })
        else {
            return out;
        };

        if let Some(key_hex) = conversation.strip_prefix("c:") {
            if flood {
                out.extend(self.reset_contact_path(key_hex, now_ms));
            }
            let route_hex = if flood {
                None
            } else {
                self.current_route_hex_for(key_hex)
            };
            if let Ok(key_bytes) = from_hex(key_hex) {
                if key_bytes.len() >= PUB_KEY_PREFIX_SIZE {
                    if let Ok(cmd) = commands::send_text_message(
                        &key_bytes[..PUB_KEY_PREFIX_SIZE],
                        &text,
                        TXT_TYPE_PLAIN,
                        next_attempt,
                        timestamp,
                    ) {
                        let cmd = self.track_radio_text(message_id, conversation, cmd, now_ms);
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue_send_text_message(cmd, now_ms);
                            self.pending.insert(
                                id,
                                PendingOp::SendDirect {
                                    message_id: message_id.to_string(),
                                    conversation: conversation.to_string(),
                                    route_hex,
                                },
                            );
                            self.translate_client_effects(effs, now_ms, &mut out);
                        } else {
                            self.mark_message_failed(
                                conversation,
                                message_id,
                                "Radio disconnected".into(),
                            );
                        }
                    }
                }
            }
        } else if let Some(ch_str) = conversation.strip_prefix("ch:") {
            if let Ok(ch_idx) = ch_str.parse::<u8>() {
                let sender_name = self.self_info.as_ref().map(|s| s.name.clone());
                if let Ok(cmd) = commands::send_channel_text_message(
                    ch_idx,
                    &text,
                    timestamp,
                    sender_name.as_deref(),
                ) {
                    if self.client.is_some() {
                        self.register_channel_echo_watch(
                            ch_idx,
                            conversation,
                            message_id,
                            timestamp,
                            &text,
                            now_ms,
                        );
                        self.enqueue_channel_scoped_request(
                            ch_idx,
                            RequestSpec::ok("sendChannelTextMessage", cmd),
                            PendingOp::SendChannel {
                                message_id: message_id.to_string(),
                                conversation: conversation.to_string(),
                            },
                            now_ms,
                            &mut out,
                        );
                    } else {
                        self.mark_message_failed(
                            conversation,
                            message_id,
                            "Radio disconnected".into(),
                        );
                    }
                }
            }
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn add_contact_by_key(
        &mut self,
        public_key_hex: &str,
        name: &str,
        kind: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.trim().to_ascii_lowercase();
        let Ok(key_bytes) = from_hex(&key_hex) else {
            return out;
        };
        if key_bytes.len() != 32 {
            return out;
        }
        let clean_name = if name.trim().is_empty() {
            key_hex.chars().take(8).collect::<String>().to_uppercase()
        } else {
            name.trim().to_string()
        };
        let existing = self.contacts.get(&key_hex).cloned();
        let rec = ContactRecord {
            public_key: key_hex.clone(),
            kind: existing.as_ref().map(|c| c.kind).unwrap_or(kind.max(1)),
            flags: existing.as_ref().map(|c| c.flags).unwrap_or(0),
            out_path_len: existing.as_ref().map(|c| c.out_path_len).unwrap_or(0xFF),
            out_path: existing.as_ref().map(|c| c.out_path.clone()).unwrap_or_default(),
            name: clean_name,
            last_advert: existing
                .as_ref()
                .map(|c| c.last_advert)
                .unwrap_or((now_ms / 1000).max(0) as u32),
            lat: existing.as_ref().map(|c| c.lat).unwrap_or(0.0),
            lon: existing.as_ref().map(|c| c.lon).unwrap_or(0.0),
            last_mod: (now_ms / 1000).max(0) as u32,
            last_heard_at: existing.as_ref().and_then(|c| c.last_heard_at),
            path_since: existing.as_ref().and_then(|c| c.path_since),
        };
        out.extend(self.push_contact_record(rec, now_ms));
        out
    }

    /// Adds a repeater/node that answered "Who hears me" by its full 64-hex key,
    /// matching `packages/meshcore/src/session.ts#addHeard`: direct 0-hop route,
    /// empty name, and `last_advert = 0` so its own advert overwrites name & position.
    pub fn add_heard_contact(
        &mut self,
        public_key_hex: &str,
        kind: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.trim().to_ascii_lowercase();
        let Ok(key_bytes) = from_hex(&key_hex) else {
            return out;
        };
        if key_bytes.len() != 32 || kind == 0 {
            return out;
        }
        if self.contacts.contains_key(&key_hex) {
            return out;
        }
        let rec = ContactRecord {
            public_key: key_hex,
            kind,
            flags: 0,
            out_path_len: 0,
            out_path: String::new(),
            name: String::new(),
            last_advert: 0,
            lat: 0.0,
            lon: 0.0,
            last_mod: (now_ms / 1000).max(0) as u32,
            last_heard_at: (now_ms > 0).then_some(now_ms),
            path_since: Some(now_ms),
        };
        out.extend(self.push_contact_record(rec, now_ms));
        out
    }

    pub fn set_contact_favourite(
        &mut self,
        public_key_hex: &str,
        favourite: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(mut rec) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        if favourite {
            rec.flags |= 0x01;
        } else {
            rec.flags &= !0x01;
        }
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        self.push_contact_record(rec, now_ms)
    }

    /// Toggles all three telemetry trust bits (`0x02 | 0x04 | 0x08`) on a contact.
    pub fn set_trusted(
        &mut self,
        public_key_hex: &str,
        trusted: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(mut rec) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        if trusted {
            rec.flags |= TRUSTED_FLAGS;
        } else {
            rec.flags &= !TRUSTED_FLAGS;
        }
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        self.push_contact_record(rec, now_ms)
    }

    /// Toggles MeshCore 1.18 remote console CLI access (`CONTACT_FLAG_REMOTE_CLI = 0x10`) on a contact.
    pub fn set_remote_control(
        &mut self,
        public_key_hex: &str,
        allowed: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(mut rec) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        if allowed {
            rec.flags |= CONTACT_FLAG_REMOTE_CLI;
        } else {
            rec.flags &= !CONTACT_FLAG_REMOTE_CLI;
        }
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        let label = if rec.name.is_empty() {
            key_hex[..key_hex.len().min(12)].to_string()
        } else {
            rec.name.clone()
        };
        let mut out = self.push_contact_record(rec, now_ms);
        out.push(SessionEffect::Log {
            line: format!(
                "{label} {} run commands on this radio",
                if allowed { "may" } else { "may no longer" }
            ),
        });
        out
    }

    /// Writes a contact from the 90-day removed archive back to the radio.
    pub fn restore_contact(
        &mut self,
        public_key_hex: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let rec = self
            .removed_contacts
            .remove(&key_hex)
            .map(|r| r.contact)
            .or_else(|| self.contacts.get(&key_hex).cloned());
        let Some(mut rec) = rec else {
            return Vec::new();
        };
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        self.push_contact_record(rec, now_ms)
    }

    /// Drops a contact from the 90-day removed archive permanently.
    pub fn forget_removed(&mut self, public_key_hex: &str) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        if self.removed_contacts.remove(&key_hex).is_some() {
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    fn archive_removed_contact(&mut self, contact: ContactRecord, by: &str, now_ms: i64) {
        if now_ms > 0 {
            self.removed_contacts
                .retain(|_, r| now_ms - r.at_ms <= REMOVED_KEEP_MS);
        }
        let key = contact.public_key.to_ascii_lowercase();
        self.removed_contacts.insert(
            key,
            RemovedContactRecord {
                contact,
                at_ms: now_ms,
                by: by.to_string(),
            },
        );
    }

    pub fn rename_contact(
        &mut self,
        public_key_hex: &str,
        name: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return Vec::new();
        }
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(mut rec) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        rec.name = trimmed.to_string();
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        self.push_contact_record(rec, now_ms)
    }

    pub fn place_contact(
        &mut self,
        public_key_hex: &str,
        lat: f64,
        lon: f64,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        if !lat.is_finite() || !lon.is_finite() {
            return Vec::new();
        }
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(mut rec) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        rec.lat = lat;
        rec.lon = lon;
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        self.push_contact_record(rec, now_ms)
    }

    pub fn set_contact_path(
        &mut self,
        public_key_hex: &str,
        out_path_len: u8,
        out_path_hex: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.set_contact_route(public_key_hex, out_path_len, out_path_hex, None, now_ms)
    }

    /// Writes a contact's outgoing route. When `learned_at` is `None`, marks the route as set by
    /// hand (never auto-forgotten, unpins flood). When `learned_at` is `Some(ts)`, writes it back
    /// as a learned route (used for Undo and detour auto-apply).
    pub fn set_contact_route(
        &mut self,
        public_key_hex: &str,
        out_path_len: u8,
        out_path_hex: &str,
        learned_at: Option<i64>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(mut rec) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        let trimmed = out_path_hex.trim();
        if !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) || trimmed.len() % 2 != 0 {
            return Vec::new();
        }
        let capped_len = trimmed.len().min(128);
        let normalized_hex = trimmed[..capped_len].to_ascii_lowercase();
        let (normalized_len, mut padded_hex) = if out_path_len == 0xFF {
            (0xFFu8, String::with_capacity(128))
        } else {
            let hops = (out_path_len & 0x3F) as usize;
            let hash_size = (((out_path_len >> 6) & 0x03) as usize) + 1;
            let needed_bytes = hops * hash_size;
            if needed_bytes > 64 {
                return Vec::new();
            }
            let needed_hex = needed_bytes * 2;
            if normalized_hex.len() < needed_hex {
                return Vec::new();
            }
            let norm_len = if hops == 0 { 0u8 } else { out_path_len };
            let mut buf = String::with_capacity(128);
            buf.push_str(&normalized_hex[..needed_hex]);
            (norm_len, buf)
        };
        if padded_hex.len() < 128 {
            padded_hex.extend(std::iter::repeat_n('0', 128 - padded_hex.len()));
        }
        rec.out_path_len = normalized_len;
        rec.out_path = padded_hex;
        rec.last_mod = (now_ms / 1000).max(0) as u32;
        rec.path_since = if normalized_len == 0xFF {
            None
        } else {
            Some(learned_at.unwrap_or(now_ms))
        };
        if learned_at.is_none() {
            let sig = route_signature(normalized_len, &rec.out_path);
            let policy = self.routing.contacts.entry(key_hex.clone()).or_default();
            policy.flood = false;
            policy.manual = if normalized_len == 0xFF { None } else { Some(sig) };
            self.compact_route_policy(&key_hex);
        }
        self.push_contact_record(rec, now_ms)
    }

    /// Pins every message/request to this contact to flood, or lets routes be used again
    /// (restoring any route previously set by hand).
    pub fn set_flood_pinned(
        &mut self,
        public_key_hex: &str,
        flood: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Some(contact) = self.contacts.get(&key_hex).cloned() else {
            return Vec::new();
        };
        {
            let policy = self.routing.contacts.entry(key_hex.clone()).or_default();
            policy.flood = flood;
        }
        self.compact_route_policy(&key_hex);
        let mut out = Vec::new();
        if flood {
            let mut rcmds = Vec::new();
            self.routing_engine.clear_ping(&key_hex, &mut rcmds);
            self.apply_routing_cmds(rcmds, now_ms, &mut out);
            if contact.out_path_len != 0xFF {
                out.extend(self.reset_contact_path(&key_hex, now_ms));
            }
        } else if let Some((path_len, padded)) = self.manual_route(&key_hex) {
            let mut restored = contact;
            restored.out_path_len = path_len;
            restored.out_path = padded;
            restored.path_since = Some(now_ms);
            restored.last_mod = (now_ms / 1000).max(0) as u32;
            out.extend(self.push_contact_record(restored, now_ms));
            return out;
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Switches a contact back to automatic learned routes: unpins flood, drops manual lock and
    /// per-contact time limit, and keeps any held route as newly learned.
    pub fn use_learned_routes(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let was_manual = self.is_route_manual(&key_hex);
        self.routing.contacts.remove(&key_hex);
        if was_manual {
            if let Some(c) = self.contacts.get_mut(&key_hex) {
                if c.out_path_len != 0xFF {
                    c.path_since = Some(now_ms);
                }
            }
        }
        let mut out = self.sweep_stale_routes(now_ms);
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Sets per-contact learned route auto-reset:
    /// - `follow_default = true`: clear override (`reset_after_min = None`)
    /// - `follow_default = false, minutes = None | Some(0)`: never auto-reset (`Some(0)`)
    /// - `follow_default = false, minutes = Some(m)`: reset after `m` minutes
    pub fn set_route_reset(
        &mut self,
        public_key_hex: &str,
        minutes: Option<u32>,
        follow_default: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        if !self.contacts.contains_key(&key_hex) {
            return Vec::new();
        }
        {
            let policy = self.routing.contacts.entry(key_hex.clone()).or_default();
            policy.reset_after_min = if follow_default {
                None
            } else {
                Some(minutes.unwrap_or(0))
            };
        }
        self.compact_route_policy(&key_hex);
        let mut out = self.sweep_stale_routes(now_ms);
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Sets global learned route expiration defaults.
    pub fn set_routing_defaults(
        &mut self,
        reset_after_min: Option<u32>,
        nodes_too: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.routing.reset_after_min = reset_after_min.filter(|&m| m > 0);
        self.routing.nodes_too = nodes_too;
        let mut out = self.sweep_stale_routes(now_ms);
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Drops any learned routes that have exceeded their expiration time limit or are flood-pinned.
    pub fn sweep_stale_routes(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let stale_keys: Vec<String> = self
            .contacts
            .keys()
            .filter(|k| self.is_route_stale_or_pinned(k, now_ms))
            .cloned()
            .collect();
        let mut out = Vec::new();
        for key in stale_keys {
            out.extend(self.reset_contact_path(&key, now_ms));
        }
        out
    }

    fn compact_route_policy(&mut self, key_hex: &str) {
        let empty = self
            .routing
            .contacts
            .get(key_hex)
            .map(|p| !p.flood && p.manual.is_none() && p.reset_after_min.is_none())
            .unwrap_or(false);
        if empty {
            self.routing.contacts.remove(key_hex);
        }
    }

    fn is_flood_pinned(&self, key_hex: &str) -> bool {
        self.routing
            .contacts
            .get(key_hex)
            .map(|p| p.flood)
            .unwrap_or(false)
    }

    /// The route last written by hand for this contact, whatever the radio holds now;
    /// `None` while its flood is pinned or no manual route is configured.
    fn manual_route(&self, key_hex: &str) -> Option<(u8, String)> {
        let policy = self.routing.contacts.get(key_hex)?;
        if policy.flood {
            return None;
        }
        let manual = policy.manual.as_deref()?;
        if manual.is_empty() || manual == "none" {
            return None;
        }
        let (len_str, hex_part) = manual.split_once(':')?;
        let raw_path_len = len_str.parse::<u8>().ok()?;
        if raw_path_len == 0xFF {
            return None;
        }
        let hops = (raw_path_len & 0x3F) as usize;
        let path_len = if hops == 0 { 0 } else { raw_path_len };
        let trimmed = hex_part.trim();
        if !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) || trimmed.len() % 2 != 0 {
            return None;
        }
        let mut padded = trimmed[..trimmed.len().min(128)].to_ascii_lowercase();
        if padded.len() < 128 {
            padded.extend(std::iter::repeat_n('0', 128 - padded.len()));
        }
        Some((path_len, padded))
    }

    fn is_route_manual(&self, key_hex: &str) -> bool {
        let Some(contact) = self.contacts.get(key_hex) else {
            return false;
        };
        if contact.out_path_len == 0xFF {
            return false;
        }
        let Some(manual) = self
            .routing
            .contacts
            .get(key_hex)
            .and_then(|p| p.manual.as_deref())
        else {
            return false;
        };
        let normalized_manual = if let Some((len_str, hex_part)) = manual.split_once(':') {
            if let Ok(len) = len_str.parse::<u8>() {
                route_signature(len, hex_part)
            } else {
                manual.to_string()
            }
        } else {
            manual.to_string()
        };
        normalized_manual == route_signature(contact.out_path_len, &contact.out_path)
    }

    fn effective_reset_min(&self, key_hex: &str) -> Option<u32> {
        if let Some(own) = self
            .routing
            .contacts
            .get(key_hex)
            .and_then(|p| p.reset_after_min)
        {
            return if own == 0 { None } else { Some(own) };
        }
        let contact = self.contacts.get(key_hex);
        let applies = contact
            .map(|c| self.routing.nodes_too || is_conversation_kind(c.kind))
            .unwrap_or(true);
        if applies {
            self.routing.reset_after_min.filter(|&m| m > 0)
        } else {
            None
        }
    }

    fn is_route_stale_or_pinned(&self, key_hex: &str, now_ms: i64) -> bool {
        let Some(contact) = self.contacts.get(key_hex) else {
            return false;
        };
        if contact.out_path_len == 0xFF {
            return false;
        }
        if self.is_flood_pinned(key_hex) {
            return true;
        }
        if self.is_route_manual(key_hex) {
            return false;
        }
        let Some(limit_min) = self.effective_reset_min(key_hex) else {
            return false;
        };
        let Some(since) = contact.path_since else {
            return false;
        };
        now_ms.saturating_sub(since) >= (limit_min as i64) * 60_000
    }

    fn ensure_fresh_route_for(&mut self, key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        if self.is_route_stale_or_pinned(key_hex, now_ms) {
            self.reset_contact_path(key_hex, now_ms)
        } else {
            Vec::new()
        }
    }

    /// Restore the policy carried by this identity's backup, without dropping policies
    /// already held for other peers or issuing unrequested radio writes.
    pub fn adopt_backup_routing(&mut self, policy: RoutingConfigRecord) -> Vec<SessionEffect> {
        self.routing.reset_after_min = policy.reset_after_min.filter(|m| *m > 0);
        self.routing.nodes_too = policy.nodes_too;
        for (key, p) in policy.contacts {
            if key.len() == 64 && key.bytes().all(|c| c.is_ascii_hexdigit()) {
                self.routing.contacts.insert(key.to_ascii_lowercase(), p);
            }
        }
        vec![SessionEffect::PersistRequired, SessionEffect::MetaChanged, SessionEffect::StateChanged]
    }

    /// The radio owns its contact list. Do not mark an imported contact saved
    /// until AddUpdateContact's existing OK handler has confirmed it.
    pub fn restore_missing_contact(&mut self, rec: ContactRecord, now_ms: i64) -> Vec<SessionEffect> {
        if self.contacts.contains_key(&rec.public_key) { return Vec::new(); }
        self.send_contact_record(rec, now_ms, false)
    }

    fn push_contact_record(&mut self, rec: ContactRecord, now_ms: i64) -> Vec<SessionEffect> {
        self.send_contact_record(rec, now_ms, true)
    }

    fn send_contact_record(&mut self, rec: ContactRecord, now_ms: i64, eager: bool) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Ok(pk_bytes) = from_hex(&rec.public_key) else {
            return out;
        };
        let path_bytes = from_hex(&rec.out_path).unwrap_or_default();
        let input = commands::ContactRecordInput {
            public_key: pk_bytes,
            kind: rec.kind,
            flags: rec.flags,
            out_path_len: rec.out_path_len,
            out_path: path_bytes,
            name: rec.name.clone(),
            last_advert: rec.last_advert,
            lat: rec.lat,
            lon: rec.lon,
            last_mod: Some(rec.last_mod),
        };
        let Ok(cmd) = commands::add_update_contact(&input) else {
            return out;
        };
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue_saving_ok("addUpdateContact", cmd);
            self.pending.insert(id, PendingOp::AddUpdateContact(rec.clone()));
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        if !eager { return out; }
        self.upsert_contact(rec, &mut out);
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn share_contact(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Ok(pk) = from_hex(public_key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::share_contact(&pk) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok("shareContact", cmd));
        self.pending
            .insert(id, PendingOp::ShareContact(public_key_hex.to_ascii_lowercase()));
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn refresh_contacts(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        self.refresh_contacts_ext(true, now_ms)
    }

    /// Fetches contacts from the radio. When `force` is false and a `contacts_cursor` exists,
    /// performs an incremental sync since `contacts_cursor`; when `force` is true, fetches
    /// the full list and reconciles removed contacts into the 90-day archive.
    pub fn refresh_contacts_ext(&mut self, force: bool, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let full = force || self.contacts_cursor == 0;
        let since = if full { None } else { Some(self.contacts_cursor) };
        let (id, effs) = client.enqueue_get_contacts(since);
        self.pending.insert(id, PendingOp::GetContacts { full });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    /// 8-step sequential resync matching `packages/meshcore/src/session.ts#resync`:
    /// `device` -> `self` -> `clock` -> `contacts` -> `channels` -> `autoAdd` -> `messages` -> `battery`.
    pub fn resync(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if self.client.is_none() {
            return out;
        }
        let contacts_before: HashSet<String> = self.contacts.keys().cloned().collect();
        let in_messages_before: HashSet<String> = self
            .messages
            .values()
            .flat_map(|list| list.iter())
            .filter(|m| m.direction == MessageDirection::In)
            .map(|m| m.id.clone())
            .collect();
        self.active_resync = Some(ActiveResync {
            stage: ResyncStage::Device,
            contacts_before,
            in_messages_before,
            channels_remaining: 0,
        });
        self.resync_progress = Some(ResyncProgressRecord {
            step: ResyncStage::Device.name().to_string(),
            done: 0,
            total: 8,
            running: true,
            new_contacts: 0,
            new_messages: 0,
            error: None,
        });
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue_device_query();
            self.pending.insert(id, PendingOp::ResyncDevice);
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    fn advance_resync(&mut self, next: ResyncStage, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if let Some(active) = self.active_resync.as_mut() {
            active.stage = next;
        } else {
            return;
        }
        self.resync_progress = Some(ResyncProgressRecord {
            step: next.name().to_string(),
            done: next.index(),
            total: 8,
            running: true,
            new_contacts: 0,
            new_messages: 0,
            error: None,
        });
        let Some(client) = self.client.as_mut() else {
            self.fail_resync(next.name(), "Radio disconnected".into(), out);
            return;
        };
        match next {
            ResyncStage::Device => {
                let (id, effs) = client.enqueue_device_query();
                self.pending.insert(id, PendingOp::ResyncDevice);
                self.translate_client_effects(effs, now_ms, out);
            }
            ResyncStage::SelfInfo => {
                let app_name = if self.app_name.is_empty() {
                    DEFAULT_APP_NAME.to_string()
                } else {
                    self.app_name.clone()
                };
                let (id, effs) = client.enqueue_app_start(&app_name);
                self.pending.insert(id, PendingOp::ResyncSelf);
                self.translate_client_effects(effs, now_ms, out);
            }
            ResyncStage::Clock => {
                let (id, effs) = client.enqueue(RequestSpec::one(
                    "getDeviceTime",
                    commands::get_device_time(),
                    FrameKind::CurrTime,
                ));
                self.pending.insert(id, PendingOp::ResyncClock);
                self.translate_client_effects(effs, now_ms, out);
            }
            ResyncStage::Contacts => {
                let (id, effs) = client.enqueue_get_contacts(None);
                self.pending.insert(id, PendingOp::ResyncContacts);
                self.translate_client_effects(effs, now_ms, out);
            }
            ResyncStage::Channels => {
                self.probed_empty_channels.clear();
                self.verified_channels.clear();
                let max_ch = self
                    .device_info
                    .as_ref()
                    .map(|d| d.max_channels.clamp(1, 64))
                    .unwrap_or(DEFAULT_MAX_CHANNELS);
                if let Some(active) = self.active_resync.as_mut() {
                    active.channels_remaining = max_ch;
                }
                let mut all = Vec::new();
                for idx in 0..max_ch {
                    let (id, effs) = client.enqueue_get_channel(idx);
                    self.pending.insert(id, PendingOp::ResyncChannel(idx));
                    all.extend(effs);
                }
                self.translate_client_effects(all, now_ms, out);
            }
            ResyncStage::AutoAdd => {
                let (id, effs) = client.enqueue(RequestSpec::one(
                    "getAutoAddConfig",
                    commands::get_auto_add_config(),
                    FrameKind::AutoAddConfig,
                ));
                self.pending.insert(id, PendingOp::ResyncAutoAdd);
                self.translate_client_effects(effs, now_ms, out);
            }
            ResyncStage::Messages => {
                let (id, effs) = client.enqueue_sync_next_message();
                self.pending.insert(id, PendingOp::ResyncMessage);
                self.translate_client_effects(effs, now_ms, out);
            }
            ResyncStage::Battery => {
                let (id, effs) = client.enqueue(RequestSpec::one(
                    "getBattAndStorage",
                    commands::get_batt_and_storage(),
                    FrameKind::BattAndStorage,
                ));
                self.pending.insert(id, PendingOp::ResyncBattery);
                self.translate_client_effects(effs, now_ms, out);
            }
        }
    }

    fn finish_resync(&mut self, out: &mut Vec<SessionEffect>) {
        let Some(active) = self.active_resync.take() else {
            return;
        };
        let new_contacts = self
            .contacts
            .keys()
            .filter(|k| !active.contacts_before.contains(*k))
            .count() as u32;
        let new_messages = self
            .messages
            .values()
            .flat_map(|list| list.iter())
            .filter(|m| m.direction == MessageDirection::In && !active.in_messages_before.contains(&m.id))
            .count() as u32;
        self.resync_progress = Some(ResyncProgressRecord {
            step: "done".to_string(),
            done: 8,
            total: 8,
            running: false,
            new_contacts,
            new_messages,
            error: None,
        });
        out.push(SessionEffect::Log {
            line: format!(
                "refreshed from the radio: {new_contacts} new contacts, {new_messages} new messages"
            ),
        });
    }

    fn fail_resync(&mut self, step: &str, error: String, out: &mut Vec<SessionEffect>) {
        let done = self
            .active_resync
            .take()
            .map(|a| a.stage.index())
            .unwrap_or(0);
        self.resync_progress = Some(ResyncProgressRecord {
            step: step.to_string(),
            done,
            total: 8,
            running: false,
            new_contacts: 0,
            new_messages: 0,
            error: Some(error.clone()),
        });
        out.push(SessionEffect::Log {
            line: format!("refresh stopped at {step}: {error}"),
        });
    }

    /// Reads the radio's clock and sets it to ours if it lags behind by more than `slack_secs`
    /// (`0` for manual sync matching `session.ts#syncClock(0)`).
    pub fn sync_own_clock(&mut self, slack_secs: u32, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getDeviceTime",
            commands::get_device_time(),
            FrameKind::CurrTime,
        ));
        self.pending
            .insert(id, PendingOp::SyncOwnClock { slack_secs });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    /// Syncs the radio's screen timezone (not its UTC clock). Fractional-capable
    /// radios use quarter hours; legacy integer replies retain whole-hour rounding.
    pub fn sync_time_zone(&mut self, tz_offset_min: i32, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if !self.has_own_cli() {
            return out;
        }
        self.enqueue_quiet_cli(
            "get tz.offset",
            QuietCliKind::TzGet { phone_offset_min: tz_offset_min.clamp(-720, 840) },
            now_ms,
            &mut out,
        );
        out
    }

    pub fn set_auto_add_config(
        &mut self,
        config: u8,
        max_hops: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setAutoAddConfig",
            commands::set_auto_add_config(config, Some(max_hops)),
        ));
        self.pending
            .insert(id, PendingOp::SetAutoAddConfig { config, max_hops });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn get_auto_add_config(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getAutoAddConfig",
            commands::get_auto_add_config(),
            FrameKind::AutoAddConfig,
        ));
        self.pending.insert(id, PendingOp::GetAutoAddConfig);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn get_allowed_repeat_freq(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getAllowedRepeatFreq",
            commands::get_allowed_repeat_freq(),
            FrameKind::AllowedRepeatFreq,
        ));
        self.pending.insert(id, PendingOp::GetAllowedRepeatFreq);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn refresh_tuning(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getTuningParams",
            commands::get_tuning_params(),
            FrameKind::TuningParams,
        ));
        self.pending.insert(id, PendingOp::GetTuningParams);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn set_tuning(
        &mut self,
        rx_delay_base: f64,
        airtime_factor: f64,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setTuningParams",
            commands::set_tuning_params(rx_delay_base, airtime_factor),
        ));
        self.pending.insert(
            id,
            PendingOp::SetTuningParams {
                rx_delay_base,
                airtime_factor,
            },
        );
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn refresh_custom_vars(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getCustomVars",
            commands::get_custom_vars(),
            FrameKind::CustomVars,
        ));
        self.pending.insert(id, PendingOp::GetCustomVars);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn set_custom_var(&mut self, name: &str, value: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setCustomVar",
            commands::set_custom_var(name, value),
        ));
        self.pending.insert(
            id,
            PendingOp::SetCustomVar {
                name: name.to_string(),
                value: value.to_string(),
            },
        );
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    fn has_own_cli(&self) -> bool {
        self.device_info
            .as_ref()
            .is_some_and(|d| d.firmware_ver_code >= 14)
    }

    fn enqueue_quiet_cli(
        &mut self,
        cmd: &str,
        kind: QuietCliKind,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let tag = self.alloc_cli_tag();
        let wire_cmd = format!("{tag}|{cmd}");
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "runCliCommand",
            commands::run_cli_command(&wire_cmd),
            FrameKind::CliReply,
        ));
        self.pending.insert(id, PendingOp::QuietCli { kind, tag });
        self.translate_client_effects(effs, now_ms, out);
    }

    /// Reads the radio's Wi-Fi configuration (`get wifi.ssid`, `wifi.enabled`, `wifi.status`, `wifi.ip`)
    /// into `wifi_state` without polluting `own_console`.
    pub fn read_wifi(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if !self.has_own_cli() {
            if self.wifi_state.take().is_some() {
                out.push(SessionEffect::MetaChanged);
                out.push(SessionEffect::StateChanged);
            }
            return out;
        }
        if self.wifi_state.as_ref().is_some_and(|w| w.pending) && self.wifi_pending_disconnected {
            self.enqueue_stats_core_if_idle(now_ms, &mut out);
        }
        self.enqueue_quiet_cli("get wifi.ssid", QuietCliKind::WifiSsid, now_ms, &mut out);
        out
    }

    fn enqueue_stats_core_if_idle(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if self
            .pending
            .values()
            .any(|op| matches!(op, PendingOp::GetStatsCore))
        {
            return;
        }
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getStatsCore",
            commands::get_stats(STATS_TYPE_CORE),
            FrameKind::StatsCore,
        ));
        self.pending.insert(id, PendingOp::GetStatsCore);
        self.translate_client_effects(effs, now_ms, out);
    }

    fn mark_wifi_pending(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        self.wifi_pending_since_ms = Some(now_ms);
        self.wifi_pending_disconnected = false;
        self.wifi_pending_uptime = self
            .own_stats
            .uptime_secs
            .and_then(|u| (self.own_stats.at_ms > 0).then_some((self.own_stats.at_ms, u)));
        self.enqueue_stats_core_if_idle(now_ms, out);
    }

    fn check_wifi_reboot_confirmed(
        &mut self,
        now_ms: i64,
        uptime_secs: u32,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        if !self.wifi_state.as_ref().is_some_and(|w| w.pending) {
            return false;
        }
        let since_ms = self.wifi_pending_since_ms.unwrap_or(now_ms);
        let elapsed_since_change_secs = ((now_ms - since_ms).max(0) / 1000) as u64;
        let confirmed = match self.wifi_pending_uptime {
            Some((base_ms, base_uptime)) if now_ms >= base_ms => {
                let elapsed_since_base_secs = ((now_ms - base_ms) / 1000) as u64;
                let expected = u64::from(base_uptime) + elapsed_since_base_secs;
                let uptime_dropped = u64::from(uptime_secs) < u64::from(base_uptime)
                    || u64::from(uptime_secs) + 5 < expected;
                uptime_dropped && u64::from(uptime_secs) <= elapsed_since_change_secs + 5
            }
            Some(_) => false,
            None => {
                if !self.wifi_pending_disconnected {
                    self.wifi_pending_uptime = Some((now_ms, uptime_secs));
                    false
                } else {
                    elapsed_since_change_secs >= 3
                        && u64::from(uptime_secs) + 2 < elapsed_since_change_secs
                }
            }
        };
        if confirmed {
            if let Some(w) = self.wifi_state.as_mut() {
                w.pending = false;
            }
            self.wifi_pending_since_ms = None;
            self.wifi_pending_uptime = None;
            self.wifi_pending_disconnected = false;
            if self.has_own_cli() {
                self.enqueue_quiet_cli("get wifi.ssid", QuietCliKind::WifiSsid, now_ms, out);
            }
            return true;
        }
        if !self.wifi_pending_disconnected {
            self.wifi_pending_uptime = Some((now_ms, uptime_secs));
        }
        false
    }

    /// Reads the radio's Wi-Fi password (`get wifi.pwd`, MeshCore 1.18) into `wifi_state.password`.
    pub fn read_wifi_password(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if !self.has_own_cli() {
            return out;
        }
        self.enqueue_quiet_cli("get wifi.pwd", QuietCliKind::WifiPassword, now_ms, &mut out);
        out
    }

    /// Enables or disables the radio's Wi-Fi (`set wifi.enabled 1|0`), taking effect on reboot.
    pub fn set_wifi_enabled(&mut self, on: bool, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if !self.has_own_cli() {
            return out;
        }
        let cmd = if on {
            "set wifi.enabled 1"
        } else {
            "set wifi.enabled 0"
        };
        self.enqueue_quiet_cli(cmd, QuietCliKind::WifiSetEnabled { on }, now_ms, &mut out);
        out
    }

    /// Writes the radio's Wi-Fi SSID and password (`set wifi.ssid`, `set wifi.pwd`), taking effect on reboot.
    pub fn set_wifi_network(
        &mut self,
        ssid: &str,
        password: &str,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if !self.has_own_cli() {
            return out;
        }
        let ssid_trim = ssid.trim();
        if ssid_trim.is_empty() || ssid_trim.len() > WIFI_SSID_MAX {
            out.push(SessionEffect::Log {
                line: format!("a network name is 1 to {WIFI_SSID_MAX} characters"),
            });
            return out;
        }
        if password.len() > WIFI_PASSWORD_MAX {
            out.push(SessionEffect::Log {
                line: format!("a Wi-Fi password is at most {WIFI_PASSWORD_MAX} characters"),
            });
            return out;
        }
        let cmd = format!("set wifi.ssid {ssid_trim}");
        self.enqueue_quiet_cli(
            &cmd,
            QuietCliKind::WifiSetSsid {
                ssid: ssid_trim.to_string(),
                password: password.to_string(),
            },
            now_ms,
            &mut out,
        );
        out
    }

    /// Turns the radio off via unanswered `poweroff` CLI command (MeshCore 1.18).
    pub fn power_off(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::answerless(
            "poweroff",
            commands::run_cli_command("poweroff"),
        ));
        self.pending.insert(id, PendingOp::PowerOff);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    /// Queries a sensor's min/max/avg series over the last `window_secs`.
    pub fn request_sensor_series(
        &mut self,
        public_key_hex: &str,
        window_secs: u32,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        let body = commands::avg_min_max_request(window_secs, 0);
        let Ok(cmd) = commands::send_binary_req(&pk, &body) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) =
            client.enqueue(RequestSpec::one("sendBinaryAvgMinMax", cmd, FrameKind::Sent));
        self.pending.insert(
            id,
            PendingOp::SendBinaryAvgMinMax {
                key: key_hex.clone(),
                window_secs,
            },
        );
        self.translate_client_effects(effs, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "min/max/avg", now_ms, &mut out);
        out
    }

    /// Subscribes to threshold-triggered sensor push readings (MeshCore 1.18).
    pub fn watch_sensor(
        &mut self,
        public_key_hex: &str,
        thresholds: Vec<PushThreshold>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        let kept = self.sensor_watches.get(&key_hex).cloned();
        let tag = kept
            .as_ref()
            .map(|w| w.tag)
            .filter(|&t| t != 0)
            .unwrap_or_else(|| self.alloc_tag(now_ms));
        let Ok(body) = subscribe_request(tag, f64::from(PUSH_MAX_SECS), &thresholds) else {
            return out;
        };
        let Ok(cmd) = commands::send_binary_req(&pk, &body) else {
            return out;
        };
        let state = if kept.as_ref().is_some_and(|w| w.state == "on") {
            "on".to_string()
        } else {
            "asking".to_string()
        };
        self.sensor_watches.insert(
            key_hex.clone(),
            SensorWatchRecord {
                tag,
                thresholds,
                state,
                until_ms: kept.as_ref().and_then(|w| w.until_ms),
                region: kept.as_ref().and_then(|w| w.region.clone()),
                asked_at_ms: now_ms,
            },
        );
        if let Some(client) = self.client.as_mut() {
            let (id, effs) =
                client.enqueue(RequestSpec::one("sendBinarySubscribe", cmd, FrameKind::Sent));
            self.pending.insert(
                id,
                PendingOp::SendBinarySubscribe {
                    key: key_hex.clone(),
                    tag,
                },
            );
            self.translate_client_effects(effs, now_ms, &mut out);
            self.start_remote_activity(&key_hex, "sensor push", now_ms, &mut out);
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    /// Cancels threshold-triggered sensor push readings (MeshCore 1.18).
    pub fn unwatch_sensor(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        self.sensor_watches.remove(&key_hex);
        if let Ok(pk) = from_hex(&key_hex) {
            let body = unsubscribe_request();
            if let Ok(cmd) = commands::send_binary_req(&pk, &body) {
                if let Some(client) = self.client.as_mut() {
                    let (id, effs) = client.enqueue(RequestSpec::one(
                        "sendBinaryUnsubscribe",
                        cmd,
                        FrameKind::Sent,
                    ));
                    self.pending.insert(
                        id,
                        PendingOp::SendBinaryUnsubscribe {
                            key: key_hex.clone(),
                        },
                    );
                    self.translate_client_effects(effs, now_ms, &mut out);
                }
            }
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn set_device_time(&mut self, unix_secs: u32, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setDeviceTime",
            commands::set_device_time(unix_secs),
        ));
        self.pending.insert(id, PendingOp::SetTime);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn set_path_hash_mode(&mut self, mode: u8, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setPathHashMode",
            commands::set_path_hash_mode(mode),
        ));
        self.pending.insert(id, PendingOp::SetPathHashMode);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn set_other_params(
        &mut self,
        params: commands::OtherParams,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setOtherParams",
            commands::set_other_params(&params),
        ));
        self.pending.insert(id, PendingOp::SetOtherParams(params));
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn set_default_flood_scope(
        &mut self,
        region: Option<&str>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let normalized = match region.map(str::trim).filter(|s| !s.is_empty()) {
            None => None,
            Some(raw) => {
                let name = raw.strip_prefix('#').unwrap_or(raw);
                if name.is_empty()
                    || name.len() > REGION_NAME_MAX
                    || name.chars().any(|c| c.is_whitespace() || c == ',' || c == '\0')
                {
                    out.push(SessionEffect::Log {
                        line: format!("invalid region name: {raw}"),
                    });
                    return out;
                }
                Some(name.to_string())
            }
        };
        let cmd = match normalized.as_deref() {
            Some(name) => {
                let key = region_key(name);
                match commands::set_default_flood_scope(Some((name, &key))) {
                    Ok(b) => b,
                    Err(_) => return out,
                }
            }
            None => match commands::set_default_flood_scope(None) {
                Ok(b) => b,
                Err(_) => return out,
            },
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok("setDefaultFloodScope", cmd));
        self.pending
            .insert(id, PendingOp::SetDefaultFloodScope(normalized));
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    /// A channel's own region (`"*"` for unscoped, or a region name without `#`);
    /// `None` when the channel follows the radio's default region.
    pub fn channel_region(&self, channel_index: u8) -> Option<String> {
        let ch = self.channels.get(&channel_index)?;
        self.channel_regions
            .get(&ch.secret.to_ascii_lowercase())
            .cloned()
    }

    /// Gives a channel a region of its own (`"*"` for unscoped, `None` to follow the radio's).
    /// Keyed by the channel's 16-byte secret hex so it survives slot moves and backups.
    pub fn set_channel_region(
        &mut self,
        channel_index: u8,
        region: Option<&str>,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(secret) = self
            .channels
            .get(&channel_index)
            .map(|c| c.secret.to_ascii_lowercase())
        else {
            return out;
        };
        match region.map(str::trim).filter(|s| !s.is_empty()) {
            None => {
                self.channel_regions.remove(&secret);
            }
            Some(UNSCOPED) => {
                self.channel_regions.insert(secret, UNSCOPED.to_string());
            }
            Some(raw) => {
                let name = raw.strip_prefix('#').unwrap_or(raw);
                if name.is_empty()
                    || name.len() > REGION_NAME_MAX
                    || name.chars().any(|c| c.is_whitespace() || c == ',' || c == '\0')
                {
                    return out;
                }
                self.channel_regions.insert(secret, name.to_string());
            }
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    fn channel_flood_override(&self, channel_index: u8) -> ChannelFloodOverride {
        let code = self
            .device_info
            .as_ref()
            .map(|d| d.firmware_ver_code)
            .unwrap_or(0);
        let support_channel = code >= 8;
        let support_unscoped = code >= 12;
        let own = self
            .channels
            .get(&channel_index)
            .and_then(|c| self.channel_regions.get(&c.secret.to_ascii_lowercase()))
            .map(String::as_str);
        let radio = self.flood_region.as_deref();
        if own == Some(UNSCOPED) && support_unscoped && radio.is_some() {
            ChannelFloodOverride::Unscoped
        } else if let Some(name) = own {
            if name != UNSCOPED && Some(name) != radio && support_channel {
                ChannelFloodOverride::Scoped(region_key(name))
            } else {
                ChannelFloodOverride::None
            }
        } else {
            ChannelFloodOverride::None
        }
    }

    fn enqueue_channel_scoped_request(
        &mut self,
        channel_index: u8,
        mut req: RequestSpec,
        op: PendingOp,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if let PendingOp::SendChannel { message_id, conversation } = &op {
            req.bytes = self.track_radio_text(message_id, conversation, req.bytes, now_ms);
        }
        let mode = self.channel_flood_override(channel_index);
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let mut all = Vec::new();
        match mode {
            ChannelFloodOverride::Scoped(key) => {
                if let Ok(cmd) = commands::set_flood_scope(Some(&key)) {
                    let (id, effs) = client.enqueue(RequestSpec::ok("setFloodScope", cmd));
                    self.pending.insert(id, PendingOp::SetTempFloodScope);
                    all.extend(effs);
                }
            }
            ChannelFloodOverride::Unscoped => {
                let cmd = commands::set_flood_unscoped();
                let (id, effs) = client.enqueue(RequestSpec::ok("setFloodUnscoped", cmd));
                self.pending.insert(id, PendingOp::SetTempFloodScope);
                all.extend(effs);
            }
            ChannelFloodOverride::None => {}
        }

        let (id, effs) = client.enqueue(req);
        self.pending.insert(id, op);
        all.extend(effs);

        if mode != ChannelFloodOverride::None {
            if let Ok(cmd) = commands::set_flood_scope(None) {
                let (id, effs) = client.enqueue(RequestSpec::ok("setFloodScope", cmd));
                self.pending.insert(id, PendingOp::ClearTempFloodScope);
                all.extend(effs);
            }
        }
        self.translate_client_effects(all, now_ms, out);
    }

    /// Surveys repeaters in direct range for the regions they carry, mirroring
    /// `MeshSession.askRegions` in `packages/meshcore/src/session.ts`.
    pub fn start_region_survey(
        &mut self,
        listen_ms: Option<u64>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if let Some(prev) = self.active_region_survey.take() {
            if let Some(tid) = prev.timer_id {
                self.cancel_timer_id(tid, &mut out);
            }
        }
        if self.client.is_none() || self.status != SessionStatus::Ready {
            self.region_survey = Some(RegionSurveySnapshot {
                phase: "error".into(),
                done: 0,
                total: 0,
                asked: 0,
                answered: 0,
                regions: Vec::new(),
                error: Some("Radio disconnected".into()),
            });
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
            return out;
        }
        let listen = listen_ms.unwrap_or(REGION_LISTEN_MS).max(1);
        let tag = self.alloc_tag(now_ms);
        let payload = commands::node_discover_request(tag, 1 << ADV_TYPE_REPEATER, false, 0);
        let cmd = commands::send_control_data(&payload);

        self.active_region_survey = Some(ActiveRegionSurvey {
            discover_tag: Some(tag),
            heard: HashMap::new(),
            queue: Vec::new(),
            cursor: 0,
            answered: 0,
            counts: BTreeMap::new(),
            awaiting_tag: None,
            reset_path_key: None,
            timer_id: None,
        });
        self.region_survey = Some(RegionSurveySnapshot {
            phase: "listening".into(),
            done: 0,
            total: 0,
            asked: 0,
            answered: 0,
            regions: Vec::new(),
            error: None,
        });

        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue(RequestSpec::ok("sendNodeDiscover", cmd));
            self.pending.insert(
                id,
                PendingOp::RegionSurveyDiscover {
                    tag,
                    listen_ms: listen,
                },
            );
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn clear_region_survey(&mut self) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if let Some(prev) = self.active_region_survey.take() {
            if let Some(tid) = prev.timer_id {
                self.cancel_timer_id(tid, &mut out);
            }
        }
        if self.region_survey.take().is_some() {
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    fn on_region_survey_listen_done(
        &mut self,
        timer_id: u64,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some(mut survey) = self.active_region_survey.take() else {
            return;
        };
        if survey.timer_id != Some(timer_id) {
            self.active_region_survey = Some(survey);
            return;
        }
        survey.timer_id = None;
        survey.discover_tag = None;

        let strangers = self
            .device_info
            .as_ref()
            .is_some_and(|d| d.firmware_ver_code >= 13);
        let mut candidates: Vec<(String, f64)> = survey
            .heard
            .iter()
            .filter(|(key, (kind, known, _))| {
                *kind == ADV_TYPE_REPEATER && (*known || (strangers && key.len() == 64))
            })
            .map(|(key, (_, _, snr))| (key.clone(), *snr))
            .collect();
        candidates.sort_by(|a, b| b.1.total_cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        candidates.truncate(REGION_ASK_MAX);

        survey.queue = candidates.into_iter().map(|(k, _)| k).collect();
        survey.cursor = 0;
        self.active_region_survey = Some(survey);
        self.ask_next_region_repeater(now_ms, out);
    }

    fn on_region_survey_wait_timeout(
        &mut self,
        timer_id: u64,
        tag: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some(survey) = self.active_region_survey.as_mut() else {
            return;
        };
        if survey.timer_id != Some(timer_id) || survey.awaiting_tag != Some(tag) {
            return;
        }
        survey.timer_id = None;
        survey.awaiting_tag = None;
        if let Some(key) = survey.queue.get(survey.cursor) {
            let label = self
                .contacts
                .get(key)
                .map(|c| c.name.as_str())
                .filter(|n| !n.is_empty())
                .unwrap_or(&key[..key.len().min(12)]);
            out.push(SessionEffect::Log {
                line: format!("region: {label}: timed out"),
            });
        }
        survey.cursor += 1;
        self.ask_next_region_repeater(now_ms, out);
    }

    fn ask_next_region_repeater(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        loop {
            let Some(survey) = self.active_region_survey.as_mut() else {
                return;
            };
            if survey.cursor >= survey.queue.len() {
                let survey = self.active_region_survey.take().unwrap();
                let mut regions: Vec<RegionSurveyEntry> = survey
                    .counts
                    .into_iter()
                    .map(|(name, repeaters)| RegionSurveyEntry { name, repeaters })
                    .collect();
                regions.sort_by(|a, b| b.repeaters.cmp(&a.repeaters).then_with(|| a.name.cmp(&b.name)));
                let summary = if regions.is_empty() {
                    "nothing".to_string()
                } else {
                    regions
                        .iter()
                        .map(|r| format!("{} {}", r.name, r.repeaters))
                        .collect::<Vec<_>>()
                        .join(", ")
                };
                out.push(SessionEffect::Log {
                    line: format!(
                        "region: {} of {} repeater(s) said what they carry: {summary}",
                        survey.answered,
                        survey.queue.len()
                    ),
                });
                let total = survey.queue.len() as u32;
                self.region_survey = Some(RegionSurveySnapshot {
                    phase: "done".into(),
                    done: total,
                    total,
                    asked: total,
                    answered: survey.answered,
                    regions,
                    error: None,
                });
                out.push(SessionEffect::MetaChanged);
                out.push(SessionEffect::StateChanged);
                return;
            }

            let key = survey.queue[survey.cursor].clone();
            let done = survey.cursor as u32;
            let total = survey.queue.len() as u32;
            let answered = survey.answered;
            let Ok(pk_bytes) = from_hex(&key) else {
                survey.cursor += 1;
                continue;
            };
            let body = regions_request();
            let Ok(anon_cmd) = commands::send_anon_req(&pk_bytes, &body) else {
                survey.cursor += 1;
                continue;
            };

            let temp_route_cmd = self.contacts.get(&key).and_then(|c| {
                if c.out_path_len != OUT_PATH_UNKNOWN {
                    return None;
                }
                let input = commands::ContactRecordInput {
                    public_key: pk_bytes.clone(),
                    kind: c.kind,
                    flags: c.flags,
                    out_path_len: 0,
                    out_path: Vec::new(),
                    name: c.name.clone(),
                    last_advert: c.last_advert,
                    lat: c.lat,
                    lon: c.lon,
                    last_mod: Some(c.last_mod),
                };
                commands::add_update_contact(&input).ok()
            });

            survey.reset_path_key = if temp_route_cmd.is_some() {
                Some(key.clone())
            } else {
                None
            };
            survey.awaiting_tag = None;

            self.region_survey = Some(RegionSurveySnapshot {
                phase: "asking".into(),
                done,
                total,
                asked: total,
                answered,
                regions: Vec::new(),
                error: None,
            });

            let Some(client) = self.client.as_mut() else {
                self.active_region_survey = None;
                self.region_survey = Some(RegionSurveySnapshot {
                    phase: "error".into(),
                    done,
                    total,
                    asked: total,
                    answered,
                    regions: Vec::new(),
                    error: Some("Radio disconnected".into()),
                });
                out.push(SessionEffect::MetaChanged);
                out.push(SessionEffect::StateChanged);
                return;
            };

            let mut all = Vec::new();
            if let Some(route_cmd) = temp_route_cmd {
                let (id, effs) = client.enqueue_saving_ok("addUpdateContact", route_cmd);
                self.pending.insert(id, PendingOp::RegionSurveyTempRoute);
                all.extend(effs);
            }
            let (id, effs) =
                client.enqueue(RequestSpec::one("sendAnonReq", anon_cmd, FrameKind::Sent));
            self.pending.insert(id, PendingOp::RegionSurveyAnonReq { key });
            all.extend(effs);
            self.translate_client_effects(all, now_ms, out);
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
            return;
        }
    }

    fn region_reply_wait_ms(&self, key: &str, est_timeout_ms: u32, flood: bool) -> u64 {
        let body_len = regions_request().len();
        let size = ReplySize {
            ask_bytes: 1 + 32 + sealed_bytes(4 + body_len),
            answer_bytes: REGION_ANSWER_BYTES,
            hold_ms: REGION_ANSWER_HOLD_MS,
        };
        let budget = if let Some(self_info) = self.self_info.as_ref().filter(|s| s.bandwidth_hz > 0)
        {
            let radio = AirtimeRadio {
                bandwidth_hz: self_info.bandwidth_hz as f64,
                spreading_factor: self_info.spreading_factor,
                coding_rate: self_info.coding_rate,
            };
            let held = self.contacts.get(key);
            let nearby = held
                .map(|c| c.out_path_len == OUT_PATH_UNKNOWN || (c.out_path_len & 63) == 0)
                .unwrap_or(true);
            let way = if nearby {
                ReplyWay {
                    hops: 0,
                    hash_size: 1,
                    flood: false,
                }
            } else {
                let c = held.unwrap();
                ReplyWay {
                    hops: (c.out_path_len & 63) as usize,
                    hash_size: 1usize << ((c.out_path_len >> 6) & 3),
                    flood,
                }
            };
            reply_budget_ms(way, size, radio)
        } else {
            0.0
        };
        ((est_timeout_ms as f64) * 1.25 + 1_500.0 + REGION_ANSWER_HOLD_MS)
            .max(budget)
            .max(6_000.0)
            .min(60_000.0) as u64
    }

    fn restore_region_survey_temp_route(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(reset_key) = self
            .active_region_survey
            .as_mut()
            .and_then(|s| s.reset_path_key.take())
        else {
            return;
        };
        let Ok(pk) = from_hex(&reset_key) else {
            return;
        };
        let Ok(cmd) = commands::reset_path(&pk) else {
            return;
        };
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue(RequestSpec::ok("resetPath", cmd));
            self.pending.insert(id, PendingOp::RegionSurveyRestoreRoute);
            self.translate_client_effects(effs, now_ms, out);
        }
    }

    pub fn set_device_pin(&mut self, pin: u32, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setDevicePin",
            commands::set_device_pin(pin),
        ));
        self.pending.insert(
            id,
            PendingOp::SetDevicePin { pin, reboot: false },
        );
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    /// Sets the BLE PIN and automatically reboots the radio on `RESP_OK`
    /// (matching `packages/meshcore/src/session.ts#setBlePin`).
    pub fn set_device_pin_and_reboot(&mut self, pin: u32, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "setDevicePin",
            commands::set_device_pin(pin),
        ));
        self.pending
            .insert(id, PendingOp::SetDevicePin { pin, reboot: true });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn export_private_key(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "exportPrivateKey",
            commands::export_private_key(),
            FrameKind::PrivateKey,
        ));
        self.pending.insert(id, PendingOp::ExportPrivateKey);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn import_private_key(&mut self, key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        self.import_private_key_ext(key_hex, None, false, now_ms)
    }

    /// Imports a 64-byte (128-hex) private key, optionally renaming and rebooting the radio
    /// upon `RESP_OK` (matching `packages/meshcore/src/session.ts#importKey`).
    pub fn import_private_key_ext(
        &mut self,
        key_hex: &str,
        name: Option<&str>,
        reboot: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Ok(bytes) = from_hex(key_hex.trim()) else {
            return out;
        };
        let Ok(cmd) = commands::import_private_key(&bytes) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok("importPrivateKey", cmd));
        self.pending.insert(
            id,
            PendingOp::ImportPrivateKey {
                name: name.map(str::trim).filter(|s| !s.is_empty()).map(str::to_string),
                reboot,
            },
        );
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn factory_reset(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::ok(
            "factoryReset",
            commands::factory_reset(),
        ));
        self.pending.insert(id, PendingOp::FactoryReset);
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn logout(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::logout(&pk) else {
            return out;
        };
        self.logins.remove(&key_hex);
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue(RequestSpec::ok("logout", cmd));
            self.pending.insert(id, PendingOp::Logout { key: key_hex });
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn run_own_cli(&mut self, command: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let prepared = prepare_cli_command(command);
        if prepared.is_empty() {
            return out;
        }
        let self_key = self
            .self_info
            .as_ref()
            .map(|s| s.public_key.to_ascii_lowercase());
        let tag = self.alloc_cli_tag();
        let wire_cmd = format!("{tag}|{prepared}");
        let entry_id = self.alloc_msg_id(now_ms);
        let display_cmd = mask_cli_command(&prepared);
        let has_client = self.client.is_some();
        let entry = ConsoleEntryRecord {
            id: entry_id.clone(),
            command: display_cmd,
            tag: tag.clone(),
            reply: if has_client {
                None
            } else {
                Some("Radio disconnected".into())
            },
            status: if has_client { "waiting" } else { "failed" }.into(),
            error: if has_client {
                None
            } else {
                Some("Не подключено".into())
            },
            at_ms: now_ms,
        };
        if self.own_console.len() >= CONSOLE_LIMIT {
            let drop_n = self.own_console.len() - CONSOLE_LIMIT + 1;
            self.own_console.drain(0..drop_n);
        }
        self.own_console.push(entry.clone());
        if let Some(ref key) = self_key {
            let list = self.consoles.entry(key.clone()).or_default();
            if list.len() >= CONSOLE_LIMIT {
                let drop_n = list.len() - CONSOLE_LIMIT + 1;
                list.drain(0..drop_n);
            }
            list.push(entry);
        }
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue(RequestSpec::one(
                "runCliCommand",
                commands::run_cli_command(&wire_cmd),
                FrameKind::CliReply,
            ));
            self.pending.insert(
                id,
                PendingOp::RunOwnCli {
                    key: self_key,
                    entry_id,
                    tag,
                },
            );
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out.push(SessionEffect::PersistRequired);
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn clear_own_console(&mut self) -> Vec<SessionEffect> {
        let mut changed = false;
        if !self.own_console.is_empty() {
            self.own_console.clear();
            changed = true;
        }
        if let Some(self_key) = self
            .self_info
            .as_ref()
            .map(|s| s.public_key.to_ascii_lowercase())
        {
            if self.consoles.remove(&self_key).is_some() {
                changed = true;
            }
        }
        if changed {
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    pub fn send_telemetry_req(
        &mut self,
        public_key_hex: Option<&str>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let (target, pk_vec) = match public_key_hex {
            Some(hex_str) => {
                let Ok(bytes) = from_hex(hex_str) else {
                    return out;
                };
                (hex_str.to_ascii_lowercase(), Some(bytes))
            }
            None => ("self".to_string(), None),
        };
        let Ok(cmd) = commands::send_telemetry_req(pk_vec.as_deref()) else {
            return out;
        };
        let is_remote = pk_vec.is_some();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let spec = if is_remote {
            RequestSpec::one("sendTelemetryReq", cmd, FrameKind::Sent)
        } else {
            // Firmware replies to a self telemetry request with only a TelemetryResponse push, never RESP_OK.
            RequestSpec::fire_and_forget("sendTelemetryReq", cmd, 300)
        };
        let (id, effs) = client.enqueue(spec);
        self.pending
            .insert(id, PendingOp::SendTelemetryReq { target: target.clone() });
        self.translate_client_effects(effs, now_ms, &mut out);
        if is_remote {
            self.start_remote_activity(&target, "telemetry", now_ms, &mut out);
        }
        out
    }

    pub fn send_status_req(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::send_status_req(&pk) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one("sendStatusReq", cmd, FrameKind::Sent));
        self.pending.insert(id, PendingOp::SendStatusReq { key: key_hex.clone() });
        self.translate_client_effects(effs, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "status", now_ms, &mut out);
        out
    }

    pub fn send_neighbours_req(
        &mut self,
        public_key_hex: &str,
        count: u8,
        offset: u16,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.send_neighbours_req_ordered(public_key_hex, count, offset, 0, now_ms)
    }

    pub fn send_neighbours_req_ordered(
        &mut self,
        public_key_hex: &str,
        count: u8,
        offset: u16,
        order: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        out.extend(self.ensure_fresh_route_for(&key_hex, now_ms));
        let tag = self.alloc_tag(now_ms);
        let prefix_len = 4usize;
        let body =
            commands::neighbours_request(count, offset, order, prefix_len as u8, tag.to_le_bytes());
        let Ok(cmd) = commands::send_binary_req(&pk, &body) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one("sendNeighboursReq", cmd, FrameKind::Sent));
        self.pending.insert(
            id,
            PendingOp::SendNeighboursReq {
                key: key_hex.clone(),
                prefix_len,
                offset,
                order,
            },
        );
        self.translate_client_effects(effs, now_ms, &mut out);
        let label = if offset > 0 { "more neighbours" } else { "neighbours" };
        self.start_remote_activity(&key_hex, label, now_ms, &mut out);
        out
    }

    pub fn request_access_list(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        out.extend(self.ensure_fresh_route_for(&key_hex, now_ms));
        let body = commands::access_list_request();
        let Ok(cmd) = commands::send_binary_req(&pk, &body) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one("requestAccessList", cmd, FrameKind::Sent));
        self.pending
            .insert(id, PendingOp::SendBinaryAccessList { key: key_hex.clone() });
        self.translate_client_effects(effs, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "access list", now_ms, &mut out);
        out
    }

    pub fn request_owner_info(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        out.extend(self.ensure_fresh_route_for(&key_hex, now_ms));
        let body = commands::owner_info_request();
        let Ok(cmd) = commands::send_binary_req(&pk, &body) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one("requestOwnerInfo", cmd, FrameKind::Sent));
        self.pending
            .insert(id, PendingOp::SendBinaryOwnerInfo { key: key_hex.clone() });
        self.translate_client_effects(effs, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "owner info", now_ms, &mut out);
        out
    }

    pub fn request_node_mcrs(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        out.extend(self.ensure_fresh_route_for(&key_hex, now_ms));
        let body = commands::mcrs_node_info_request();
        let Ok(cmd) = commands::send_binary_req(&pk, &body) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one("requestNodeMcrs", cmd, FrameKind::Sent));
        self.pending
            .insert(id, PendingOp::SendBinaryNodeMcrs { key: key_hex.clone() });
        self.translate_client_effects(effs, now_ms, &mut out);
        self.start_remote_activity(&key_hex, "meshcore-rs info", now_ms, &mut out);
        out
    }

    /// Drops everything remembered locally about a managed remote node (role, stats, histories,
    /// neighbours, ACL, owner info, MCRS info, settings, console), matching `session.ts:forgetNode`.
    pub fn forget_node(&mut self, public_key_hex: &str) -> Vec<SessionEffect> {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let mut changed = false;
        changed |= self.logins.remove(&key_hex).is_some();
        changed |= self.status_history.remove(&key_hex).is_some();
        changed |= self.battery_history.remove(&key_hex).is_some();
        changed |= self.reading_history.remove(&key_hex).is_some();
        changed |= self.node_stats.remove(&key_hex).is_some();
        changed |= self.node_stats_raw.remove(&key_hex).is_some();
        changed |= self.telemetry.remove(&key_hex).is_some();
        changed |= self.node_neighbours.remove(&key_hex).is_some();
        changed |= self.node_neighbours_meta.remove(&key_hex).is_some();
        changed |= self.access_lists.remove(&key_hex).is_some();
        changed |= self.owner_info.remove(&key_hex).is_some();
        changed |= self.node_mcrs.remove(&key_hex).is_some();
        changed |= self.node_settings.remove(&key_hex).is_some();
        changed |= self.consoles.remove(&key_hex).is_some();
        if changed {
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    /// Starts one of a node's reading lines (`"battery"`, `"noise"`, or `"{ch}:{type}"`) again from
    /// its latest sample, returning a backup for Undo (`restore_node_readings`).
    pub fn restart_reading_line(
        &mut self,
        public_key_hex: &str,
        line: &str,
    ) -> (Option<KeptReadingsBackup>, Vec<SessionEffect>) {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let mut kept = KeptReadingsBackup {
            key: key_hex.clone(),
            battery: None,
            status: None,
            readings: None,
        };
        if line == "battery" {
            if let Some(list) = self.battery_history.get(&key_hex) {
                if list.len() > 1 {
                    kept.battery = Some(list.clone());
                    let last = list.last().cloned().into_iter().collect();
                    self.battery_history.insert(key_hex.clone(), last);
                }
            }
        }
        if line == "battery" || line == "noise" {
            if let Some(status) = self.status_history.get(&key_hex) {
                let is_batt = line == "battery";
                let has_val = |s: &StatusSampleRecord| {
                    if is_batt {
                        s.battery_mv.is_some()
                    } else {
                        s.noise_floor.is_some()
                    }
                };
                if let Some(last_idx) = status.iter().rposition(has_val) {
                    if status.iter().enumerate().any(|(i, s)| i != last_idx && has_val(s)) {
                        kept.status = Some(status.clone());
                        let next: Vec<StatusSampleRecord> = status
                            .iter()
                            .enumerate()
                            .filter_map(|(i, s)| {
                                if i == last_idx || !has_val(s) {
                                    Some(s.clone())
                                } else {
                                    let mut stripped = s.clone();
                                    if is_batt {
                                        stripped.battery_mv = None;
                                    } else {
                                        stripped.noise_floor = None;
                                    }
                                    if stripped.battery_mv.is_some() || stripped.noise_floor.is_some() {
                                        Some(stripped)
                                    } else {
                                        None
                                    }
                                }
                            })
                            .collect();
                        self.status_history.insert(key_hex.clone(), next);
                    }
                }
            }
        } else if let Some(record) = self.reading_history.get_mut(&key_hex) {
            if let Some(series) = record.get(line) {
                if series.len() > 1 {
                    let mut map = BTreeMap::new();
                    map.insert(line.to_string(), series.clone());
                    kept.readings = Some(map);
                    let last = series.last().cloned().into_iter().collect();
                    record.insert(line.to_string(), last);
                }
            }
        }
        if kept.battery.is_none() && kept.status.is_none() && kept.readings.is_none() {
            return (None, Vec::new());
        }
        (
            Some(kept),
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ],
        )
    }

    /// Starts every history line of a node again from its latest sample, returning a backup
    /// for Undo (`restore_node_readings`).
    pub fn clear_node_readings(
        &mut self,
        public_key_hex: &str,
    ) -> (Option<KeptReadingsBackup>, Vec<SessionEffect>) {
        let key_hex = public_key_hex.to_ascii_lowercase();
        let mut kept = KeptReadingsBackup {
            key: key_hex.clone(),
            battery: None,
            status: None,
            readings: None,
        };
        if let Some(list) = self.battery_history.get(&key_hex) {
            if list.len() > 1 {
                kept.battery = Some(list.clone());
                let last = list.last().cloned().into_iter().collect();
                self.battery_history.insert(key_hex.clone(), last);
            }
        }
        if let Some(list) = self.status_history.get(&key_hex) {
            if list.len() > 1 {
                kept.status = Some(list.clone());
                let last = list.last().cloned().into_iter().collect();
                self.status_history.insert(key_hex.clone(), last);
            }
        }
        if let Some(record) = self.reading_history.get_mut(&key_hex) {
            let mut saved = BTreeMap::new();
            for (id, series) in record.iter_mut() {
                if series.len() > 1 {
                    saved.insert(id.clone(), series.clone());
                    if let Some(last) = series.last().cloned() {
                        *series = vec![last];
                    }
                }
            }
            if !saved.is_empty() {
                kept.readings = Some(saved);
            }
        }
        if kept.battery.is_none() && kept.status.is_none() && kept.readings.is_none() {
            return (None, Vec::new());
        }
        (
            Some(kept),
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ],
        )
    }

    /// Restores reading histories cleared by `restart_reading_line` or `clear_node_readings`,
    /// keeping any newer readings that arrived since.
    pub fn restore_node_readings(&mut self, kept: KeptReadingsBackup) -> Vec<SessionEffect> {
        let key = kept.key.to_ascii_lowercase();
        let mut changed = false;
        if let Some(was) = kept.battery {
            let end = was.last().map(|s| s.at_ms).unwrap_or(i64::MIN);
            let mut merged = was;
            if let Some(now) = self.battery_history.get(&key) {
                merged.extend(now.iter().filter(|s| s.at_ms > end).cloned());
            }
            self.battery_history.insert(key.clone(), merged);
            changed = true;
        }
        if let Some(was) = kept.status {
            let end = was.last().map(|s| s.at_ms).unwrap_or(i64::MIN);
            let mut merged = was;
            if let Some(now) = self.status_history.get(&key) {
                merged.extend(now.iter().filter(|s| s.at_ms > end).cloned());
            }
            self.status_history.insert(key.clone(), merged);
            changed = true;
        }
        if let Some(was_map) = kept.readings {
            let dst = self.reading_history.entry(key).or_default();
            for (id, was) in was_map {
                let end = was.last().map(|s| s.at_ms).unwrap_or(i64::MIN);
                let mut merged = was;
                if let Some(now) = dst.get(&id) {
                    merged.extend(now.iter().filter(|s| s.at_ms > end).cloned());
                }
                dst.insert(id, merged);
            }
            changed = true;
        }
        if changed {
            vec![
                SessionEffect::PersistRequired,
                SessionEffect::MetaChanged,
                SessionEffect::StateChanged,
            ]
        } else {
            Vec::new()
        }
    }

    pub fn send_trace_path(
        &mut self,
        path_bytes: &[u8],
        flags: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        self.send_trace_path_tagged(0, path_bytes, flags, now_ms)
    }

    pub fn send_trace_path_tagged(
        &mut self,
        requested_tag: u32,
        path_bytes: &[u8],
        flags: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let tag = if requested_tag != 0 {
            requested_tag
        } else {
            self.alloc_tag(now_ms)
        };
        let auth = tag.wrapping_mul(2654435761);
        let cmd = commands::send_trace_path(tag, auth, flags, path_bytes);
        let path_hex = to_hex(path_bytes);
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one("sendTracePath", cmd, FrameKind::Sent));
        self.pending_trace_path
            .insert(tag, (path_hex.clone(), now_ms));
        self.pending
            .insert(id, PendingOp::SendTracePath { tag, path_hex });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn get_advert_path(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::get_advert_path(&pk) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) = client.enqueue(RequestSpec::one(
            "getAdvertPath",
            cmd,
            FrameKind::AdvertPath,
        ));
        self.pending.insert(id, PendingOp::GetAdvertPath { key: key_hex });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn send_path_discovery(&mut self, public_key_hex: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key_hex = public_key_hex.to_ascii_lowercase();
        let Ok(pk) = from_hex(&key_hex) else {
            return out;
        };
        let Ok(cmd) = commands::send_path_discovery_req(&pk) else {
            return out;
        };
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let (id, effs) =
            client.enqueue(RequestSpec::one("sendPathDiscovery", cmd, FrameKind::Sent));
        self.pending
            .insert(id, PendingOp::SendPathDiscovery { key: key_hex });
        self.translate_client_effects(effs, now_ms, &mut out);
        out
    }

    pub fn send_node_discover(&mut self, filter: u8, now_ms: i64) -> Vec<SessionEffect> {
        self.send_node_discover_ext(filter, false, false, now_ms)
    }

    /// Sends a zero-hop prefix-only repeater discover for an active coverage survey,
    /// sharing the same 4-asks-per-2-minutes repeater budget as "Who hears me".
    pub fn send_survey_ask(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        self.send_node_discover_ext(1 << ADV_TYPE_REPEATER, true, true, now_ms)
    }

    fn send_node_discover_ext(
        &mut self,
        filter: u8,
        prefix_only: bool,
        for_survey: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        self.who_hears
            .asks
            .retain(|&t| now_ms - t < WHO_HEARS_WINDOW_MS);
        if self.who_hears.listening || self.who_hears.asks.len() >= WHO_HEARS_LIMIT {
            if for_survey {
                out.push(SessionEffect::SurveyAskResult {
                    ok: false,
                    replies: Vec::new(),
                });
            }
            return out;
        }
        if self.status != SessionStatus::Ready || self.client.is_none() {
            if for_survey {
                out.push(SessionEffect::SurveyAskResult {
                    ok: false,
                    replies: Vec::new(),
                });
            } else {
                self.who_hears.error = Some("Radio disconnected".into());
                out.push(SessionEffect::MetaChanged);
                out.push(SessionEffect::StateChanged);
            }
            return out;
        }
        if let Some(tid) = self.active_discover_timer_id.take() {
            self.cancel_timer_id(tid, &mut out);
        }
        let tag = self.alloc_tag(now_ms);
        self.discovered_nodes.clear();
        self.active_discover_tag = Some(tag);
        self.active_discover_is_survey = for_survey;
        self.who_hears.listening = true;
        self.who_hears.started_at_ms = Some(now_ms);
        self.who_hears.at_ms = Some(now_ms);
        self.who_hears.asks.push(now_ms);
        self.who_hears.error = None;
        let payload = commands::node_discover_request(tag, filter, prefix_only, 0);
        let cmd = commands::send_control_data(&payload);
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue(RequestSpec::ok("sendNodeDiscover", cmd));
            self.pending.insert(id, PendingOp::SendNodeDiscover { tag });
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
        out
    }

    pub fn stop_node_discover(&mut self) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if let Some(tid) = self.active_discover_timer_id.take() {
            self.cancel_timer_id(tid, &mut out);
        }
        self.active_discover_tag = None;
        if std::mem::take(&mut self.active_discover_is_survey) {
            out.push(SessionEffect::SurveyAskResult {
                ok: false,
                replies: Vec::new(),
            });
        }
        if self.who_hears.listening {
            self.who_hears.listening = false;
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
        out
    }

    /// Sends a one-hop trace check to a single repeater during a coverage survey.
    /// Trace hash widths are powers of two (`1`, `2`, `4`), matching `traceRoute` on Web.
    pub fn send_survey_check(
        &mut self,
        key_hex: &str,
        hash_bytes: u8,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let key = key_hex.to_ascii_lowercase();
        let (size, flags): (usize, u8) = if hash_bytes >= 4 {
            (4, 2)
        } else if hash_bytes >= 2 {
            (2, 1)
        } else {
            (1, 0)
        };
        if self.status != SessionStatus::Ready
            || self.client.is_none()
            || self.active_survey_check.is_some()
        {
            out.push(SessionEffect::SurveyCheckResult {
                key,
                ok: false,
                refused: true,
                snrs: Vec::new(),
            });
            return out;
        }
        let Some(prefix_hex) = key.get(..size * 2) else {
            out.push(SessionEffect::SurveyCheckResult {
                key,
                ok: false,
                refused: true,
                snrs: Vec::new(),
            });
            return out;
        };
        let Ok(path_bytes) = from_hex(prefix_hex) else {
            out.push(SessionEffect::SurveyCheckResult {
                key,
                ok: false,
                refused: true,
                snrs: Vec::new(),
            });
            return out;
        };
        let tag = self.alloc_tag(now_ms);
        let cmd = commands::send_trace_path(tag, 0, flags, &path_bytes);
        self.active_survey_check = Some(ActiveSurveyCheck {
            tag,
            key: key.clone(),
            timer_id: None,
        });
        if let Some(client) = self.client.as_mut() {
            let (id, effs) =
                client.enqueue(RequestSpec::one("sendSurveyCheck", cmd, FrameKind::Sent));
            self.pending.insert(id, PendingOp::SurveyCheck { tag, key });
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out
    }

    /// Signs arbitrary bytes using the radio's own Ed25519 key via the chunked
    /// `CMD_SIGN_START` / `CMD_SIGN_DATA` / `CMD_SIGN_FINISH` handshake.
    pub fn sign_data(
        &mut self,
        request_id: u64,
        data: Vec<u8>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if data.is_empty() {
            out.push(SessionEffect::SignResult {
                request_id,
                signature: None,
                error: Some("nothing to sign".into()),
            });
            return out;
        }
        if self.status != SessionStatus::Ready || self.client.is_none() {
            out.push(SessionEffect::SignResult {
                request_id,
                signature: None,
                error: Some("radio disconnected".into()),
            });
            return out;
        }
        if self.active_sign.is_some() {
            out.push(SessionEffect::SignResult {
                request_id,
                signature: None,
                error: Some("signing already in progress".into()),
            });
            return out;
        }
        self.active_sign = Some(ActiveSign {
            request_id,
            data,
            offset: 0,
        });
        if let Some(client) = self.client.as_mut() {
            let (id, effs) = client.enqueue(RequestSpec::one(
                "signStart",
                commands::sign_start(),
                FrameKind::SignStart,
            ));
            self.pending.insert(id, PendingOp::SignStart { request_id });
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out
    }

    pub fn request_own_stats(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(client) = self.client.as_mut() else {
            return out;
        };
        let mut all = Vec::new();
        let (id1, e1) = client.enqueue(RequestSpec::one(
            "getStatsCore",
            commands::get_stats(STATS_TYPE_CORE),
            FrameKind::StatsCore,
        ));
        self.pending.insert(id1, PendingOp::GetStatsCore);
        all.extend(e1);
        let (id2, e2) = client.enqueue(RequestSpec::one(
            "getStatsRadio",
            commands::get_stats(STATS_TYPE_RADIO),
            FrameKind::StatsRadio,
        ));
        self.pending.insert(id2, PendingOp::GetStatsRadio);
        all.extend(e2);
        let (id3, e3) = client.enqueue(RequestSpec::one(
            "getStatsPackets",
            commands::get_stats(STATS_TYPE_PACKETS),
            FrameKind::StatsPackets,
        ));
        self.pending.insert(id3, PendingOp::GetStatsPackets);
        all.extend(e3);
        self.translate_client_effects(all, now_ms, &mut out);
        out
    }

    fn alloc_tag(&mut self, now_ms: i64) -> u32 {
        self.next_tag = self.next_tag.wrapping_add(1).max(1);
        ((now_ms as u32) ^ (self.next_tag.wrapping_mul(0x9E37_79B9))).max(1)
    }

    // ---- internals ----

    fn alloc_msg_id(&mut self, now_ms: i64) -> String {
        let seq = self.next_msg_seq;
        self.next_msg_seq += 1;
        format!("m-{now_ms}-{seq}")
    }

    fn alloc_cli_tag(&mut self) -> String {
        let t = self.cli_tag;
        self.cli_tag = self.cli_tag.wrapping_add(1);
        format!("{t:02x}")
    }

    fn alloc_timer(&mut self, target: TimerTarget, millis: u64, out: &mut Vec<SessionEffect>) -> u64 {
        let timer_id = self.next_timer_id;
        self.next_timer_id += 1;
        self.timers.insert(timer_id, target);
        out.push(SessionEffect::SetTimer {
            timer_id,
            millis: millis.max(1),
        });
        timer_id
    }

    fn cancel_timer_id(&mut self, timer_id: u64, out: &mut Vec<SessionEffect>) {
        if let Some(target) = self.timers.remove(&timer_id) {
            if let TimerTarget::Client { req_id, generation } = target {
                self.timer_by_req_gen.remove(&(req_id, generation));
            }
            out.push(SessionEffect::CancelTimer { timer_id });
        }
    }

    fn cancel_all_timers(&mut self, out: &mut Vec<SessionEffect>) {
        let ids: Vec<u64> = self.timers.keys().copied().collect();
        self.timers.clear();
        self.timer_by_req_gen.clear();
        self.peer_data_pump_timers.clear();
        self.routing_timers.clear();
        self.msg_ack_timers.clear();
        self.msg_retry_timers.clear();
        self.msg_silence_timers.clear();
        self.reaction_silence_timers.clear();
        for timer_id in ids {
            out.push(SessionEffect::CancelTimer { timer_id });
        }
    }

    fn translate_client_effects(
        &mut self,
        effects: Vec<ClientEffect>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let mut dirty = false;
        let mut persist = false;
        for effect in effects {
            match effect {
                ClientEffect::SendFrame { id, bytes } => {
                    self.record_frame_entry("out", &bytes, now_ms);
                    out.push(SessionEffect::SendFrame {
                        write_id: id.0,
                        bytes,
                    });
                }
                ClientEffect::SetTimer {
                    id,
                    generation,
                    millis,
                } => {
                    let timer_id = self.next_timer_id;
                    self.next_timer_id += 1;
                    self.timers.insert(
                        timer_id,
                        TimerTarget::Client {
                            req_id: id,
                            generation,
                        },
                    );
                    self.timer_by_req_gen.insert((id, generation), timer_id);
                    out.push(SessionEffect::SetTimer { timer_id, millis });
                }
                ClientEffect::CancelTimer { id, generation } => {
                    if let Some(timer_id) = self.timer_by_req_gen.remove(&(id, generation)) {
                        self.timers.remove(&timer_id);
                        out.push(SessionEffect::CancelTimer { timer_id });
                    }
                }
                ClientEffect::Push { frame } => {
                    let (d, p) = self.handle_push(frame, now_ms, out);
                    dirty |= d;
                    persist |= p;
                }
                ClientEffect::Stray { frame, late } => {
                    match frame {
                        Frame::ContactMessage {
                            txt_type,
                            snr,
                            signer_prefix,
                            sender_prefix,
                            path_len,
                            timestamp,
                            text,
                            ..
                        } => {
                            if txt_type == TXT_TYPE_CLI_DATA {
                                let changed = self.ingest_contact_cli_data(sender_prefix, text, timestamp, now_ms, out);
                                dirty |= changed;
                                persist |= changed;
                            } else if txt_type == TXT_TYPE_CLI_COMMAND {
                                let changed = self.ingest_refused_cli_command(sender_prefix, text, timestamp, now_ms, out);
                                dirty |= changed;
                            } else {
                                let mc = self.ingest_contact_message(
                                    sender_prefix,
                                    signer_prefix,
                                    text,
                                    timestamp,
                                    snr,
                                    path_len,
                                    now_ms,
                                    out,
                                );
                                dirty |= mc;
                                persist |= mc;
                            }
                        }
                        Frame::ChannelMessage {
                            snr,
                            channel_index,
                            path_len,
                            timestamp,
                            text,
                            ..
                        } => {
                            let mc = self.ingest_channel_message(
                                channel_index,
                                text,
                                timestamp,
                                snr,
                                path_len,
                                now_ms,
                                out,
                            );
                            dirty |= mc;
                            persist |= mc;
                        }
                        Frame::ChannelData {
                            channel_index,
                            data_type,
                            data,
                            ..
                        } => {
                            self.ensure_channel_fetched(channel_index, now_ms, out);
                            if data_type == REACTION_DATA_TYPE {
                                if let Some(r) = decode_reaction(&data) {
                                    let conv = channel_conversation(channel_index);
                                    let mc = self.apply_reaction(
                                        &conv,
                                        &r.target,
                                        &r.emoji,
                                        &r.by,
                                        None,
                                        r.stamp,
                                        true,
                                        now_ms,
                                        out,
                                    );
                                    dirty |= mc;
                                    persist |= mc;
                                }
                            }
                        }
                        _ => {}
                    }
                    if !late {
                        if self.shared_at.is_none() {
                            out.push(SessionEffect::Log {
                                line: "the radio answered something this app did not ask: another app is on it".into(),
                            });
                        }
                        self.shared_at = Some(now_ms);
                        dirty = true;
                    }
                }
                ClientEffect::Refused { command, code } => {
                    out.push(SessionEffect::Log {
                        line: format!("radio refused {command} (code {code})"),
                    });
                }
                ClientEffect::Completed { id, frames } => {
                    if let Some(op) = self.pending.remove(&id) {
                        let (d, p) = self.handle_completed(op, frames, now_ms, out);
                        dirty |= d;
                        persist |= p;
                    }
                }
                ClientEffect::Failed { id, error } => {
                    if let Some(op) = self.pending.remove(&id) {
                        let (d, p) = self.handle_failed(op, error, now_ms, out);
                        dirty |= d;
                        persist |= p;
                    }
                }
                ClientEffect::Closed { reason } => {
                    if self.status != SessionStatus::Disconnected {
                        self.status = SessionStatus::Disconnected;
                        if reason.is_some() {
                            self.error = reason;
                        }
                        dirty = true;
                    }
                }
            }
        }
        if persist {
            out.push(SessionEffect::PersistRequired);
        }
        if dirty {
            out.push(SessionEffect::MetaChanged);
            out.push(SessionEffect::StateChanged);
        }
    }

    fn handle_completed(
        &mut self,
        op: PendingOp,
        frames: Vec<Frame>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        // An OK/SENT response accepts a tracked frame into the radio queue.
        // Leave the message pending until a status query confirms actual TX.
        if let PendingOp::SendDirect { message_id, conversation, .. }
            | PendingOp::SendChannel { message_id, conversation } = &op
        {
            if let Some(wait) = self.radio_queued_text.get_mut(message_id) {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.first() {
                    record_ack_owner(&mut self.ack_owners, *ack_tag, conversation, message_id);
                }
                let message_id = message_id.clone();
                let token = wait.token;
                wait.completion = Some((op, frames));
                self.alloc_timer(TimerTarget::RadioQueuePoll { message_id, token }, 600, out);
                return (false, false);
            }
        }
        match op {
            PendingOp::RadioQueueStatus { message_id, token } => {
                if !self.radio_queued_text.get(&message_id).is_some_and(|w| w.token == token) {
                    return (false, false);
                }
                let state = match frames.first() {
                    Some(Frame::Mcrs { payload, .. }) if payload.len() == 8
                        && payload[..3] == [SUB_TX_QUEUE, 1, 0]
                        && payload[3..7] == token.to_le_bytes() => payload[7],
                    _ => {
                        self.alloc_timer(TimerTarget::RadioQueuePoll { message_id, token }, 1_000, out);
                        return (false, false);
                    }
                };
                match state {
                    TX_QUEUE_WAITING => {
                        self.alloc_timer(TimerTarget::RadioQueuePoll { message_id, token }, 1_000, out);
                    }
                    TX_QUEUE_SENT => {
                        if let Some(wait) = self.radio_queued_text.remove(&message_id) {
                            if let Some((op, frames)) = wait.completion {
                                return self.handle_completed(op, frames, now_ms, out);
                            }
                        }
                    }
                    TX_QUEUE_EXPIRED => self.fail_radio_queue(&message_id, "Не передано: эфир не освободился за 60 секунд", now_ms, out),
                    TX_QUEUE_FAILED => self.fail_radio_queue(&message_id, "Радио не смогло передать сообщение", now_ms, out),
                    _ => self.fail_radio_queue(&message_id, "Статус передачи неизвестен", now_ms, out),
                }
                (false, false)
            }
            PendingOp::AppStart => {
                if let Some(Frame::SelfInfo { info }) = frames.into_iter().next() {
                    self.alerts_link_started();
                    let rec = SelfInfoRecord::from(&info);
                    let pk = rec.public_key.clone();
                    self.self_info = Some(rec);
                    self.migrate_self_prefix_telemetry();
                    if let Some(radio_key) = self.routing_engine.on_self_key(&pk) {
                        out.push(SessionEffect::LinkBookLoadRequired { radio_key });
                    }
                    self.status = SessionStatus::Syncing;
                    self.enqueue_after_app_start(now_ms, out);
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::DeviceQuery => {
                if let Some(Frame::DeviceInfo { info }) = frames.into_iter().next() {
                    let max_channels = info.max_channels.clamp(1, 64);
                    let is_mcrs = should_probe_mcrs_info(&info.firmware_version);
                    if !is_mcrs { self.alerts_discovered(None); }
                    self.device_info = Some(info);
                    if is_mcrs {
                        if let Some(client) = self.client.as_mut() {
                            let (id, eff) = client.enqueue_mcrs(SUB_INFO, None);
                            self.pending.insert(id, PendingOp::GetMcrsInfo);
                            self.translate_client_effects(eff, now_ms, out);
                        }
                    }
                    self.enqueue_channels_and_sync(max_channels, now_ms, out);
                    if self.status == SessionStatus::Syncing
                        && !self.pending.values().any(|p| matches!(p, PendingOp::SetTime))
                    {
                        self.status = SessionStatus::Ready;
                        self.on_became_ready(now_ms, out);
                    }
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::SetTime => {
                // Ready once the radio has answered and its clock is synced (matching
                // packages/meshcore/src/session.ts): contacts and channel slots catch up
                // in the background over BLE while the link is already usable and online.
                if self.status == SessionStatus::Syncing {
                    self.status = SessionStatus::Ready;
                    self.on_became_ready(now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::SyncOwnClock { slack_secs } => {
                if let Some(Frame::CurrTime { time: radio_secs }) = frames.into_iter().next() {
                    let ours = (now_ms / 1000).max(0) as u32;
                    if radio_secs < ours.saturating_sub(slack_secs) {
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue(RequestSpec::ok(
                                "setDeviceTime",
                                commands::set_device_time(ours),
                            ));
                            self.pending.insert(id, PendingOp::SetTime);
                            self.translate_client_effects(effs, now_ms, out);
                        }
                        out.push(SessionEffect::Log {
                            line: format!(
                                "radio clock was {} s behind; set",
                                ours.saturating_sub(radio_secs)
                            ),
                        });
                    }
                }
                (false, false)
            }
            PendingOp::GetContacts { full } => {
                let changed = self.ingest_contacts_batch(frames, full, now_ms, out);
                (changed, changed)
            }
            PendingOp::GetChannel(idx) => {
                let mut changed = false;
                if let Some(Frame::ChannelInfo { index, name, secret }) = frames.into_iter().next() {
                    if is_empty_channel(&name, &secret) {
                        if self.channels.remove(&index).is_some() {
                            changed = true;
                        }
                    } else {
                        self.probed_empty_channels.remove(&index);
                        self.channels.insert(
                            index,
                            ChannelRecord {
                                index,
                                name,
                                secret: to_hex(&secret),
                            },
                        );
                        changed = true;
                    }
                    self.channel_confirmed(index, now_ms, out);
                } else if self.channels.remove(&idx).is_some() {
                    changed = true;
                }
                if self.sync_channels_remaining > 0 {
                    self.sync_channels_remaining -= 1;
                    if self.sync_channels_remaining == 0 && self.status == SessionStatus::Syncing {
                        self.status = SessionStatus::Ready;
                        self.on_became_ready(now_ms, out);
                        changed = true;
                    }
                }
                (changed, changed)
            }
            PendingOp::FetchChannel(idx) => {
                let mut changed = false;
                if let Some(Frame::ChannelInfo { index, name, secret }) = frames.into_iter().next() {
                    if is_empty_channel(&name, &secret) {
                        self.probed_empty_channels.insert(index);
                        if self.channels.remove(&index).is_some() {
                            changed = true;
                        }
                    } else {
                        self.probed_empty_channels.remove(&index);
                        self.channels.insert(
                            index,
                            ChannelRecord {
                                index,
                                name,
                                secret: to_hex(&secret),
                            },
                        );
                        changed = true;
                    }
                    self.channel_confirmed(index, now_ms, out);
                } else {
                    self.probed_empty_channels.insert(idx);
                }
                (changed, changed)
            }
            PendingOp::SyncNextMessage => {
                let Some(frame) = frames.into_iter().next() else {
                    self.finish_message_drain(now_ms, out);
                    return (false, false);
                };
                match frame {
                    Frame::NoMoreMessages => {
                        self.finish_message_drain(now_ms, out);
                        if self.draining_messages {
                            return (false, false);
                        }
                        // Clear any temporary per-channel flood scope left behind by a dropped link.
                        if !self.cleared_temp_flood_scope
                            && self
                                .device_info
                                .as_ref()
                                .is_some_and(|d| d.firmware_ver_code >= 11)
                        {
                            self.cleared_temp_flood_scope = true;
                            if let Ok(cmd) = commands::set_flood_scope(None) {
                                if let Some(client) = self.client.as_mut() {
                                    let (id, effs) =
                                        client.enqueue(RequestSpec::ok("setFloodScope", cmd));
                                    self.pending.insert(id, PendingOp::ClearTempFloodScope);
                                    self.translate_client_effects(effs, now_ms, out);
                                }
                            }
                        }
                        if self.status == SessionStatus::Syncing && self.sync_channels_remaining == 0 {
                            self.status = SessionStatus::Ready;
                            self.on_became_ready(now_ms, out);
                            return (true, false);
                        }
                        if self.status == SessionStatus::Ready {
                            self.maybe_emit_peer_ready(now_ms, out);
                        }
                        (false, false)
                    }
                    Frame::ContactMessage {
                        txt_type,
                        snr,
                        signer_prefix,
                        sender_prefix,
                        path_len,
                        timestamp,
                        text,
                        ..
                    } => {
                        self.note_peer_taken();
                        if txt_type == TXT_TYPE_CLI_DATA {
                            let changed = self.ingest_contact_cli_data(sender_prefix, text, timestamp, now_ms, out);
                            self.enqueue_sync_next(now_ms, out);
                            if !changed {
                                out.push(SessionEffect::StateChanged);
                            }
                            (changed, changed)
                        } else if txt_type == TXT_TYPE_CLI_COMMAND {
                            let changed = self.ingest_refused_cli_command(sender_prefix, text, timestamp, now_ms, out);
                            self.enqueue_sync_next(now_ms, out);
                            (changed, false)
                        } else {
                            let meta_changed = self.ingest_contact_message(
                                sender_prefix,
                                signer_prefix,
                                text,
                                timestamp,
                                snr,
                                path_len,
                                now_ms,
                                out,
                            );
                            self.enqueue_sync_next(now_ms, out);
                            if meta_changed {
                                (true, true)
                            } else {
                                out.push(SessionEffect::StateChanged);
                                (false, false)
                            }
                        }
                    }
                    Frame::ChannelMessage {
                        snr,
                        channel_index,
                        path_len,
                        timestamp,
                        text,
                        ..
                    } => {
                        self.note_peer_taken();
                        let meta_changed = self.ingest_channel_message(
                            channel_index,
                            text,
                            timestamp,
                            snr,
                            path_len,
                            now_ms,
                            out,
                        );
                        self.enqueue_sync_next(now_ms, out);
                        if meta_changed {
                            (true, true)
                        } else {
                            out.push(SessionEffect::StateChanged);
                            (false, false)
                        }
                    }
                    Frame::ChannelData {
                        channel_index,
                        data_type,
                        data,
                        ..
                    } => {
                        self.note_peer_taken();
                        self.ensure_channel_fetched(channel_index, now_ms, out);
                        let mut meta_changed = false;
                        if data_type == REACTION_DATA_TYPE {
                            if let Some(r) = decode_reaction(&data) {
                                let conv = channel_conversation(channel_index);
                                meta_changed = self.apply_reaction(
                                    &conv,
                                    &r.target,
                                    &r.emoji,
                                    &r.by,
                                    None,
                                    r.stamp,
                                    true,
                                    now_ms,
                                    out,
                                );
                            }
                        }
                        self.enqueue_sync_next(now_ms, out);
                        if meta_changed {
                            (true, true)
                        } else {
                            out.push(SessionEffect::StateChanged);
                            (false, false)
                        }
                    }
                    _ => {
                        self.enqueue_sync_next(now_ms, out);
                        (false, false)
                    }
                }
            }
            PendingOp::GetBattery => {
                if let Some(Frame::BattAndStorage {
                    battery_mv,
                    storage_used_kb,
                    storage_total_kb,
                }) = frames.into_iter().next()
                {
                    self.battery = Some(BatteryInfo {
                        battery_mv,
                        storage_used_kb,
                        storage_total_kb,
                    });
                    if battery_mv > 0 {
                        self.record_battery_sample("self", battery_mv, now_ms);
                    }
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::SendDirect {
                message_id,
                conversation,
                route_hex,
            } => {
                if let Some(Frame::Sent {
                    flood,
                    ack_tag,
                    est_timeout_ms,
                }) = frames.into_iter().next()
                {
                    let mut armed_wait: Option<u64> = None;
                    if let Some(list) = self.messages.get_mut(&conversation) {
                        if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                            // An earlier attempt's ACK may have arrived while this attempt was going out.
                            if msg.status == MessageStatus::Delivered {
                                return (false, false);
                            }
                            msg.status = MessageStatus::Sent;
                            msg.flood = flood;
                            msg.route_hex = if flood { None } else { route_hex };
                            if ack_tag != 0 {
                                msg.ack_tag = Some(ack_tag);
                                record_ack_owner(&mut self.ack_owners, ack_tag, &conversation, &message_id);
                                armed_wait =
                                    Some(((est_timeout_ms.max(4_000) as f64) * 1.5).round() as u64);
                            } else {
                                msg.ack_tag = None;
                            }
                            let updated = msg.clone();
                            out.push(SessionEffect::MessageUpdated { message: updated });
                            out.push(SessionEffect::StateChanged);
                        }
                    }
                    if let Some(wait_ms) = armed_wait {
                        if let Some(prev) = self.msg_ack_timers.remove(&message_id) {
                            self.cancel_timer_id(prev, out);
                        }
                        let tid = self.alloc_timer(
                            TimerTarget::MessageAck {
                                conversation,
                                message_id: message_id.clone(),
                            },
                            wait_ms,
                            out,
                        );
                        self.msg_ack_timers.insert(message_id, tid);
                    }
                }
                (false, false)
            }
            PendingOp::SendChannel {
                message_id,
                conversation,
            } => {
                let mut arm_silence = false;
                let sender_name = self.self_info.as_ref().map(|s| s.name.clone()).unwrap_or_default();
                if let Some(list) = self.messages.get_mut(&conversation) {
                    if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                        msg.status = MessageStatus::Sent;
                        if msg.echoes.is_empty() && !sender_name.is_empty() && relays_audible(&sender_name, &msg.text) {
                            arm_silence = true;
                        }
                        let updated = msg.clone();
                        out.push(SessionEffect::MessageUpdated { message: updated });
                        out.push(SessionEffect::StateChanged);
                    }
                }
                if arm_silence {
                    if let Some(prev) = self.msg_silence_timers.remove(&message_id) {
                        self.cancel_timer_id(prev, out);
                    }
                    let tid = self.alloc_timer(
                        TimerTarget::ChannelSilence {
                            conversation,
                            message_id: message_id.clone(),
                        },
                        SILENCE_MS,
                        out,
                    );
                    self.msg_silence_timers.insert(message_id, tid);
                }
                (false, false)
            }
            PendingOp::SendReaction {
                conversation,
                message_id,
                watch_channel,
                ..
            } => {
                if let Some((_, emoji, _)) = watch_channel {
                    let already_heard = self
                        .messages
                        .get(&conversation)
                        .and_then(|list| list.iter().rev().find(|m| m.id == message_id))
                        .and_then(|m| m.reactions.iter().find(|r| r.mine && r.emoji == emoji))
                        .is_some_and(|r| r.relays > 0);
                    if !already_heard {
                        if let Some(prev) = self.reaction_silence_timers.remove(&message_id) {
                            self.cancel_timer_id(prev, out);
                        }
                        let tid = self.alloc_timer(
                            TimerTarget::ReactionSilence {
                                conversation,
                                message_id: message_id.clone(),
                                emoji,
                            },
                            SILENCE_MS,
                            out,
                        );
                        self.reaction_silence_timers.insert(message_id, tid);
                    }
                }
                out.push(SessionEffect::Log {
                    line: "reaction sent".into(),
                });
                (false, false)
            }
            PendingOp::SendAdvert => {
                out.push(SessionEffect::Log {
                    line: "advert sent".into(),
                });
                (false, false)
            }
            PendingOp::SetAdvertName(name) => {
                if let Some(info) = self.self_info.as_mut() {
                    info.name = name.clone();
                }
                out.push(SessionEffect::Log {
                    line: format!("node name updated: {name}"),
                });
                (true, true)
            }
            // A bare OK acknowledges the command, not the values the radio kept.
            PendingOp::SetRadioParams { has_repeat } => {
                self.enqueue_radio_readback(true, has_repeat, now_ms, out);
                (false, false)
            }
            PendingOp::SetTxPower => {
                self.enqueue_radio_readback(true, false, now_ms, out);
                (false, false)
            }
            PendingOp::SetPathHashMode => {
                self.enqueue_radio_readback(false, true, now_ms, out);
                (false, false)
            }
            PendingOp::ReadRadioSelf => {
                if let (Some(Frame::SelfInfo { info }), Some(current)) =
                    (frames.into_iter().next(), self.self_info.as_mut())
                {
                    if current.public_key == to_hex(&info.public_key) {
                        current.frequency_khz = info.frequency_khz;
                        current.bandwidth_hz = info.bandwidth_hz;
                        current.spreading_factor = info.spreading_factor;
                        current.coding_rate = info.coding_rate;
                        current.tx_power = info.tx_power;
                        self.radio_self_reads += 1;
                        return (true, true);
                    }
                }
                (false, false)
            }
            PendingOp::ReadRadioDevice => {
                if let (Some(Frame::DeviceInfo { info }), Some(current)) =
                    (frames.into_iter().next(), self.device_info.as_mut())
                {
                    current.repeat_enabled = info.repeat_enabled;
                    current.path_hash_mode = info.path_hash_mode;
                    self.radio_device_reads += 1;
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::SetAdvertLatLon { lat, lon } => {
                if let Some(info) = self.self_info.as_mut() {
                    info.lat = lat;
                    info.lon = lon;
                }
                out.push(SessionEffect::Log {
                    line: format!("position updated: {lat:.4}, {lon:.4}"),
                });
                (true, true)
            }
            PendingOp::SetOtherParams(params) => {
                if let Some(info) = self.self_info.as_mut() {
                    info.manual_add_contacts = params.manual_add_contacts;
                    info.telemetry_mode_base = params.telemetry_mode_base;
                    info.telemetry_mode_location = params.telemetry_mode_location;
                    info.telemetry_mode_environment = params.telemetry_mode_environment;
                    info.advert_loc_policy = params.advert_loc_policy;
                    info.multi_acks = params.multi_acks;
                }
                out.push(SessionEffect::Log {
                    line: "radio options updated".into(),
                });
                (true, true)
            }
            PendingOp::SetAutoAddConfig { config, max_hops } => {
                self.auto_add_config = Some(AutoAddConfigRecord { config, max_hops });
                out.push(SessionEffect::Log {
                    line: format!("auto-add config updated: 0x{config:02x} max_hops={max_hops}"),
                });
                (true, true)
            }
            PendingOp::GetAutoAddConfig => {
                if let Some(Frame::AutoAddConfig { config, max_hops }) = frames.into_iter().next() {
                    self.auto_add_config = Some(AutoAddConfigRecord { config, max_hops });
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::GetAllowedRepeatFreq => {
                if let Some(Frame::AllowedRepeatFreq { ranges }) = frames.into_iter().next() {
                    self.allowed_repeat_freqs = Some(ranges);
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::GetTuningParams => {
                if let Some(Frame::TuningParams {
                    rx_delay_base,
                    airtime_factor,
                }) = frames.into_iter().next()
                {
                    self.tuning = Some(TuningParamsRecord {
                        rx_delay_base,
                        airtime_factor,
                    });
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::SetTuningParams {
                rx_delay_base,
                airtime_factor,
            } => {
                self.tuning = Some(TuningParamsRecord {
                    rx_delay_base,
                    airtime_factor,
                });
                (true, true)
            }
            PendingOp::GetCustomVars => {
                if let Some(Frame::CustomVars { vars }) = frames.into_iter().next() {
                    self.custom_vars = vars.into_iter().collect();
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::SetCustomVar { name, value } => {
                if value.is_empty() {
                    self.custom_vars.remove(&name);
                } else {
                    self.custom_vars.insert(name, value);
                }
                (true, true)
            }
            PendingOp::SetDefaultFloodScope(region) => {
                self.flood_region = region.clone();
                self.flood_region_loaded = true;
                out.push(SessionEffect::Log {
                    line: match region {
                        Some(r) => format!("the radio floods under {r}"),
                        None => "the radio floods without a region".into(),
                    },
                });
                // Read back what the radio actually kept, matching `MeshSession.setRadioRegion`.
                if let Some(client) = self.client.as_mut() {
                    let (id, effs) = client.enqueue(RequestSpec::one(
                        "getDefaultFloodScope",
                        commands::get_default_flood_scope(),
                        FrameKind::DefaultFloodScope,
                    ));
                    self.pending.insert(id, PendingOp::GetDefaultFloodScope);
                    self.translate_client_effects(effs, now_ms, out);
                }
                (true, true)
            }
            PendingOp::GetDefaultFloodScope => {
                if let Some(Frame::DefaultFloodScope { name, .. }) = frames.into_iter().next() {
                    self.flood_region = name
                        .map(|n| n.trim_start_matches('#').to_string())
                        .filter(|n| !n.is_empty());
                    self.flood_region_loaded = true;
                    return (true, true);
                }
                (false, false)
            }
            PendingOp::SetTempFloodScope
            | PendingOp::ClearTempFloodScope
            | PendingOp::RegionSurveyTempRoute
            | PendingOp::RegionSurveyRestoreRoute => (false, false),
            PendingOp::RegionSurveyDiscover { tag, listen_ms } => {
                let matches = self
                    .active_region_survey
                    .as_ref()
                    .is_some_and(|s| s.discover_tag == Some(tag));
                if matches {
                    let tid = self.alloc_timer(TimerTarget::RegionSurveyListen, listen_ms, out);
                    if let Some(s) = self.active_region_survey.as_mut() {
                        s.timer_id = Some(tid);
                    }
                }
                (false, false)
            }
            PendingOp::RegionSurveyAnonReq { key } => {
                self.restore_region_survey_temp_route(now_ms, out);
                let is_current = self
                    .active_region_survey
                    .as_ref()
                    .and_then(|s| s.queue.get(s.cursor))
                    .is_some_and(|cur| cur == &key);
                if !is_current {
                    return (false, false);
                }
                if let Some(Frame::Sent {
                    ack_tag,
                    est_timeout_ms,
                    flood,
                }) = frames.into_iter().next()
                {
                    let wait_ms = self.region_reply_wait_ms(&key, est_timeout_ms, flood);
                    let tid = self.alloc_timer(
                        TimerTarget::RegionSurveyWait { tag: ack_tag },
                        wait_ms,
                        out,
                    );
                    if let Some(s) = self.active_region_survey.as_mut() {
                        s.awaiting_tag = Some(ack_tag);
                        s.timer_id = Some(tid);
                    }
                } else if let Some(s) = self.active_region_survey.as_mut() {
                    s.cursor += 1;
                    self.ask_next_region_repeater(now_ms, out);
                }
                (false, false)
            }
            PendingOp::SetDevicePin { pin, reboot } => {
                if let Some(dev) = self.device_info.as_mut() {
                    dev.ble_pin = pin;
                }
                out.push(SessionEffect::Log {
                    line: if reboot {
                        format!("BLE PIN updated ({pin}); rebooting radio")
                    } else {
                        format!("BLE PIN updated: {pin}")
                    },
                });
                if reboot {
                    out.extend(self.reboot_radio(now_ms));
                }
                (true, true)
            }
            PendingOp::ExportPrivateKey => {
                if let Some(Frame::PrivateKey { key }) = frames.into_iter().next() {
                    self.exported_private_key = Some(to_hex(&key));
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::ImportPrivateKey { name, reboot } => {
                out.push(SessionEffect::Log {
                    line: "private key imported".into(),
                });
                if let Some(new_name) = name {
                    if self.self_info.as_ref().map(|s| s.name.as_str()) != Some(new_name.as_str()) {
                        out.extend(self.set_advert_name(&new_name, now_ms));
                    }
                }
                if reboot {
                    out.extend(self.reboot_radio(now_ms));
                }
                (false, false)
            }
            PendingOp::FactoryReset => {
                out.push(SessionEffect::Log {
                    line: "factory reset sent".into(),
                });
                (false, false)
            }
            PendingOp::PowerOff => {
                out.push(SessionEffect::Log {
                    line: "poweroff sent to radio".into(),
                });
                let disc = self.disconnect(None, now_ms);
                out.extend(disc);
                (false, false)
            }
            PendingOp::QuietCli { kind, tag } => {
                let reply_text = frames.into_iter().find_map(|f| match f {
                    Frame::CliReply { text } => Some(text),
                    _ => None,
                });
                let prefix = format!("{tag}|");
                let clean = reply_text
                    .map(|t| t.strip_prefix(&prefix).unwrap_or(&t).trim().to_string())
                    .filter(|s| !is_cli_error_reply(s));
                self.handle_quiet_cli(kind, clean, now_ms, out)
            }
            PendingOp::AddUpdateContact(rec) => {
                self.upsert_contact(rec, out);
                (true, true)
            }
            PendingOp::ShareContact(key) => {
                out.push(SessionEffect::Log {
                    line: format!("contact shared: {}", &key[..key.len().min(8)]),
                });
                (false, false)
            }
            PendingOp::ResetPath(key) => {
                if let Some(contact) = self.contacts.get_mut(&key) {
                    contact.out_path_len = 0xFF;
                    contact.out_path.clear();
                    contact.path_since = None;
                }
                out.push(SessionEffect::Log {
                    line: format!("route reset for {}", &key[..key.len().min(8)]),
                });
                (true, true)
            }
            PendingOp::RemoveContact(key) => {
                if let Some(removed) = self.contacts.remove(&key) {
                    self.archive_removed_contact(removed, "you", now_ms);
                }
                out.push(SessionEffect::Log {
                    line: format!("contact removed: {}", &key[..key.len().min(8)]),
                });
                (true, true)
            }
            PendingOp::SetChannel {
                index,
                name,
                secret_hex,
            } => {
                self.probed_empty_channels.remove(&index);
                if name.is_empty() && secret_hex.chars().all(|c| c == '0') {
                    self.channels.remove(&index);
                    out.push(SessionEffect::Log {
                        line: format!("channel #{index} cleared"),
                    });
                } else {
                    self.channels.insert(
                        index,
                        ChannelRecord {
                            index,
                            name: name.clone(),
                            secret: secret_hex,
                        },
                    );
                    out.push(SessionEffect::Log {
                        line: format!("channel #{index} saved: {name}"),
                    });
                }
                self.channel_confirmed(index, now_ms, out);
                (true, true)
            }
            PendingOp::Reboot => {
                out.push(SessionEffect::Log {
                    line: "radio reboot sent".into(),
                });
                (false, false)
            }
            PendingOp::SendLogin { key } => {
                out.push(SessionEffect::Log {
                    line: format!("login sent to {}", &key[..key.len().min(8)]),
                });
                (false, false)
            }
            PendingOp::RelearnTempRoute | PendingOp::RelearnRestoreRoute => (false, false),
            PendingOp::Logout { key } => {
                out.push(SessionEffect::Log {
                    line: format!("logged out from {}", &key[..key.len().min(8)]),
                });
                (false, false)
            }
            PendingOp::SendCli { key, entry_id } => {
                // Keep the console entry in `"waiting"` until the remote node's reply arrives or
                // the reply timeout fires, matching `ConsoleStatus` in `packages/meshcore/src/session.ts`.
                let still_waiting = self
                    .consoles
                    .get(&key)
                    .and_then(|list| list.iter().rev().find(|e| e.id == entry_id))
                    .is_some_and(|e| e.status == "waiting");
                if still_waiting {
                    self.alloc_timer(
                        TimerTarget::CliReplyTimeout { key, entry_id },
                        CLI_REPLY_TIMEOUT_MS,
                        out,
                    );
                }
                (false, false)
            }
            PendingOp::RunOwnCli { key, entry_id, tag } => {
                let reply_text = frames.into_iter().find_map(|f| match f {
                    Frame::CliReply { text } => Some(text),
                    _ => None,
                });
                let prefix = format!("{tag}|");
                let clean = reply_text.map(|t| t.strip_prefix(&prefix).unwrap_or(&t).to_string());
                let mut updated = false;
                if let Some(entry) = self.own_console.iter_mut().rev().find(|e| e.id == entry_id) {
                    let masked = entry.command.contains("••");
                    let body = clean.clone().unwrap_or_else(|| "OK".into());
                    entry.reply = Some(if masked { mask_cli_reply(&body) } else { body });
                    entry.status = "done".into();
                    entry.error = None;
                    updated = true;
                }
                if let Some(ref self_key) = key {
                    if let Some(list) = self.consoles.get_mut(self_key) {
                        if let Some(entry) = list.iter_mut().rev().find(|e| e.id == entry_id) {
                            let masked = entry.command.contains("••");
                            let body = clean.unwrap_or_else(|| "OK".into());
                            entry.reply = Some(if masked { mask_cli_reply(&body) } else { body });
                            entry.status = "done".into();
                            entry.error = None;
                            updated = true;
                        }
                    }
                }
                (updated, updated)
            }
            PendingOp::SendTelemetryReq { target } => {
                out.push(SessionEffect::Log {
                    line: format!("telemetry requested: {}", &target[..target.len().min(8)]),
                });
                (false, false)
            }
            PendingOp::SendStatusReq { key } => {
                out.push(SessionEffect::Log {
                    line: format!("status requested: {}", &key[..key.len().min(8)]),
                });
                (false, false)
            }
            PendingOp::SendNeighboursReq {
                key,
                prefix_len,
                offset,
                order,
            } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary.insert(
                        ack_tag,
                        PendingBinaryOp::Neighbours {
                            key,
                            prefix_len,
                            offset,
                            order,
                        },
                    );
                }
                (false, false)
            }
            PendingOp::SendBinaryAccessList { key } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary
                        .insert(ack_tag, PendingBinaryOp::AccessList { key });
                }
                (false, false)
            }
            PendingOp::SendBinaryOwnerInfo { key } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary
                        .insert(ack_tag, PendingBinaryOp::OwnerInfo { key });
                }
                (false, false)
            }
            PendingOp::SendBinaryNodeMcrs { key } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary
                        .insert(ack_tag, PendingBinaryOp::NodeMcrs { key });
                }
                (false, false)
            }
            PendingOp::SendBinaryAvgMinMax { key, window_secs } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary.insert(
                        ack_tag,
                        PendingBinaryOp::AvgMinMax { key, window_secs },
                    );
                }
                (false, false)
            }
            PendingOp::SendBinarySubscribe { key, tag } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary
                        .insert(ack_tag, PendingBinaryOp::Subscribe { key, tag });
                }
                (false, false)
            }
            PendingOp::SendBinaryUnsubscribe { key } => {
                if let Some(Frame::Sent { ack_tag, .. }) = frames.into_iter().next() {
                    self.pending_binary
                        .insert(ack_tag, PendingBinaryOp::Unsubscribe { key });
                }
                (false, false)
            }
            PendingOp::SendTracePath { tag, path_hex } => {
                out.push(SessionEffect::Log {
                    line: format!("trace #{tag} sent ({path_hex})"),
                });
                (false, false)
            }
            PendingOp::SurveyCheck { tag, .. } => {
                if self
                    .active_survey_check
                    .as_ref()
                    .is_some_and(|c| c.tag == tag)
                {
                    let est = match frames.into_iter().next() {
                        Some(Frame::Sent { est_timeout_ms, .. }) if est_timeout_ms > 0 => {
                            est_timeout_ms as u64
                        }
                        _ => 8_000,
                    };
                    let wait_ms = est.clamp(1_500, 8_000);
                    let tid = self.alloc_timer(TimerTarget::SurveyCheck { tag }, wait_ms, out);
                    if let Some(check) = self.active_survey_check.as_mut() {
                        if check.tag == tag {
                            check.timer_id = Some(tid);
                        }
                    }
                }
                (false, false)
            }
            PendingOp::SignStart { request_id } => {
                let max_len = match frames.into_iter().next() {
                    Some(Frame::SignStart { max_length }) => max_length as usize,
                    _ => 0,
                };
                let data_len = self
                    .active_sign
                    .as_ref()
                    .filter(|s| s.request_id == request_id)
                    .map(|s| s.data.len());
                let Some(total) = data_len else {
                    return (false, false);
                };
                if total > max_len {
                    self.active_sign = None;
                    out.push(SessionEffect::SignResult {
                        request_id,
                        signature: None,
                        error: Some(format!(
                            "data ({total} bytes) exceeds radio sign limit ({max_len} bytes)"
                        )),
                    });
                    return (false, false);
                }
                let end = total.min(commands::SIGN_CHUNK);
                let chunk = self
                    .active_sign
                    .as_mut()
                    .map(|s| {
                        s.offset = end;
                        s.data[..end].to_vec()
                    })
                    .unwrap_or_default();
                match commands::sign_data(&chunk) {
                    Ok(cmd) => {
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue(RequestSpec::ok("signData", cmd));
                            self.pending.insert(id, PendingOp::SignData { request_id });
                            self.translate_client_effects(effs, now_ms, out);
                        }
                    }
                    Err(err) => {
                        self.active_sign = None;
                        out.push(SessionEffect::SignResult {
                            request_id,
                            signature: None,
                            error: Some(err.to_string()),
                        });
                    }
                }
                (false, false)
            }
            PendingOp::SignData { request_id } => {
                let next_chunk = self
                    .active_sign
                    .as_mut()
                    .filter(|s| s.request_id == request_id)
                    .map(|s| {
                        if s.offset < s.data.len() {
                            let start = s.offset;
                            let end = (start + commands::SIGN_CHUNK).min(s.data.len());
                            s.offset = end;
                            Some(s.data[start..end].to_vec())
                        } else {
                            None
                        }
                    });
                let Some(chunk_opt) = next_chunk else {
                    return (false, false);
                };
                if let Some(chunk) = chunk_opt {
                    match commands::sign_data(&chunk) {
                        Ok(cmd) => {
                            if let Some(client) = self.client.as_mut() {
                                let (id, effs) = client.enqueue(RequestSpec::ok("signData", cmd));
                                self.pending.insert(id, PendingOp::SignData { request_id });
                                self.translate_client_effects(effs, now_ms, out);
                            }
                        }
                        Err(err) => {
                            self.active_sign = None;
                            out.push(SessionEffect::SignResult {
                                request_id,
                                signature: None,
                                error: Some(err.to_string()),
                            });
                        }
                    }
                } else if let Some(client) = self.client.as_mut() {
                    let (id, effs) = client.enqueue(RequestSpec::one(
                        "signFinish",
                        commands::sign_finish(),
                        FrameKind::Signature,
                    ));
                    self.pending
                        .insert(id, PendingOp::SignFinish { request_id });
                    self.translate_client_effects(effs, now_ms, out);
                }
                (false, false)
            }
            PendingOp::SignFinish { request_id } => {
                if self
                    .active_sign
                    .as_ref()
                    .is_some_and(|s| s.request_id == request_id)
                {
                    self.active_sign = None;
                    match frames.into_iter().next() {
                        Some(Frame::Signature { signature }) => {
                            out.push(SessionEffect::SignResult {
                                request_id,
                                signature: Some(signature),
                                error: None,
                            });
                        }
                        _ => {
                            out.push(SessionEffect::SignResult {
                                request_id,
                                signature: None,
                                error: Some("radio returned no signature".into()),
                            });
                        }
                    }
                }
                (false, false)
            }
            PendingOp::SendPathDiscovery { key } => {
                out.push(SessionEffect::Log {
                    line: format!("path discovery sent to {}", &key[..key.len().min(8)]),
                });
                (false, false)
            }
            PendingOp::GetAdvertPath { key } => {
                if let Some(Frame::AdvertPath {
                    received_at,
                    path_len,
                    path,
                }) = frames.into_iter().next()
                {
                    let rec = AdvertPathRecord {
                        key: key.clone(),
                        received_at,
                        path_len,
                        path: to_hex(&path),
                        at_ms: now_ms,
                    };
                    self.advert_paths.insert(key, rec.clone());
                    let cmds = self.with_routing_engine(|eng, ctx, cmds| {
                        eng.on_advert_path(ctx, &rec, now_ms, cmds);
                    });
                    self.apply_routing_cmds(cmds, now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::SendNodeDiscover { tag } => {
                out.push(SessionEffect::Log {
                    line: format!("who-hears discover #{tag} sent"),
                });
                if self.active_discover_tag == Some(tag) {
                    if let Some(prev) = self.active_discover_timer_id.take() {
                        self.cancel_timer_id(prev, out);
                    }
                    let tid = self.alloc_timer(
                        TimerTarget::NodeDiscover { tag },
                        WHO_HEARS_LISTEN_MS,
                        out,
                    );
                    self.active_discover_timer_id = Some(tid);
                    self.who_hears.started_at_ms = Some(now_ms);
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::GetStatsCore => {
                if let Some(Frame::StatsCore { uptime_secs, .. }) = frames.into_iter().next() {
                    self.own_stats.uptime_secs = Some(uptime_secs);
                    self.own_stats.at_ms = now_ms;
                    let cleared = self.check_wifi_reboot_confirmed(now_ms, uptime_secs, out);
                    return (true, cleared);
                }
                (false, false)
            }
            PendingOp::GetStatsRadio => {
                if let Some(Frame::StatsRadio {
                    noise_floor,
                    last_rssi,
                    last_snr,
                    tx_air_secs,
                    rx_air_secs,
                }) = frames.into_iter().next()
                {
                    self.own_stats.noise_floor = Some(noise_floor);
                    self.own_stats.last_rssi = Some(last_rssi);
                    self.own_stats.last_snr = Some(last_snr);
                    self.own_stats.tx_air_secs = Some(tx_air_secs);
                    self.own_stats.rx_air_secs = Some(rx_air_secs);
                    self.own_stats.at_ms = now_ms;
                    self.own_stats.radio_at_ms = now_ms;
                    self.own_stats.radio_failed_at_ms = 0;
                    return (true, false);
                }
                self.own_stats.radio_failed_at_ms = now_ms;
                (true, false)
            }
            PendingOp::GetStatsPackets => {
                if let Some(Frame::StatsPackets {
                    recv,
                    sent,
                    recv_errors,
                    ..
                }) = frames.into_iter().next()
                {
                    self.own_stats.packets_recv = Some(recv);
                    self.own_stats.packets_sent = Some(sent);
                    self.own_stats.recv_errors = Some(recv_errors);
                    self.own_stats.at_ms = now_ms;
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::GetMcrsInfo => {
                if let Some(Frame::Mcrs { payload, .. }) = frames.into_iter().next() {
                    if let Some(info) = read_mcrs_info(&payload) {
                        let supports_pd = has_mcrs_cap(Some(&info), CAP_PEER_DATA);
                        let supports_mcsp = meshcore_protocol::mcrs::has_feature(
                            Some(&info),
                            meshcore_protocol::mcrs::FEAT_SPOOLER_CLIENT,
                            2,
                        );
                        self.alerts_discovered(Some(&info));
                        self.mcrs = Some(info);
                        if supports_pd {
                            if self.draining_peer_data {
                                self.peer_data_check_pending = true;
                            } else {
                                self.enqueue_sync_peer_data(now_ms, out);
                            }
                        }
                        if supports_mcsp {
                            self.enqueue_mcsp_live_hashes(false, now_ms, out);
                        }
                        return (true, true);
                    }
                }
                self.alerts_discovery_failed();
                (true, false)
            }
            PendingOp::McspLiveHashes { for_sync } => {
                if let Some(Frame::Mcrs { payload, .. }) = frames.into_iter().next() {
                    return self.on_mcsp_live_hashes_reply(for_sync, &payload, now_ms, out);
                }
                self.on_mcsp_live_hashes_failed(for_sync, "Empty LIVE_HASHES reply", now_ms, out)
            }
            PendingOp::McspSendReq { seq_gen, is_ack } => {
                if let Some(Frame::Mcrs { payload, .. }) = frames.into_iter().next() {
                    return self.on_mcsp_send_req_reply(seq_gen, is_ack, &payload, now_ms, out);
                }
                self.on_mcsp_send_req_failed(seq_gen, is_ack, "Empty SEND_REQ reply", now_ms, out)
            }
            PendingOp::McspDecryptDm { seq_gen } => {
                if let Some(Frame::Mcrs { payload, .. }) = frames.into_iter().next() {
                    return self.on_mcsp_decrypt_dm_reply(seq_gen, &payload, now_ms, out);
                }
                self.on_mcsp_decrypt_dm_failed(seq_gen, now_ms, out)
            }
            PendingOp::SyncPeerData => {
                if let Some(Frame::Mcrs { payload, .. }) = frames.into_iter().next() {
                    if let Some(pdf) = read_peer_data_frame(&payload) {
                        let sender_prefix = to_hex(&pdf.sender_prefix);
                        let dedup_key = format!(
                            "{sender_prefix}:{}:{}:{}",
                            pdf.app_id,
                            pdf.timestamp,
                            to_hex(&pdf.payload)
                        );
                        if !self.seen_peer_data.iter().any(|k| k == &dedup_key) {
                            self.seen_peer_data.push_back(dedup_key);
                            while self.seen_peer_data.len() > MAX_SEEN_PEER_DATA {
                                self.seen_peer_data.pop_front();
                            }
                            let mirrored = self
                                .self_info
                                .as_ref()
                                .map(|s| s.public_key.starts_with(&sender_prefix))
                                .unwrap_or(false);
                            if !mirrored {
                                // Enforce RX→TX turnaround so synchronous mini-app auto-replies
                                // never collide on-air with the radio's own ACK / PATH+ACK.
                                self.peer_data_guard.record_peer_rx(&sender_prefix, now_ms);
                            }
                            out.push(SessionEffect::PeerDataReceived {
                                packet: PeerDataPacketRecord {
                                    sender_prefix,
                                    app_id: pdf.app_id,
                                    payload: pdf.payload,
                                    timestamp: pdf.timestamp,
                                    snr: pdf.snr,
                                    hops: pdf.hops,
                                },
                            });
                        }
                        self.enqueue_sync_peer_data(now_ms, out);
                        return (false, false);
                    }
                }
                self.finish_peer_data_drain(now_ms, out);
                (false, false)
            }
            PendingOp::SendPeerData {
                packet_id,
                app_id,
                peer_prefix,
                attempt,
            } => {
                if let Some(Frame::Mcrs { payload, .. }) = frames.into_iter().next() {
                    if let Some(sent) = read_peer_data_sent(&payload) {
                        self.on_peer_data_sent_reply(
                            &peer_prefix,
                            &packet_id,
                            app_id,
                            attempt,
                            sent.flood,
                            sent.ack_tag,
                            sent.est_timeout_ms,
                            now_ms,
                            out,
                        );
                        return (false, false);
                    }
                }
                self.on_peer_data_send_failed(
                    &peer_prefix,
                    &packet_id,
                    app_id,
                    attempt,
                    "malformed peerData reply".into(),
                    now_ms,
                    out,
                );
                (false, false)
            }
            PendingOp::ResyncDevice => {
                if let Some(Frame::DeviceInfo { info }) = frames.into_iter().next() {
                    let is_mcrs = should_probe_mcrs_info(&info.firmware_version);
                    if !is_mcrs { self.alerts_discovered(None); }
                    let has_repeat = info.repeat_enabled.is_some();
                    let fw = info.firmware_ver_code;
                    self.device_info = Some(info);
                    if is_mcrs {
                        if let Some(client) = self.client.as_mut() {
                            let (id, eff) = client.enqueue_mcrs(SUB_INFO, None);
                            self.pending.insert(id, PendingOp::GetMcrsInfo);
                            self.translate_client_effects(eff, now_ms, out);
                        }
                    }
                    if has_repeat {
                        out.extend(self.get_allowed_repeat_freq(now_ms));
                    }
                    if fw >= 11 {
                        self.cleared_temp_flood_scope = false;
                        if let Some(client) = self.client.as_mut() {
                            let (fs_id, effs) = client.enqueue(RequestSpec::one(
                                "getDefaultFloodScope",
                                commands::get_default_flood_scope(),
                                FrameKind::DefaultFloodScope,
                            ));
                            self.pending.insert(fs_id, PendingOp::GetDefaultFloodScope);
                            self.translate_client_effects(effs, now_ms, out);
                        }
                    }
                }
                self.advance_resync(ResyncStage::SelfInfo, now_ms, out);
                (true, true)
            }
            PendingOp::ResyncSelf => {
                if let Some(Frame::SelfInfo { info }) = frames.into_iter().next() {
                    self.self_info = Some(SelfInfoRecord::from(&info));
                }
                self.advance_resync(ResyncStage::Clock, now_ms, out);
                (true, true)
            }
            PendingOp::ResyncClock => {
                let needs_set = match frames.into_iter().next() {
                    Some(Frame::CurrTime { time: radio_secs }) => {
                        let ours = (now_ms / 1000).max(0) as u32;
                        if radio_secs < ours.saturating_sub(30) {
                            Some(ours)
                        } else {
                            None
                        }
                    }
                    _ => None,
                };
                if let Some(ours) = needs_set {
                    if let Some(client) = self.client.as_mut() {
                        let (id, effs) = client.enqueue(RequestSpec::ok(
                            "setDeviceTime",
                            commands::set_device_time(ours),
                        ));
                        self.pending.insert(id, PendingOp::ResyncClockSet);
                        self.translate_client_effects(effs, now_ms, out);
                    }
                } else {
                    self.advance_resync(ResyncStage::Contacts, now_ms, out);
                }
                (true, false)
            }
            PendingOp::ResyncClockSet => {
                self.advance_resync(ResyncStage::Contacts, now_ms, out);
                (true, false)
            }
            PendingOp::ResyncContacts => {
                let changed = self.ingest_contacts_batch(frames, true, now_ms, out);
                self.advance_resync(ResyncStage::Channels, now_ms, out);
                (true, changed)
            }
            PendingOp::ResyncChannel(idx) => {
                let mut changed = false;
                if let Some(Frame::ChannelInfo { index, name, secret }) = frames.into_iter().next() {
                    if is_empty_channel(&name, &secret) {
                        if self.channels.remove(&index).is_some() {
                            changed = true;
                        }
                    } else {
                        self.channels.insert(
                            index,
                            ChannelRecord {
                                index,
                                name,
                                secret: to_hex(&secret),
                            },
                        );
                        changed = true;
                    }
                    self.channel_confirmed(index, now_ms, out);
                } else if self.channels.remove(&idx).is_some() {
                    changed = true;
                }
                let done_channels = if let Some(active) = self.active_resync.as_mut() {
                    active.channels_remaining = active.channels_remaining.saturating_sub(1);
                    active.channels_remaining == 0
                } else {
                    false
                };
                if done_channels {
                    self.advance_resync(ResyncStage::AutoAdd, now_ms, out);
                }
                (true, changed)
            }
            PendingOp::ResyncAutoAdd => {
                if let Some(Frame::AutoAddConfig { config, max_hops }) = frames.into_iter().next() {
                    self.auto_add_config = Some(AutoAddConfigRecord { config, max_hops });
                }
                self.advance_resync(ResyncStage::Messages, now_ms, out);
                (true, true)
            }
            PendingOp::ResyncMessage => {
                let Some(frame) = frames.into_iter().next() else {
                    self.advance_resync(ResyncStage::Battery, now_ms, out);
                    return (true, false);
                };
                match frame {
                    Frame::NoMoreMessages => {
                        self.advance_resync(ResyncStage::Battery, now_ms, out);
                        (true, false)
                    }
                    Frame::ContactMessage {
                        txt_type,
                        snr,
                        signer_prefix,
                        sender_prefix,
                        path_len,
                        timestamp,
                        text,
                        ..
                    } => {
                        self.note_peer_taken();
                        if txt_type == TXT_TYPE_CLI_DATA {
                            self.ingest_contact_cli_data(sender_prefix, text, timestamp, now_ms, out);
                        } else if txt_type == TXT_TYPE_CLI_COMMAND {
                            self.ingest_refused_cli_command(sender_prefix, text, timestamp, now_ms, out);
                        } else {
                            self.ingest_contact_message(
                                sender_prefix,
                                signer_prefix,
                                text,
                                timestamp,
                                snr,
                                path_len,
                                now_ms,
                                out,
                            );
                        }
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue_sync_next_message();
                            self.pending.insert(id, PendingOp::ResyncMessage);
                            self.translate_client_effects(effs, now_ms, out);
                        }
                        (true, true)
                    }
                    Frame::ChannelMessage {
                        snr,
                        channel_index,
                        path_len,
                        timestamp,
                        text,
                        ..
                    } => {
                        self.note_peer_taken();
                        self.ingest_channel_message(
                            channel_index,
                            text,
                            timestamp,
                            snr,
                            path_len,
                            now_ms,
                            out,
                        );
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue_sync_next_message();
                            self.pending.insert(id, PendingOp::ResyncMessage);
                            self.translate_client_effects(effs, now_ms, out);
                        }
                        (true, true)
                    }
                    Frame::ChannelData {
                        channel_index,
                        data_type,
                        data,
                        ..
                    } => {
                        self.note_peer_taken();
                        self.ensure_channel_fetched(channel_index, now_ms, out);
                        if data_type == REACTION_DATA_TYPE {
                            if let Some(r) = decode_reaction(&data) {
                                let conv = channel_conversation(channel_index);
                                self.apply_reaction(
                                    &conv,
                                    &r.target,
                                    &r.emoji,
                                    &r.by,
                                    None,
                                    r.stamp,
                                    true,
                                    now_ms,
                                    out,
                                );
                            }
                        }
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue_sync_next_message();
                            self.pending.insert(id, PendingOp::ResyncMessage);
                            self.translate_client_effects(effs, now_ms, out);
                        }
                        (true, true)
                    }
                    _ => {
                        if let Some(client) = self.client.as_mut() {
                            let (id, effs) = client.enqueue_sync_next_message();
                            self.pending.insert(id, PendingOp::ResyncMessage);
                            self.translate_client_effects(effs, now_ms, out);
                        }
                        (false, false)
                    }
                }
            }
            PendingOp::ResyncBattery => {
                if let Some(Frame::BattAndStorage {
                    battery_mv,
                    storage_used_kb,
                    storage_total_kb,
                }) = frames.into_iter().next()
                {
                    self.battery = Some(BatteryInfo {
                        battery_mv,
                        storage_used_kb,
                        storage_total_kb,
                    });
                    if battery_mv > 0 {
                        self.record_battery_sample("self", battery_mv, now_ms);
                    }
                }
                self.finish_resync(out);
                (true, true)
            }
        }
    }

    fn handle_failed(
        &mut self,
        op: PendingOp,
        error: ClientError,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        let is_timeout = matches!(error, ClientError::Timeout { .. });
        let msg = if matches!(op, PendingOp::SendChannel { .. })
            && matches!(error, ClientError::TransportClosed { .. } | ClientError::Timeout { .. })
        {
            format!("{error} (delivery unknown, retrying may send a duplicate)")
        } else {
            error.to_string()
        };
        match op {
            PendingOp::RadioQueueStatus { message_id, token } => {
                if self.radio_queued_text.get(&message_id).is_some_and(|w| w.token == token) {
                    self.alloc_timer(TimerTarget::RadioQueuePoll { message_id, token }, 1_000, out);
                }
                (false, false)
            }
            PendingOp::AppStart => {
                self.status = SessionStatus::Disconnected;
                self.app_start_error_code = match error {
                    ClientError::MeshCore { code, .. } => Some(code),
                    _ => None,
                };
                self.error = Some(msg);
                (true, false)
            }
            PendingOp::DeviceQuery => {
                self.alerts_discovery_failed();
                // Older firmware may not answer deviceQuery; continue syncing with default channels.
                self.enqueue_channels_and_sync(DEFAULT_MAX_CHANNELS, now_ms, out);
                if self.status == SessionStatus::Syncing
                    && !self.pending.values().any(|p| matches!(p, PendingOp::SetTime))
                {
                    self.status = SessionStatus::Ready;
                    self.on_became_ready(now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::SetTime => {
                if self.status == SessionStatus::Syncing {
                    self.status = SessionStatus::Ready;
                    self.on_became_ready(now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::GetChannel(_) => {
                if self.sync_channels_remaining > 0 {
                    self.sync_channels_remaining -= 1;
                    if self.sync_channels_remaining == 0 && self.status == SessionStatus::Syncing {
                        self.status = SessionStatus::Ready;
                        self.on_became_ready(now_ms, out);
                        return (true, false);
                    }
                }
                (false, false)
            }
            PendingOp::FetchChannel(idx) => {
                out.push(SessionEffect::Log {
                    line: format!("cannot read channel slot {idx}: {msg}"),
                });
                (false, false)
            }
            PendingOp::SyncNextMessage => {
                self.finish_message_drain(now_ms, out);
                (false, false)
            }
            PendingOp::SendDirect {
                message_id,
                conversation,
                ..
            }
            | PendingOp::SendChannel {
                message_id,
                conversation,
            } => {
                let msg = if self.radio_queued_text.remove(&message_id).is_some() && crate::client::no_room(&error) {
                    "Очередь радио заполнена".into()
                } else { msg };
                if let Some(updated) = self.mark_message_failed(&conversation, &message_id, msg) {
                    out.push(SessionEffect::MessageUpdated { message: updated });
                    out.push(SessionEffect::StateChanged);
                    let mut rcmds = Vec::new();
                    self.routing_engine.on_message_status(
                        &conversation,
                        &message_id,
                        MessageStatus::Failed,
                        false,
                        now_ms,
                        &mut rcmds,
                    );
                    self.apply_routing_cmds(rcmds, now_ms, out);
                }
                (false, false)
            }
            PendingOp::SendReaction {
                conversation,
                message_id,
                prev_own,
                sent_emoji,
                ..
            } => {
                let me = self
                    .self_info
                    .as_ref()
                    .map(|s| s.name.as_str())
                    .unwrap_or("");
                if let Some(list) = self.messages.get_mut(&conversation) {
                    if let Some(m) = list.iter_mut().rev().find(|m| m.id == message_id) {
                        let still_matches = match m
                            .reactions
                            .iter()
                            .find(|r| r.mine || (!me.is_empty() && r.by == me))
                        {
                            Some(cur) => !sent_emoji.is_empty() && cur.emoji == sent_emoji,
                            None => sent_emoji.is_empty(),
                        };
                        if still_matches {
                            m.reactions
                                .retain(|r| !(r.mine || (!me.is_empty() && r.by == me)));
                            if let Some(prev) = prev_own {
                                m.reactions.push(prev);
                            }
                            out.push(SessionEffect::MessageUpdated { message: m.clone() });
                            out.push(SessionEffect::StateChanged);
                        }
                    }
                }
                out.push(SessionEffect::Log {
                    line: format!("reaction failed: {msg}"),
                });
                (false, false)
            }
            PendingOp::SendBinarySubscribe { key, tag } => {
                self.clear_remote_activity_for(&key, out);
                if let Some(w) = self.sensor_watches.get_mut(&key) {
                    if w.tag == tag && w.state == "asking" {
                        w.state = "silent".to_string();
                        return (true, true);
                    }
                }
                (false, false)
            }
            PendingOp::QuietCli { kind, .. } => self.handle_quiet_cli(kind, None, now_ms, out),
            PendingOp::PowerOff => {
                let disc = self.disconnect(None, now_ms);
                out.extend(disc);
                (false, false)
            }
            PendingOp::ResyncDevice => {
                self.fail_resync("device", msg, out);
                (true, false)
            }
            PendingOp::ResyncSelf => {
                self.fail_resync("self", msg, out);
                (true, false)
            }
            PendingOp::ResyncClock | PendingOp::ResyncClockSet => {
                self.fail_resync("clock", msg, out);
                (true, false)
            }
            PendingOp::ResyncContacts => {
                self.fail_resync("contacts", msg, out);
                (true, false)
            }
            PendingOp::ResyncChannel(_) => {
                let done_channels = if let Some(active) = self.active_resync.as_mut() {
                    active.channels_remaining = active.channels_remaining.saturating_sub(1);
                    active.channels_remaining == 0
                } else {
                    false
                };
                if done_channels {
                    self.advance_resync(ResyncStage::AutoAdd, now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::ResyncAutoAdd => {
                // Older firmware may not support getAutoAddConfig; continue to messages.
                self.advance_resync(ResyncStage::Messages, now_ms, out);
                (true, false)
            }
            PendingOp::ResyncMessage => {
                self.fail_resync("messages", msg, out);
                (true, false)
            }
            PendingOp::ResyncBattery => {
                self.fail_resync("battery", msg, out);
                (true, false)
            }
            PendingOp::SendCli { key, entry_id } => {
                if let Some(list) = self.consoles.get_mut(&key) {
                    if let Some(entry) = list.iter_mut().rev().find(|e| e.id == entry_id) {
                        entry.status = if is_timeout { "timeout" } else { "failed" }.into();
                        entry.error = if is_timeout { None } else { Some(msg.clone()) };
                    }
                }
                self.clear_remote_activity_for(&key, out);
                out.push(SessionEffect::Log {
                    line: format!("CLI failed: {msg}"),
                });
                (true, true)
            }
            PendingOp::RunOwnCli { key, entry_id, .. } => {
                if let Some(entry) = self.own_console.iter_mut().rev().find(|e| e.id == entry_id) {
                    entry.status = if is_timeout { "timeout" } else { "failed" }.into();
                    entry.error = if is_timeout { None } else { Some(msg.clone()) };
                }
                if let Some(ref self_key) = key {
                    if let Some(list) = self.consoles.get_mut(self_key) {
                        if let Some(entry) = list.iter_mut().rev().find(|e| e.id == entry_id) {
                            entry.status = if is_timeout { "timeout" } else { "failed" }.into();
                            entry.error = if is_timeout { None } else { Some(msg.clone()) };
                        }
                    }
                }
                out.push(SessionEffect::Log {
                    line: format!("own CLI failed: {msg}"),
                });
                (true, true)
            }
            PendingOp::SyncPeerData => {
                self.finish_peer_data_drain(now_ms, out);
                (false, false)
            }
            PendingOp::SendPeerData {
                packet_id,
                app_id,
                peer_prefix,
                attempt,
            } => {
                self.on_peer_data_send_failed(
                    &peer_prefix,
                    &packet_id,
                    app_id,
                    attempt,
                    msg,
                    now_ms,
                    out,
                );
                (false, false)
            }
            PendingOp::GetMcrsInfo => { self.alerts_discovery_failed(); (true,false) },
            PendingOp::McspLiveHashes { for_sync } => {
                self.on_mcsp_live_hashes_failed(for_sync, &msg, now_ms, out)
            }
            PendingOp::McspSendReq { seq_gen, is_ack } => {
                self.on_mcsp_send_req_failed(seq_gen, is_ack, &msg, now_ms, out)
            }
            PendingOp::McspDecryptDm { seq_gen } => {
                self.on_mcsp_decrypt_dm_failed(seq_gen, now_ms, out)
            }
            PendingOp::GetDefaultFloodScope => {
                self.flood_region = None;
                self.flood_region_loaded = false;
                (true, false)
            }
            PendingOp::SetTempFloodScope => {
                out.push(SessionEffect::Log {
                    line: format!(
                        "the channel's region was not set, so it went under the radio's: {msg}"
                    ),
                });
                (false, false)
            }
            PendingOp::ClearTempFloodScope => {
                out.push(SessionEffect::Log {
                    line: format!("the channel's region was not taken off: {msg}"),
                });
                (false, false)
            }
            PendingOp::SendNodeDiscover { tag } => {
                if self.active_discover_tag == Some(tag) {
                    self.active_discover_tag = None;
                    if let Some(tid) = self.active_discover_timer_id.take() {
                        self.cancel_timer_id(tid, out);
                    }
                    self.who_hears.listening = false;
                    if std::mem::take(&mut self.active_discover_is_survey) {
                        out.push(SessionEffect::SurveyAskResult {
                            ok: false,
                            replies: Vec::new(),
                        });
                    } else {
                        self.who_hears.error = Some(msg);
                    }
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::SurveyCheck { tag, key } => {
                if self
                    .active_survey_check
                    .as_ref()
                    .is_some_and(|c| c.tag == tag)
                {
                    if let Some(check) = self.active_survey_check.take() {
                        if let Some(tid) = check.timer_id {
                            self.cancel_timer_id(tid, out);
                        }
                    }
                    out.push(SessionEffect::SurveyCheckResult {
                        key,
                        ok: false,
                        refused: true,
                        snrs: Vec::new(),
                    });
                }
                (false, false)
            }
            PendingOp::SignStart { request_id }
            | PendingOp::SignData { request_id }
            | PendingOp::SignFinish { request_id } => {
                if self
                    .active_sign
                    .as_ref()
                    .is_some_and(|s| s.request_id == request_id)
                {
                    self.active_sign = None;
                    out.push(SessionEffect::SignResult {
                        request_id,
                        signature: None,
                        error: Some(msg),
                    });
                }
                (false, false)
            }
            PendingOp::RegionSurveyTempRoute | PendingOp::RegionSurveyRestoreRoute => {
                out.push(SessionEffect::Log {
                    line: format!("region survey temporary route step failed: {msg}"),
                });
                (false, false)
            }
            PendingOp::RegionSurveyDiscover { tag, .. } => {
                let matches = self
                    .active_region_survey
                    .as_ref()
                    .is_some_and(|s| s.discover_tag == Some(tag));
                if matches {
                    if let Some(prev) = self.active_region_survey.take() {
                        if let Some(tid) = prev.timer_id {
                            self.cancel_timer_id(tid, out);
                        }
                    }
                    self.region_survey = Some(RegionSurveySnapshot {
                        phase: "error".into(),
                        done: 0,
                        total: 0,
                        asked: 0,
                        answered: 0,
                        regions: Vec::new(),
                        error: Some(msg),
                    });
                    return (true, false);
                }
                (false, false)
            }
            PendingOp::RegionSurveyAnonReq { key } => {
                self.restore_region_survey_temp_route(now_ms, out);
                let is_current = self
                    .active_region_survey
                    .as_ref()
                    .and_then(|s| s.queue.get(s.cursor))
                    .is_some_and(|cur| cur == &key);
                if !is_current {
                    return (false, false);
                }
                if self.status != SessionStatus::Ready {
                    let prev = self.active_region_survey.take();
                    if let Some(tid) = prev.as_ref().and_then(|s| s.timer_id) {
                        self.cancel_timer_id(tid, out);
                    }
                    self.region_survey = Some(RegionSurveySnapshot {
                        phase: "error".into(),
                        done: prev.as_ref().map(|s| s.cursor as u32).unwrap_or(0),
                        total: prev.as_ref().map(|s| s.queue.len() as u32).unwrap_or(0),
                        asked: prev.as_ref().map(|s| s.queue.len() as u32).unwrap_or(0),
                        answered: prev.as_ref().map(|s| s.answered).unwrap_or(0),
                        regions: Vec::new(),
                        error: Some(msg),
                    });
                    return (true, false);
                }
                let label = self
                    .contacts
                    .get(&key)
                    .map(|c| c.name.as_str())
                    .filter(|n| !n.is_empty())
                    .unwrap_or(&key[..key.len().min(12)]);
                out.push(SessionEffect::Log {
                    line: format!("region: {label}: {msg}"),
                });
                if let Some(s) = self.active_region_survey.as_mut() {
                    s.cursor += 1;
                }
                self.ask_next_region_repeater(now_ms, out);
                (false, false)
            }
            PendingOp::GetStatsRadio => {
                out.push(SessionEffect::Log {
                    line: format!("radio stats failed: {msg}"),
                });
                if !matches!(error, ClientError::TransportClosed { .. }) {
                    self.own_stats.radio_failed_at_ms = now_ms;
                    return (true, false);
                }
                (false, false)
            }
            _ => {
                out.push(SessionEffect::Log {
                    line: format!("command failed: {msg}"),
                });
                (false, false)
            }
        }
    }

    fn handle_push(
        &mut self,
        frame: Frame,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        match frame {
            Frame::MsgWaiting => {
                // A notification can race an empty reply already on its way from the radio.
                // Coalesce the burst; a normal continuation also satisfies this check.
                if self.draining_messages {
                    self.message_check_pending = true;
                } else {
                    self.enqueue_sync_next(now_ms, out);
                }
                (false, false)
            }
            Frame::PeerHello { version, side } => {
                self.peer_version = version;
                self.start_keeping(version, now_ms, out);
                let mut changed = false;
                if self.peer != Some(side) {
                    self.peer = Some(side);
                    let side_name = match side {
                        PeerSide::Phone => "phone",
                        PeerSide::Computer => "computer",
                    };
                    out.push(SessionEffect::Log {
                        line: format!(
                            "the radio is shared through the phone, with this app as the {side_name}"
                        ),
                    });
                    changed = true;
                }
                if self.status == SessionStatus::Ready && !self.draining_messages {
                    self.maybe_emit_peer_ready(now_ms, out);
                }
                (changed, false)
            }
            Frame::PeerEntry { key, value } => {
                if self.status == SessionStatus::Ready {
                    self.take_peer_entry(&key, &value, now_ms, out);
                } else {
                    self.peer_backlog.push((key, value));
                }
                (false, false)
            }
            Frame::Mirror { command, answer } => {
                let late = self.status != SessionStatus::Ready || self.draining_messages;
                let meta_changed = self.handle_mirror(&command, &answer, late, now_ms, out);
                self.note_peer_mirror();
                if meta_changed {
                    (true, true)
                } else {
                    out.push(SessionEffect::StateChanged);
                    (false, false)
                }
            }
            Frame::SendConfirmed {
                ack_tag,
                round_trip_ms,
            } => {
                let peer_matches = self.peer_data_in_flight.values()
                    .filter(|entry| entry.ack_tags.contains(&ack_tag)).take(2).count();
                let (conv, msg_id) = match claim_ack(&mut self.ack_owners, ack_tag, peer_matches) {
                    AckRecipient::Ignore => return (false, false),
                    AckRecipient::PeerData => {
                        self.confirm_peer_data_ack(ack_tag, round_trip_ms, now_ms, out);
                        return (false, false);
                    }
                    AckRecipient::Message(conv, id) => (conv, id),
                };
                // A matched confirmation can beat the next status poll. Commit
                // the send metadata now so a link loss cannot lose the ACK.
                if let Some(wait) = self.radio_queued_text.remove(&msg_id) {
                    if let Some((op, frames)) = wait.completion {
                        self.handle_completed(op, frames, now_ms, out);
                    }
                }
                let Some(msg) = self.messages.get_mut(&conv)
                    .and_then(|list| list.iter_mut().rev().find(|m| m.id == msg_id)) else {
                    return (false, false);
                };
                if msg.status == MessageStatus::Delivered { return (false, false); }
                msg.status = MessageStatus::Delivered;
                msg.round_trip_ms = Some(round_trip_ms);
                msg.next_retry_at = None;
                out.push(SessionEffect::MessageUpdated { message: msg.clone() });
                out.push(SessionEffect::StateChanged);
                let ack_heard = conv
                    .strip_prefix("c:")
                    .is_some_and(|key| self.note_heard_from(key, now_ms));
                if let Some(tid) = self.msg_ack_timers.remove(&msg_id) {
                    self.cancel_timer_id(tid, out);
                }
                if let Some(tid) = self.msg_retry_timers.remove(&msg_id) {
                    self.cancel_timer_id(tid, out);
                }
                let mut rcmds = Vec::new();
                self.routing_engine.on_message_status(
                    &conv,
                    &msg_id,
                    MessageStatus::Delivered,
                    false,
                    now_ms,
                    &mut rcmds,
                );
                self.apply_routing_cmds(rcmds, now_ms, out);
                self.tell_delivery(&conv, &msg_id, now_ms, out);
                (ack_heard, ack_heard)
            }
            Frame::NewAdvert { contact } => {
                let mut rec = ContactRecord::from(&contact);
                if now_ms > 0 {
                    rec.last_heard_at = Some(now_ms);
                }
                self.upsert_contact_at(rec, now_ms, out);
                (true, true)
            }
            Frame::Advert { public_key } | Frame::PathUpdated { public_key } => {
                let key = to_hex(&public_key);
                let mut heard_changed = false;
                if now_ms > 0 {
                    if self.note_heard_from(&key, now_ms) {
                        heard_changed = true;
                    } else {
                        let slot = self.pending_heard_at.entry(key).or_insert(0);
                        if now_ms > *slot {
                            *slot = now_ms;
                        }
                    }
                }
                if let Some(client) = self.client.as_mut() {
                    let (id, effs) = client.enqueue_get_contact_by_key(public_key);
                    self.pending.insert(id, PendingOp::GetContacts { full: false });
                    self.translate_client_effects(effs, now_ms, out);
                }
                (heard_changed, heard_changed)
            }
            Frame::LoginSuccess {
                admin_flag,
                prefix,
                server_time,
                permissions,
                firmware_level,
            } => {
                let p_hex = to_hex(&prefix);
                let target_key = self
                    .contacts
                    .keys()
                    .find(|k| k.starts_with(&p_hex))
                    .cloned()
                    .unwrap_or(p_hex);
                let role = permissions.or(Some(if admin_flag != 0 { 3 } else { 0 }));
                self.logins.insert(
                    target_key.clone(),
                    LoginRecord {
                        ok: true,
                        role,
                        firmware_level,
                        server_time,
                        clock: None,
                        at_ms: now_ms,
                    },
                );
                self.note_heard_from(&target_key, now_ms);
                self.clear_remote_activity_for(&target_key, out);
                (true, true)
            }
            Frame::LoginFail { prefix } => {
                let p_hex = to_hex(&prefix);
                let target_key = self
                    .contacts
                    .keys()
                    .find(|k| k.starts_with(&p_hex))
                    .cloned()
                    .unwrap_or(p_hex);
                self.logins.insert(
                    target_key.clone(),
                    LoginRecord {
                        ok: false,
                        role: None,
                        firmware_level: None,
                        server_time: None,
                        clock: None,
                        at_ms: now_ms,
                    },
                );
                self.note_heard_from(&target_key, now_ms);
                self.clear_remote_activity_for(&target_key, out);
                (true, true)
            }
            Frame::TelemetryResponse {
                prefix, readings, ..
            } => {
                let p_hex = to_hex(&prefix);
                let is_self = prefix.is_empty()
                    || prefix.iter().all(|&b| b == 0)
                    || self.self_info.as_ref().is_some_and(|si| {
                        !p_hex.is_empty()
                            && si
                                .public_key
                                .to_ascii_lowercase()
                                .starts_with(&p_hex)
                    });
                let target = if is_self {
                    "self".to_string()
                } else {
                    self.contacts
                        .keys()
                        .find(|k| k.starts_with(&p_hex))
                        .cloned()
                        .unwrap_or(p_hex)
                };
                if let Some(mv) = readings.iter().find_map(|r| match r {
                    LppReading::Voltage { channel, volts } if *channel == LPP_CHANNEL_SELF => {
                        let mv = (volts * 1000.0).round() as i64;
                        if mv > 0 && mv <= u16::MAX as i64 {
                            Some(mv as u16)
                        } else {
                            None
                        }
                    }
                    _ => None,
                }) {
                    self.record_battery_sample(&target, mv, now_ms);
                }
                self.record_reading_samples(&target, &readings, now_ms);
                self.telemetry.insert(
                    target.clone(),
                    TelemetryRecord {
                        readings,
                        at_ms: now_ms,
                    },
                );
                if target != "self" {
                    self.note_heard_from(&target, now_ms);
                    self.clear_remote_activity_for(&target, out);
                }
                (true, true)
            }
            Frame::StatusResponse { prefix, raw } => {
                let p_hex = to_hex(&prefix);
                let target_key = self
                    .contacts
                    .keys()
                    .find(|k| k.starts_with(&p_hex))
                    .cloned()
                    .unwrap_or(p_hex);
                let is_room = self
                    .contacts
                    .get(&target_key)
                    .is_some_and(|c| c.kind == 3);
                let heard_changed = self.note_heard_from(&target_key, now_ms);
                self.clear_remote_activity_for(&target_key, out);
                if let Some(stats) = read_node_stats(&raw, is_room) {
                    self.record_status_sample(
                        &target_key,
                        (stats.battery_mv > 0).then_some(stats.battery_mv),
                        Some(stats.noise_floor),
                        now_ms,
                    );
                    self.node_stats_raw.remove(&target_key);
                    self.node_stats.insert(
                        target_key,
                        NodeStatsRecord {
                            stats,
                            at_ms: now_ms,
                        },
                    );
                    return (true, true);
                }
                self.node_stats_raw.insert(
                    target_key,
                    NodeRawStatusRecord {
                        raw_len: raw.len(),
                        at_ms: now_ms,
                    },
                );
                (true, heard_changed)
            }
            Frame::BinaryResponse { tag, data } => {
                let survey_hit = self
                    .active_region_survey
                    .as_ref()
                    .is_some_and(|s| s.awaiting_tag == Some(tag));
                if survey_hit {
                    let cancel_tid = self
                        .active_region_survey
                        .as_mut()
                        .and_then(|s| s.timer_id.take());
                    if let Some(tid) = cancel_tid {
                        self.cancel_timer_id(tid, out);
                    }
                    let names = read_region_list(&data);
                    if let Some(s) = self.active_region_survey.as_mut() {
                        s.awaiting_tag = None;
                        for name in names {
                            *s.counts.entry(name).or_insert(0) += 1;
                        }
                        s.answered += 1;
                        s.cursor += 1;
                    }
                    self.ask_next_region_repeater(now_ms, out);
                    return (false, false);
                }
                if let Some(op) = self.pending_binary.remove(&tag) {
                    match op {
                        PendingBinaryOp::Neighbours {
                            key,
                            prefix_len,
                            offset,
                            order,
                        } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            if let Ok(page) = read_neighbours(&data, prefix_len) {
                                let rows: Vec<NeighbourRecord> = page
                                    .neighbours
                                    .into_iter()
                                    .map(|n| NeighbourRecord {
                                        prefix_hex: to_hex(&n.prefix),
                                        heard_secs_ago: n.heard_secs_ago,
                                        snr: n.snr,
                                    })
                                    .collect();
                                if offset == 0 {
                                    self.node_neighbours.insert(key.clone(), rows);
                                } else {
                                    let existing =
                                        self.node_neighbours.entry(key.clone()).or_default();
                                    for row in rows {
                                        if let Some(slot) = existing
                                            .iter_mut()
                                            .find(|e| e.prefix_hex == row.prefix_hex)
                                        {
                                            *slot = row;
                                        } else {
                                            existing.push(row);
                                        }
                                    }
                                }
                                let count_now = self
                                    .node_neighbours
                                    .get(&key)
                                    .map(|v| v.len())
                                    .unwrap_or(0);
                                self.node_neighbours_meta.insert(
                                    key.clone(),
                                    NodeNeighboursMeta {
                                        total: page.total,
                                        order,
                                        at_ms: now_ms,
                                    },
                                );
                                let mut rcmds = Vec::new();
                                self.routing_engine.on_neighbours_page(
                                    &key,
                                    count_now,
                                    page.total as usize,
                                    &mut rcmds,
                                );
                                self.apply_routing_cmds(rcmds, now_ms, out);
                                return (true, hc);
                            }
                            return (hc, hc);
                        }
                        PendingBinaryOp::AccessList { key } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            let entries = read_access_list(&data)
                                .into_iter()
                                .map(|e| AccessEntryRecord {
                                    prefix: to_hex(&e.prefix),
                                    permissions: e.permissions,
                                })
                                .collect();
                            self.access_lists.insert(
                                key,
                                AccessListRecord {
                                    entries,
                                    at_ms: now_ms,
                                },
                            );
                            return (true, hc);
                        }
                        PendingBinaryOp::OwnerInfo { key } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            let info = read_owner_info(&data);
                            self.owner_info.insert(
                                key,
                                OwnerInfoRecord {
                                    firmware: info.firmware,
                                    name: info.name,
                                    owner: info.owner,
                                    at_ms: now_ms,
                                },
                            );
                            return (true, hc);
                        }
                        PendingBinaryOp::NodeMcrs { key } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            if let Some(info) = read_mcrs_info(&data) {
                                self.node_mcrs.insert(
                                    key,
                                    NodeMcrsRecord {
                                        version: info.version,
                                        board: info.board,
                                        role: info.role,
                                        counter: info.counter,
                                        caps: info.caps,
                                        product_version: info.product_version,
                                        features: info.features,
                                        at_ms: now_ms,
                                    },
                                );
                                return (true, hc);
                            }
                            return (hc, hc);
                        }
                        PendingBinaryOp::AvgMinMax { key, window_secs } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            if let Ok(avg) = read_avg_min_max(&data) {
                                self.sensor_series.insert(
                                    key,
                                    SensorSeriesRecord {
                                        window_secs,
                                        time: avg.time,
                                        series: avg.series,
                                        at_ms: now_ms,
                                    },
                                );
                                return (true, true);
                            }
                            return (hc, hc);
                        }
                        PendingBinaryOp::Subscribe { key, tag: watch_tag } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            let ans = read_subscribe_answer(&data);
                            if let Some(w) = self.sensor_watches.get_mut(&key) {
                                if w.tag == watch_tag {
                                    if ans.secs == 0 {
                                        w.state = "refused".to_string();
                                        w.until_ms = None;
                                    } else {
                                        w.state = "on".to_string();
                                        w.until_ms =
                                            Some(now_ms + i64::from(ans.secs) * 1000);
                                        w.region = ans.region;
                                    }
                                    return (true, true);
                                }
                            }
                            return (hc, hc);
                        }
                        PendingBinaryOp::Unsubscribe { key } => {
                            let hc = self.note_heard_from(&key, now_ms);
                            self.clear_remote_activity_for(&key, out);
                            return (hc, hc);
                        }
                    }
                }
                // Unsolicited threshold-triggered sensor push (MeshCore 1.18), matched by tag.
                if self.handle_pushed_telemetry(tag, &data, now_ms, out) {
                    return (true, true);
                }
                (false, false)
            }
            Frame::TraceData {
                tag, hashes, snrs, ..
            } => {
                if self
                    .active_survey_check
                    .as_ref()
                    .is_some_and(|c| c.tag == tag)
                {
                    if let Some(check) = self.active_survey_check.take() {
                        if let Some(tid) = check.timer_id {
                            self.cancel_timer_id(tid, out);
                        }
                        let ok = snrs.len() >= 2;
                        if ok {
                            let us = snrs[0];
                            let them = *snrs.last().unwrap();
                            let mut rcmds = Vec::new();
                            self.routing_engine
                                .on_discover_hit(&check.key, us, them, now_ms, &mut rcmds);
                            self.apply_routing_cmds(rcmds, now_ms, out);
                        }
                        out.push(SessionEffect::SurveyCheckResult {
                            key: check.key,
                            ok,
                            refused: false,
                            snrs,
                        });
                    }
                    return (true, false);
                }
                let (path_hex, sent_at) = self
                    .pending_trace_path
                    .remove(&tag)
                    .unwrap_or_else(|| (String::new(), now_ms));
                let rtt_ms = Some(now_ms.saturating_sub(sent_at).max(0) as u32);
                let rec = TraceRecord {
                    tag,
                    path_hex,
                    hashes_hex: to_hex(&hashes),
                    snrs,
                    rtt_ms,
                    at_ms: now_ms,
                };
                self.last_trace = Some(rec.clone());
                let cmds = self.with_routing_engine(|eng, ctx, cmds| {
                    eng.on_trace(ctx, &rec, now_ms, cmds);
                });
                self.apply_routing_cmds(cmds, now_ms, out);
                (true, false)
            }
            Frame::PathDiscoveryResponse {
                prefix,
                out_path_len,
                out_path,
                in_path_len,
                in_path,
            } => {
                let p_hex = to_hex(&prefix);
                if let Some(key) = self
                    .contacts
                    .keys()
                    .find(|k| k.starts_with(&p_hex))
                    .cloned()
                {
                    let out_hex = to_hex(&out_path);
                    let in_hex = to_hex(&in_path);
                    let new_sig = route_signature(out_path_len, &out_hex);
                    let prev_sig = self
                        .contacts
                        .get(&key)
                        .map(|c| route_signature(c.out_path_len, &c.out_path))
                        .unwrap_or_else(|| "none".to_string());
                    let changed = new_sig != prev_sig;
                    let kept = !self.is_flood_pinned(&key) && self.manual_route(&key).is_none();
                    if kept {
                        if changed {
                            if let Some(mut updated) = self.contacts.get(&key).cloned() {
                                let mut padded = out_hex.clone();
                                if padded.len() < 128 {
                                    padded.extend(std::iter::repeat_n('0', 128 - padded.len()));
                                }
                                updated.out_path_len = out_path_len;
                                updated.out_path = padded;
                                updated.path_since = if out_path_len == 0xFF {
                                    None
                                } else {
                                    Some(now_ms)
                                };
                                updated.last_mod = (now_ms / 1000).max(0) as u32;
                                out.extend(self.push_contact_record(updated, now_ms));
                            }
                        } else if let Some(contact) = self.contacts.get_mut(&key) {
                            contact.path_since = if out_path_len == 0xFF {
                                None
                            } else {
                                Some(now_ms)
                            };
                        }
                    } else if self.is_flood_pinned(&key) {
                        out.extend(self.reset_contact_path(&key, now_ms));
                    }
                    let rec = PathDiscoveryRecord {
                        key,
                        out_path_len,
                        out_path: out_hex,
                        in_path_len,
                        in_path: in_hex,
                        changed,
                        kept,
                        at_ms: now_ms,
                    };
                    self.last_path_discovery = Some(rec.clone());
                    let mut rcmds = Vec::new();
                    self.routing_engine
                        .on_path_discovery(&rec, now_ms, &mut rcmds);
                    self.apply_routing_cmds(rcmds, now_ms, out);
                    return (true, kept);
                }
                (false, false)
            }
            Frame::ControlData {
                snr, rssi, payload, ..
            } => {
                // Node Discover Response: [sub_type (0x90 | node_type), heard_us_i8_q4, tag_u32_le, pubkey(8 or 32 bytes)]
                // `snr_in` = how well the repeater heard US (`heardUs` in web); `snr_out` = how well WE heard it (`heardThem`).
                if payload.len() >= 14 && (payload[0] & 0xF0) == CTL_NODE_DISCOVER_RESP {
                    let node_type = payload[0] & 0x0F;
                    let snr_in = (payload[1] as i8) as f64 / 4.0;
                    let tag = u32::from_le_bytes([payload[2], payload[3], payload[4], payload[5]]);
                    if self
                        .active_region_survey
                        .as_ref()
                        .is_some_and(|s| s.discover_tag == Some(tag))
                    {
                        let raw_hex = to_hex(&payload[6..]);
                        let matched = self
                            .contacts
                            .keys()
                            .find(|k| k.starts_with(&raw_hex))
                            .cloned();
                        let known = matched.is_some();
                        let key_hex = matched.unwrap_or(raw_hex);
                        if let Some(s) = self.active_region_survey.as_mut() {
                            s.heard.insert(key_hex, (node_type, known, snr));
                        }
                    }
                    if self.active_discover_tag == Some(tag) {
                        let raw_hex = to_hex(&payload[6..]);
                        let key_hex = self
                            .contacts
                            .keys()
                            .find(|k| k.starts_with(&raw_hex))
                            .cloned()
                            .unwrap_or(raw_hex);
                        if let Some(existing) = self
                            .discovered_nodes
                            .iter_mut()
                            .find(|h| h.key_hex == key_hex)
                        {
                            existing.snr_in = snr_in;
                            existing.snr_out = snr;
                            existing.rssi = rssi;
                            existing.at_ms = now_ms;
                        } else {
                            self.discovered_nodes.push(DiscoverHitRecord {
                                key_hex: key_hex.clone(),
                                node_type,
                                snr_in,
                                snr_out: snr,
                                rssi,
                                at_ms: now_ms,
                            });
                        }
                        let mut rcmds = Vec::new();
                        self.routing_engine
                            .on_discover_hit(&key_hex, snr_in, snr, now_ms, &mut rcmds);
                        self.apply_routing_cmds(rcmds, now_ms, out);
                        // Sort best-heard-us first, matching `WhoHears.tsx:38` (`b.heardUs - a.heardUs`).
                        self.discovered_nodes
                            .sort_by(|a, b| b.snr_in.total_cmp(&a.snr_in));
                        return (true, false);
                    }
                }
                (false, false)
            }
            Frame::LogRxData { snr, rssi, raw } => {
                let radio = self.peer_data_radio();
                self.peer_data_guard.record_channel_rx(raw.len(), now_ms, radio);
                let parsed = parse_raw_packet(&raw);
                let (route_type, payload_type, hops, flood, path_hashes, origin_key) =
                    match &parsed {
                        Some(pkt) => {
                            let origin = if pkt.payload_type == PAYLOAD_TYPE_ADVERT
                                && pkt.payload.len() >= 32
                            {
                                Some(to_hex(&pkt.payload[..32]))
                            } else {
                                None
                            };
                            (
                                pkt.route_type,
                                pkt.payload_type,
                                pkt.path.len(),
                                pkt.flood,
                                pkt.path.clone(),
                                origin,
                            )
                        }
                        None => (0, 0, 0, false, Vec::new(), None),
                    };
                if let Some(pkt) = parsed {
                    if pkt.flood && pkt.payload_type == PAYLOAD_TYPE_GROUP_DATA && !pkt.path.is_empty() {
                        let phex = to_hex(&pkt.payload);
                        self.on_reaction_heard(&phex, &pkt.path, out);
                    }
                    if pkt.flood
                        && (pkt.payload_type == PAYLOAD_TYPE_GROUP_TEXT
                            || pkt.payload_type == PAYLOAD_TYPE_TXT_MSG)
                    {
                        let phex = to_hex(&pkt.payload);
                        self.heard_packets
                            .retain(|h| now_ms - h.at_ms <= HEARD_WINDOW_MS);
                        while self.heard_packets.len() >= HEARD_LIMIT {
                            self.heard_packets.pop_front();
                        }
                        self.heard_packets.push_back(HeardPacket {
                            at_ms: now_ms,
                            snr,
                            payload_type: pkt.payload_type,
                            path: pkt.path.clone(),
                            payload: pkt.payload,
                            payload_hex: phex.clone(),
                        });
                        self.claimed_heard
                            .retain(|c| self.heard_packets.iter().any(|h| &h.payload_hex == c));
                        if let Some(watch) = self.echo_watch.get(&phex).cloned() {
                            if watch.incoming || !pkt.path.is_empty() {
                                self.add_message_echo(
                                    &watch.conversation,
                                    &watch.message_id,
                                    &pkt.path,
                                    snr,
                                    out,
                                );
                            }
                        }
                    }
                }
                if self.air_packets.len() >= MAX_AIR_PACKETS {
                    self.air_packets.remove(0);
                }
                let mut advert_heard = false;
                if let Some(ref origin) = origin_key {
                    // An advert names its sender by the full 32-byte key. The radio drops one
                    // stamped no later than the last it kept (e.g. a repeater restarted without
                    // its clock), yet the node was heard on the air by our clock (#101, #145).
                    if now_ms > 0 {
                        let prev = self
                            .contacts
                            .get(origin)
                            .and_then(|c| c.last_heard_at)
                            .unwrap_or(0);
                        if now_ms.saturating_sub(prev) >= 60_000
                            && self.note_heard_from(origin, now_ms)
                        {
                            advert_heard = true;
                        }
                    }
                }
                let pkt_rec = AirPacketRecord {
                    at_ms: now_ms,
                    snr,
                    rssi,
                    route_type,
                    payload_type,
                    hops,
                    size: raw.len(),
                    raw_hex: to_hex(&raw),
                    flood,
                    path_hashes,
                    origin_key,
                };
                let self_pk = self.self_info.as_ref().map(|s| s.public_key.as_str());
                let mut rcmds = Vec::new();
                self.routing_engine
                    .on_air_packet(&pkt_rec, self_pk, &mut rcmds);
                self.air_packets.push(pkt_rec);
                self.apply_routing_cmds(rcmds, now_ms, out);
                (true, advert_heard)
            }
            Frame::ContactDeleted { public_key } => {
                let key = to_hex(&public_key);
                if let Some(removed) = self.contacts.remove(&key) {
                    self.archive_removed_contact(removed, "radio", now_ms);
                    return (true, true);
                }
                (false, false)
            }
            Frame::McrsPush { sub, .. } if sub == SUB_PEER_DATA_WAITING => {
                // A waiting push can race an empty reply already on its way from the radio or mux.
                // Coalesce the burst so the drain always re-checks once the in-flight read ends.
                if matches!(self.status, SessionStatus::Syncing | SessionStatus::Ready) {
                    if self.draining_peer_data {
                        self.peer_data_check_pending = true;
                    } else {
                        self.enqueue_sync_peer_data(now_ms, out);
                    }
                }
                (false, false)
            }
            Frame::McrsPush { sub, payload }
                if sub == meshcore_protocol::mcrs::SUB_MCSP =>
            {
                self.on_mcsp_push(&payload, now_ms, out)
            }
            _ => (false, false),
        }
    }

    fn enqueue_after_app_start(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let mut all = Vec::new();
        let (q_id, eff) = client.enqueue_device_query();
        self.pending.insert(q_id, PendingOp::DeviceQuery);
        all.extend(eff);

        let unix_secs = (now_ms / 1000).max(0) as u32;
        if unix_secs > 1_700_000_000 {
            let (t_id, eff) = client.enqueue(RequestSpec::ok(
                "setDeviceTime",
                commands::set_device_time(unix_secs),
            ));
            self.pending.insert(t_id, PendingOp::SetTime);
            all.extend(eff);
        }

        let (c_id, eff) = client.enqueue_get_contacts(None);
        self.pending.insert(c_id, PendingOp::GetContacts { full: true });
        all.extend(eff);

        let (b_id, eff) = client.enqueue(RequestSpec::one(
            "getBattAndStorage",
            commands::get_batt_and_storage(),
            FrameKind::BattAndStorage,
        ));
        self.pending.insert(b_id, PendingOp::GetBattery);
        all.extend(eff);

        let (fs_id, eff) = client.enqueue(RequestSpec::one(
            "getDefaultFloodScope",
            commands::get_default_flood_scope(),
            FrameKind::DefaultFloodScope,
        ));
        self.pending.insert(fs_id, PendingOp::GetDefaultFloodScope);
        all.extend(eff);

        self.translate_client_effects(all, now_ms, out);
    }

    fn enqueue_channels_and_sync(
        &mut self,
        max_channels: u8,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let mut all = Vec::new();
        self.sync_channels_remaining = max_channels;
        for idx in 0..max_channels {
            let (id, eff) = client.enqueue_get_channel(idx);
            self.pending.insert(id, PendingOp::GetChannel(idx));
            all.extend(eff);
        }
        if !self.draining_messages {
            self.draining_messages = true;
            let (id, eff) = client.enqueue_sync_next_message();
            self.pending.insert(id, PendingOp::SyncNextMessage);
            all.extend(eff);
        }
        self.translate_client_effects(all, now_ms, out);
    }

    /// Reads a channel slot on demand when traffic arrives for a slot absent from `self.channels`
    /// (for instance, a channel added by another client sharing the radio).
    fn ensure_channel_fetched(
        &mut self,
        index: u8,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.channels.contains_key(&index) || self.probed_empty_channels.contains(&index) {
            return;
        }
        self.request_channel_read(index, now_ms, out);
    }

    fn request_channel_read(&mut self, index: u8, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let already_pending = self.pending.values().any(|op| {
            matches!(
                op,
                PendingOp::GetChannel(i)
                    | PendingOp::ResyncChannel(i)
                    | PendingOp::FetchChannel(i)
                    if *i == index
            )
        });
        if already_pending {
            return;
        }
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let (id, eff) = client.enqueue_get_channel(index);
        self.pending.insert(id, PendingOp::FetchChannel(index));
        self.translate_client_effects(eff, now_ms, out);
    }

    fn finish_message_drain(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        self.draining_messages = false;
        if std::mem::take(&mut self.message_check_pending) {
            self.enqueue_sync_next(now_ms, out);
        }
    }

    fn enqueue_sync_next(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        // The initial handshake schedules its own drain after the contact and channel reads.
        if !matches!(self.status, SessionStatus::Syncing | SessionStatus::Ready) {
            return;
        }
        let Some(client) = self.client.as_mut().filter(|c| !c.is_closed()) else {
            return;
        };
        self.draining_messages = true;
        self.message_check_pending = false;
        let (id, eff) = client.enqueue_sync_next_message();
        self.pending.insert(id, PendingOp::SyncNextMessage);
        self.translate_client_effects(eff, now_ms, out);
    }

    fn finish_peer_data_drain(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        self.draining_peer_data = false;
        if std::mem::take(&mut self.peer_data_check_pending) {
            self.enqueue_sync_peer_data(now_ms, out);
        }
    }

    fn enqueue_sync_peer_data(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if !matches!(self.status, SessionStatus::Syncing | SessionStatus::Ready) {
            return;
        }
        let Some(client) = self.client.as_mut().filter(|c| !c.is_closed()) else {
            return;
        };
        self.draining_peer_data = true;
        self.peer_data_check_pending = false;
        let (id, eff) = client.enqueue_mcrs(SUB_SYNC_PEER_DATA, None);
        self.pending.insert(id, PendingOp::SyncPeerData);
        self.translate_client_effects(eff, now_ms, out);
    }

    pub fn set_peer_data_policy(&mut self, policy: PeerDataPolicy) {
        self.peer_data_guard.set_policy(policy);
    }

    fn peer_data_radio(&self) -> AirtimeRadio {
        if let Some(self_info) = self.self_info.as_ref() {
            if self_info.bandwidth_hz > 0
                && self_info.spreading_factor > 0
                && self_info.coding_rate > 0
            {
                return AirtimeRadio {
                    bandwidth_hz: self_info.bandwidth_hz as f64,
                    spreading_factor: self_info.spreading_factor,
                    coding_rate: self_info.coding_rate,
                };
            }
        }
        FALLBACK_AIRTIME_RADIO
    }

    fn contact_by_prefix(&self, short_prefix: &str) -> Option<&ContactRecord> {
        self.contacts
            .values()
            .find(|c| c.public_key.starts_with(short_prefix))
    }

    fn peer_data_hash_size(contact: Option<&ContactRecord>) -> usize {
        match contact {
            Some(c) if c.out_path_len != 0xFF => ((c.out_path_len >> 6) as usize) + 1,
            _ => 2,
        }
    }

    fn peer_data_hops(contact: Option<&ContactRecord>) -> Option<u8> {
        match contact {
            Some(c) if c.out_path_len != 0xFF => Some(c.out_path_len & 0x3F),
            _ => None,
        }
    }

    fn estimate_peer_data_airtime(&self, contact: Option<&ContactRecord>, payload_len: usize) -> f64 {
        let hops = Self::peer_data_hops(contact).unwrap_or(0) as usize;
        peer_data_airtime_ms(
            payload_len,
            hops,
            Self::peer_data_hash_size(contact),
            self.peer_data_radio(),
        )
    }

    fn estimate_peer_data_timeout(&self, contact: Option<&ContactRecord>, payload_len: usize) -> u32 {
        let hops = Self::peer_data_hops(contact);
        let airtime = self.estimate_peer_data_airtime(contact, payload_len);
        let est = match hops {
            None => self
                .peer_data_guard
                .ack_timeout_ms((500.0 + 16.0 * airtime).round() as u64, true),
            Some(h) => self.peer_data_guard.ack_timeout_ms(
                (500.0 + ((h as f64) + 1.0) * 6.0 * airtime).round() as u64,
                false,
            ),
        };
        est.min(u32::MAX as u64) as u32
    }

    fn normalize_peer_prefix(peer_prefix_hex: &str) -> Result<([u8; PUB_KEY_PREFIX_SIZE], String), String> {
        let prefix_clean = peer_prefix_hex.trim().to_ascii_lowercase();
        let prefix_bytes = from_hex(&prefix_clean).map_err(|e| e.0)?;
        if prefix_bytes.len() < PUB_KEY_PREFIX_SIZE {
            return Err(format!(
                "peer prefix must be at least {} hex chars",
                PUB_KEY_PREFIX_SIZE * 2
            ));
        }
        let mut arr = [0u8; PUB_KEY_PREFIX_SIZE];
        arr.copy_from_slice(&prefix_bytes[..PUB_KEY_PREFIX_SIZE]);
        let short_prefix = to_hex(&arr);
        Ok((arr, short_prefix))
    }

    /// Returns the current route, queue, flood-cooldown and airtime status for a peer.
    pub fn peer_data_route_status(
        &self,
        peer_prefix_hex: &str,
        now_ms: i64,
    ) -> Option<PeerDataRouteStatus> {
        let (_, short_prefix) = Self::normalize_peer_prefix(peer_prefix_hex).ok()?;
        let contact = self.contact_by_prefix(&short_prefix)?;
        let hops = Self::peer_data_hops(Some(contact));
        let manual = self.is_route_manual(&contact.public_key);
        let is_flood = hops.is_none();
        let mode = if is_flood { "flood" } else { "direct" }.to_string();
        let healthy = !is_flood
            && (manual || hops.unwrap_or(0) <= self.peer_data_guard.policy().max_direct_hops);
        let queued_count = (if self.peer_data_in_flight.contains_key(&short_prefix) {
            1
        } else {
            0
        }) + self
            .peer_data_queues
            .get(&short_prefix)
            .map(|q| q.len())
            .unwrap_or(0);
        let sample_airtime = self.estimate_peer_data_airtime(Some(contact), 24);
        let channel_busy = self.peer_data_guard.is_channel_busy(now_ms);
        let airtime_wait_ms = self
            .peer_data_guard
            .airtime_wait_ms(sample_airtime, now_ms)
            .max(if channel_busy {
                self.peer_data_guard.policy().rx_busy_defer_ms
            } else {
                0
            });
        Some(PeerDataRouteStatus {
            contact_key: contact.public_key.clone(),
            peer_prefix: short_prefix.clone(),
            mode,
            hops,
            manual,
            healthy,
            flood_cooldown_remaining_ms: self
                .peer_data_guard
                .flood_cooldown_remaining_ms(&short_prefix, now_ms),
            queued_count: queued_count as u32,
            airtime_wait_ms,
            channel_busy,
        })
    }

    /// Cancels queued (not yet transmitted) peerData packets for `(peer_prefix, app_id)`,
    /// optionally filtered by `replace_key`.
    pub fn cancel_peer_data(
        &mut self,
        peer_prefix_hex: &str,
        app_id: u16,
        replace_key: Option<&str>,
    ) -> (u32, Vec<SessionEffect>) {
        let mut out = Vec::new();
        let Ok((_, short_prefix)) = Self::normalize_peer_prefix(peer_prefix_hex) else {
            return (0, out);
        };
        let Some(mut queue) = self.peer_data_queues.remove(&short_prefix) else {
            return (0, out);
        };
        let mut kept = VecDeque::with_capacity(queue.len());
        let mut removed = 0u32;
        while let Some(item) = queue.pop_front() {
            let key_matches = match replace_key {
                Some(rk) => item.replace_key.as_deref() == Some(rk),
                None => true,
            };
            if item.app_id == app_id && key_matches {
                removed += 1;
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id: item.packet_id,
                        app_id: item.app_id,
                        peer_prefix: item.peer_prefix,
                        status: "replaced".into(),
                        attempt: item.attempt,
                        flood: None,
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: None,
                        reason: None,
                        error: None,
                    },
                });
            } else {
                kept.push_back(item);
            }
        }
        if kept.is_empty() {
            self.clear_peer_data_pump_timer(&short_prefix, &mut out);
        } else {
            self.peer_data_queues.insert(short_prefix, kept);
        }
        (removed, out)
    }

    /// Sends an MCRS v2 binary P2P datagram (`CMD_MCRS` / `MCRS_SUB_SEND_PEER_DATA`)
    /// with default safe options (`retry = true`, guarded queue, turnaround, cooldown, airtime budget).
    pub fn send_peer_data(
        &mut self,
        peer_prefix_hex: &str,
        app_id: u16,
        payload: &[u8],
        _attempt: u8,
        now_ms: i64,
    ) -> Result<(String, Vec<SessionEffect>), String> {
        let (res, effects) = self.send_peer_data_with_options(
            peer_prefix_hex,
            app_id,
            payload,
            PeerDataSendOptions::default(),
            now_ms,
        )?;
        Ok((res.packet_id, effects))
    }

    /// Sends an encrypted, ACK-confirmed binary P2P datagram to a peer over MCRS v2,
    /// enforcing per-peer FIFO serialization (`in-flight = 1`), RX→TX turnaround pauses,
    /// global airtime/rate budgeting, channel-busy deferral, flood payload limits,
    /// manual-route preservation, and per-peer flood cooldowns.
    pub fn send_peer_data_with_options(
        &mut self,
        peer_prefix_hex: &str,
        app_id: u16,
        payload: &[u8],
        options: PeerDataSendOptions,
        now_ms: i64,
    ) -> Result<(PeerDataSendResult, Vec<SessionEffect>), String> {
        if self.client.is_none() {
            return Err("not connected".into());
        }
        if !has_mcrs_cap(self.mcrs.as_ref(), CAP_PEER_DATA) {
            return Err("connected radio does not support MCRS v2 peer data".into());
        }
        let (prefix_bytes, short_prefix) = Self::normalize_peer_prefix(peer_prefix_hex)?;
        // Validate payload length early using the protocol encoder.
        let unix_secs = (now_ms / 1000).max(0) as u32;
        encode_send_peer_data_body(&prefix_bytes, app_id, payload, 0, unix_secs)
            .map_err(|e| e.0)?;

        let contact = self.contact_by_prefix(&short_prefix).cloned();
        let is_flood_route = contact
            .as_ref()
            .map(|c| c.out_path_len == 0xFF)
            .unwrap_or(true);
        let policy = self.peer_data_guard.policy().clone();

        if is_flood_route && options.direct_only {
            return Err("direct route required; no path to peer".into());
        }
        if is_flood_route && payload.len() > policy.max_flood_payload_bytes {
            return Err(format!(
                "payload too large for flood ({} B > {} B); direct route required",
                payload.len(),
                policy.max_flood_payload_bytes
            ));
        }

        let payload_hex = to_hex(payload);

        // Coalesce identical payload already in-flight for this peer.
        if let Some(in_flight) = self.peer_data_in_flight.get(&short_prefix) {
            if in_flight.app_id == app_id && in_flight.payload_hex == payload_hex {
                return Ok((
                    PeerDataSendResult {
                        packet_id: in_flight.packet_id.clone(),
                        flood: in_flight.last_flood,
                        ack_tag: in_flight.last_ack_tag,
                        est_timeout_ms: in_flight.last_est_timeout_ms,
                        queued: false,
                        coalesced: true,
                    },
                    Vec::new(),
                ));
            }
        }

        // Coalesce identical payload already queued for this peer.
        if let Some(queue) = self.peer_data_queues.get(&short_prefix) {
            if let Some(dup) = queue
                .iter()
                .find(|item| item.app_id == app_id && item.payload_hex == payload_hex)
            {
                let est = self.estimate_peer_data_timeout(contact.as_ref(), payload.len());
                return Ok((
                    PeerDataSendResult {
                        packet_id: dup.packet_id.clone(),
                        flood: is_flood_route,
                        ack_tag: 0,
                        est_timeout_ms: est,
                        queued: true,
                        coalesced: true,
                    },
                    Vec::new(),
                ));
            }
        }

        let mut out = Vec::new();
        let packet_id = format!("pd-{}", self.next_msg_seq);
        self.next_msg_seq += 1;
        let max_attempts = if !options.retry {
            1
        } else {
            options
                .max_attempts
                .unwrap_or(policy.max_attempts)
                .clamp(1, policy.max_attempts)
        };
        let est_timeout_ms = self.estimate_peer_data_timeout(contact.as_ref(), payload.len());

        let new_entry = OutboundPeerData {
            packet_id: packet_id.clone(),
            app_id,
            peer_prefix: short_prefix.clone(),
            prefix_bytes,
            payload: payload.to_vec(),
            payload_hex,
            replace_key: options.replace_key.clone(),
            direct_only: options.direct_only,
            timestamp: unix_secs,
            attempt: 0,
            max_attempts,
            ack_tags: HashSet::new(),
            last_flood: is_flood_route,
            last_ack_tag: 0,
            last_est_timeout_ms: est_timeout_ms,
            last_defer_reason: None,
            defer_count: 0,
            retry_timer_id: None,
            awaiting_send_reply: false,
        };

        // Replace queued packet sharing the same replace_key (e.g. repeated sync requests).
        if let Some(ref rk) = options.replace_key {
            if let Some(queue) = self.peer_data_queues.get_mut(&short_prefix) {
                if let Some(idx) = queue
                    .iter()
                    .position(|item| item.app_id == app_id && item.replace_key.as_deref() == Some(rk.as_str()))
                {
                    let prev = std::mem::replace(&mut queue[idx], new_entry);
                    out.push(SessionEffect::PeerDataDelivery {
                        update: PeerDataDeliveryRecord {
                            packet_id: prev.packet_id,
                            app_id: prev.app_id,
                            peer_prefix: prev.peer_prefix,
                            status: "replaced".into(),
                            attempt: prev.attempt,
                            flood: None,
                            est_timeout_ms: None,
                            rtt_ms: None,
                            retry_after_ms: None,
                            reason: None,
                            error: None,
                        },
                    });
                    out.push(SessionEffect::PeerDataDelivery {
                        update: PeerDataDeliveryRecord {
                            packet_id: packet_id.clone(),
                            app_id,
                            peer_prefix: short_prefix.clone(),
                            status: "queued".into(),
                            attempt: 0,
                            flood: Some(is_flood_route),
                            est_timeout_ms: Some(est_timeout_ms),
                            rtt_ms: None,
                            retry_after_ms: None,
                            reason: None,
                            error: None,
                        },
                    });
                    if !self.peer_data_in_flight.contains_key(&short_prefix)
                        && !self.peer_data_pump_timers.contains_key(&short_prefix)
                    {
                        self.pump_peer_data_queue(&short_prefix, now_ms, &mut out);
                    }
                    return Ok((
                        PeerDataSendResult {
                            packet_id,
                            flood: is_flood_route,
                            ack_tag: 0,
                            est_timeout_ms,
                            queued: true,
                            coalesced: false,
                        },
                        out,
                    ));
                }
            }
        }

        let current_q_len = self
            .peer_data_queues
            .get(&short_prefix)
            .map(|q| q.len())
            .unwrap_or(0);
        if current_q_len >= policy.max_queue_per_peer {
            return Err(format!(
                "peerData queue full for peer ({} pending)",
                policy.max_queue_per_peer
            ));
        }

        let airtime_ms = self.estimate_peer_data_airtime(contact.as_ref(), payload.len());
        let delay = self.peer_data_guard.check_initial_delay(
            &short_prefix,
            airtime_ms,
            is_flood_route,
            now_ms,
            options.replace_key.is_none().then_some(app_id),
        );

        // Fast path: nothing in flight, nothing queued, and guard permits immediate TX.
        if !self.peer_data_in_flight.contains_key(&short_prefix)
            && current_q_len == 0
            && delay.delay_ms == 0
            && !self.peer_data_send_pending()
        {
            self.start_peer_data_in_flight(new_entry, now_ms, &mut out);
            return Ok((
                PeerDataSendResult {
                    packet_id,
                    flood: is_flood_route,
                    ack_tag: 0,
                    est_timeout_ms,
                    queued: false,
                    coalesced: false,
                },
                out,
            ));
        }

        // Serialized or deferred path: enqueue FIFO and wake when ready.
        let mut entry = new_entry;
        let is_deferred_head = !self.peer_data_in_flight.contains_key(&short_prefix)
            && current_q_len == 0
            && delay.delay_ms > 0;
        if is_deferred_head {
            entry.last_defer_reason = delay.reason;
        }
        self.peer_data_queues
            .entry(short_prefix.clone())
            .or_default()
            .push_back(entry);

        if is_deferred_head {
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: packet_id.clone(),
                    app_id,
                    peer_prefix: short_prefix.clone(),
                    status: "deferred".into(),
                    attempt: 0,
                    flood: Some(is_flood_route),
                    est_timeout_ms: Some(est_timeout_ms),
                    rtt_ms: None,
                    retry_after_ms: Some(delay.delay_ms.min(u32::MAX as u64) as u32),
                    reason: delay.reason.map(|r| r.as_str().to_string()),
                    error: None,
                },
            });
            self.schedule_peer_data_pump(&short_prefix, delay.delay_ms, &mut out);
        } else {
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: packet_id.clone(),
                    app_id,
                    peer_prefix: short_prefix.clone(),
                    status: "queued".into(),
                    attempt: 0,
                    flood: Some(is_flood_route),
                    est_timeout_ms: Some(est_timeout_ms),
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: None,
                },
            });
            if !self.peer_data_in_flight.contains_key(&short_prefix)
                && !self.peer_data_pump_timers.contains_key(&short_prefix)
            {
                self.schedule_peer_data_pump(&short_prefix, PEER_DATA_REPLY_RECHECK_MS, &mut out);
            }
        }

        Ok((
            PeerDataSendResult {
                packet_id,
                flood: is_flood_route,
                ack_tag: 0,
                est_timeout_ms,
                queued: true,
                coalesced: false,
            },
            out,
        ))
    }

    // Airtime is charged on the companion's local reply. Don't let another
    // contact spend the same remaining slot while that reply is outstanding.
    fn peer_data_send_pending(&self) -> bool {
        self.pending.values().any(|op| matches!(op, PendingOp::SendPeerData { .. }))
    }

    fn start_peer_data_in_flight(
        &mut self,
        mut entry: OutboundPeerData,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        entry.timestamp = (now_ms / 1000).max(0) as u32;
        entry.awaiting_send_reply = true;
        let peer_prefix = entry.peer_prefix.clone();
        let packet_id = entry.packet_id.clone();
        let app_id = entry.app_id;
        let attempt = entry.attempt;
        let body = match encode_send_peer_data_body(
            &entry.prefix_bytes,
            app_id,
            &entry.payload,
            attempt,
            entry.timestamp,
        ) {
            Ok(b) => b,
            Err(e) => {
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id,
                        app_id,
                        peer_prefix: peer_prefix.clone(),
                        status: "failed".into(),
                        attempt,
                        flood: None,
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: None,
                        reason: None,
                        error: Some(e.0),
                    },
                });
                self.pump_peer_data_queue(&peer_prefix, now_ms, out);
                return;
            }
        };
        let Some(client) = self.client.as_mut() else {
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id,
                    app_id,
                    peer_prefix,
                    status: "failed".into(),
                    attempt,
                    flood: None,
                    est_timeout_ms: None,
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: Some("not connected".into()),
                },
            });
            return;
        };
        self.peer_data_in_flight.insert(peer_prefix.clone(), entry);
        let (req_id, effs) = client.enqueue_mcrs(SUB_SEND_PEER_DATA, Some(&body));
        self.pending.insert(
            req_id,
            PendingOp::SendPeerData {
                packet_id,
                app_id,
                peer_prefix,
                attempt,
            },
        );
        self.translate_client_effects(effs, now_ms, out);
    }

    fn clear_peer_data_pump_timer(&mut self, peer_prefix: &str, out: &mut Vec<SessionEffect>) {
        if let Some(tid) = self.peer_data_pump_timers.remove(peer_prefix) {
            self.cancel_timer_id(tid, out);
        }
    }

    fn schedule_peer_data_pump(
        &mut self,
        peer_prefix: &str,
        delay_ms: u64,
        out: &mut Vec<SessionEffect>,
    ) {
        self.clear_peer_data_pump_timer(peer_prefix, out);
        let tid = self.alloc_timer(
            TimerTarget::PeerDataPump {
                peer_prefix: peer_prefix.to_string(),
            },
            delay_ms.max(1),
            out,
        );
        self.peer_data_pump_timers
            .insert(peer_prefix.to_string(), tid);
    }

    fn wake_peer_data_queue(&mut self, peer_prefix: &str, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if self.peer_data_in_flight.contains_key(peer_prefix) {
            return;
        }
        let has_queued = self
            .peer_data_queues
            .get(peer_prefix)
            .map(|q| !q.is_empty())
            .unwrap_or(false);
        if !has_queued {
            return;
        }
        self.clear_peer_data_pump_timer(peer_prefix, out);
        self.pump_peer_data_queue(peer_prefix, now_ms, out);
    }

    fn pump_peer_data_queue(&mut self, peer_prefix: &str, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if self.client.is_none() || self.peer_data_in_flight.contains_key(peer_prefix) {
            return;
        }
        loop {
            if self.client.is_none() || self.peer_data_in_flight.contains_key(peer_prefix) {
                break;
            }
            let Some(front_info) = self
                .peer_data_queues
                .get(peer_prefix)
                .and_then(|q| q.front())
                .map(|e| {
                    let interactive_app = e.replace_key.is_none().then_some(e.app_id);
                    (e.direct_only, e.payload.len(), e.last_defer_reason, interactive_app)
                })
            else {
                self.peer_data_queues.remove(peer_prefix);
                break;
            };

            let (direct_only, payload_len, last_defer_reason, interactive_app) = front_info;
            let contact = self.contact_by_prefix(peer_prefix).cloned();
            let is_flood_route = contact
                .as_ref()
                .map(|c| c.out_path_len == 0xFF)
                .unwrap_or(true);

            if is_flood_route && direct_only {
                let Some(next) = self
                    .peer_data_queues
                    .get_mut(peer_prefix)
                    .and_then(|q| q.pop_front())
                else {
                    break;
                };
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id: next.packet_id,
                        app_id: next.app_id,
                        peer_prefix: next.peer_prefix,
                        status: "failed".into(),
                        attempt: 0,
                        flood: Some(true),
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: None,
                        reason: None,
                        error: Some("direct route required; no path to peer".into()),
                    },
                });
                continue;
            }

            let max_flood = self.peer_data_guard.policy().max_flood_payload_bytes;
            if is_flood_route && payload_len > max_flood {
                let Some(next) = self
                    .peer_data_queues
                    .get_mut(peer_prefix)
                    .and_then(|q| q.pop_front())
                else {
                    break;
                };
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id: next.packet_id,
                        app_id: next.app_id,
                        peer_prefix: next.peer_prefix,
                        status: "failed".into(),
                        attempt: 0,
                        flood: Some(true),
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: None,
                        reason: None,
                        error: Some(format!(
                            "payload too large for flood ({payload_len} B > {max_flood} B); direct route required"
                        )),
                    },
                });
                continue;
            }

            let airtime_ms = self.estimate_peer_data_airtime(contact.as_ref(), payload_len);
            let delay = self.peer_data_guard.check_initial_delay(
                peer_prefix,
                airtime_ms,
                is_flood_route,
                now_ms,
                interactive_app,
            );
            if delay.delay_ms > 0 {
                if delay.reason.is_some() && last_defer_reason != delay.reason {
                    if let Some(front) = self
                        .peer_data_queues
                        .get_mut(peer_prefix)
                        .and_then(|q| q.front_mut())
                    {
                        front.last_defer_reason = delay.reason;
                        out.push(SessionEffect::PeerDataDelivery {
                            update: PeerDataDeliveryRecord {
                                packet_id: front.packet_id.clone(),
                                app_id: front.app_id,
                                peer_prefix: front.peer_prefix.clone(),
                                status: "deferred".into(),
                                attempt: 0,
                                flood: Some(is_flood_route),
                                est_timeout_ms: Some(front.last_est_timeout_ms),
                                rtt_ms: None,
                                retry_after_ms: Some(delay.delay_ms.min(u32::MAX as u64) as u32),
                                reason: delay.reason.map(|r| r.as_str().to_string()),
                                error: None,
                            },
                        });
                    }
                }
                self.schedule_peer_data_pump(peer_prefix, delay.delay_ms, out);
                break;
            }

            if self.peer_data_send_pending() {
                self.schedule_peer_data_pump(peer_prefix, PEER_DATA_REPLY_RECHECK_MS, out);
                break;
            }
            let Some(next) = self
                .peer_data_queues
                .get_mut(peer_prefix)
                .and_then(|q| q.pop_front())
            else {
                break;
            };
            if self
                .peer_data_queues
                .get(peer_prefix)
                .map(|q| q.is_empty())
                .unwrap_or(false)
            {
                self.peer_data_queues.remove(peer_prefix);
            }
            self.start_peer_data_in_flight(next, now_ms, out);
            break;
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn on_peer_data_sent_reply(
        &mut self,
        peer_prefix: &str,
        packet_id: &str,
        app_id: u16,
        attempt: u8,
        flood: bool,
        ack_tag: u32,
        est_timeout_ms: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let contact = if flood {
            None
        } else {
            self.contact_by_prefix(peer_prefix).cloned()
        };
        let payload_len = self
            .peer_data_in_flight
            .get(peer_prefix)
            .filter(|e| e.packet_id == packet_id)
            .map(|e| e.payload.len())
            .unwrap_or(24);
        let airtime_ms = self.estimate_peer_data_airtime(contact.as_ref(), payload_len);
        self.peer_data_guard
            .record_tx(peer_prefix, airtime_ms, flood, now_ms);

        let is_matching_in_flight = self
            .peer_data_in_flight
            .get(peer_prefix)
            .map(|e| e.packet_id == packet_id)
            .unwrap_or(false);
        if !is_matching_in_flight {
            return;
        }

        let (prev_timer, max_attempts) = {
            let entry = self.peer_data_in_flight.get_mut(peer_prefix).unwrap();
            entry.awaiting_send_reply = false;
            entry.ack_tags.insert(ack_tag);
            entry.last_flood = flood;
            entry.last_ack_tag = ack_tag;
            entry.last_est_timeout_ms = est_timeout_ms;
            (entry.retry_timer_id.take(), entry.max_attempts)
        };
        if let Some(tid) = prev_timer {
            self.cancel_timer_id(tid, out);
        }

        if attempt == 0 {
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: packet_id.to_string(),
                    app_id,
                    peer_prefix: peer_prefix.to_string(),
                    status: "sent".into(),
                    attempt: 0,
                    flood: Some(flood),
                    est_timeout_ms: Some(est_timeout_ms),
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: None,
                },
            });
        }

        // After a flood attempt, never fire a second back-to-back flood: wait the full flood ACK
        // window, then only retry if a direct route arrived meanwhile; otherwise stop unconfirmed.
        let can_attempt_more = attempt.saturating_add(1) < max_attempts;
        let wait_ms = self.peer_data_guard.next_wait_ms(
            attempt,
            can_attempt_more && !flood,
            est_timeout_ms as u64,
            flood,
            now_ms,
        );
        let timer_id = self.alloc_timer(
            TimerTarget::PeerDataRetry {
                peer_prefix: peer_prefix.to_string(),
                packet_id: packet_id.to_string(),
            },
            wait_ms,
            out,
        );
        if let Some(entry) = self.peer_data_in_flight.get_mut(peer_prefix) {
            if entry.packet_id == packet_id {
                entry.retry_timer_id = Some(timer_id);
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn on_peer_data_send_failed(
        &mut self,
        peer_prefix: &str,
        packet_id: &str,
        app_id: u16,
        attempt: u8,
        error: String,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let matched = self
            .peer_data_in_flight
            .get(peer_prefix)
            .map(|e| e.packet_id == packet_id)
            .unwrap_or(false);
        if matched {
            self.finish_peer_data_in_flight(peer_prefix, now_ms, out);
        }
        out.push(SessionEffect::PeerDataDelivery {
            update: PeerDataDeliveryRecord {
                packet_id: packet_id.to_string(),
                app_id,
                peer_prefix: peer_prefix.to_string(),
                status: "failed".into(),
                attempt,
                flood: None,
                est_timeout_ms: None,
                rtt_ms: None,
                retry_after_ms: None,
                reason: None,
                error: Some(error),
            },
        });
    }

    fn finish_peer_data_in_flight(
        &mut self,
        peer_prefix: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if let Some(entry) = self.peer_data_in_flight.remove(peer_prefix) {
            if let Some(tid) = entry.retry_timer_id {
                self.cancel_timer_id(tid, out);
            }
        }
        self.pump_peer_data_queue(peer_prefix, now_ms, out);
    }

    fn confirm_peer_data_ack(
        &mut self,
        ack_tag: u32,
        round_trip_ms: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let matched = self
            .peer_data_in_flight
            .iter()
            .find(|(_, entry)| entry.ack_tags.contains(&ack_tag))
            .map(|(prefix, entry)| {
                (
                    prefix.clone(),
                    entry.packet_id.clone(),
                    entry.app_id,
                    entry.attempt,
                    entry.last_flood,
                )
            });
        let Some((peer_prefix, packet_id, app_id, attempt, last_flood)) = matched else {
            return false;
        };
        if let Some(entry) = self.peer_data_in_flight.remove(&peer_prefix) {
            if let Some(tid) = entry.retry_timer_id {
                self.cancel_timer_id(tid, out);
            }
        }
        out.push(SessionEffect::PeerDataDelivery {
            update: PeerDataDeliveryRecord {
                packet_id,
                app_id,
                peer_prefix: peer_prefix.clone(),
                status: "delivered".into(),
                attempt,
                flood: Some(last_flood),
                est_timeout_ms: None,
                rtt_ms: Some(round_trip_ms),
                retry_after_ms: None,
                reason: None,
                error: None,
            },
        });
        self.pump_peer_data_queue(&peer_prefix, now_ms, out);
        true
    }

    fn on_peer_data_retry_timer(
        &mut self,
        peer_prefix: &str,
        packet_id: &str,
        timer_id: u64,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let snapshot = {
            let Some(entry) = self.peer_data_in_flight.get_mut(peer_prefix) else {
                return;
            };
            if entry.packet_id != packet_id || entry.retry_timer_id != Some(timer_id) {
                return;
            }
            entry.retry_timer_id = None;
            (
                entry.app_id,
                entry.attempt,
                entry.max_attempts,
                entry.last_flood,
                entry.direct_only,
                entry.payload.len(),
                entry.defer_count,
                entry.prefix_bytes,
                entry.payload.clone(),
                entry.timestamp,
            )
        };
        if self.client.is_none() {
            return;
        }
        let (
            app_id,
            attempt,
            max_attempts,
            last_flood,
            direct_only,
            payload_len,
            defer_count,
            prefix_bytes,
            payload,
            timestamp,
        ) = snapshot;

        let contact = self.contact_by_prefix(peer_prefix).cloned();
        let currently_flood = contact
            .as_ref()
            .map(|c| c.out_path_len == 0xFF)
            .unwrap_or(true);
        let next_attempt = attempt.saturating_add(1);

        if next_attempt >= max_attempts || (last_flood && currently_flood) {
            self.finish_peer_data_in_flight(peer_prefix, now_ms, out);
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: packet_id.to_string(),
                    app_id,
                    peer_prefix: peer_prefix.to_string(),
                    status: "unconfirmed".into(),
                    attempt,
                    flood: Some(last_flood),
                    est_timeout_ms: None,
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: None,
                },
            });
            return;
        }

        let policy = self.peer_data_guard.policy().clone();
        let manual_route = contact
            .as_ref()
            .map(|c| self.is_route_manual(&c.public_key))
            .unwrap_or(false);

        // Decide whether this retry should perform a rate-limited path discovery (reset_path + 1 flood).
        let want_path_discovery = !last_flood
            && !currently_flood
            && contact.is_some()
            && next_attempt == policy.direct_tries_before_backoff
            && !direct_only
            && !manual_route
            && payload_len <= policy.max_flood_payload_bytes
            && self
                .peer_data_guard
                .flood_cooldown_remaining_ms(peer_prefix, now_ms)
                == 0;

        let will_flood = currently_flood || want_path_discovery;

        // Never flood oversized payloads or violate directOnly even if the route was cleared mid-flight.
        if will_flood && (direct_only || payload_len > policy.max_flood_payload_bytes) {
            self.finish_peer_data_in_flight(peer_prefix, now_ms, out);
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: packet_id.to_string(),
                    app_id,
                    peer_prefix: peer_prefix.to_string(),
                    status: "unconfirmed".into(),
                    attempt,
                    flood: Some(last_flood),
                    est_timeout_ms: None,
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: None,
                },
            });
            return;
        }

        // If the route disappeared externally while flood cooldown is active, stop rather than flooding.
        if currently_flood
            && self
                .peer_data_guard
                .flood_cooldown_remaining_ms(peer_prefix, now_ms)
                > 0
        {
            self.finish_peer_data_in_flight(peer_prefix, now_ms, out);
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: packet_id.to_string(),
                    app_id,
                    peer_prefix: peer_prefix.to_string(),
                    status: "unconfirmed".into(),
                    attempt,
                    flood: Some(last_flood),
                    est_timeout_ms: None,
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: None,
                },
            });
            return;
        }

        let airtime_ms = self.estimate_peer_data_airtime(
            if will_flood { None } else { contact.as_ref() },
            payload_len,
        );
        let delay = self.peer_data_guard.check_transmit_delay(
            peer_prefix,
            airtime_ms,
            will_flood,
            now_ms,
        );
        let pending = self.peer_data_send_pending() && delay.delay_ms == 0;
        if delay.delay_ms > 0 || pending {
            let next_defer = defer_count.saturating_add(u8::from(!pending));
            if next_defer > MAX_PEER_DATA_DEFERS {
                self.finish_peer_data_in_flight(peer_prefix, now_ms, out);
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id: packet_id.to_string(),
                        app_id,
                        peer_prefix: peer_prefix.to_string(),
                        status: "unconfirmed".into(),
                        attempt,
                        flood: Some(last_flood),
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: None,
                        reason: None,
                        error: None,
                    },
                });
                return;
            }
            if let Some(entry) = self.peer_data_in_flight.get_mut(peer_prefix) {
                entry.defer_count = next_defer;
            }
            if !pending {
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id: packet_id.to_string(),
                        app_id,
                        peer_prefix: peer_prefix.to_string(),
                        status: "deferred".into(),
                        attempt,
                        flood: Some(will_flood),
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: Some(delay.delay_ms.min(u32::MAX as u64) as u32),
                        reason: delay.reason.map(|r| r.as_str().to_string()),
                        error: None,
                    },
                });
            }
            let next_tid = self.alloc_timer(
                TimerTarget::PeerDataRetry {
                    peer_prefix: peer_prefix.to_string(),
                    packet_id: packet_id.to_string(),
                },
                if pending { PEER_DATA_REPLY_RECHECK_MS } else { delay.delay_ms },
                out,
            );
            if let Some(entry) = self.peer_data_in_flight.get_mut(peer_prefix) {
                entry.retry_timer_id = Some(next_tid);
            }
            return;
        }

        if let Some(entry) = self.peer_data_in_flight.get_mut(peer_prefix) {
            entry.attempt = next_attempt;
            entry.awaiting_send_reply = true;
        }
        out.push(SessionEffect::PeerDataDelivery {
            update: PeerDataDeliveryRecord {
                packet_id: packet_id.to_string(),
                app_id,
                peer_prefix: peer_prefix.to_string(),
                status: "retrying".into(),
                attempt: next_attempt,
                flood: Some(will_flood),
                est_timeout_ms: None,
                rtt_ms: None,
                retry_after_ms: None,
                reason: None,
                error: None,
            },
        });

        // If performing path discovery, enqueue reset_path right before SUB_SEND_PEER_DATA on the
        // serial client queue so the radio clears the stale route before transmitting the retry.
        if want_path_discovery {
            if let Some(ref c) = contact {
                if let Ok(key_bytes) = from_hex(&c.public_key) {
                    if let Ok(cmd) = commands::reset_path(&key_bytes) {
                        if let Some(client) = self.client.as_mut() {
                            let (rid, effs) = client.enqueue(RequestSpec::ok("resetPath", cmd));
                            self.pending
                                .insert(rid, PendingOp::ResetPath(c.public_key.clone()));
                            self.translate_client_effects(effs, now_ms, out);
                        }
                    }
                }
            }
        }

        let body = match encode_send_peer_data_body(
            &prefix_bytes,
            app_id,
            &payload,
            next_attempt,
            timestamp,
        ) {
            Ok(b) => b,
            Err(e) => {
                self.on_peer_data_send_failed(
                    peer_prefix,
                    packet_id,
                    app_id,
                    next_attempt,
                    e.0,
                    now_ms,
                    out,
                );
                return;
            }
        };
        let Some(client) = self.client.as_mut() else {
            return;
        };
        let (req_id, effs) = client.enqueue_mcrs(SUB_SEND_PEER_DATA, Some(&body));
        self.pending.insert(
            req_id,
            PendingOp::SendPeerData {
                packet_id: packet_id.to_string(),
                app_id,
                peer_prefix: peer_prefix.to_string(),
                attempt: next_attempt,
            },
        );
        self.translate_client_effects(effs, now_ms, out);
    }

    fn drop_peer_data_queues(&mut self, reason: &str, out: &mut Vec<SessionEffect>) {
        let pump_ids: Vec<u64> = self.peer_data_pump_timers.drain().map(|(_, id)| id).collect();
        for tid in pump_ids {
            self.cancel_timer_id(tid, out);
        }
        let in_flight: Vec<OutboundPeerData> =
            self.peer_data_in_flight.drain().map(|(_, e)| e).collect();
        for entry in in_flight {
            if let Some(tid) = entry.retry_timer_id {
                self.cancel_timer_id(tid, out);
            }
            out.push(SessionEffect::PeerDataDelivery {
                update: PeerDataDeliveryRecord {
                    packet_id: entry.packet_id,
                    app_id: entry.app_id,
                    peer_prefix: entry.peer_prefix,
                    status: "failed".into(),
                    attempt: entry.attempt,
                    flood: None,
                    est_timeout_ms: None,
                    rtt_ms: None,
                    retry_after_ms: None,
                    reason: None,
                    error: Some(reason.to_string()),
                },
            });
        }
        let queues: Vec<VecDeque<OutboundPeerData>> =
            self.peer_data_queues.drain().map(|(_, q)| q).collect();
        for mut queue in queues {
            while let Some(entry) = queue.pop_front() {
                out.push(SessionEffect::PeerDataDelivery {
                    update: PeerDataDeliveryRecord {
                        packet_id: entry.packet_id,
                        app_id: entry.app_id,
                        peer_prefix: entry.peer_prefix,
                        status: "failed".into(),
                        attempt: entry.attempt,
                        flood: None,
                        est_timeout_ms: None,
                        rtt_ms: None,
                        retry_after_ms: None,
                        reason: None,
                        error: Some(reason.to_string()),
                    },
                });
            }
        }
        self.peer_data_guard.reset_channel_state();
    }

    /// Moves any self telemetry / history entries previously filed under the radio's 6-byte
    /// hex prefix (before `TelemetryResponse` matched `self_info.public_key`) into `"self"`.
    fn migrate_self_prefix_telemetry(&mut self) {
        let Some(prefix) = self
            .self_info
            .as_ref()
            .map(|si| si.public_key.to_ascii_lowercase())
            .filter(|k| k.len() >= 12)
            .map(|k| k[..12].to_string())
        else {
            return;
        };
        if let Some(rec) = self.telemetry.remove(&prefix) {
            let replace = self
                .telemetry
                .get("self")
                .is_none_or(|cur| rec.at_ms >= cur.at_ms);
            if replace {
                self.telemetry.insert("self".to_string(), rec);
            }
        }
        if let Some(mut extra) = self.battery_history.remove(&prefix) {
            let list = self.battery_history.entry("self".to_string()).or_default();
            list.append(&mut extra);
            list.sort_by_key(|s| s.at_ms);
            list.dedup_by(|a, b| a.at_ms == b.at_ms && a.mv == b.mv);
            if list.len() > MAX_HISTORY_SAMPLES {
                let drop_n = list.len() - MAX_HISTORY_SAMPLES;
                list.drain(0..drop_n);
            }
        }
        if let Some(extra_series) = self.reading_history.remove(&prefix) {
            let target_map = self.reading_history.entry("self".to_string()).or_default();
            for (line_id, mut samples) in extra_series {
                let dst = target_map.entry(line_id).or_default();
                dst.append(&mut samples);
                dst.sort_by_key(|s| s.at_ms);
                dst.dedup_by(|a, b| a.at_ms == b.at_ms);
                if dst.len() > MAX_HISTORY_SAMPLES {
                    let drop_n = dst.len() - MAX_HISTORY_SAMPLES;
                    dst.drain(0..drop_n);
                }
            }
        }
    }

    fn record_battery_sample(&mut self, key: &str, mv: u16, now_ms: i64) {
        if mv == 0 {
            return;
        }
        let cutoff = now_ms - HISTORY_MS;
        let list = self.battery_history.entry(key.to_string()).or_default();
        list.retain(|s| s.at_ms >= cutoff && s.mv > 0);
        // Coalesce readings within 60 seconds (like session.ts) so periodic own-battery polls stay compact.
        if let Some(last) = list.last_mut() {
            if now_ms - last.at_ms < 60_000 && last.n < 60 {
                let n = last.n as u64;
                last.mv = ((last.mv as u64 * n + mv as u64) / (n + 1)) as u16;
                last.n += 1;
                last.at_ms = now_ms;
                return;
            }
        }
        list.push(BatterySampleRecord {
            at_ms: now_ms,
            mv,
            n: 1,
        });
        if list.len() > MAX_HISTORY_SAMPLES {
            let drop_n = list.len() - MAX_HISTORY_SAMPLES;
            list.drain(0..drop_n);
        }
    }

    fn record_status_sample(
        &mut self,
        key: &str,
        battery_mv: Option<u16>,
        noise_floor: Option<i16>,
        now_ms: i64,
    ) {
        if battery_mv.is_none() && noise_floor.is_none() {
            return;
        }
        let cutoff = now_ms - HISTORY_MS;
        let list = self.status_history.entry(key.to_string()).or_default();
        list.retain(|s| s.at_ms >= cutoff);
        list.push(StatusSampleRecord {
            at_ms: now_ms,
            battery_mv,
            noise_floor,
        });
        if list.len() > MAX_HISTORY_SAMPLES {
            let drop_n = list.len() - MAX_HISTORY_SAMPLES;
            list.drain(0..drop_n);
        }
    }

    fn record_reading_samples(&mut self, key: &str, readings: &[LppReading], now_ms: i64) {
        let cutoff = now_ms - DAY_MS;
        let mut seen = HashSet::new();
        for r in readings {
            let (ch, kind, val) = match r {
                LppReading::Voltage { channel, volts } if *channel != LPP_CHANNEL_SELF => {
                    (*channel, "voltage", *volts)
                }
                LppReading::Current { channel, amps } => (*channel, "current", *amps),
                _ => continue,
            };
            let line_id = format!("{ch}:{kind}");
            if !seen.insert(line_id.clone()) {
                continue;
            }
            let record = self.reading_history.entry(key.to_string()).or_default();
            let series = record.entry(line_id).or_default();
            series.retain(|s| s.at_ms >= cutoff);
            series.push(ReadingSampleRecord {
                at_ms: now_ms,
                value: val,
            });
            if series.len() > MAX_HISTORY_SAMPLES {
                let drop_n = series.len() - MAX_HISTORY_SAMPLES;
                series.drain(0..drop_n);
            }
        }
    }

    /// An unauthorized remote CLI command forwarded by the companion radio (`TXT_TYPE_CLI_COMMAND`).
    /// Never delivered as an unread plain chat message; logged and noted on contact last-heard.
    fn ingest_refused_cli_command(
        &mut self,
        sender_prefix: Vec<u8>,
        text: String,
        timestamp: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let prefix = to_hex(&sender_prefix);
        let contact = self
            .contacts
            .values()
            .find(|c| c.public_key.starts_with(&prefix))
            .cloned();
        let (who, heard) = match contact {
            Some(c) => {
                let heard_at = (i64::from(timestamp) * 1000).min(now_ms);
                let h = self.note_heard_from(&c.public_key, heard_at);
                let label = if c.name.is_empty() { prefix } else { c.name };
                (label, h)
            }
            None => (prefix, false),
        };
        out.push(SessionEffect::Log {
            line: format!("{who} asked this radio to run \"{text}\"; not run"),
        });
        heard
    }

    /// CLI_DATA is shared by real console replies and direct-chat reactions.
    /// Classify it identically for live inbox reads, stray replies, and explicit resyncs.
    fn ingest_contact_cli_data(
        &mut self,
        sender_prefix: Vec<u8>,
        text: String,
        timestamp: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let prefix = to_hex(&sender_prefix);
        let contact = self.contacts.values()
            .find(|c| c.public_key.starts_with(&prefix))
            .filter(|c| c.kind == ADV_TYPE_CHAT);
        if let (Some(contact), Some(reaction)) = (contact, parse_direct_reaction(&text)) {
            let (key, name) = (contact.public_key.clone(), contact.name.clone());
            let heard_at = (i64::from(timestamp) * 1000).min(now_ms);
            let heard = self.note_heard_from(&key, heard_at);
            self.apply_reaction(
                &contact_conversation(&key), &reaction.target, &reaction.emoji, &name,
                None, timestamp, true, now_ms, out,
            ) || heard
        } else {
            self.ingest_cli_reply(sender_prefix, text, timestamp, now_ms, out);
            true
        }
    }

    fn ingest_cli_reply(
        &mut self,
        sender_prefix: Vec<u8>,
        text: String,
        timestamp: u32,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let prefix_hex = to_hex(&sender_prefix);
        let key = self
            .contacts
            .keys()
            .find(|k| k.starts_with(&prefix_hex))
            .cloned()
            .unwrap_or(prefix_hex);
        let heard_at = (i64::from(timestamp) * 1000).min(now_ms);
        self.note_heard_from(&key, heard_at);
        let (reply_tag, body) = split_cli_tag(&text);
        let next_id = self.alloc_msg_id(now_ms);
        let mut matched_cmd: Option<String> = None;
        let mut sent_at_ms = now_ms;
        {
            let list = self.consoles.entry(key.clone()).or_default();
            let matched = if let Some(ref rt) = reply_tag {
                list.iter_mut()
                    .rev()
                    .find(|e| e.tag.eq_ignore_ascii_case(rt) && e.status != "done")
            } else {
                list.iter_mut()
                    .rev()
                    .find(|e| e.status == "waiting" || e.status == "sent")
            };
            if let Some(entry) = matched {
                let masked = entry.command.contains("••");
                sent_at_ms = entry.at_ms;
                if !masked {
                    matched_cmd = Some(entry.command.clone());
                }
                entry.reply = Some(if masked {
                    mask_cli_reply(body)
                } else {
                    body.to_string()
                });
                entry.status = "done".into();
                entry.error = None;
            } else {
                if list.len() >= CONSOLE_LIMIT {
                    let drop_n = list.len() - CONSOLE_LIMIT + 1;
                    list.drain(0..drop_n);
                }
                list.push(ConsoleEntryRecord {
                    id: next_id,
                    command: String::new(),
                    tag: reply_tag.unwrap_or_default(),
                    reply: Some(body.to_string()),
                    status: "done".into(),
                    error: None,
                    at_ms: now_ms,
                });
            }
        }
        // Record clock reading from the node's reply stamp when signed in (matches session.ts:noteClock).
        if timestamp > 0 {
            if let Some(login) = self.logins.get_mut(&key) {
                if login.ok {
                    let mid_sec = ((sent_at_ms + now_ms) as f64 / 2000.0).round() as i64;
                    login.clock = Some(ClockReading {
                        drift: mid_sec - timestamp as i64,
                        at_ms: now_ms,
                        reset: false,
                    });
                }
            }
        }
        // Keep `node_settings` in sync with `get <k>`, `set <k> <v>`, and `powersaving` CLI answers.
        if let Some(cmd) = matched_cmd {
            if !is_cli_error_reply(body) {
                let trimmed_cmd = cmd.trim();
                let lower = trimmed_cmd.to_ascii_lowercase();
                if let Some(rest) = lower.strip_prefix("get ") {
                    let name = rest.trim();
                    if !name.is_empty() && !name.contains(' ') {
                        let val = extract_cli_value(body);
                        self.node_settings
                            .entry(key.clone())
                            .or_default()
                            .insert(name.to_string(), NodeSettingRecord { value: val, at_ms: now_ms });
                    }
                } else if lower == "powersaving" {
                    let val = extract_cli_value(body);
                    self.node_settings
                        .entry(key.clone())
                        .or_default()
                        .insert("powersaving".into(), NodeSettingRecord { value: val, at_ms: now_ms });
                } else if let Some(rest) = trimmed_cmd.strip_prefix("powersaving ").or_else(|| trimmed_cmd.strip_prefix("POWERSAVING ")) {
                    let val = rest.trim().to_ascii_lowercase();
                    if val == "on" || val == "off" {
                        self.node_settings
                            .entry(key.clone())
                            .or_default()
                            .insert("powersaving".into(), NodeSettingRecord { value: val, at_ms: now_ms });
                    }
                } else if lower.starts_with("set ") {
                    let rest = trimmed_cmd[4..].trim_start();
                    if let Some((name_raw, val_raw)) = rest.split_once(' ') {
                        let name = name_raw.trim().to_ascii_lowercase();
                        let val = val_raw.trim().to_string();
                        if !name.is_empty() {
                            self.node_settings
                                .entry(key.clone())
                                .or_default()
                                .insert(name, NodeSettingRecord { value: val, at_ms: now_ms });
                        }
                    }
                }
            }
        }
        self.clear_remote_activity_for(&key, out);
    }

    fn ingest_contacts_batch(
        &mut self,
        frames: Vec<Frame>,
        full: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let mut changed = false;
        let mut reset_flood_keys = Vec::new();
        let mut restore_manual = Vec::new();
        let mut fresh_keys = HashSet::new();
        let mut most_recent_last_mod = 0u32;
        for frame in frames {
            match frame {
                Frame::Contact { contact } => {
                    let rec = ContactRecord::from(&contact);
                    let key = rec.public_key.to_ascii_lowercase();
                    fresh_keys.insert(key.clone());
                    if rec.last_mod > most_recent_last_mod {
                        most_recent_last_mod = rec.last_mod;
                    }
                    let should_drop = rec.out_path_len != 0xFF && self.is_flood_pinned(&key);
                    self.upsert_contact_at(rec, now_ms, out);
                    if should_drop {
                        reset_flood_keys.push(key);
                    } else if let Some((m_len, m_path)) = self.manual_route(&key) {
                        if let Some(current) = self.contacts.get(&key) {
                            if route_signature(current.out_path_len, &current.out_path)
                                != route_signature(m_len, &m_path)
                            {
                                let mut restored = current.clone();
                                restored.out_path_len = m_len;
                                restored.out_path = m_path;
                                restored.path_since = Some(now_ms);
                                restored.last_mod = (now_ms / 1000).max(0) as u32;
                                restore_manual.push(restored);
                            }
                        }
                    }
                    changed = true;
                }
                Frame::EndOfContacts {
                    most_recent_last_mod: lm,
                } => {
                    if lm > most_recent_last_mod {
                        most_recent_last_mod = lm;
                    }
                }
                _ => {}
            }
        }
        if most_recent_last_mod > self.contacts_cursor {
            self.contacts_cursor = most_recent_last_mod;
        }
        if full && !self.contacts.is_empty() {
            let gone_keys: Vec<String> = self
                .contacts
                .keys()
                .filter(|k| !fresh_keys.contains(*k))
                .cloned()
                .collect();
            for key in gone_keys {
                if let Some(removed) = self.contacts.remove(&key) {
                    self.archive_removed_contact(removed, "radio", now_ms);
                    changed = true;
                }
            }
        }
        for key in reset_flood_keys {
            out.extend(self.reset_contact_path(&key, now_ms));
        }
        for restored in restore_manual {
            out.extend(self.push_contact_record(restored, now_ms));
        }
        changed
    }

    fn handle_quiet_cli(
        &mut self,
        kind: QuietCliKind,
        reply: Option<String>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        match kind {
            QuietCliKind::WifiSsid => {
                let Some(raw) = reply else {
                    if self.wifi_state.take().is_some() {
                        return (true, false);
                    }
                    return (false, false);
                };
                let val = extract_cli_value(&raw);
                let ssid = if val.is_empty() || val == "(not set)" {
                    None
                } else {
                    Some(val)
                };
                self.enqueue_quiet_cli(
                    "get wifi.enabled",
                    QuietCliKind::WifiEnabled { ssid },
                    now_ms,
                    out,
                );
                (false, false)
            }
            QuietCliKind::WifiEnabled { ssid } => {
                let enabled = reply
                    .as_deref()
                    .map(extract_cli_value)
                    .map(|v| v != "0")
                    .unwrap_or(true);
                self.enqueue_quiet_cli(
                    "get wifi.status",
                    QuietCliKind::WifiStatus { ssid, enabled },
                    now_ms,
                    out,
                );
                (false, false)
            }
            QuietCliKind::WifiStatus { ssid, enabled } => {
                let connected = reply
                    .as_deref()
                    .map(extract_cli_value)
                    .is_some_and(|v| v.eq_ignore_ascii_case("connected"));
                self.enqueue_quiet_cli(
                    "get wifi.ip",
                    QuietCliKind::WifiIp {
                        ssid,
                        enabled,
                        connected,
                    },
                    now_ms,
                    out,
                );
                (false, false)
            }
            QuietCliKind::WifiIp {
                ssid,
                enabled,
                connected,
            } => {
                let ip = if connected {
                    reply
                        .as_deref()
                        .map(extract_cli_value)
                        .filter(|v| {
                            !v.is_empty()
                                && v.bytes()
                                    .all(|b| b.is_ascii_hexdigit() || b == b'.' || b == b':')
                        })
                } else {
                    None
                };
                let prev = self.wifi_state.as_ref();
                self.wifi_state = Some(RadioWifiRecord {
                    ssid,
                    enabled,
                    connected,
                    ip,
                    pending: prev.is_some_and(|w| w.pending),
                    password: prev.and_then(|w| w.password.clone()),
                });
                (true, false)
            }
            QuietCliKind::WifiPassword => {
                let pwd = reply.as_deref().map(extract_cli_value).unwrap_or_default();
                if let Some(w) = self.wifi_state.as_mut() {
                    w.password = Some(pwd);
                } else {
                    self.wifi_state = Some(RadioWifiRecord {
                        ssid: None,
                        enabled: true,
                        connected: false,
                        ip: None,
                        pending: false,
                        password: Some(pwd),
                    });
                }
                (true, false)
            }
            QuietCliKind::WifiSetSsid { ssid, password } => {
                if reply.is_some() {
                    let cmd = format!("set wifi.pwd {password}");
                    self.enqueue_quiet_cli(&cmd, QuietCliKind::WifiSetPwd { ssid }, now_ms, out);
                }
                (false, false)
            }
            QuietCliKind::WifiSetPwd { ssid } => {
                if reply.is_some() {
                    out.push(SessionEffect::Log {
                        line: format!("network set to {ssid}; used from the radio's next start"),
                    });
                    if let Some(w) = self.wifi_state.as_mut() {
                        w.ssid = Some(ssid);
                        w.pending = true;
                    } else {
                        self.wifi_state = Some(RadioWifiRecord {
                            ssid: Some(ssid),
                            enabled: true,
                            connected: false,
                            ip: None,
                            pending: true,
                            password: None,
                        });
                    }
                    self.mark_wifi_pending(now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            QuietCliKind::WifiSetEnabled { on } => {
                if reply.is_some() {
                    out.push(SessionEffect::Log {
                        line: format!(
                            "Wi-Fi {} from the radio's next start",
                            if on { "on" } else { "off" }
                        ),
                    });
                    if let Some(w) = self.wifi_state.as_mut() {
                        w.enabled = on;
                        w.pending = true;
                    } else {
                        self.wifi_state = Some(RadioWifiRecord {
                            ssid: None,
                            enabled: on,
                            connected: false,
                            ip: None,
                            pending: true,
                            password: None,
                        });
                    }
                    self.mark_wifi_pending(now_ms, out);
                    return (true, false);
                }
                (false, false)
            }
            QuietCliKind::TzGet { phone_offset_min } => {
                if let Some((current_min, supports_quarters)) = reply.as_deref().and_then(parse_timezone_reply) {
                    let step = if supports_quarters { 15 } else { 60 };
                    let target_min = ((f64::from(phone_offset_min) / f64::from(step)).round() as i32) * step;
                    if current_min != target_min {
                        let cmd = format!("set tz.offset {}", format_timezone_hours(target_min));
                        self.enqueue_quiet_cli(&cmd, QuietCliKind::TzSet { target_min }, now_ms, out);
                    }
                }
                (false, false)
            }
            QuietCliKind::TzSet { target_min } => {
                if reply.as_deref().is_some_and(|raw| extract_cli_value(raw).eq_ignore_ascii_case("OK")) {
                    self.enqueue_quiet_cli("get tz.offset", QuietCliKind::TzVerify { target_min }, now_ms, out);
                } else {
                    out.push(SessionEffect::Log { line: "radio time zone update not accepted".into() });
                }
                (false, false)
            }
            QuietCliKind::TzVerify { target_min } => {
                let current = reply.as_deref().and_then(parse_timezone_reply).map(|(minutes, _)| minutes);
                let line = if current == Some(target_min) {
                    format!("radio time zone set to {} h", format_timezone_hours(target_min))
                } else {
                    "radio time zone update not confirmed".into()
                };
                out.push(SessionEffect::Log { line });
                (false, false)
            }
            kind @ (QuietCliKind::AlertGet { .. }
            | QuietCliKind::AlertSet { .. }
            | QuietCliKind::AlertPreview { .. }
            | QuietCliKind::AlertStop { .. }) => {
                self.handle_alert_quiet_cli(kind, reply, now_ms, out)
            }
        }
    }

    fn handle_pushed_telemetry(
        &mut self,
        tag: u32,
        data: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let Some(key) = self
            .sensor_watches
            .iter()
            .find(|(_, w)| w.tag == tag)
            .map(|(k, _)| k.clone())
        else {
            return false;
        };
        let Ok(pushed) = read_pushed(data) else {
            return false;
        };
        if let Some(mv) = pushed.readings.iter().find_map(|r| match r {
            LppReading::Voltage { channel, volts } if *channel == LPP_CHANNEL_SELF => {
                let mv = (volts * 1000.0).round() as i64;
                if mv > 0 && mv <= u16::MAX as i64 {
                    Some(mv as u16)
                } else {
                    None
                }
            }
            _ => None,
        }) {
            self.record_battery_sample(&key, mv, now_ms);
        }
        self.record_reading_samples(&key, &pushed.readings, now_ms);
        let count = pushed.readings.len();
        self.telemetry.insert(
            key.clone(),
            TelemetryRecord {
                readings: pushed.readings,
                at_ms: now_ms,
            },
        );
        let label = self
            .contacts
            .get(&key)
            .map(|c| c.name.as_str())
            .filter(|n| !n.is_empty())
            .unwrap_or(&key);
        out.push(SessionEffect::Log {
            line: format!("{label} sent {count} reading(s) by itself"),
        });
        true
    }

    fn add_message_echo(
        &mut self,
        conversation: &str,
        message_id: &str,
        path: &[String],
        snr: f64,
        out: &mut Vec<SessionEffect>,
    ) {
        let dedup_key = path.join(",");
        let by_name = path.last().and_then(|hop| {
            let hl = hop.to_ascii_lowercase();
            let mut matches = self
                .contacts
                .values()
                .filter(|c| c.public_key.starts_with(&hl) && !c.name.is_empty());
            let first = matches.next()?;
            if matches.next().is_none() {
                Some(first.name.clone())
            } else {
                None
            }
        });
        let mut cancel_silence = false;
        let mut added = false;
        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                if msg.echoes.iter().any(|e| e.path.join(",") == dedup_key) {
                    return;
                }
                msg.echoes.push(MessageEchoRecord {
                    snr,
                    hops: path.len(),
                    path_hex: path.join(""),
                    path: path.to_vec(),
                    by_name,
                });
                added = true;
                if msg.direction == MessageDirection::Out {
                    cancel_silence = true;
                    // A relay may repeat the text before the first queue status.
                    // Still poll for the phone mux, which needs TX to mirror it.
                    if msg.status == MessageStatus::Unheard
                        || (msg.status == MessageStatus::Sending && !path.is_empty()
                            && self.radio_queued_text.contains_key(message_id))
                    {
                        msg.status = MessageStatus::Sent;
                    }
                }
                out.push(SessionEffect::MessageUpdated {
                    message: msg.clone(),
                });
                out.push(SessionEffect::StateChanged);
            }
        }
        if cancel_silence {
            if let Some(tid) = self.msg_silence_timers.remove(message_id) {
                self.cancel_timer_id(tid, out);
            }
        }
        if added {
            self.schedule_echo_share(conversation, message_id, out);
        }
    }

    fn adopt_heard_echoes(
        &mut self,
        conversation: &str,
        message_id: &str,
        payload_hex: &str,
        incoming: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        self.insert_echo_watch(
            payload_hex.to_string(),
            EchoWatchEntry {
                conversation: conversation.to_string(),
                message_id: message_id.to_string(),
                at_ms: now_ms,
                incoming,
            },
            now_ms,
        );
        if self.heard_packets.is_empty() {
            return;
        }
        let hits: Vec<(Vec<String>, f64)> = self
            .heard_packets
            .iter()
            .filter(|h| h.payload_hex == payload_hex && (incoming
                || (h.payload_type == PAYLOAD_TYPE_GROUP_TEXT && !h.path.is_empty()
                    && (0..=HEARD_WINDOW_MS).contains(&now_ms.saturating_sub(h.at_ms)))))
            .map(|h| (h.path.clone(), h.snr))
            .collect();
        for (path, snr) in hits {
            self.add_message_echo(conversation, message_id, &path, snr, out);
        }
    }

    fn on_reaction_heard(&mut self, payload_hex: &str, path: &[String], out: &mut Vec<SessionEffect>) {
        let key = path.join(",");
        let Some((conversation, message_id, emoji)) = self
            .reaction_watch
            .get_mut(payload_hex)
            .and_then(|w| {
                if w.paths.iter().any(|p| p == &key) {
                    return None;
                }
                w.paths.push(key);
                Some((w.conversation.clone(), w.message_id.clone(), w.emoji.clone()))
            })
        else {
            return;
        };
        let mut updated_msg = None;
        if let Some(list) = self.messages.get_mut(&conversation) {
            if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                if let Some(r) = msg
                    .reactions
                    .iter_mut()
                    .find(|r| r.mine && r.emoji == emoji)
                {
                    r.relays = r.relays.saturating_add(1);
                    r.unheard = false;
                    updated_msg = Some(msg.clone());
                }
            }
        }
        if let Some(msg) = updated_msg {
            if let Some(tid) = self.reaction_silence_timers.remove(&message_id) {
                self.cancel_timer_id(tid, out);
            }
            out.push(SessionEffect::MessageUpdated { message: msg });
            out.push(SessionEffect::StateChanged);
        }
    }

    fn ingest_contact_message(
        &mut self,
        sender_prefix: Vec<u8>,
        signer_prefix: Option<Vec<u8>>,
        text: String,
        timestamp: u32,
        snr: Option<f64>,
        hops: Option<usize>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let prefix_hex = to_hex(&sender_prefix);
        let matched = self
            .contacts
            .values()
            .find(|c| c.public_key.starts_with(&prefix_hex))
            .cloned();
        let (conversation, peer_name) = match matched {
            Some(c) => {
                let heard_at = (i64::from(timestamp) * 1000).min(now_ms);
                self.note_heard_from(&c.public_key, heard_at);
                (contact_conversation(&c.public_key), Some(c.name))
            }
            None => (prefix_conversation(&prefix_hex), Some(prefix_hex.clone())),
        };
        let room_author_prefix = signer_prefix.map(|prefix| to_hex(&prefix));
        let sender_name = match room_author_prefix.as_deref() {
            None => peer_name,
            Some(prefix) => {
                // A short prefix is a display hint: never pick one of several contacts.
                let mut matches = self.contacts.values()
                    .filter(|c| c.public_key.starts_with(prefix));
                let first = matches.next();
                let name = match (first, matches.next()) {
                    (Some(contact), None) if !contact.name.trim().is_empty() => &contact.name,
                    _ => prefix,
                };
                Some(name.to_string())
            }
        };
        // A sender that heard no acknowledgement sends the same message again,
        // stamp and all, and the radio hands up every copy that arrives; a phone's
        // relay also hands a message again when it was not told it was saved.
        let fp = incoming_fingerprint(timestamp, room_author_prefix.as_deref(), &text);
        if self
            .incoming_fingerprints
            .get(&conversation)
            .is_some_and(|set| set.contains(&fp))
            && self.messages.get(&conversation).is_some_and(|list| {
                list.iter().rev().any(|m| {
                    m.timestamp == timestamp
                        && m.direction == MessageDirection::In
                        && m.room_author_prefix == room_author_prefix
                        && m.text == text
                })
            })
        {
            let who = sender_name.as_deref().unwrap_or(&prefix_hex);
            out.push(SessionEffect::Log {
                line: format!("another copy of a message from {who}, sent again"),
            });
            return false;
        }
        let id = self.alloc_msg_id(now_ms);
        let record = MessageRecord {
            room_author_prefix,
            id: id.clone(),
            conversation: conversation.clone(),
            direction: MessageDirection::In,
            text,
            sender_name,
            timestamp,
            received_at: now_ms,
            snr,
            hops,
            status: MessageStatus::Delivered,
            ack_tag: None,
            round_trip_ms: None,
            error: None,
            reactions: Vec::new(),
            attempt: 0,
            echoes: Vec::new(),
            route_hex: None,
            flood: false,
            original: None,
            sent_at: i64::from(timestamp),
            max_attempts: 0,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: None,
        };
        let msg_text = record.text.clone();
        self.messages
            .entry(conversation.clone())
            .or_default()
            .push(record.clone());
        self.incoming_fingerprints
            .entry(conversation.clone())
            .or_default()
            .insert(fp);
        out.push(SessionEffect::MessageAdded { message: record });
        self.record_incoming_unread(&conversation, out);
        self.check_pending_read_mark(&conversation, timestamp, &msg_text, now_ms, out);
        // Match recently heard flood TXT_MSG packets by first key bytes and hop count.
        if let (Some(h_count), Some(self_key)) = (
            hops,
            self.self_info.as_ref().map(|s| s.public_key.as_str()),
        ) {
            if let (Ok(to_byte), Some(&from_byte)) = (
                u8::from_str_radix(&self_key[..self_key.len().min(2)], 16),
                sender_prefix.first(),
            ) {
                let found_hex = self
                    .heard_packets
                    .iter()
                    .find(|h| {
                        now_ms - h.at_ms <= DM_MATCH_MS
                            && h.payload_type == PAYLOAD_TYPE_TXT_MSG
                            && h.path.len() == h_count
                            && h.payload.len() >= 2
                            && h.payload[0] == to_byte
                            && h.payload[1] == from_byte
                            && !self.claimed_heard.contains(&h.payload_hex)
                    })
                    .map(|h| h.payload_hex.clone());
                if let Some(phex) = found_hex {
                    self.claimed_heard.insert(phex.clone());
                    self.adopt_heard_echoes(&conversation, &id, &phex, true, now_ms, out);
                }
            }
        }
        self.adopt_pending_peer_meta(&conversation, &id, now_ms, out);
        self.adopt_pending_reactions(&conversation, &id, now_ms, out)
    }

    fn ingest_channel_message(
        &mut self,
        channel_index: u8,
        raw_text: String,
        timestamp: u32,
        snr: Option<f64>,
        hops: Option<usize>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        self.ensure_channel_fetched(channel_index, now_ms, out);
        let conversation = channel_conversation(channel_index);
        let raw_for_echo = raw_text.clone();
        let (sender_name, text) = match raw_text.split_once(": ") {
            Some((name, body)) if !name.is_empty() && name.len() <= 40 => {
                (Some(name.to_string()), body.to_string())
            }
            _ => (None, raw_text),
        };
        if let (Some(by), Some(tr)) = (sender_name.as_deref(), parse_text_reaction(&text)) {
            return self.apply_reaction(
                &conversation,
                &tr.target,
                &tr.emoji,
                by,
                Some(&tr.to),
                timestamp,
                false,
                now_ms,
                out,
            );
        }
        // A phone's relay hands a message again when it was not told it was saved;
        // the radio itself never hands one up twice, as it drops a packet it has
        // heard before. Check the O(1) fingerprint index before scanning exact fields.
        let fp = incoming_fingerprint(timestamp, sender_name.as_deref(), &text);
        if self
            .incoming_fingerprints
            .get(&conversation)
            .is_some_and(|set| set.contains(&fp))
            && self.messages.get(&conversation).is_some_and(|list| {
                list.iter().rev().any(|m| {
                    m.timestamp == timestamp
                        && m.direction == MessageDirection::In
                        && m.sender_name == sender_name
                        && m.text == text
                })
            })
        {
            let who = sender_name.as_deref().unwrap_or("someone");
            out.push(SessionEffect::Log {
                line: format!("another copy of a message from {who} in {conversation}, set aside"),
            });
            return false;
        }
        let id = self.alloc_msg_id(now_ms);
        let record = MessageRecord {
            room_author_prefix: None,
            id: id.clone(),
            conversation: conversation.clone(),
            direction: MessageDirection::In,
            text,
            sender_name,
            timestamp,
            received_at: now_ms,
            snr,
            hops,
            status: MessageStatus::Delivered,
            ack_tag: None,
            round_trip_ms: None,
            error: None,
            reactions: Vec::new(),
            attempt: 0,
            echoes: Vec::new(),
            route_hex: None,
            flood: true,
            original: None,
            sent_at: i64::from(timestamp),
            max_attempts: 0,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: None,
        };
        let msg_text = record.text.clone();
        self.messages
            .entry(conversation.clone())
            .or_default()
            .push(record.clone());
        self.incoming_fingerprints
            .entry(conversation.clone())
            .or_default()
            .insert(fp);
        out.push(SessionEffect::MessageAdded { message: record });
        self.record_incoming_unread(&conversation, out);
        self.check_pending_read_mark(&conversation, timestamp, &msg_text, now_ms, out);
        if let Some(ch) = self.channels.get(&channel_index) {
            if let Ok(sec) = from_hex(&ch.secret) {
                if sec.len() == 16 {
                    let mut secret = [0u8; 16];
                    secret.copy_from_slice(&sec);
                    let payload = heard_group_text_payload(
                        &secret,
                        timestamp,
                        TXT_TYPE_PLAIN,
                        &raw_for_echo,
                    );
                    self.adopt_heard_echoes(&conversation, &id, &to_hex(&payload), true, now_ms, out);
                }
            }
        }
        self.adopt_pending_peer_meta(&conversation, &id, now_ms, out);
        self.adopt_pending_reactions(&conversation, &id, now_ms, out)
    }

    #[allow(clippy::too_many_arguments)]
    fn apply_reaction(
        &mut self,
        conversation: &str,
        target_hash: &[u8],
        emoji: &str,
        by: &str,
        to: Option<&str>,
        stamp: u32,
        replaces: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let me = self.self_info.as_ref().map(|s| s.name.clone());
        let is_mine = me.as_deref() == Some(by);
        let Some(list) = self.messages.get_mut(conversation) else {
            self.push_pending_reaction(PendingReaction {
                conversation: conversation.to_string(),
                target: target_hash.to_vec(),
                emoji: emoji.to_string(),
                by: by.to_string(),
                to: to.map(|s| s.to_string()),
                stamp,
                replaces,
                at_ms: now_ms,
            });
            return false;
        };
        let Some(msg) = list.iter_mut().rev().take(REACTION_REACH).find(|m| {
            if let Some(target_sender) = to {
                let sender = m.sender_name.as_deref().or_else(|| {
                    if m.direction == MessageDirection::Out {
                        me.as_deref()
                    } else {
                        None
                    }
                });
                if sender != Some(target_sender) {
                    return false;
                }
            }
            if message_hash(&m.text, m.timestamp).as_slice() == target_hash {
                return true;
            }
            m.past_stamps
                .iter()
                .any(|&ps| message_hash(&m.text, ps).as_slice() == target_hash)
        }) else {
            self.push_pending_reaction(PendingReaction {
                conversation: conversation.to_string(),
                target: target_hash.to_vec(),
                emoji: emoji.to_string(),
                by: by.to_string(),
                to: to.map(|s| s.to_string()),
                stamp,
                replaces,
                at_ms: now_ms,
            });
            return false;
        };

        let effective_replaces = replaces || is_mine;
        if effective_replaces {
            msg.reactions
                .retain(|r| !(r.by == by || (is_mine && r.mine)));
        } else if msg.reactions.iter().any(|r| r.by == by && r.emoji == emoji) {
            return false;
        }
        let mut meta_changed = false;
        if !emoji.is_empty() {
            let is_my_msg = msg.direction == MessageDirection::Out;
            let unread = is_my_msg && !is_mine && self.focused.as_deref() != Some(conversation);
            msg.reactions.push(ReactionRecord {
                emoji: emoji.to_string(),
                by: by.to_string(),
                stamp,
                mine: is_mine,
                relays: 0,
                unheard: false,
                unread,
                at: now_ms,
            });
            if unread {
                self.unread_reactions
                    .insert(conversation.to_string(), msg.id.clone());
                meta_changed = true;
            }
        }
        out.push(SessionEffect::MessageUpdated {
            message: msg.clone(),
        });
        meta_changed
    }

    fn push_pending_reaction(&mut self, pending: PendingReaction) {
        let now_ms = pending.at_ms;
        self.pending_reactions
            .retain(|p| now_ms - p.at_ms < REACTION_WAIT_MS);
        self.pending_reactions.push(pending);
        if self.pending_reactions.len() > MAX_PENDING_REACTIONS {
            let excess = self.pending_reactions.len() - MAX_PENDING_REACTIONS;
            self.pending_reactions.drain(0..excess);
        }
    }

    fn adopt_pending_reactions(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        if self.pending_reactions.is_empty() {
            return false;
        }
        self.pending_reactions
            .retain(|p| now_ms - p.at_ms < REACTION_WAIT_MS);
        let me = self.self_info.as_ref().map(|s| s.name.clone());
        let Some((msg_hash, msg_sender)) = self
            .messages
            .get(conversation)
            .and_then(|list| list.iter().rev().find(|m| m.id == message_id))
            .map(|m| {
                let sender = m.sender_name.clone().or_else(|| {
                    if m.direction == MessageDirection::Out {
                        me.clone()
                    } else {
                        None
                    }
                });
                (message_hash(&m.text, m.timestamp), sender)
            })
        else {
            return false;
        };

        let mut matched = Vec::new();
        let mut remaining = Vec::with_capacity(self.pending_reactions.len());
        for p in self.pending_reactions.drain(..) {
            let sender_ok = p
                .to
                .as_deref()
                .map(|target| msg_sender.as_deref() == Some(target))
                .unwrap_or(true);
            if p.conversation == conversation && sender_ok && p.target.as_slice() == msg_hash {
                matched.push(p);
            } else {
                remaining.push(p);
            }
        }
        self.pending_reactions = remaining;

        let mut meta_changed = false;
        for p in matched {
            if self.apply_reaction(
                &p.conversation,
                &p.target,
                &p.emoji,
                &p.by,
                p.to.as_deref(),
                p.stamp,
                p.replaces,
                now_ms,
                out,
            ) {
                meta_changed = true;
            }
        }
        meta_changed
    }

    /// Notes that a contact was heard at `at_ms` (local ms) from a packet only it could
    /// have sent: its advert, message, acknowledgement, learned route, or reply (#94, #101, #145).
    fn note_heard_from(&mut self, key: &str, at_ms: i64) -> bool {
        if at_ms <= 0 {
            return false;
        }
        let k = key.to_ascii_lowercase();
        let Some(c) = self.contacts.get_mut(&k) else {
            return false;
        };
        if c.last_heard_at.unwrap_or(0) >= at_ms {
            return false;
        }
        c.last_heard_at = Some(at_ms);
        true
    }

    fn upsert_contact(&mut self, rec: ContactRecord, out: &mut Vec<SessionEffect>) {
        self.upsert_contact_at(rec, 0, out);
    }

    fn upsert_contact_at(
        &mut self,
        mut rec: ContactRecord,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let key = rec.public_key.to_ascii_lowercase();
        let name = rec.name.clone();
        let prev_heard = self.contacts.get(&key).and_then(|c| c.last_heard_at);
        let prev_last_mod = self.contacts.get(&key).map(|c| c.last_mod);
        let pending_heard = self.pending_heard_at.remove(&key);
        let mod_advanced_heard = if now_ms > 0 {
            match prev_last_mod {
                Some(prev_lm) if rec.last_mod > prev_lm => {
                    Some((i64::from(rec.last_mod) * 1000).min(now_ms))
                }
                _ => None,
            }
        } else {
            None
        };
        rec.last_heard_at = [rec.last_heard_at, prev_heard, pending_heard, mod_advanced_heard]
            .into_iter()
            .flatten()
            .filter(|&t| t > 0)
            .max();
        if rec.path_since.is_none() {
            if rec.out_path_len == 0xFF {
                rec.path_since = None;
            } else if let Some(prev) = self.contacts.get(&key) {
                let same_route = route_signature(prev.out_path_len, &prev.out_path)
                    == route_signature(rec.out_path_len, &rec.out_path);
                rec.path_since = if same_route {
                    prev.path_since.or(if now_ms > 0 { Some(now_ms) } else { None })
                } else if now_ms > 0 {
                    Some(now_ms)
                } else {
                    prev.path_since
                };
            } else if now_ms > 0 {
                rec.path_since = Some(now_ms);
            }
        }
        let prev_was_flood = self
            .contacts
            .get(&key)
            .map(|c| c.out_path_len == 0xFF)
            .unwrap_or(true);
        let now_direct = rec.out_path_len != 0xFF;
        self.contacts.insert(key.clone(), rec);
        self.removed_contacts.remove(&key);
        self.reconcile_prefix_conversation(&key, &name, out);
        if prev_was_flood && now_direct && now_ms > 0 && key.len() >= PUB_KEY_PREFIX_SIZE * 2 {
            let prefix = key[..PUB_KEY_PREFIX_SIZE * 2].to_string();
            self.wake_peer_data_queue(&prefix, now_ms, out);
        }
    }

    fn reconcile_prefix_conversation(
        &mut self,
        full_key_hex: &str,
        name: &str,
        out: &mut Vec<SessionEffect>,
    ) {
        let prefix_len = PUB_KEY_PREFIX_SIZE * 2;
        if full_key_hex.len() < prefix_len {
            return;
        }
        let prefix_conv = prefix_conversation(&full_key_hex[..prefix_len]);
        let full_conv = contact_conversation(full_key_hex);
        let mut skipped_duplicates: u32 = 0;
        self.incoming_fingerprints.remove(&prefix_conv);
        if let Some(orphaned) = self.messages.remove(&prefix_conv) {
            out.push(SessionEffect::ConversationCleared {
                conversation: prefix_conv.clone(),
            });
            let target = self.messages.entry(full_conv.clone()).or_default();
            let target_fps = self.incoming_fingerprints.entry(full_conv.clone()).or_default();
            for mut msg in orphaned {
                let fp = incoming_message_fingerprint(&full_conv, &msg);
                let is_dup = fp.is_some_and(|k| target_fps.contains(&k))
                    && target.iter().rev().any(|existing| {
                        existing.timestamp == msg.timestamp
                            && existing.direction == MessageDirection::In
                            && existing.room_author_prefix == msg.room_author_prefix
                            && existing.text == msg.text
                    });
                if is_dup {
                    skipped_duplicates = skipped_duplicates.saturating_add(1);
                    continue;
                }
                msg.conversation = full_conv.clone();
                if msg.direction == MessageDirection::In
                    && msg.room_author_prefix.is_none()
                    && !name.is_empty()
                {
                    msg.sender_name = Some(name.to_string());
                }
                if let Some(k) = fp {
                    target_fps.insert(k);
                }
                out.push(SessionEffect::MessageAdded {
                    message: msg.clone(),
                });
                target.push(msg);
            }
            target.sort_by_key(|m| (m.received_at, m.timestamp));
        }
        if let Some(count) = self.unread.remove(&prefix_conv) {
            out.push(SessionEffect::UnreadChanged {
                conversation: prefix_conv.clone(),
                count: 0,
            });
            let migrated = count.saturating_sub(skipped_duplicates);
            if migrated > 0 {
                let next_count = {
                    let e = self.unread.entry(full_conv.clone()).or_insert(0);
                    *e += migrated;
                    *e
                };
                out.push(SessionEffect::UnreadChanged {
                    conversation: full_conv.clone(),
                    count: next_count,
                });
            }
        }
        if self.focused.as_deref() == Some(prefix_conv.as_str()) {
            self.focused = Some(full_conv);
        }
    }

    fn track_radio_text(&mut self, id: &str, conversation: &str, cmd: Vec<u8>, now_ms: i64) -> Vec<u8> {
        // A v1/v2 phone passes the radio's features through but cannot match
        // the SENT/OK reply to the tracked command. Use legacy text on that link.
        if self.peer.is_some() && self.peer_version < TX_QUEUE_RELAY_VERSION {
            return cmd;
        }
        // Queue tracking is versioned independently of the older MCRS capability bits.
        if self.client.is_none() || !self.mcrs.as_ref().is_some_and(|info| {
            info.version >= 4 && info.role == ROLE_COMPANION
                && info.feature_version(FEAT_TX_QUEUE) == Some(1)
        }) {
            return cmd;
        }
        self.radio_queue_sequence = self.radio_queue_sequence.wrapping_add(1);
        let token = ((now_ms as u64 ^ (now_ms as u64 >> 32)) as u32)
            .wrapping_mul(2654435761)
            .wrapping_add(self.radio_queue_sequence) | 0x80000000;
        self.radio_queued_text.insert(id.into(), RadioQueuedText {
            conversation: conversation.into(), token, deadline: now_ms.saturating_add(70_000),
            completion: None,
        });
        let mut wrapped = vec![CMD_MCRS, SUB_TX_QUEUE_SEND];
        wrapped.extend_from_slice(&token.to_le_bytes());
        wrapped.extend_from_slice(&cmd);
        wrapped
    }

    fn fail_radio_queue(&mut self, id: &str, reason: &str, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if let Some(wait) = self.radio_queued_text.remove(id) {
            let mut failed = false;
            if let Some(msg) = self.messages.get_mut(&wait.conversation)
                .and_then(|list| list.iter_mut().rev().find(|msg| msg.id == id))
            {
                if msg.status != MessageStatus::Delivered
                    && !(msg.status == MessageStatus::Sent && !msg.echoes.is_empty())
                {
                    msg.status = MessageStatus::Failed;
                    msg.error = Some(reason.into());
                    msg.next_retry_at = None;
                    msg.max_attempts = u32::from(msg.attempt) + 1;
                    out.push(SessionEffect::MessageUpdated { message: msg.clone() });
                    out.push(SessionEffect::StateChanged);
                    failed = true;
                }
            }
            if failed {
                if let Some(tid) = self.msg_retry_timers.remove(id) {
                    self.cancel_timer_id(tid, out);
                }
                let mut rcmds = Vec::new();
                self.routing_engine.on_message_status(
                    &wait.conversation,
                    id,
                    MessageStatus::Failed,
                    false,
                    now_ms,
                    &mut rcmds,
                );
                self.apply_routing_cmds(rcmds, now_ms, out);
            }
        }
    }

    fn resolve_disconnected_radio_queue(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let ids: Vec<_> = self.radio_queued_text.keys().cloned().collect();
        for id in ids {
            self.fail_radio_queue(&id, "Радио отключилось: статус передачи неизвестен", now_ms, out);
        }
    }

    fn mark_message_failed(
        &mut self,
        conversation: &str,
        message_id: &str,
        error: String,
    ) -> Option<MessageRecord> {
        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.iter_mut().rev().find(|m| m.id == message_id) {
                msg.status = MessageStatus::Failed;
                msg.error = Some(error);
                return Some(msg.clone());
            }
        }
        None
    }

    // ---- Built-in Routing Engine API ----

    fn with_routing_engine<F>(&mut self, f: F) -> Vec<RoutingCmd>
    where
        F: FnOnce(&mut RoutingEngine, &RoutingCtx<'_>, &mut Vec<RoutingCmd>),
    {
        let mut cmds = Vec::new();
        let ctx = RoutingCtx {
            status: self.status,
            self_info: self.self_info.as_ref(),
            path_hash_mode: self.device_info.as_ref().and_then(|d| d.path_hash_mode),
            contacts: &self.contacts,
            routing: &self.routing,
            node_neighbours: &self.node_neighbours,
            node_neighbours_meta: &self.node_neighbours_meta,
            advert_paths: &self.advert_paths,
        };
        f(&mut self.routing_engine, &ctx, &mut cmds);
        cmds
    }

    fn routing_ctx(&self) -> RoutingCtx<'_> {
        RoutingCtx {
            status: self.status,
            self_info: self.self_info.as_ref(),
            path_hash_mode: self.device_info.as_ref().and_then(|d| d.path_hash_mode),
            contacts: &self.contacts,
            routing: &self.routing,
            node_neighbours: &self.node_neighbours,
            node_neighbours_meta: &self.node_neighbours_meta,
            advert_paths: &self.advert_paths,
        }
    }

    fn apply_routing_cmds(
        &mut self,
        cmds: Vec<RoutingCmd>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let mut emitted_routing_changed = false;
        for cmd in cmds {
            match cmd {
                RoutingCmd::SendTrace {
                    tag,
                    path_bytes,
                    flags,
                } => {
                    out.extend(self.send_trace_path_tagged(tag, &path_bytes, flags, now_ms));
                }
                RoutingCmd::SendPathDiscovery { key } => {
                    out.extend(self.send_path_discovery(&key, now_ms));
                }
                RoutingCmd::GetAdvertPath { key } => {
                    out.extend(self.get_advert_path(&key, now_ms));
                }
                RoutingCmd::SendNeighboursReq { key, count, offset } => {
                    // A partial list may come from the strongest/weakest/oldest tab.
                    // Continue in its wire order: offsets are meaningless across sorts.
                    let order = self.node_neighbours_meta.get(&key).map_or(0, |m| m.order);
                    out.extend(self.send_neighbours_req_ordered(&key, count, offset, order, now_ms));
                }
                RoutingCmd::SendDirectMessage { key, text } => {
                    let effs = self.send_direct(&key, &text, now_ms);
                    for e in &effs {
                        if let SessionEffect::MessageAdded { message } = e {
                            self.routing_engine
                                .bind_message_ping_id(&key, message.id.clone());
                            let mut prog = Vec::new();
                            self.routing_engine.on_message_retry_progress(
                                &message.conversation,
                                &message.id,
                                u32::from(message.attempt) + 1,
                                message.max_attempts.max(1),
                                &mut prog,
                            );
                            self.apply_routing_cmds(prog, now_ms, out);
                            let more = u32::from(message.attempt) + 1 < message.max_attempts;
                            if matches!(
                                message.status,
                                MessageStatus::Delivered | MessageStatus::Failed
                            ) {
                                let mut follow = Vec::new();
                                self.routing_engine.on_message_status(
                                    &message.conversation,
                                    &message.id,
                                    message.status,
                                    more,
                                    now_ms,
                                    &mut follow,
                                );
                                self.apply_routing_cmds(follow, now_ms, out);
                            }
                        }
                    }
                    out.extend(effs);
                }
                RoutingCmd::SetContactRoute {
                    key,
                    out_path_len,
                    out_path_hex,
                    learned_at,
                } => {
                    out.extend(self.set_contact_route(
                        &key,
                        out_path_len,
                        &out_path_hex,
                        learned_at,
                        now_ms,
                    ));
                }
                RoutingCmd::ResetContactPath { key } => {
                    out.extend(self.reset_contact_path(&key, now_ms));
                }
                RoutingCmd::UseLearnedRoutes { key } => {
                    out.extend(self.use_learned_routes(&key, now_ms));
                }
                RoutingCmd::SetTimer { token, millis } => {
                    if let Some(prev_tid) = self.routing_timers.remove(&token) {
                        self.cancel_timer_id(prev_tid, out);
                    }
                    let tid = self.alloc_timer(
                        TimerTarget::Routing {
                            token: token.clone(),
                        },
                        millis,
                        out,
                    );
                    self.routing_timers.insert(token, tid);
                }
                RoutingCmd::CancelTimer { token } => {
                    if let Some(prev_tid) = self.routing_timers.remove(&token) {
                        self.cancel_timer_id(prev_tid, out);
                    }
                }
                RoutingCmd::EmitRoutingChanged => {
                    if !emitted_routing_changed {
                        emitted_routing_changed = true;
                        out.push(SessionEffect::RoutingChanged);
                    }
                }
                RoutingCmd::PersistLinkBook { radio_key } => {
                    out.push(SessionEffect::LinkBookPersist { radio_key });
                }
            }
        }
    }

    pub fn routing_snapshot(&self) -> &RoutingUiSnapshot {
        &self.routing_engine.state
    }

    pub fn routing_stats(&self) -> RoutingStats {
        self.routing_engine.stats()
    }

    pub fn routing_overlay(
        &self,
        selected_profile_key: Option<&str>,
        now_ms: i64,
        ru: bool,
    ) -> MapOverlay {
        let ctx = self.routing_ctx();
        self.routing_engine
            .compute_overlay(&ctx, selected_profile_key, now_ms, ru)
    }

    pub fn routing_relay_choices(
        &self,
        prev: &str,
        target: &str,
        taken: &[String],
        query: &str,
        size_bytes: usize,
        now_ms: i64,
    ) -> RelayChoices {
        let ctx = self.routing_ctx();
        self.routing_engine
            .compute_relay_choices(&ctx, prev, target, taken, query, size_bytes, now_ms)
    }

    pub fn routing_neighbour_rows(
        &self,
        hub_key: &str,
        now_ms: i64,
        order: NeighbourSort,
    ) -> Vec<NeighbourRow> {
        let ctx = self.routing_ctx();
        self.routing_engine
            .compute_neighbour_rows(&ctx, hub_key, now_ms, order)
    }

    pub fn routing_load_link_book(&mut self, radio_key: String, raw_json: &str, now_ms: i64) {
        self.routing_engine
            .load_link_book(radio_key, raw_json, now_ms);
    }

    pub fn routing_export_link_book(&mut self, now_ms: i64) -> Option<(String, String)> {
        self.routing_engine.export_link_book(now_ms)
    }

    pub fn routing_open_route(
        &mut self,
        key: &str,
        draft: Option<Vec<String>>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.open_route(key, draft, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_edit_route(
        &mut self,
        key: &str,
        draft: Vec<String>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.edit_route(key, draft, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_cancel_route_edit(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.cancel_route_edit(&mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_open_span(
        &mut self,
        from: &str,
        to: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.open_span(from, to, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_open_neighbours(
        &mut self,
        key: &str,
        link: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.open_neighbours(ctx, key, link, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_set_neighbour_link(
        &mut self,
        link: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.set_neighbour_link(link, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_set_neighbour_filter(
        &mut self,
        filter: NeighbourFilter,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.set_neighbour_filter(filter, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_set_neighbour_sort(
        &mut self,
        sort: NeighbourSort,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.set_neighbour_sort(sort, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_close_tool(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.close_tool(&mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_close_all_tools(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.close_all_tools(&mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_set_route(
        &mut self,
        key: &str,
        hashes: &[String],
        learned_at: Option<i64>,
        now_ms: i64,
    ) -> (bool, Vec<SessionEffect>) {
        let mut out = Vec::new();
        let mut ok = false;
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            ok = eng.set_route(ctx, key, hashes, learned_at, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        (ok, out)
    }

    pub fn routing_forget_route(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.forget_route(key, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_set_way(
        &mut self,
        key: &str,
        way: PingWay,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.set_way(key, way, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_forget_way(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.forget_way(key, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_stop_ping(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.stop_ping(key, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_clear_ping(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.clear_ping(key, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_settle_ping(
        &mut self,
        key: &str,
        relays: &[String],
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.settle_ping(key, relays, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_settle_direct(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.settle_direct(key, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_ping_once(
        &mut self,
        key: &str,
        direct: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.ping_once(ctx, key, direct, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_ping(
        &mut self,
        key: &str,
        via: Option<Vec<String>>,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.ping(ctx, key, via, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_find_way_round(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.find_way_round(ctx, key, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_keep_looking(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.keep_looking(ctx, key, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_undo_found(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.undo_found(ctx, key, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_discover(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.discover(ctx, key, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_undo_discovery(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.undo_discovery(ctx, key, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_forget_discovery(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine.forget_discovery(key, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_ping_by_message(&mut self, key: &str, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let mut cmds = Vec::new();
        self.routing_engine
            .ping_by_message(key, now_ms, &mut cmds);
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    pub fn routing_fetch_all_neighbours(
        &mut self,
        key: &str,
        force: bool,
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let cmds = self.with_routing_engine(|eng, ctx, cmds| {
            eng.fetch_all_neighbours(ctx, key, force, now_ms, cmds);
        });
        self.apply_routing_cmds(cmds, now_ms, &mut out);
        out
    }

    // ---- shared-radio peer protocol (`PEER`, `PUSH_MIRROR`, read marks) ----

    pub fn peer_side(&self) -> Option<PeerSide> {
        self.peer
    }

    /// Sends a `PEER_ENTRY` frame (`s:<setting>` or `r:<conv>`) to the other app sharing the radio.
    pub fn tell_peer(&mut self, key: &str, value: &[u8], now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        self.send_peer_entry(key, value, now_ms, &mut out);
        out
    }

    /// Has this relay handed us anything not yet covered by a durable save?
    pub fn peer_save_pending(&self) -> bool {
        self.peer_keeping.as_ref().is_some_and(|k| {
            k.taken > k.told || k.mirrors > k.mirrors_told || k.meta > k.meta_told
        })
    }

    /// Reports durably saved inbox messages, mirrors, and per-message meta entries
    /// to the phone's relay (`PEER_SAVED`), called right after SQLite commits pending writes.
    pub fn ack_peer_saved(&mut self, now_ms: i64) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        let Some(keeping) = self.peer_keeping.as_mut() else {
            return out;
        };
        if keeping.taken <= keeping.told
            && keeping.mirrors <= keeping.mirrors_told
            && keeping.meta <= keeping.meta_told
        {
            return out;
        }
        let taken = keeping.taken;
        let mirrors = keeping.mirrors;
        let meta = keeping.meta;
        keeping.told = taken;
        keeping.mirrors_told = mirrors;
        keeping.meta_told = meta;
        if let Some(client) = self.client.as_mut() {
            let (_, effs) = client.enqueue_tell(peer_saved_meta(taken, mirrors, meta));
            self.translate_client_effects(effs, now_ms, &mut out);
        }
        out
    }

    fn start_keeping(&mut self, version: u8, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if version < KEEP_VERSION || self.peer_keeping.is_some() {
            return;
        }
        let Some(client) = self.client.as_mut() else {
            return;
        };
        self.peer_keeping = Some(PeerKeeping::default());
        let (_, effs) = client.enqueue_tell(peer_keep());
        self.translate_client_effects(effs, now_ms, out);
    }

    fn note_peer_taken(&mut self) {
        if let Some(keeping) = self.peer_keeping.as_mut() {
            keeping.taken = keeping.taken.saturating_add(1);
        }
    }

    fn note_peer_mirror(&mut self) {
        if let Some(keeping) = self.peer_keeping.as_mut() {
            keeping.mirrors = keeping.mirrors.saturating_add(1);
        }
    }

    fn note_peer_meta(&mut self) {
        if let Some(keeping) = self.peer_keeping.as_mut() {
            keeping.meta = keeping.meta.saturating_add(1);
        }
    }

    fn maybe_emit_peer_ready(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        if self.peer.is_none() || self.peer_ready_emitted || self.status != SessionStatus::Ready {
            return;
        }
        self.peer_ready_emitted = true;
        self.tell_marks(now_ms, out);
        out.push(SessionEffect::PeerReady);
    }

    fn send_peer_entry(
        &mut self,
        key: &str,
        value: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        if self.peer.is_none() || self.client.is_none() {
            return false;
        }
        let frame = match peer_entry(key, value) {
            Ok(f) => f,
            Err(err) => {
                out.push(SessionEffect::Log {
                    line: format!("peer entry \"{key}\": {err}"),
                });
                return false;
            }
        };
        if frame.len() > MAX_FRAME_SIZE {
            out.push(SessionEffect::Log {
                line: format!(
                    "\"{key}\" is {} bytes, too long to hand the other app",
                    frame.len()
                ),
            });
            return false;
        }
        if let Some(client) = self.client.as_mut() {
            let (_, effs) = client.enqueue_tell(frame);
            self.translate_client_effects(effs, now_ms, out);
            return true;
        }
        false
    }

    fn read_through(&self, conversation: &str) -> Option<ReadMark> {
        let list = self.messages.get(conversation)?;
        let counted: Vec<&MessageRecord> = list
            .iter()
            .filter(|m| m.direction == MessageDirection::In)
            .collect();
        if counted.is_empty() {
            return None;
        }
        let unread = *self.unread.get(conversation).unwrap_or(&0) as usize;
        if unread >= counted.len() {
            return None;
        }
        let read = counted[counted.len() - 1 - unread];
        Some(ReadMark {
            timestamp: read.timestamp,
            hash: text_hash(&read.text),
        })
    }

    fn mark_later(&mut self, conversation: &str, out: &mut Vec<SessionEffect>) {
        if self.peer.is_none() {
            return;
        }
        if let Some(prev) = self.mark_timers.remove(conversation) {
            self.cancel_timer_id(prev, out);
        }
        let tid = self.alloc_timer(
            TimerTarget::ReadMark {
                conversation: conversation.to_string(),
            },
            MARK_DELAY_MS,
            out,
        );
        self.mark_timers.insert(conversation.to_string(), tid);
    }

    fn tell_mark(&mut self, conversation: &str, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let Some(mark) = self.read_through(conversation) else {
            return;
        };
        let said = format!("{}:{}", mark.timestamp, mark.hash);
        if self.marks_told.get(conversation).map(String::as_str) == Some(said.as_str()) {
            return;
        }
        let key = format!("{READ_MARK_PREFIX}{conversation}");
        let val = read_mark_value(mark);
        if self.send_peer_entry(&key, &val, now_ms, out) {
            self.marks_told.insert(conversation.to_string(), said);
        }
    }

    fn tell_marks(&mut self, now_ms: i64, out: &mut Vec<SessionEffect>) {
        let convs: Vec<String> = self
            .messages
            .iter()
            .filter(|(_, list)| list.iter().any(|m| m.direction == MessageDirection::In))
            .map(|(k, _)| k.clone())
            .collect();
        for conv in convs {
            self.tell_mark(&conv, now_ms, out);
        }
    }

    fn take_peer_entry(
        &mut self,
        key: &str,
        value: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if is_meta_entry_key(key) {
            self.note_peer_meta();
        }
        if let Some(conv) = key.strip_prefix(READ_MARK_PREFIX) {
            if let Some(mark) = read_mark_of(value) {
                self.take_read_mark(conv, mark, now_ms, out);
            }
            return;
        }
        if key.starts_with(ECHO_PREFIX) {
            if let (Some(parsed), Some(echoes)) = (parse_echo_key(key), echoes_of(value)) {
                self.take_peer_echoes(key, parsed, echoes, now_ms, out);
            }
            return;
        }
        if key.starts_with(DELIVERY_PREFIX) {
            if let (Some(parsed), Some(delivery)) = (parse_delivery_key(key), delivery_of(value)) {
                self.take_peer_delivery(key, parsed, delivery, now_ms, out);
            }
            return;
        }
        out.push(SessionEffect::PeerEntry {
            key: key.to_string(),
            value: value.to_vec(),
        });
    }

    fn schedule_echo_share(
        &mut self,
        conversation: &str,
        message_id: &str,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.peer.is_none() || self.client.is_none() {
            return;
        }
        if let Some(prev) = self.echo_share_timers.remove(message_id) {
            self.cancel_timer_id(prev, out);
        }
        let tid = self.alloc_timer(
            TimerTarget::EchoShare {
                conversation: conversation.to_string(),
                message_id: message_id.to_string(),
            },
            ECHO_SHARE_DELAY_MS,
            out,
        );
        self.echo_share_timers.insert(message_id.to_string(), tid);
    }

    fn tell_echoes(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.peer.is_none() || self.client.is_none() {
            return;
        }
        let Some((outgoing, timestamp, hash, peer_echoes)) = self
            .messages
            .get(conversation)
            .and_then(|list| list.iter().rev().find(|m| m.id == message_id))
            .filter(|m| !m.echoes.is_empty())
            .map(|m| {
                let list = m
                    .echoes
                    .iter()
                    .map(|e| PeerEcho {
                        path: e.path.clone(),
                        snr: e.snr,
                    })
                    .collect::<Vec<_>>();
                (
                    m.direction == MessageDirection::Out,
                    m.timestamp,
                    text_hash(&m.text),
                    list,
                )
            })
        else {
            return;
        };
        let key = echo_entry_key(outgoing, conversation, timestamp, hash);
        let value = echo_entry_value(&peer_echoes, peer_entry_max_value_len(&key));
        if value.is_empty() {
            return;
        }
        self.send_peer_entry(&key, &value, now_ms, out);
    }

    fn tell_delivery(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.peer.is_none() || self.client.is_none() || conversation.starts_with("ch:") {
            return;
        }
        let Some((timestamp, hash, delivery)) = self
            .messages
            .get(conversation)
            .and_then(|list| list.iter().rev().find(|m| m.id == message_id))
            .filter(|m| {
                m.direction == MessageDirection::Out && m.status == MessageStatus::Delivered
            })
            .map(|m| {
                let route = m.route_hex.as_deref().map(|s| {
                    let trimmed = s.trim();
                    if trimmed.is_empty() {
                        Vec::new()
                    } else {
                        trimmed
                            .split_whitespace()
                            .map(|h| h.to_ascii_lowercase())
                            .collect()
                    }
                });
                (
                    m.timestamp,
                    text_hash(&m.text),
                    PeerDelivery {
                        delivered: true,
                        flood: m.flood,
                        round_trip_ms: m.round_trip_ms,
                        route,
                    },
                )
            })
        else {
            return;
        };
        let key = delivery_entry_key(conversation, timestamp, hash);
        let value = delivery_entry_value(&delivery);
        self.send_peer_entry(&key, &value, now_ms, out);
    }

    fn find_matching_message(
        &self,
        conv_short: &str,
        outgoing: bool,
        timestamp: u32,
        hash: u32,
    ) -> Option<(String, usize)> {
        let dir = if outgoing {
            MessageDirection::Out
        } else {
            MessageDirection::In
        };
        let matches_msg = |m: &MessageRecord| {
            m.direction == dir
                && text_hash(&m.text) == hash
                && (m.timestamp.abs_diff(timestamp) <= 2 || m.past_stamps.contains(&timestamp))
        };
        if conv_short.starts_with("ch:") {
            let list = self.messages.get(conv_short)?;
            let idx = list.iter().rposition(matches_msg)?;
            return Some((conv_short.to_string(), idx));
        }
        for (conv, list) in &self.messages {
            if !conv_matches_short(conv, conv_short) {
                continue;
            }
            if let Some(idx) = list.iter().rposition(matches_msg) {
                return Some((conv.clone(), idx));
            }
        }
        None
    }

    fn resolve_echo_by_name(&self, path: &[String]) -> Option<String> {
        path.last().and_then(|hop| {
            let hl = hop.to_ascii_lowercase();
            let mut matches = self
                .contacts
                .values()
                .filter(|c| c.public_key.starts_with(&hl) && !c.name.is_empty());
            let first = matches.next()?;
            if matches.next().is_none() {
                Some(first.name.clone())
            } else {
                None
            }
        })
    }

    fn take_peer_echoes(
        &mut self,
        raw_key: &str,
        key: PeerEchoKey,
        echoes: Vec<PeerEcho>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some((conv, idx)) =
            self.find_matching_message(&key.conversation, key.outgoing, key.timestamp, key.hash)
        else {
            self.pending_echoes.retain(|_, p| p.until_ms >= now_ms);
            if let Some(existing) = self.pending_echoes.get_mut(raw_key) {
                for echo in echoes {
                    let dk = echo.path.join(",");
                    if !existing.echoes.iter().any(|e| e.path.join(",") == dk) {
                        existing.echoes.push(echo);
                    }
                }
                existing.until_ms = now_ms + PENDING_MARK_MS;
            } else {
                if self.pending_echoes.len() >= PENDING_META_LIMIT {
                    if let Some(oldest) = self
                        .pending_echoes
                        .iter()
                        .min_by_key(|(_, p)| p.until_ms)
                        .map(|(k, _)| k.clone())
                    {
                        self.pending_echoes.remove(&oldest);
                    }
                }
                self.pending_echoes.insert(
                    raw_key.to_string(),
                    PendingPeerEcho {
                        key,
                        echoes,
                        until_ms: now_ms + PENDING_MARK_MS,
                    },
                );
            }
            return;
        };
        self.pending_echoes.remove(raw_key);
        self.apply_peer_echoes_to(&conv, idx, &echoes, out);
    }

    fn apply_peer_echoes_to(
        &mut self,
        conversation: &str,
        index: usize,
        echoes: &[PeerEcho],
        out: &mut Vec<SessionEffect>,
    ) {
        let resolved: Vec<(&PeerEcho, Option<String>)> = echoes
            .iter()
            .map(|e| (e, self.resolve_echo_by_name(&e.path)))
            .collect();
        let mut cancel_silence: Option<String> = None;
        let mut cancel_retry: Option<String> = None;
        let mut cancel_share: Option<String> = None;
        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.get_mut(index) {
                let mut changed = false;
                for (echo, by_name) in resolved {
                    let dedup_key = echo.path.join(",");
                    if msg.echoes.iter().any(|e| e.path.join(",") == dedup_key) {
                        continue;
                    }
                    msg.echoes.push(MessageEchoRecord {
                        snr: echo.snr,
                        hops: echo.path.len(),
                        path_hex: echo.path.join(""),
                        path: echo.path.clone(),
                        by_name,
                    });
                    changed = true;
                }
                if msg.direction == MessageDirection::Out
                    && msg.echoes.iter().any(|e| !e.path.is_empty())
                {
                    cancel_silence = Some(msg.id.clone());
                    if msg.status == MessageStatus::Unheard
                        || (msg.status == MessageStatus::Sending
                            && self.radio_queued_text.contains_key(&msg.id))
                    {
                        msg.status = MessageStatus::Sent;
                        changed = true;
                    }
                    if msg.next_retry_at.is_some() {
                        msg.next_retry_at = None;
                        cancel_retry = Some(msg.id.clone());
                        changed = true;
                    }
                }
                // Avoid sending a redundant echo frame right back if the peer already has everything we do.
                if self.echo_share_timers.contains_key(&msg.id)
                    && msg
                        .echoes
                        .iter()
                        .all(|mine| echoes.iter().any(|theirs| theirs.path == mine.path))
                {
                    cancel_share = Some(msg.id.clone());
                }
                if changed {
                    out.push(SessionEffect::MessageUpdated {
                        message: msg.clone(),
                    });
                    out.push(SessionEffect::StateChanged);
                }
            }
        }
        if let Some(id) = cancel_silence {
            if let Some(tid) = self.msg_silence_timers.remove(&id) {
                self.cancel_timer_id(tid, out);
            }
        }
        if let Some(id) = cancel_retry {
            if let Some(tid) = self.msg_retry_timers.remove(&id) {
                self.cancel_timer_id(tid, out);
            }
        }
        if let Some(id) = cancel_share {
            if let Some(tid) = self.echo_share_timers.remove(&id) {
                self.cancel_timer_id(tid, out);
            }
        }
    }

    fn take_peer_delivery(
        &mut self,
        raw_key: &str,
        key: PeerDeliveryKey,
        delivery: PeerDelivery,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some((conv, idx)) =
            self.find_matching_message(&key.conversation, true, key.timestamp, key.hash)
        else {
            self.pending_deliveries.retain(|_, p| p.until_ms >= now_ms);
            if self.pending_deliveries.len() >= PENDING_META_LIMIT
                && !self.pending_deliveries.contains_key(raw_key)
            {
                if let Some(oldest) = self
                    .pending_deliveries
                    .iter()
                    .min_by_key(|(_, p)| p.until_ms)
                    .map(|(k, _)| k.clone())
                {
                    self.pending_deliveries.remove(&oldest);
                }
            }
            self.pending_deliveries.insert(
                raw_key.to_string(),
                PendingPeerDelivery {
                    key,
                    delivery,
                    until_ms: now_ms + PENDING_MARK_MS,
                },
            );
            return;
        };
        self.pending_deliveries.remove(raw_key);
        self.apply_peer_delivery_to(&conv, idx, &delivery, now_ms, out);
    }

    fn apply_peer_delivery_to(
        &mut self,
        conversation: &str,
        index: usize,
        delivery: &PeerDelivery,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let mut cancel_id: Option<String> = None;
        let mut delivered_ts: Option<u32> = None;
        if let Some(list) = self.messages.get_mut(conversation) {
            if let Some(msg) = list.get_mut(index) {
                if msg.direction != MessageDirection::Out {
                    return;
                }
                let mut changed = false;
                if delivery.delivered {
                    if msg.status != MessageStatus::Delivered {
                        msg.status = MessageStatus::Delivered;
                        msg.next_retry_at = None;
                        msg.error = None;
                        cancel_id = Some(msg.id.clone());
                        changed = true;
                    }
                    if msg.round_trip_ms.is_none() && delivery.round_trip_ms.is_some() {
                        msg.round_trip_ms = delivery.round_trip_ms;
                        changed = true;
                    }
                    delivered_ts = Some(msg.timestamp);
                }
                if delivery.flood && !msg.flood {
                    msg.flood = true;
                    changed = true;
                }
                if msg.route_hex.is_none() {
                    if let Some(ref route) = delivery.route {
                        msg.route_hex = Some(route.join(" "));
                        changed = true;
                    }
                }
                if changed {
                    out.push(SessionEffect::MessageUpdated {
                        message: msg.clone(),
                    });
                    out.push(SessionEffect::StateChanged);
                }
            }
        }
        if let Some(id) = cancel_id {
            if let Some(tid) = self.msg_ack_timers.remove(&id) {
                self.cancel_timer_id(tid, out);
            }
            if let Some(tid) = self.msg_retry_timers.remove(&id) {
                self.cancel_timer_id(tid, out);
            }
        }
        if let (Some(ts), Some(key)) = (delivered_ts, conversation.strip_prefix("c:")) {
            let heard_at = if now_ms > 0 {
                (i64::from(ts) * 1000).min(now_ms)
            } else {
                i64::from(ts) * 1000
            };
            if self.note_heard_from(key, heard_at) {
                out.push(SessionEffect::MetaChanged);
            }
        }
    }

    fn adopt_pending_peer_meta(
        &mut self,
        conversation: &str,
        message_id: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if self.pending_echoes.is_empty() && self.pending_deliveries.is_empty() {
            return;
        }
        self.pending_echoes.retain(|_, p| p.until_ms >= now_ms);
        self.pending_deliveries.retain(|_, p| p.until_ms >= now_ms);
        let Some((idx, outgoing, timestamp, past_stamps, hash)) = self
            .messages
            .get(conversation)
            .and_then(|list| {
                list.iter()
                    .enumerate()
                    .rev()
                    .find(|(_, m)| m.id == message_id)
            })
            .map(|(i, m)| {
                (
                    i,
                    m.direction == MessageDirection::Out,
                    m.timestamp,
                    m.past_stamps.clone(),
                    text_hash(&m.text),
                )
            })
        else {
            return;
        };
        let matching_echo_keys: Vec<String> = self
            .pending_echoes
            .iter()
            .filter(|(_, p)| {
                p.key.outgoing == outgoing
                    && p.key.hash == hash
                    && conv_matches_short(conversation, &p.key.conversation)
                    && (timestamp.abs_diff(p.key.timestamp) <= 2
                        || past_stamps.contains(&p.key.timestamp))
            })
            .map(|(k, _)| k.clone())
            .collect();
        for k in matching_echo_keys {
            if let Some(pending) = self.pending_echoes.remove(&k) {
                self.apply_peer_echoes_to(conversation, idx, &pending.echoes, out);
            }
        }
        if outgoing {
            let matching_delivery_keys: Vec<String> = self
                .pending_deliveries
                .iter()
                .filter(|(_, p)| {
                    p.key.hash == hash
                        && conv_matches_short(conversation, &p.key.conversation)
                        && (timestamp.abs_diff(p.key.timestamp) <= 2
                            || past_stamps.contains(&p.key.timestamp))
                })
                .map(|(k, _)| k.clone())
                .collect();
            for k in matching_delivery_keys {
                if let Some(pending) = self.pending_deliveries.remove(&k) {
                    self.apply_peer_delivery_to(conversation, idx, &pending.delivery, now_ms, out);
                }
            }
        }
    }

    fn take_read_mark(
        &mut self,
        conversation: &str,
        mark: ReadMark,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let counted_pos = self.messages.get(conversation).and_then(|list| {
            let counted: Vec<&MessageRecord> = list
                .iter()
                .filter(|m| m.direction == MessageDirection::In)
                .collect();
            let at = counted
                .iter()
                .rposition(|m| m.timestamp == mark.timestamp && text_hash(&m.text) == mark.hash)?;
            Some(counted.len() - 1 - at)
        });
        let Some(after) = counted_pos else {
            self.pending_marks.insert(
                conversation.to_string(),
                PendingReadMark {
                    mark,
                    until_ms: now_ms + PENDING_MARK_MS,
                },
            );
            return;
        };
        self.pending_marks.remove(conversation);
        self.marks_told.insert(
            conversation.to_string(),
            format!("{}:{}", mark.timestamp, mark.hash),
        );
        let cur = *self.unread.get(conversation).unwrap_or(&0) as usize;
        if after >= cur {
            return;
        }
        let after_u32 = after as u32;
        if after_u32 > 0 {
            self.unread.insert(conversation.to_string(), after_u32);
        } else {
            self.unread.remove(conversation);
        }
        out.push(SessionEffect::UnreadChanged {
            conversation: conversation.to_string(),
            count: after_u32,
        });
        out.push(SessionEffect::MetaChanged);
        out.push(SessionEffect::StateChanged);
    }

    fn check_pending_read_mark(
        &mut self,
        conversation: &str,
        timestamp: u32,
        text: &str,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        let Some(&pending) = self.pending_marks.get(conversation) else {
            return;
        };
        if pending.until_ms < now_ms {
            self.pending_marks.remove(conversation);
            return;
        }
        if pending.mark.timestamp == timestamp && pending.mark.hash == text_hash(text) {
            self.pending_marks.remove(conversation);
            self.take_read_mark(conversation, pending.mark, now_ms, out);
        }
    }

    fn handle_mirror(
        &mut self,
        command: &[u8],
        answer: &[u8],
        late: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> bool {
        let mut r = ByteReader::new(command);
        let Ok(code) = r.u8() else {
            return false;
        };
        if code == CMD_MCRS {
            let Ok(sub) = r.u8() else {
                return false;
            };
            if sub != SUB_SEND_PEER_DATA {
                return false;
            }
            if r.skip(1).is_err() {
                return false;
            }
            let Ok(timestamp) = r.u32() else {
                return false;
            };
            let Ok(recipient_prefix) = r.take(PUB_KEY_PREFIX_SIZE) else {
                return false;
            };
            let Ok(app_id) = r.u16() else {
                return false;
            };
            if app_id == 0 {
                return false;
            }
            let payload = r.rest();
            let prefix_hex = to_hex(&recipient_prefix);
            let dedup_key = format!("m:{prefix_hex}:{timestamp}:{app_id}:{}", to_hex(&payload));
            if !self.seen_peer_data.iter().any(|k| k == &dedup_key) {
                self.seen_peer_data.push_back(dedup_key);
                while self.seen_peer_data.len() > MAX_SEEN_PEER_DATA {
                    self.seen_peer_data.pop_front();
                }
                out.push(SessionEffect::PeerDataReceived {
                    packet: PeerDataPacketRecord {
                        sender_prefix: prefix_hex,
                        app_id,
                        payload,
                        timestamp,
                        snr: 0.0,
                        hops: None,
                    },
                });
            }
            return false;
        }
        if code == CMD_SET_CHANNEL {
            let Ok(index) = r.u8() else {
                return false;
            };
            let Ok(name_raw) = r.take(32) else {
                return false;
            };
            let Ok(secret) = r.take(16) else {
                return false;
            };
            let name = from_utf8_nul(&name_raw);
            // A mirrored command can invalidate this link's last read. Re-read the
            // actual slot; the mirrored arguments alone are not authorization to send.
            self.verified_channels.remove(&index);
            if self.messages.get(&channel_conversation(index)).is_some_and(|rows|
                rows.iter().any(|m| m.direction == MessageDirection::Out && m.status == MessageStatus::Queued)
            ) {
                self.request_channel_read(index, now_ms, out);
            }
            self.probed_empty_channels.remove(&index);
            if is_empty_channel(&name, &secret) {
                return self.channels.remove(&index).is_some();
            }
            let secret_hex = to_hex(&secret);
            let next = ChannelRecord {
                index,
                name,
                secret: secret_hex,
            };
            let changed = self.channels.get(&index) != Some(&next);
            self.channels.insert(index, next);
            return changed;
        }
        if code == CMD_SEND_CHANNEL_DATA {
            let Ok(index) = r.u8() else {
                return false;
            };
            self.ensure_channel_fetched(index, now_ms, out);
            let Ok(path_len) = r.u8() else {
                return false;
            };
            if path_len != OUT_PATH_UNKNOWN && r.skip(path_byte_length(path_len)).is_err() {
                return false;
            }
            let Ok(data_type) = r.u16() else {
                return false;
            };
            if data_type != REACTION_DATA_TYPE {
                return false;
            }
            let data = r.rest();
            let Some(reaction) = decode_reaction(&data) else {
                return false;
            };
            let conv = channel_conversation(index);
            let me = self
                .self_info
                .as_ref()
                .map(|s| s.name.clone())
                .unwrap_or_else(|| reaction.by.clone());
            let meta_changed = self.apply_reaction(
                &conv,
                &reaction.target,
                &reaction.emoji,
                &me,
                None,
                reaction.stamp,
                true,
                now_ms,
                out,
            );
            if !late && !reaction.emoji.is_empty() {
                if let Some(msg_id) = self.messages.get(&conv).and_then(|list| {
                    list.iter()
                        .rev()
                        .take(REACTION_REACH)
                        .find(|m| {
                            message_hash(&m.text, m.timestamp).as_slice()
                                == reaction.target.as_slice()
                                || m.past_stamps.iter().any(|&ps| {
                                    message_hash(&m.text, ps).as_slice()
                                        == reaction.target.as_slice()
                                })
                        })
                        .map(|m| m.id.clone())
                }) {
                    self.register_reaction_watch(
                        index,
                        &conv,
                        &msg_id,
                        &reaction.emoji,
                        &data,
                        now_ms,
                    );
                }
            }
            return meta_changed;
        }
        if code != CMD_SEND_TXT_MSG && code != CMD_SEND_CHANNEL_TXT_MSG {
            return false;
        }
        let Ok(txt_type) = r.u8() else {
            return false;
        };
        if code == CMD_SEND_TXT_MSG && txt_type == TXT_TYPE_CLI_DATA {
            let Ok(_attempt) = r.u8() else {
                return false;
            };
            let Ok(timestamp) = r.u32() else {
                return false;
            };
            let Ok(prefix) = r.take(PUB_KEY_PREFIX_SIZE) else {
                return false;
            };
            let prefix_hex = to_hex(&prefix);
            let person = self
                .contacts
                .values()
                .find(|c| c.public_key.starts_with(&prefix_hex) && c.kind == ADV_TYPE_CHAT)
                .cloned();
            let rest_str = from_utf8_nul(&r.rest());
            if let (Some(contact), Some(dr)) = (person, parse_direct_reaction(&rest_str)) {
                let conv = contact_conversation(&contact.public_key);
                let me = self
                    .self_info
                    .as_ref()
                    .map(|s| s.name.clone())
                    .unwrap_or_default();
                return self.apply_reaction(
                    &conv,
                    &dr.target,
                    &dr.emoji,
                    &me,
                    None,
                    timestamp,
                    true,
                    now_ms,
                    out,
                );
            }
            return false;
        }
        if txt_type != TXT_TYPE_PLAIN {
            return false;
        }
        if code == CMD_SEND_TXT_MSG {
            let Ok(attempt) = r.u8() else {
                return false;
            };
            let Ok(timestamp) = r.u32() else {
                return false;
            };
            let Ok(prefix) = r.take(PUB_KEY_PREFIX_SIZE) else {
                return false;
            };
            let prefix_hex = to_hex(&prefix);
            let Some(contact) = self
                .contacts
                .values()
                .find(|c| c.public_key.starts_with(&prefix_hex))
                .cloned()
            else {
                return false;
            };
            let conv = contact_conversation(&contact.public_key);
            let text = from_utf8_nul(&r.rest());
            let Some((msg_id, _fresh)) =
                self.keep_mirrored(&conv, timestamp, text, attempt, late, now_ms, out)
            else {
                return false;
            };
            if !late {
                let mut armed_wait: Option<u64> = None;
                let route_hex = self.current_route_hex_for(&contact.public_key);
                match decode_frame(answer) {
                    Frame::Sent {
                        flood,
                        ack_tag,
                        est_timeout_ms,
                    } => {
                        if let Some(list) = self.messages.get_mut(&conv) {
                            if let Some(msg) = list.iter_mut().rev().find(|m| m.id == msg_id) {
                                msg.status = MessageStatus::Sent;
                                msg.flood = flood;
                                msg.route_hex = if flood { None } else { route_hex };
                                if ack_tag != 0 {
                                    msg.ack_tag = Some(ack_tag);
                                    record_ack_owner(&mut self.ack_owners, ack_tag, &conv, &msg_id);
                                    armed_wait = Some(
                                        ((est_timeout_ms.max(4_000) as f64) * 1.5).round() as u64,
                                    );
                                }
                                out.push(SessionEffect::MessageUpdated {
                                    message: msg.clone(),
                                });
                            }
                        }
                    }
                    _ => {
                        if let Some(list) = self.messages.get_mut(&conv) {
                            if let Some(msg) = list.iter_mut().rev().find(|m| m.id == msg_id) {
                                msg.status = MessageStatus::Sent;
                                out.push(SessionEffect::MessageUpdated {
                                    message: msg.clone(),
                                });
                            }
                        }
                    }
                }
                if let Some(wait_ms) = armed_wait {
                    if let Some(prev) = self.msg_ack_timers.remove(&msg_id) {
                        self.cancel_timer_id(prev, out);
                    }
                    let tid = self.alloc_timer(
                        TimerTarget::MessageAck {
                            conversation: conv.clone(),
                            message_id: msg_id.clone(),
                        },
                        wait_ms,
                        out,
                    );
                    self.msg_ack_timers.insert(msg_id.clone(), tid);
                }
                self.adopt_pending_peer_meta(&conv, &msg_id, now_ms, out);
            }
            false
        } else {
            let Ok(index) = r.u8() else {
                return false;
            };
            self.ensure_channel_fetched(index, now_ms, out);
            let Ok(timestamp) = r.u32() else {
                return false;
            };
            let conv = channel_conversation(index);
            let text = from_utf8_nul(&r.rest());
            let Some((msg_id, fresh)) =
                self.keep_mirrored(&conv, timestamp, text.clone(), 0, late, now_ms, out)
            else {
                return false;
            };
            if !late {
                // Queue60 mirrors only after TX is confirmed. A relay echo can
                // already be in this peer's short packet history by that time.
                if fresh {
                    if let Some(key) = self.channel_echo_key(index, timestamp, &text) {
                        self.adopt_heard_echoes(&conv, &msg_id, &key, false, now_ms, out);
                    }
                }
                let mut arm_silence = false;
                let sender_name = self
                    .self_info
                    .as_ref()
                    .map(|s| s.name.clone())
                    .unwrap_or_default();
                if let Some(list) = self.messages.get_mut(&conv) {
                    if let Some(msg) = list.iter_mut().rev().find(|m| m.id == msg_id) {
                        msg.status = MessageStatus::Sent;
                        if msg.echoes.is_empty()
                            && !sender_name.is_empty()
                            && relays_audible(&sender_name, &msg.text)
                        {
                            arm_silence = true;
                        }
                        out.push(SessionEffect::MessageUpdated {
                            message: msg.clone(),
                        });
                    }
                }
                if arm_silence {
                    if let Some(prev) = self.msg_silence_timers.remove(&msg_id) {
                        self.cancel_timer_id(prev, out);
                    }
                    let tid = self.alloc_timer(
                        TimerTarget::ChannelSilence {
                            conversation: conv.clone(),
                            message_id: msg_id.clone(),
                        },
                        SILENCE_MS,
                        out,
                    );
                    self.msg_silence_timers.insert(msg_id.clone(), tid);
                }
                self.adopt_pending_peer_meta(&conv, &msg_id, now_ms, out);
            }
            false
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn keep_mirrored(
        &mut self,
        conversation: &str,
        timestamp: u32,
        text: String,
        attempt: u8,
        late: bool,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> Option<(String, bool)> {
        let existing = if let Some(list) = self.messages.get_mut(conversation) {
            let existing_idx = list
                .iter()
                .position(|m| {
                    m.direction == MessageDirection::Out
                        && m.text == text
                        && m.timestamp.abs_diff(timestamp) <= 2
                })
                .or_else(|| {
                    list.iter().rposition(|m| {
                        m.direction == MessageDirection::Out
                            && m.text == text
                            && m.timestamp < timestamp
                            && timestamp - m.timestamp <= MIRRORED_RETRY_S
                            && m.echoes.is_empty()
                            && m.status != MessageStatus::Delivered
                            && m.status != MessageStatus::Sending
                    })
                });
            existing_idx.map(|idx| {
                let msg = &mut list[idx];
                let old_ts = msg.timestamp;
                let again = old_ts != timestamp || attempt > msg.attempt;
                if old_ts != timestamp && !msg.past_stamps.contains(&old_ts) {
                    msg.past_stamps.push(old_ts);
                }
                let msg_id = msg.id.clone();
                if late {
                    if again {
                        msg.timestamp = timestamp;
                        msg.attempt = msg.attempt.max(attempt);
                        msg.error = None;
                        if old_ts != timestamp {
                            msg.sent_at = i64::from(timestamp);
                        }
                        if msg.status != MessageStatus::Delivered {
                            msg.status = MessageStatus::Sent;
                        }
                        out.push(SessionEffect::MessageUpdated {
                            message: msg.clone(),
                        });
                    }
                    return (msg_id, None);
                }
                msg.timestamp = timestamp;
                msg.attempt = msg.attempt.max(attempt);
                msg.error = None;
                msg.ack_tag = None;
                msg.round_trip_ms = None;
                if again {
                    let now_sec = (now_ms / 1000).max(0);
                    msg.sent_at = now_sec.max(i64::from(timestamp));
                }
                out.push(SessionEffect::MessageUpdated {
                    message: msg.clone(),
                });
                (msg_id, Some(old_ts != timestamp))
            })
        } else {
            None
        };
        if let Some((msg_id, live_fresh)) = existing {
            if live_fresh.is_none() {
                self.adopt_pending_peer_meta(conversation, &msg_id, now_ms, out);
            }
            return live_fresh.map(|fresh| (msg_id, fresh));
        }
        let id = self.alloc_msg_id(now_ms);
        let sender_name = self.self_info.as_ref().map(|s| s.name.clone());
        let record = MessageRecord {
            room_author_prefix: None,
            id: id.clone(),
            conversation: conversation.to_string(),
            direction: MessageDirection::Out,
            text,
            sender_name,
            timestamp,
            received_at: now_ms,
            snr: None,
            hops: None,
            status: if late {
                MessageStatus::Sent
            } else {
                MessageStatus::Sending
            },
            ack_tag: None,
            round_trip_ms: None,
            error: None,
            reactions: Vec::new(),
            attempt,
            echoes: Vec::new(),
            route_hex: None,
            flood: conversation.starts_with("ch:"),
            original: None,
            sent_at: i64::from(timestamp),
            max_attempts: 0,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: None,
        };
        self.messages
            .entry(conversation.to_string())
            .or_default()
            .push(record.clone());
        out.push(SessionEffect::MessageAdded { message: record });
        if late {
            self.adopt_pending_peer_meta(conversation, &id, now_ms, out);
            None
        } else {
            Some((id, true))
        }
    }
}

fn conv_matches_short(conversation: &str, short: &str) -> bool {
    if short.starts_with("ch:") {
        return conversation == short;
    }
    let Some(prefix) = short.strip_prefix("c:").or_else(|| short.strip_prefix("p:")) else {
        return conversation == short;
    };
    if prefix.is_empty() {
        return false;
    }
    let low_prefix = prefix.to_ascii_lowercase();
    if let Some(full) = conversation.strip_prefix("c:") {
        return full.to_ascii_lowercase().starts_with(&low_prefix);
    }
    if let Some(p) = conversation.strip_prefix("p:") {
        return p.to_ascii_lowercase() == low_prefix;
    }
    false
}

fn incoming_message_fingerprint(conversation: &str, msg: &MessageRecord) -> Option<(u32, u64)> {
    if msg.direction != MessageDirection::In {
        return None;
    }
    let who = if conversation.starts_with("ch:") {
        msg.sender_name.as_deref()
    } else {
        msg.room_author_prefix.as_deref()
    };
    Some(incoming_fingerprint(msg.timestamp, who, &msg.text))
}

fn incoming_fingerprint(timestamp: u32, who: Option<&str>, text: &str) -> (u32, u64) {
    // 64-bit FNV-1a over (who, 0x00, text); hash hits are always verified against exact fields.
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    let feed = |h: &mut u64, bytes: &[u8]| {
        for &b in bytes {
            *h ^= u64::from(b);
            *h = h.wrapping_mul(0x0100_0000_01b3);
        }
    };
    if let Some(w) = who {
        feed(&mut h, &[1]);
        feed(&mut h, w.as_bytes());
    } else {
        feed(&mut h, &[0]);
    }
    feed(&mut h, &[0]);
    feed(&mut h, text.as_bytes());
    (timestamp, h)
}

fn prepare_cli_command(draft: &str) -> String {
    let trimmed = draft.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower == "set guest.password"
        || lower == "room set guest.password"
        || lower == "set owner.info"
        || lower == "room set owner.info"
    {
        format!("{trimmed} ")
    } else {
        trimmed.to_string()
    }
}

fn mask_cli_command(cmd: &str) -> String {
    let lower = cmd.to_ascii_lowercase();
    for prefix in [
        "password ",
        "set guest.password ",
        "room set guest.password ",
        "set ro.password ",
        "set wifi.pwd ",
        "set prv.key ",
        "set bridge.secret ",
        "set pin ",
    ] {
        if lower.starts_with(prefix) && cmd.len() > prefix.len() {
            let arg = &cmd[prefix.len()..];
            if !arg.trim().is_empty() {
                return format!("{}••••••", &cmd[..prefix.len()]);
            }
        }
    }
    cmd.to_string()
}

fn mask_cli_reply(reply: &str) -> String {
    let lower = reply.to_ascii_lowercase();
    if let Some(pos) = lower.find("password now:") {
        let head_end = pos + "password now:".len();
        let rest = &reply[head_end..];
        let ws_len = rest.len() - rest.trim_start().len();
        return format!("{}••••••", &reply[..head_end + ws_len]);
    }
    reply.to_string()
}

fn split_cli_tag(text: &str) -> (Option<String>, &str) {
    let bytes = text.as_bytes();
    if bytes.len() >= 3
        && bytes[2] == b'|'
        && bytes[0].is_ascii_hexdigit()
        && bytes[1].is_ascii_hexdigit()
    {
        (Some(text[..2].to_ascii_lowercase()), &text[3..])
    } else {
        (None, text)
    }
}

fn is_cli_error_reply(reply: &str) -> bool {
    let trimmed = reply.trim();
    let lower = trimmed.to_ascii_lowercase();
    lower.starts_with("err:")
        || lower.starts_with("error:")
        || lower.starts_with("unknown ")
        || lower.starts_with("invalid ")
        || lower.contains("cannot go backwards")
}

/// Returns signed minutes and whether this radio reports fractional hours.
fn parse_timezone_reply(reply: &str) -> Option<(i32, bool)> {
    let val = extract_cli_value(reply);
    let negative = val.starts_with('-');
    let digits = val.strip_prefix(['-', '+']).unwrap_or(&val);
    let (whole, fraction) = match digits.split_once('.') {
        Some((whole, fraction)) => (whole, Some(fraction)),
        None => (digits, None),
    };
    if whole.is_empty() || !whole.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let hours: i32 = whole.parse().ok()?;
    if hours > 14 {
        return None;
    }
    let minutes = match fraction {
        None | Some("0" | "00") => 0,
        Some("25") => 15,
        Some("5" | "50") => 30,
        Some("75") => 45,
        _ => return None,
    };
    let offset = (hours * 60 + minutes) * if negative { -1 } else { 1 };
    (-720..=840).contains(&offset).then_some((offset, fraction.is_some()))
}

fn format_timezone_hours(minutes: i32) -> String {
    let sign = if minutes < 0 { "-" } else { "" };
    let abs = minutes.abs();
    let fraction = match abs % 60 {
        0 => "",
        15 => ".25",
        30 => ".5",
        45 => ".75",
        _ => unreachable!("timezone rounded to a quarter hour"),
    };
    format!("{sign}{}{fraction}", abs / 60)
}

fn extract_cli_value(reply: &str) -> String {
    let trimmed = reply.trim();
    if let Some(rest) = trimmed.strip_prefix("> ") {
        rest.trim().to_string()
    } else if let Some(rest) = trimmed.strip_prefix('>') {
        rest.trim().to_string()
    } else {
        trimmed.to_string()
    }
}

#[cfg(test)]
mod ack_ownership_tests {
    use super::{claim_ack, record_ack_owner, AckOwners, AckRecipient};

    #[test]
    fn only_a_single_known_owner_can_receive_credit() {
        let mut owners = AckOwners::new();
        assert_eq!(claim_ack(&mut owners, 17, 0), AckRecipient::Ignore);
        record_ack_owner(&mut owners, 17, "local-chat", "first");
        record_ack_owner(&mut owners, 17, "local-chat", "first");
        assert_eq!(claim_ack(&mut owners, 17, 0), AckRecipient::Message("local-chat".into(), "first".into()));
        record_ack_owner(&mut owners, 17, "local-chat", "second");
        assert_eq!(claim_ack(&mut owners, 17, 0), AckRecipient::Ignore);
        assert_eq!(claim_ack(&mut owners, 17, 1), AckRecipient::Ignore);
        record_ack_owner(&mut owners, 29, "local-chat", "first");
        assert_eq!(claim_ack(&mut owners, 29, 1), AckRecipient::Ignore);
        assert_eq!(claim_ack(&mut owners, 29, 0), AckRecipient::Ignore);
        assert_eq!(claim_ack(&mut owners, 31, 1), AckRecipient::PeerData);
        assert_eq!(claim_ack(&mut owners, 31, 2), AckRecipient::Ignore);
        assert_eq!(claim_ack(&mut owners, 31, 1), AckRecipient::Ignore);
        assert_eq!(claim_ack(&mut owners, 0, 1), AckRecipient::Ignore);
    }
}
