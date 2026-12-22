//! Full Ommesh radio backup (`ommesh-backup` v1) and chat history export/import tools.
//!
//! Delegates all schema encoding, strict validation, restore planning, and import
//! deduplication to `meshcore_domain::backup` and `meshcore_domain::history`.

use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::fmt;
use std::fs;
use std::path::Path;
use std::str::FromStr;

use chrono::{DateTime, Utc};
use meshcore_domain::backup::{
    backup_file_name, parse_backup, plan_restore, write_backup, BackupAutoAdd, BackupLocation,
    BackupOtherParams, BackupRadioParams, BackupTuning, RestoreTargetInfo, WriteBackupInput,
};
use meshcore_domain::history::{
    contact_record, conversation_of, dedup_message_key, format_iso_utc, history_file_name,
    parse_iso_rfc3339_ms, plan_import, read_history_or_backup, write_history, ChannelInput,
    ContactInput, ContactOn, HistoryDirection, HistoryEcho, HistoryMessageStatus,
    HistorySelf, ImportTarget, MessageInput, PlanImportSource, RemovedBy, RemovedContactInput,
    WriteHistoryInput,
};
use meshcore_protocol::codes::{
    ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM, ADV_TYPE_SENSOR, CONTACT_FLAG_FAVOURITE,
    TXT_TYPE_PLAIN, TXT_TYPE_SIGNED_PLAIN,
};
use meshcore_session::{
    channel_conversation, contact_conversation, AutoAddConfigRecord, ChannelRecord, ContactRecord,
    MessageDirection, MessageEchoRecord, MessageRecord, MessageStatus, RemovedContactRecord,
    RoutingConfigRecord, SelfInfoRecord, SessionSnapshot, SessionStatus, TuningParamsRecord,
};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

#[allow(unused_imports)]
pub use meshcore_domain::backup::{
    BackupChannel, BackupErrorKind, BackupFile, BackupFileError, BackupKey, BackupRadioSettings,
    RestorePlanSummary, BACKUP_FORMAT, BACKUP_VERSION, RESTORE_PARTS,
};
#[allow(unused_imports)]
pub use meshcore_domain::history::{
    HistoryFile, HistoryFileError, ImportLeft, ImportPlan, ImportedContact, ImportedHistory,
    ImportedMessage, SkippedChannel, HISTORY_FORMAT, HISTORY_VERSION,
};

/// Options controlling full backup creation from a [`SessionSnapshot`].
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupExportOptions {
    pub app_name: String,
    /// Optional 128-hex expanded private key. When `None`, falls back to
    /// `snapshot.exported_private_key` if present.
    pub private_key_hex: Option<String>,
    /// Optional app settings map included under `app.settings`.
    #[serde(default)]
    pub app_settings: Map<String, Value>,
    /// Optional serialized routing config override. When `None`, serializes `snapshot.routing`.
    #[serde(default)]
    pub routing_json: Option<Value>,
}

impl Default for BackupExportOptions {
    fn default() -> Self {
        Self {
            app_name: format!("OmmeshCLI {}", env!("CARGO_PKG_VERSION")),
            private_key_hex: None,
            app_settings: Map::new(),
            routing_json: None,
        }
    }
}

impl BackupExportOptions {
    pub fn with_app_name(app_name: impl Into<String>) -> Self {
        Self {
            app_name: app_name.into(),
            ..Default::default()
        }
    }
}

/// Summary row for a contact that would be added by restoring a backup.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContactDiffItem {
    pub key: String,
    pub name: String,
    pub kind: u8,
    pub kind_label: String,
    pub favourite: bool,
    pub last_advert: u32,
}

/// Human- and machine-readable preview & diff produced when inspecting a backup file.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupPreview {
    pub format: String,
    pub version: u32,
    pub saved: String,
    pub saved_ms: i64,
    pub by: String,
    pub radio_name: String,
    pub radio_key: String,
    pub has_private_key: bool,
    pub same_radio: bool,
    pub contacts_count: usize,
    pub removed_contacts_count: usize,
    pub heard_contacts_count: usize,
    pub channels_count: usize,
    pub messages_count: usize,
    pub chats_count: usize,
    pub contacts_existing: usize,
    pub contacts_to_add: Vec<ContactDiffItem>,
    pub contacts_room: Option<usize>,
    pub contacts_overflow: usize,
    pub channels_existing: Vec<BackupChannel>,
    pub channels_to_add: Vec<BackupChannel>,
    pub available_parts: Vec<String>,
    pub plan_summary: RestorePlanSummary,
    pub restore_contacts: Vec<ImportedContact>,
}

impl BackupPreview {
    /// Formats a clean multi-line CLI/TUI preview report.
    pub fn format_report(&self) -> String {
        let short_key = self.radio_key.get(..12).unwrap_or(&self.radio_key);
        let mut out = String::new();
        out.push_str(&format!(
            "Backup: {} ({})  [{} v{}]\n",
            self.radio_name, short_key, self.format, self.version
        ));
        out.push_str(&format!("Saved:  {}  by {}\n", self.saved, self.by));
        out.push_str(&format!(
            "Identity: {}  |  Private key: {}\n",
            if self.same_radio {
                "same radio"
            } else {
                "different radio"
            },
            if self.has_private_key {
                "included"
            } else {
                "not included"
            }
        ));
        out.push_str(&format!(
            "Contents: {} contacts ({} removed, {} heard), {} channels, {} messages in {} chats\n",
            self.contacts_count,
            self.removed_contacts_count,
            self.heard_contacts_count,
            self.channels_count,
            self.messages_count,
            self.chats_count
        ));
        out.push_str(&format!(
            "Contacts diff: +{} to add, {} already present",
            self.contacts_to_add.len(),
            self.contacts_existing
        ));
        if let Some(room) = self.contacts_room {
            out.push_str(&format!(" (room for {room}"));
            if self.contacts_overflow > 0 {
                out.push_str(&format!(", {} overflow", self.contacts_overflow));
            }
            out.push(')');
        }
        out.push('\n');
        out.push_str(&format!(
            "Channels diff: +{} to add, {} already present",
            self.channels_to_add.len(),
            self.channels_existing.len()
        ));
        if !self.channels_to_add.is_empty() {
            let names: Vec<&str> = self
                .channels_to_add
                .iter()
                .map(|c| c.name.as_str())
                .collect();
            out.push_str(&format!(" [{}]", names.join(", ")));
        }
        out.push('\n');
        out.push_str(&format!(
            "Restore parts: {}\n",
            self.available_parts.join(", ")
        ));
        out
    }
}

/// Supported export formats for chat history.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum HistoryExportFormat {
    Json,
    Markdown,
    Text,
}

impl HistoryExportFormat {
    pub fn extension(self) -> &'static str {
        match self {
            Self::Json => "json",
            Self::Markdown => "md",
            Self::Text => "txt",
        }
    }
}

impl fmt::Display for HistoryExportFormat {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Json => f.write_str("json"),
            Self::Markdown => f.write_str("markdown"),
            Self::Text => f.write_str("text"),
        }
    }
}

impl FromStr for HistoryExportFormat {
    type Err = String;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        match s.trim().to_ascii_lowercase().as_str() {
            "json" => Ok(Self::Json),
            "md" | "markdown" => Ok(Self::Markdown),
            "txt" | "text" | "plain" => Ok(Self::Text),
            other => Err(format!(
                "Unknown history export format '{other}' (expected: json, markdown, text)"
            )),
        }
    }
}

/// Summary of importing an `ommesh-history` (or `ommesh-backup`) file into a target snapshot.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryImportPreview {
    pub radio_key: String,
    pub radio_name: Option<String>,
    pub exported_at: Option<String>,
    pub messages_in_file: usize,
    pub messages_to_import: usize,
    pub new_messages: usize,
    pub duplicate_messages: usize,
    pub contacts_count: usize,
    pub removed_count: usize,
    pub heard_count: usize,
    pub chats: usize,
    pub from_ms: Option<i64>,
    pub to_ms: Option<i64>,
    pub skipped_channels: Vec<SkippedChannel>,
    pub quiet_nodes_skipped: usize,
    pub plan: ImportPlan,
}

impl HistoryImportPreview {
    pub fn format_report(&self) -> String {
        let name = self.radio_name.as_deref().unwrap_or("Unknown radio");
        let short_key = self.radio_key.get(..12).unwrap_or(&self.radio_key);
        let mut out = String::new();
        out.push_str(&format!("History for: {name} ({short_key})\n"));
        if let Some(ref ts) = self.exported_at {
            out.push_str(&format!("Exported at: {ts}\n"));
        }
        out.push_str(&format!(
            "Messages:    {} importable ({} new, {} already present) across {} chats\n",
            self.messages_to_import, self.new_messages, self.duplicate_messages, self.chats
        ));
        out.push_str(&format!(
            "Contacts:    {} saved, {} removed, {} heard\n",
            self.contacts_count, self.removed_count, self.heard_count
        ));
        if !self.skipped_channels.is_empty() {
            let skipped: Vec<String> = self
                .skipped_channels
                .iter()
                .map(|c| format!("{} ({} msgs)", c.name, c.messages))
                .collect();
            out.push_str(&format!(
                "Skipped channels (not configured on radio): {}\n",
                skipped.join(", ")
            ));
        }
        if self.quiet_nodes_skipped > 0 {
            out.push_str(&format!(
                "Skipped old heard nodes: {}\n",
                self.quiet_nodes_skipped
            ));
        }
        out
    }
}

// ---- Snapshot -> Domain conversion helpers ----

fn kind_label(kind: u8) -> &'static str {
    match kind {
        ADV_TYPE_CHAT => "chat",
        ADV_TYPE_REPEATER => "repeater",
        ADV_TYPE_ROOM => "room",
        ADV_TYPE_SENSOR => "sensor",
        _ => "node",
    }
}

fn contact_record_to_input(c: &ContactRecord) -> ContactInput {
    let key = c.public_key.to_ascii_lowercase();
    let prefix = key.chars().take(12).collect();
    ContactInput {
        key,
        prefix,
        kind: c.kind,
        flags: c.flags,
        out_path_len: c.out_path_len,
        out_path: c.out_path.to_ascii_lowercase(),
        name: c.name.clone(),
        last_advert: c.last_advert,
        lat: c.lat,
        lon: c.lon,
        last_mod: c.last_mod,
        last_heard_at: c.last_heard_at,
        path_since: c.path_since,
        unsaved: false,
    }
}

fn removed_by_from_str(s: &str) -> RemovedBy {
    match s.trim().to_ascii_lowercase().as_str() {
        "you" => RemovedBy::You,
        "tidy" => RemovedBy::Tidy,
        _ => RemovedBy::Radio,
    }
}

fn removed_by_to_str(by: RemovedBy) -> &'static str {
    match by {
        RemovedBy::You => "you",
        RemovedBy::Tidy => "tidy",
        RemovedBy::Radio => "radio",
    }
}

fn message_status_to_history(status: MessageStatus) -> HistoryMessageStatus {
    match status {
        MessageStatus::Queued => HistoryMessageStatus::Queued,
        MessageStatus::Sending => HistoryMessageStatus::Sending,
        MessageStatus::Sent => HistoryMessageStatus::Sent,
        MessageStatus::Delivered => HistoryMessageStatus::Delivered,
        MessageStatus::Unheard => HistoryMessageStatus::Unheard,
        MessageStatus::Unconfirmed => HistoryMessageStatus::Unconfirmed,
        MessageStatus::Failed => HistoryMessageStatus::Failed,
    }
}

fn history_status_to_session(status: Option<HistoryMessageStatus>, is_out: bool) -> MessageStatus {
    match status {
        Some(HistoryMessageStatus::Queued) => MessageStatus::Queued,
        Some(HistoryMessageStatus::Sending) => MessageStatus::Sending,
        Some(HistoryMessageStatus::Sent) => MessageStatus::Sent,
        Some(HistoryMessageStatus::Delivered) => MessageStatus::Delivered,
        Some(HistoryMessageStatus::Unheard) => MessageStatus::Unheard,
        Some(HistoryMessageStatus::Unconfirmed) => MessageStatus::Unconfirmed,
        Some(HistoryMessageStatus::Failed) => MessageStatus::Failed,
        None => {
            if is_out {
                MessageStatus::Sent
            } else {
                MessageStatus::Delivered
            }
        }
    }
}

fn valid_route_hashes(hashes: &[String]) -> Option<Vec<String>> {
    if hashes.len() > 63 {
        return None;
    }
    let normalized: Vec<String> = hashes.iter().map(|h| h.to_ascii_lowercase()).collect();
    if let Some(first) = normalized.first() {
        let width = first.len();
        if !matches!(width, 2 | 4 | 6 | 8) {
            return None;
        }
        if normalized
            .iter()
            .any(|h| h.len() != width || !h.bytes().all(|b| b.is_ascii_hexdigit()))
        {
            return None;
        }
        if normalized.len() * width > 128 {
            return None;
        }
    }
    Some(normalized)
}

fn parse_route_hex(route_hex: Option<&str>) -> Option<Vec<String>> {
    let raw = route_hex?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Some(Vec::new());
    }
    let tokens: Vec<String> = trimmed
        .split_whitespace()
        .map(|s| s.to_ascii_lowercase())
        .collect();
    valid_route_hashes(&tokens)
}

fn message_record_to_input(m: &MessageRecord) -> MessageInput {
    let direction = match m.direction {
        MessageDirection::In => HistoryDirection::In,
        MessageDirection::Out => HistoryDirection::Out,
    };
    let sender_prefix = m
        .room_author_prefix
        .as_deref()
        .map(|p| p.trim().to_ascii_lowercase())
        .filter(|p| {
            !p.is_empty()
                && p.len() <= 64
                && p.len() % 2 == 0
                && p.bytes().all(|b| b.is_ascii_hexdigit())
        });
    let txt_type = if sender_prefix.is_some() {
        TXT_TYPE_SIGNED_PLAIN
    } else {
        TXT_TYPE_PLAIN
    };
    let status = match m.direction {
        MessageDirection::Out => Some(message_status_to_history(m.status)),
        MessageDirection::In => None,
    };
    let echoes = m
        .echoes
        .iter()
        .filter_map(|e| {
            let path = valid_route_hashes(&e.path)?;
            if !e.snr.is_finite() {
                return None;
            }
            Some(HistoryEcho { path, snr: e.snr })
        })
        .collect();

    MessageInput {
        id: m.id.clone(),
        conversation: m.conversation.clone(),
        direction,
        text: m.text.clone(),
        sender: m.sender_name.clone(),
        sender_prefix,
        timestamp: m.timestamp,
        received_at: m.received_at,
        snr: m.snr.filter(|v| v.is_finite()),
        hops: m.hops.map(|h| h.min(63) as u8),
        txt_type,
        status,
        round_trip_ms: m.round_trip_ms.map(u64::from),
        error: m.error.clone(),
        echoes,
        route: parse_route_hex(m.route_hex.as_deref()),
    }
}

/// Converts a [`SessionSnapshot`] into a [`BackupRadioSettings`] payload matching desktop `writeBackup`.
pub fn snapshot_to_radio_settings(snapshot: &SessionSnapshot) -> BackupRadioSettings {
    let Some(self_info) = snapshot.self_info.as_ref() else {
        return BackupRadioSettings::default();
    };
    let device = snapshot.device_info.as_ref();
    BackupRadioSettings {
        radio: Some(BackupRadioParams {
            frequency_khz: self_info.frequency_khz,
            bandwidth_hz: self_info.bandwidth_hz,
            spreading_factor: self_info.spreading_factor,
            coding_rate: self_info.coding_rate,
            repeat: device.and_then(|d| d.repeat_enabled),
        }),
        tx_power: Some(self_info.tx_power),
        location: Some(BackupLocation {
            lat: self_info.lat,
            lon: self_info.lon,
        }),
        other: Some(BackupOtherParams {
            manual_add_contacts: self_info.manual_add_contacts,
            telemetry_mode_base: self_info.telemetry_mode_base,
            telemetry_mode_location: self_info.telemetry_mode_location,
            telemetry_mode_environment: self_info.telemetry_mode_environment,
            advert_loc_policy: self_info.advert_loc_policy,
            multi_acks: self_info.multi_acks,
        }),
        tuning: snapshot.tuning.map(|t| BackupTuning {
            rx_delay_base: t.rx_delay_base,
            airtime_factor: t.airtime_factor,
        }),
        auto_add: snapshot.auto_add_config.map(|a| BackupAutoAdd {
            config: a.config,
            max_hops: a.max_hops,
        }),
        path_hash_mode: device.and_then(|d| d.path_hash_mode),
        region: if snapshot.flood_region_loaded || snapshot.flood_region.is_some() {
            Some(snapshot.flood_region.clone())
        } else {
            None
        },
        ble_pin: device.map(|d| d.ble_pin),
    }
}

/// Resolves a conversation selector (`c:<key>`, `ch:<idx>`, `p:<prefix>`, channel index/name,
/// or contact name/key prefix) to a canonical conversation ID in `snapshot`.
pub fn resolve_conversation_filter(
    snapshot: &SessionSnapshot,
    query: &str,
) -> Result<String, String> {
    let q = query.trim();
    if q.is_empty() {
        return Err("Conversation filter cannot be empty".into());
    }
    let q_low = q.to_ascii_lowercase();

    // Direct conversation ID prefix (`c:`, `ch:`, `p:`).
    if q_low.starts_with("c:") || q_low.starts_with("ch:") || q_low.starts_with("p:") {
        return Ok(q_low);
    }

    // Channel index.
    if let Ok(idx) = q.parse::<u8>() {
        if snapshot.channels.iter().any(|c| c.index == idx) {
            return Ok(channel_conversation(idx));
        }
    }

    // Channel exact name (with or without leading `#`).
    let q_hash = if q_low.starts_with('#') {
        q_low.clone()
    } else {
        format!("#{q_low}")
    };
    if let Some(ch) = snapshot.channels.iter().find(|c| {
        let name = c.name.to_lowercase();
        name == q_low || name == q_hash
    }) {
        return Ok(channel_conversation(ch.index));
    }

    // Contact exact public key.
    if let Some(c) = snapshot
        .contacts
        .iter()
        .find(|c| c.public_key.eq_ignore_ascii_case(&q_low))
    {
        return Ok(contact_conversation(&c.public_key));
    }

    // Contact exact name (case-insensitive).
    if let Some(c) = snapshot
        .contacts
        .iter()
        .find(|c| c.name.eq_ignore_ascii_case(q))
    {
        return Ok(contact_conversation(&c.public_key));
    }

    // Unique contact public key prefix.
    let key_matches: Vec<&ContactRecord> = snapshot
        .contacts
        .iter()
        .filter(|c| c.public_key.to_ascii_lowercase().starts_with(&q_low))
        .collect();
    if key_matches.len() == 1 {
        return Ok(contact_conversation(&key_matches[0].public_key));
    }

    // Unique contact substring match.
    let name_matches: Vec<&ContactRecord> = snapshot
        .contacts
        .iter()
        .filter(|c| c.name.to_lowercase().contains(&q_low))
        .collect();
    match name_matches.len() {
        1 => Ok(contact_conversation(&name_matches[0].public_key)),
        0 => Err(format!("No conversation matching '{q}'")),
        _ => {
            let names: Vec<String> = name_matches
                .iter()
                .take(5)
                .map(|c| {
                    let short = c.public_key.get(..12).unwrap_or(&c.public_key);
                    format!("{} ({short})", c.name)
                })
                .collect();
            Err(format!("Ambiguous conversation '{q}': {}", names.join(", ")))
        }
    }
}

/// Converts a [`SessionSnapshot`] into a [`WriteHistoryInput`], optionally restricted
/// to a single conversation.
pub fn snapshot_to_write_history_input(
    snapshot: &SessionSnapshot,
    conversation_filter: Option<&str>,
    app_name: &str,
    now_ms: i64,
) -> Result<WriteHistoryInput, String> {
    let self_info = snapshot
        .self_info
        .as_ref()
        .ok_or_else(|| "Cannot export without connected radio self info".to_string())?;

    let filter_conv = match conversation_filter {
        Some(raw) if !raw.trim().is_empty() => Some(resolve_conversation_filter(snapshot, raw)?),
        _ => None,
    };

    let self_key = self_info.public_key.to_ascii_lowercase();
    let self_prefix = self_key.chars().take(12).collect();

    let channels: Vec<ChannelInput> = snapshot
        .channels
        .iter()
        .map(|c| ChannelInput {
            index: c.index,
            name: c.name.clone(),
            secret: c.secret.to_ascii_lowercase(),
        })
        .collect();

    let contacts: Vec<ContactInput> = snapshot
        .contacts
        .iter()
        .map(contact_record_to_input)
        .collect();

    let removed: Vec<RemovedContactInput> = snapshot
        .removed_contacts
        .values()
        .map(|r| RemovedContactInput {
            contact: contact_record_to_input(&r.contact),
            at: r.at_ms,
            by: removed_by_from_str(&r.by),
        })
        .collect();

    let mut messages = Vec::new();
    for (conv, list) in &snapshot.messages {
        if let Some(ref target_conv) = filter_conv {
            if !conv.eq_ignore_ascii_case(target_conv) {
                continue;
            }
        }
        for m in list {
            messages.push(message_record_to_input(m));
        }
    }
    messages.sort_by_key(|m| (m.received_at, m.timestamp));

    Ok(WriteHistoryInput {
        self_info: Some(HistorySelf {
            key: self_key,
            name: self_info.name.clone(),
            prefix: self_prefix,
        }),
        channels,
        contacts,
        removed,
        messages,
        app: app_name.to_string(),
        now_ms,
    })
}

// ---- Full Backup Export & Restore Planning ----

/// Builds a canonical `ommesh-backup` v1 filename (`ommesh-backup-<radio>-YYYY-MM-DD.json`).
pub fn default_backup_filename(radio_name: &str, now_ms: i64, tz_offset_min: i32) -> String {
    backup_file_name(radio_name, now_ms, tz_offset_min)
}

/// Builds a [`BackupFile`] from a [`SessionSnapshot`].
pub fn build_backup(
    snapshot: &SessionSnapshot,
    opts: &BackupExportOptions,
    now_ms: i64,
) -> Result<BackupFile, String> {
    let history_input = snapshot_to_write_history_input(snapshot, None, &opts.app_name, now_ms)?;
    let radio_settings = snapshot_to_radio_settings(snapshot);
    let private_key_hex = opts
        .private_key_hex
        .clone()
        .or_else(|| snapshot.exported_private_key.clone());
    let routing_json = opts
        .routing_json
        .clone()
        .or_else(|| serde_json::to_value(&snapshot.routing).ok());

    write_backup(WriteBackupInput {
        history_input,
        private_key_hex,
        radio_settings,
        app_settings: opts.app_settings.clone(),
        routing_json,
        channel_regions: snapshot.channel_regions.clone(),
    })
    .map_err(|e| e.to_string())
}

/// Serializes a full `ommesh-backup` v1 JSON document from a [`SessionSnapshot`].
pub fn export_backup_json(
    snapshot: &SessionSnapshot,
    opts: &BackupExportOptions,
    now_ms: i64,
) -> Result<String, String> {
    let file = build_backup(snapshot, opts, now_ms)?;
    let mut json =
        serde_json::to_string_pretty(&file).map_err(|e| format!("serialize backup: {e}"))?;
    json.push('\n');
    Ok(json)
}

/// Writes a full `ommesh-backup` v1 JSON file to `path` and returns the written [`BackupFile`].
pub fn write_backup_file(
    path: &Path,
    snapshot: &SessionSnapshot,
    opts: &BackupExportOptions,
    now_ms: i64,
) -> Result<BackupFile, String> {
    let file = build_backup(snapshot, opts, now_ms)?;
    let mut json =
        serde_json::to_string_pretty(&file).map_err(|e| format!("serialize backup: {e}"))?;
    json.push('\n');
    if let Some(parent) = path.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent)
            .map_err(|e| format!("create directory {}: {e}", parent.display()))?;
    }
    fs::write(path, json).map_err(|e| format!("write {}: {e}", path.display()))?;
    Ok(file)
}

/// Parses and strictly validates an `ommesh-backup` v1 JSON string.
pub fn parse_backup_str(raw_json: &str) -> Result<BackupFile, BackupFileError> {
    parse_backup(raw_json)
}

/// Reads and strictly validates an `ommesh-backup` v1 JSON file from disk.
pub fn read_backup_file(path: &Path) -> Result<BackupFile, String> {
    let raw = fs::read_to_string(path).map_err(|e| format!("read {}: {e}", path.display()))?;
    parse_backup(&raw).map_err(|e| format!("{}: {e}", path.display()))
}

/// Computes a full [`BackupPreview`] and restore plan against an optional live `target` snapshot.
pub fn preview_backup(
    backup: &BackupFile,
    target: Option<&SessionSnapshot>,
    now_ms: i64,
) -> BackupPreview {
    let self_key = target
        .and_then(|s| s.self_info.as_ref())
        .map(|s| s.public_key.as_str())
        .unwrap_or("");
    let max_contacts = target
        .and_then(|s| s.device_info.as_ref())
        .map(|d| usize::from(d.max_contacts))
        .filter(|&m| m > 0);
    let existing_contacts: Vec<ContactInput> = target
        .map(|s| s.contacts.iter().map(contact_record_to_input).collect())
        .unwrap_or_default();
    let existing_secrets: Vec<String> = target
        .map(|s| {
            s.channels
                .iter()
                .map(|c| c.secret.to_ascii_lowercase())
                .collect()
        })
        .unwrap_or_default();

    let (summary, restore_contacts) = plan_restore(
        backup,
        &RestoreTargetInfo {
            self_key,
            max_contacts,
            existing_contacts: &existing_contacts,
            existing_channel_secrets: &existing_secrets,
            now_ms,
        },
    );

    let mut contacts_count = 0usize;
    let mut removed_contacts_count = 0usize;
    let mut heard_contacts_count = 0usize;
    for c in &backup.history.contacts {
        match c.on.unwrap_or(ContactOn::Radio) {
            ContactOn::Radio => contacts_count += 1,
            ContactOn::Removed => removed_contacts_count += 1,
            ContactOn::Heard => heard_contacts_count += 1,
        }
    }

    let existing_secret_set: HashSet<&str> = existing_secrets.iter().map(String::as_str).collect();
    let mut channels_to_add = Vec::new();
    let mut channels_existing = Vec::new();
    for ch in &backup.radio.channels {
        if existing_secret_set.contains(ch.secret.to_ascii_lowercase().as_str()) {
            channels_existing.push(ch.clone());
        } else {
            channels_to_add.push(ch.clone());
        }
    }

    let contacts_to_add: Vec<ContactDiffItem> = restore_contacts
        .iter()
        .map(|c| ContactDiffItem {
            key: c.key.clone(),
            name: c.name.clone(),
            kind: c.kind,
            kind_label: kind_label(c.kind).to_string(),
            favourite: (c.flags & CONTACT_FLAG_FAVOURITE) != 0,
            last_advert: c.last_advert,
        })
        .collect();
    let contacts_existing = contacts_count.saturating_sub(contacts_to_add.len());

    BackupPreview {
        format: backup.format.clone(),
        version: backup.version,
        saved: backup.saved.clone(),
        saved_ms: summary.saved_ms,
        by: backup.by.clone(),
        radio_name: summary.radio_name.clone(),
        radio_key: summary.radio_key.clone(),
        has_private_key: summary.has_private_key,
        same_radio: summary.same_radio,
        contacts_count,
        removed_contacts_count,
        heard_contacts_count,
        channels_count: backup.radio.channels.len(),
        messages_count: summary.messages,
        chats_count: summary.chats,
        contacts_existing,
        contacts_to_add,
        contacts_room: summary.room,
        contacts_overflow: summary.overflow,
        channels_existing,
        channels_to_add,
        available_parts: summary.available_parts.clone(),
        plan_summary: summary,
        restore_contacts,
    }
}

/// Converts an [`ImportedContact`] into a [`ContactRecord`].
pub fn imported_contact_to_record(c: &ImportedContact) -> ContactRecord {
    ContactRecord {
        public_key: c.key.to_ascii_lowercase(),
        kind: c.kind,
        flags: c.flags,
        out_path_len: c.out_path_len,
        out_path: c.out_path.to_ascii_lowercase(),
        name: c.name.clone(),
        last_advert: c.last_advert,
        lat: c.lat,
        lon: c.lon,
        last_mod: c.last_mod,
        last_heard_at: c.last_heard_at,
        path_since: c.path_since,
    }
}

/// Converts an [`ImportedMessage`] into a [`MessageRecord`].
pub fn imported_message_to_record(m: &ImportedMessage) -> MessageRecord {
    let is_out = m.direction == HistoryDirection::Out;
    let direction = if is_out {
        MessageDirection::Out
    } else {
        MessageDirection::In
    };
    let status = history_status_to_session(m.status, is_out);
    let echoes = m
        .echoes
        .iter()
        .map(|e| MessageEchoRecord {
            snr: e.snr,
            hops: e.path.len(),
            path_hex: e.path.join(""),
            path: e.path.clone(),
            by_name: None,
        })
        .collect();
    let room_author_prefix = if m.txt_type == TXT_TYPE_SIGNED_PLAIN {
        m.sender_prefix.clone()
    } else {
        None
    };

    MessageRecord {
        room_author_prefix,
        id: m.id.clone(),
        conversation: m.conversation.clone(),
        direction,
        text: m.text.clone(),
        sender_name: m.sender.clone(),
        timestamp: m.timestamp,
        received_at: m.received_at,
        snr: m.snr,
        hops: m.hops.map(usize::from),
        status,
        ack_tag: None,
        round_trip_ms: m.round_trip_ms.and_then(|v| u32::try_from(v).ok()),
        error: m.error.clone(),
        reactions: Vec::new(),
        attempt: m.attempt.min(u8::MAX as u32) as u8,
        echoes,
        route_hex: m.route.as_ref().map(|r| r.join(" ")),
        flood: m.route.is_none(),
        original: None,
        sent_at: i64::from(m.timestamp) * 1000,
        max_attempts: 0,
        next_retry_at: None,
        past_ack_tags: Vec::new(),
        past_stamps: Vec::new(),
        channel_fingerprint: None,
    }
}

/// Materializes a [`BackupFile`] into a [`SessionSnapshot`] suitable for
/// `MeshSession::restore_backup` / `RuntimeCmd::RestoreBackup`.
pub fn backup_to_session_snapshot(
    backup: &BackupFile,
    target: Option<&SessionSnapshot>,
    now_ms: i64,
) -> SessionSnapshot {
    let mut snapshot = SessionSnapshot {
        status: SessionStatus::Disconnected,
        ..Default::default()
    };

    // Build self_info from the backup's radio section & settings.
    let settings = &backup.radio.settings;
    let rf = settings.radio.as_ref();
    let loc = settings.location.as_ref();
    let other = settings.other.as_ref();
    snapshot.self_info = Some(SelfInfoRecord {
        adv_type: ADV_TYPE_CHAT,
        tx_power: settings.tx_power.unwrap_or(20),
        max_tx_power: settings.tx_power.unwrap_or(22).max(22),
        public_key: backup.radio.public_key.to_ascii_lowercase(),
        lat: loc.map(|l| l.lat).unwrap_or(0.0),
        lon: loc.map(|l| l.lon).unwrap_or(0.0),
        multi_acks: other.map(|o| o.multi_acks).unwrap_or(0),
        advert_loc_policy: other.map(|o| o.advert_loc_policy).unwrap_or(0),
        telemetry_mode_base: other.map(|o| o.telemetry_mode_base).unwrap_or(0),
        telemetry_mode_location: other.map(|o| o.telemetry_mode_location).unwrap_or(0),
        telemetry_mode_environment: other.map(|o| o.telemetry_mode_environment).unwrap_or(0),
        manual_add_contacts: other.map(|o| o.manual_add_contacts).unwrap_or(0),
        frequency_khz: rf.map(|r| r.frequency_khz).unwrap_or(869_525),
        bandwidth_hz: rf.map(|r| r.bandwidth_hz).unwrap_or(250_000),
        spreading_factor: rf.map(|r| r.spreading_factor).unwrap_or(11),
        coding_rate: rf.map(|r| r.coding_rate).unwrap_or(5),
        name: backup.radio.name.clone(),
    });

    snapshot.exported_private_key = backup.key.as_ref().map(|k| k.private_key.clone());
    snapshot.tuning = settings.tuning.as_ref().map(|t| TuningParamsRecord {
        rx_delay_base: t.rx_delay_base,
        airtime_factor: t.airtime_factor,
    });
    snapshot.auto_add_config = settings.auto_add.as_ref().map(|a| AutoAddConfigRecord {
        config: a.config,
        max_hops: a.max_hops,
    });
    if let Some(ref region_opt) = settings.region {
        snapshot.flood_region = region_opt.clone();
        snapshot.flood_region_loaded = true;
    }
    if let Some(ref regions) = backup.app.channel_regions {
        snapshot.channel_regions = regions.clone();
    }
    if let Some(ref routing_val) = backup.app.routing {
        if let Ok(routing) = serde_json::from_value::<RoutingConfigRecord>(routing_val.clone()) {
            snapshot.routing = routing;
        }
    }

    // Channels: preserve slot assignments from the backup.
    snapshot.channels = backup
        .radio
        .channels
        .iter()
        .map(|c| ChannelRecord {
            index: c.slot,
            name: c.name.clone(),
            secret: c.secret.to_ascii_lowercase(),
        })
        .collect();

    // Contacts & removed contacts.
    for c in &backup.history.contacts {
        let imported = contact_record(c, now_ms);
        let rec = imported_contact_to_record(&imported);
        match c.on.unwrap_or(ContactOn::Radio) {
            ContactOn::Radio => snapshot.contacts.push(rec),
            ContactOn::Removed => {
                let by = removed_by_to_str(c.removed_by.unwrap_or(RemovedBy::Radio)).to_string();
                snapshot.removed_contacts.insert(
                    rec.public_key.clone(),
                    RemovedContactRecord {
                        contact: rec,
                        at_ms: now_ms,
                        by,
                    },
                );
            }
            ContactOn::Heard => {}
        }
    }

    // Channel secret -> slot map (preferring target's slot if target already holds that secret).
    let mut channel_slots: BTreeMap<String, u8> = BTreeMap::new();
    for ch in &backup.radio.channels {
        channel_slots.insert(ch.secret.to_ascii_lowercase(), ch.slot);
    }
    if let Some(t) = target {
        for ch in &t.channels {
            channel_slots.insert(ch.secret.to_ascii_lowercase(), ch.index);
        }
    }

    // Map messages via domain `conversation_of` so channel secrets resolve cleanly.
    let self_name = backup.radio.name.clone();
    for (idx, m) in backup.history.messages.iter().enumerate() {
        let Some(conv) = conversation_of(&m.chat, &channel_slots) else {
            continue;
        };
        let sent_ms = parse_iso_rfc3339_ms(&m.sent_at).unwrap_or(0);
        let received_at = m
            .received_at
            .as_deref()
            .and_then(parse_iso_rfc3339_ms)
            .unwrap_or(sent_ms);
        let is_out = m.direction == HistoryDirection::Out;
        let imported = ImportedMessage {
            id: m
                .id
                .clone()
                .unwrap_or_else(|| format!("backup:{idx}:{sent_ms}")),
            conversation: conv.clone(),
            direction: m.direction,
            text: m.text.clone(),
            sender: if is_out {
                Some(self_name.clone())
            } else {
                m.from.as_ref().and_then(|f| f.name.clone())
            },
            sender_prefix: m.from.as_ref().and_then(|f| f.key.clone()),
            timestamp: sent_ms.div_euclid(1000).max(0) as u32,
            received_at,
            snr: m.snr,
            hops: m.hops,
            txt_type: if m.room_post == Some(true) {
                TXT_TYPE_SIGNED_PLAIN
            } else {
                TXT_TYPE_PLAIN
            },
            status: m.status,
            round_trip_ms: m.round_trip_ms,
            attempt: 0,
            error: m.error.clone(),
            echoes: m.echoes.clone().unwrap_or_default(),
            route: m.route.clone(),
        };
        snapshot
            .messages
            .entry(conv)
            .or_default()
            .push(imported_message_to_record(&imported));
    }
    for msgs in snapshot.messages.values_mut() {
        msgs.sort_by_key(|m| (m.received_at, m.timestamp));
    }

    snapshot
}

// ---- Chat History Export & Import ----

/// Builds a filesystem-safe export filename for the chosen [`HistoryExportFormat`].
pub fn default_history_filename(
    radio_name: &str,
    format: HistoryExportFormat,
    now_ms: i64,
    tz_offset_min: i32,
) -> String {
    let base = history_file_name(radio_name, now_ms, tz_offset_min);
    if format == HistoryExportFormat::Json {
        return base;
    }
    match base.strip_suffix(".json") {
        Some(stem) => format!("{stem}.{}", format.extension()),
        None => format!("{base}.{}", format.extension()),
    }
}

fn format_utc_datetime(secs: u32, fallback_ms: i64) -> String {
    let ts_ms = if secs > 0 {
        i64::from(secs) * 1000
    } else {
        fallback_ms
    };
    DateTime::<Utc>::from_timestamp_millis(ts_ms)
        .map(|dt| dt.format("%Y-%m-%d %H:%M:%S UTC").to_string())
        .unwrap_or_else(|| format_iso_utc(ts_ms))
}

fn conversation_title(snapshot: &SessionSnapshot, conv: &str) -> String {
    if let Some(rest) = conv.strip_prefix("ch:") {
        if let Ok(idx) = rest.parse::<u8>() {
            if let Some(ch) = snapshot.channels.iter().find(|c| c.index == idx) {
                return format!("Channel {} ({})", ch.name, conv);
            }
        }
        return format!("Channel ({conv})");
    }
    if let Some(key) = conv.strip_prefix("c:") {
        let short = key.get(..12).unwrap_or(key);
        if let Some(c) = snapshot
            .contacts
            .iter()
            .find(|c| c.public_key.eq_ignore_ascii_case(key))
        {
            if !c.name.is_empty() {
                return format!("{} ({short})", c.name);
            }
        }
        if let Some(r) = snapshot
            .removed_contacts
            .values()
            .find(|r| r.contact.public_key.eq_ignore_ascii_case(key))
        {
            if !r.contact.name.is_empty() {
                return format!("{} ({short}, removed)", r.contact.name);
            }
        }
        return format!("Contact {short}");
    }
    conv.to_string()
}

fn collect_filtered_conversations<'a>(
    snapshot: &'a SessionSnapshot,
    conversation_filter: Option<&str>,
) -> Result<Vec<(&'a String, &'a Vec<MessageRecord>)>, String> {
    let filter_conv = match conversation_filter {
        Some(raw) if !raw.trim().is_empty() => Some(resolve_conversation_filter(snapshot, raw)?),
        _ => None,
    };

    let mut out = Vec::new();
    for (conv, msgs) in &snapshot.messages {
        if let Some(ref target) = filter_conv {
            if !conv.eq_ignore_ascii_case(target) {
                continue;
            }
        }
        if !msgs.is_empty() {
            out.push((conv, msgs));
        }
    }
    Ok(out)
}

fn sender_display<'a>(
    snapshot: &'a SessionSnapshot,
    conv: &str,
    msg: &'a MessageRecord,
) -> String {
    match msg.direction {
        MessageDirection::Out => snapshot
            .self_info
            .as_ref()
            .map(|s| s.name.clone())
            .filter(|n| !n.is_empty())
            .unwrap_or_else(|| "Me".to_string()),
        MessageDirection::In => {
            if let Some(ref name) = msg.sender_name {
                if !name.is_empty() {
                    return name.clone();
                }
            }
            if let Some(key) = conv.strip_prefix("c:") {
                if let Some(c) = snapshot
                    .contacts
                    .iter()
                    .find(|c| c.public_key.eq_ignore_ascii_case(key))
                {
                    if !c.name.is_empty() {
                        return c.name.clone();
                    }
                }
                return key.get(..12).unwrap_or(key).to_string();
            }
            "Unknown".to_string()
        }
    }
}

fn format_msg_meta(msg: &MessageRecord) -> String {
    let mut parts = Vec::new();
    if let Some(hops) = msg.hops {
        if hops == 0 {
            parts.push("direct".to_string());
        } else {
            parts.push(format!("{hops}h"));
        }
    }
    if let Some(snr) = msg.snr {
        parts.push(format!("SNR {snr:+.1} dB"));
    }
    if msg.direction == MessageDirection::Out {
        parts.push(format!("{:?}", msg.status).to_ascii_lowercase());
    }
    if parts.is_empty() {
        String::new()
    } else {
        format!(" [{}]", parts.join(", "))
    }
}

/// Exports chat history from a [`SessionSnapshot`] into JSON (`ommesh-history` v1),
/// Markdown, or plain text, optionally filtered to a single conversation.
pub fn export_history(
    snapshot: &SessionSnapshot,
    format: HistoryExportFormat,
    conversation_filter: Option<&str>,
    app_name: &str,
    now_ms: i64,
) -> Result<String, String> {
    match format {
        HistoryExportFormat::Json => {
            let input = snapshot_to_write_history_input(
                snapshot,
                conversation_filter,
                app_name,
                now_ms,
            )?;
            let history_file = write_history(&input)?;
            let mut json = serde_json::to_string_pretty(&history_file)
                .map_err(|e| format!("serialize history: {e}"))?;
            json.push('\n');
            Ok(json)
        }
        HistoryExportFormat::Markdown => {
            let radio_name = snapshot
                .self_info
                .as_ref()
                .map(|s| s.name.as_str())
                .unwrap_or("Ommesh Radio");
            let convs = collect_filtered_conversations(snapshot, conversation_filter)?;
            let total_msgs: usize = convs.iter().map(|(_, list)| list.len()).sum();

            let mut out = String::new();
            out.push_str(&format!("# Ommesh Chat History — {radio_name}\n\n"));
            out.push_str(&format!(
                "- Exported: `{}`\n- Conversations: {}\n- Messages: {}\n",
                format_iso_utc(now_ms),
                convs.len(),
                total_msgs
            ));
            if let Some(filter) = conversation_filter.filter(|s| !s.trim().is_empty()) {
                out.push_str(&format!("- Filter: `{}`\n", filter.trim()));
            }
            out.push('\n');

            if convs.is_empty() {
                out.push_str("_No messages._\n");
                return Ok(out);
            }

            for (conv, msgs) in convs {
                out.push_str(&format!("## {}\n\n", conversation_title(snapshot, conv)));
                let mut sorted: Vec<&MessageRecord> = msgs.iter().collect();
                sorted.sort_by_key(|m| (m.received_at, m.timestamp));
                for m in sorted {
                    let ts = format_utc_datetime(m.timestamp, m.received_at);
                    let who = sender_display(snapshot, conv, m);
                    let arrow = match m.direction {
                        MessageDirection::Out => "->",
                        MessageDirection::In => "<-",
                    };
                    let meta = format_msg_meta(m);
                    out.push_str(&format!("- `{ts}` {arrow} **{who}**{meta}: {}\n", m.text));
                }
                out.push('\n');
            }
            Ok(out)
        }
        HistoryExportFormat::Text => {
            let radio_name = snapshot
                .self_info
                .as_ref()
                .map(|s| s.name.as_str())
                .unwrap_or("Ommesh Radio");
            let convs = collect_filtered_conversations(snapshot, conversation_filter)?;
            let total_msgs: usize = convs.iter().map(|(_, list)| list.len()).sum();

            let mut out = String::new();
            out.push_str(&format!(
                "Ommesh Chat History - {radio_name} ({})\n",
                format_iso_utc(now_ms)
            ));
            out.push_str(&format!(
                "Conversations: {} | Messages: {}\n\n",
                convs.len(),
                total_msgs
            ));

            if convs.is_empty() {
                out.push_str("(no messages)\n");
                return Ok(out);
            }

            for (conv, msgs) in convs {
                out.push_str(&format!("=== {} ===\n", conversation_title(snapshot, conv)));
                let mut sorted: Vec<&MessageRecord> = msgs.iter().collect();
                sorted.sort_by_key(|m| (m.received_at, m.timestamp));
                for m in sorted {
                    let ts = format_utc_datetime(m.timestamp, m.received_at);
                    let who = sender_display(snapshot, conv, m);
                    let meta = format_msg_meta(m);
                    out.push_str(&format!("[{ts}] {who}{meta}: {}\n", m.text));
                }
                out.push('\n');
            }
            Ok(out)
        }
    }
}

/// Exports chat history to `path` and returns the number of exported messages.
pub fn write_history_file(
    path: &Path,
    snapshot: &SessionSnapshot,
    format: HistoryExportFormat,
    conversation_filter: Option<&str>,
    app_name: &str,
    now_ms: i64,
) -> Result<usize, String> {
    let convs = collect_filtered_conversations(snapshot, conversation_filter)?;
    let count: usize = convs.iter().map(|(_, list)| list.len()).sum();
    let content = export_history(snapshot, format, conversation_filter, app_name, now_ms)?;
    if let Some(parent) = path.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent)
            .map_err(|e| format!("create directory {}: {e}", parent.display()))?;
    }
    fs::write(path, content).map_err(|e| format!("write {}: {e}", path.display()))?;
    Ok(count)
}

/// Parses an `ommesh-history` v1 or `ommesh-backup` v1 JSON string into a [`HistoryFile`].
pub fn parse_history_str(raw_json: &str) -> Result<HistoryFile, HistoryFileError> {
    read_history_or_backup(raw_json)
}

/// Reads and validates an `ommesh-history` (or `ommesh-backup`) JSON file from disk.
pub fn read_history_file(path: &Path) -> Result<HistoryFile, String> {
    let raw = fs::read_to_string(path).map_err(|e| format!("read {}: {e}", path.display()))?;
    read_history_or_backup(&raw).map_err(|e| format!("{}: {e}", path.display()))
}

/// Plans importing a [`HistoryFile`] into a target [`SessionSnapshot`], including duplicate detection.
pub fn plan_history_import(
    file: &HistoryFile,
    target: &SessionSnapshot,
    now_ms: i64,
) -> Result<HistoryImportPreview, String> {
    let self_info = target
        .self_info
        .as_ref()
        .ok_or_else(|| "Cannot plan history import without connected radio self info".to_string())?;
    let self_key = self_info.public_key.to_ascii_lowercase();
    let self_prefix: String = self_key.chars().take(12).collect();

    let import_target = ImportTarget {
        self_info: HistorySelf {
            key: self_key,
            name: self_info.name.clone(),
            prefix: self_prefix.clone(),
        },
        channels: target
            .channels
            .iter()
            .map(|c| ChannelInput {
                index: c.index,
                name: c.name.clone(),
                secret: c.secret.to_ascii_lowercase(),
            })
            .collect(),
        contacts: target
            .contacts
            .iter()
            .map(contact_record_to_input)
            .collect(),
        now_ms,
    };

    let source = PlanImportSource::from_history_file(file.clone());
    let plan = plan_import(&source, &import_target).map_err(|e| e.to_string())?;

    // Compute canonical dedup keys for existing messages in `target`.
    let mut existing_keys: BTreeSet<String> = BTreeSet::new();
    for (conv, list) in &target.messages {
        for m in list {
            let dir = match m.direction {
                MessageDirection::In => "in",
                MessageDirection::Out => "out",
            };
            let derived_prefix: Option<String> = match m.direction {
                MessageDirection::Out => Some(self_prefix.clone()),
                MessageDirection::In => {
                    if let Some(ref p) = m.room_author_prefix {
                        Some(p.to_ascii_lowercase())
                    } else if let Some(rest) = conv.strip_prefix("c:") {
                        Some(rest.chars().take(12).collect::<String>().to_ascii_lowercase())
                    } else {
                        conv.strip_prefix("p:").map(|s| s.to_ascii_lowercase())
                    }
                }
            };
            existing_keys.insert(dedup_message_key(
                conv,
                dir,
                m.timestamp,
                m.sender_name.as_deref(),
                derived_prefix.as_deref(),
                &m.text,
            ));
        }
    }

    let mut new_messages = 0usize;
    let mut duplicate_messages = 0usize;
    for m in &plan.history.messages {
        let key = dedup_message_key(
            &m.conversation,
            m.direction.as_str(),
            m.timestamp,
            m.sender.as_deref(),
            m.sender_prefix.as_deref(),
            &m.text,
        );
        if existing_keys.contains(&key) {
            duplicate_messages += 1;
        } else {
            new_messages += 1;
        }
    }

    Ok(HistoryImportPreview {
        radio_key: file.radio.key.clone(),
        radio_name: file.radio.name.clone(),
        exported_at: file.exported_at.clone(),
        messages_in_file: file.messages.len(),
        messages_to_import: plan.history.messages.len(),
        new_messages,
        duplicate_messages,
        contacts_count: plan.history.contacts.len(),
        removed_count: plan.history.removed.len(),
        heard_count: plan.history.heard.len(),
        chats: plan.chats,
        from_ms: plan.from,
        to_ms: plan.to,
        skipped_channels: plan.left.channels.clone(),
        quiet_nodes_skipped: plan.left.quiet_nodes,
        plan,
    })
}

/// Converts a planned [`ImportPlan`] into a [`SessionSnapshot`] ready for `MeshSession::restore_backup`.
pub fn import_plan_to_snapshot(plan: &ImportPlan) -> SessionSnapshot {
    let mut snapshot = SessionSnapshot::default();
    for c in &plan.history.contacts {
        snapshot.contacts.push(imported_contact_to_record(c));
    }
    for r in &plan.history.removed {
        let rec = imported_contact_to_record(&r.contact);
        snapshot.removed_contacts.insert(
            rec.public_key.clone(),
            RemovedContactRecord {
                contact: rec,
                at_ms: r.at,
                by: removed_by_to_str(r.by).to_string(),
            },
        );
    }
    for m in &plan.history.messages {
        snapshot
            .messages
            .entry(m.conversation.clone())
            .or_default()
            .push(imported_message_to_record(m));
    }
    for msgs in snapshot.messages.values_mut() {
        msgs.sort_by_key(|m| (m.received_at, m.timestamp));
    }
    snapshot
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_domain::history::HistoryChat;
    use meshcore_protocol::frames::DeviceInfo;
    use meshcore_protocol::identity::public_key_of;

    fn test_keypair() -> (String, String) {
        let mut priv_key = [0x24u8; 64];
        priv_key[0] &= !7;
        priv_key[31] &= 0x7f;
        priv_key[31] |= 0x40;
        let pub_bytes = public_key_of(&priv_key).unwrap();
        (
            meshcore_protocol::bytes::to_hex(&pub_bytes),
            meshcore_protocol::bytes::to_hex(&priv_key),
        )
    }

    fn sample_snapshot() -> (SessionSnapshot, String) {
        let (pub_hex, priv_hex) = test_keypair();
        let alice_key = "11".repeat(32);
        let bob_key = "22".repeat(32);
        let public_secret = "8b3387e9c5cdea6ac9e5edbaa115cd72".to_string();
        let private_secret = "aabbccddeeff00112233445566778899".to_string();

        let mut snap = SessionSnapshot::default();
        snap.status = SessionStatus::Ready;
        snap.self_info = Some(SelfInfoRecord {
            adv_type: ADV_TYPE_CHAT,
            tx_power: 20,
            max_tx_power: 22,
            public_key: pub_hex,
            lat: 55.7558,
            lon: 37.6173,
            multi_acks: 1,
            advert_loc_policy: 1,
            telemetry_mode_base: 1,
            telemetry_mode_location: 0,
            telemetry_mode_environment: 0,
            manual_add_contacts: 0,
            frequency_khz: 869_525,
            bandwidth_hz: 250_000,
            spreading_factor: 11,
            coding_rate: 5,
            name: "BaseNode".into(),
        });
        snap.device_info = Some(DeviceInfo {
            firmware_ver_code: 9,
            max_contacts: 100,
            max_channels: 8,
            ble_pin: 123_456,
            build_date: "2026-01-01".into(),
            manufacturer: "Heltec".into(),
            firmware_version: "1.14".into(),
            repeat_enabled: Some(false),
            path_hash_mode: Some(1),
        });
        snap.tuning = Some(TuningParamsRecord {
            rx_delay_base: 1.5,
            airtime_factor: 2.0,
        });
        snap.auto_add_config = Some(AutoAddConfigRecord {
            config: 0x06,
            max_hops: 3,
        });
        snap.flood_region = Some("#omsk".into());
        snap.flood_region_loaded = true;
        snap.exported_private_key = Some(priv_hex.clone());
        snap.channels = vec![
            ChannelRecord {
                index: 0,
                name: "Public".into(),
                secret: public_secret,
            },
            ChannelRecord {
                index: 1,
                name: "#ops".into(),
                secret: private_secret,
            },
        ];
        snap.contacts = vec![
            ContactRecord {
                public_key: alice_key.clone(),
                kind: ADV_TYPE_CHAT,
                flags: CONTACT_FLAG_FAVOURITE,
                out_path_len: 1,
                out_path: format!("aa{}", "0".repeat(126)),
                name: "Alice".into(),
                last_advert: 1_760_000_100,
                lat: 55.76,
                lon: 37.62,
                last_mod: 1_760_000_100,
                last_heard_at: Some(1_760_000_100_000),
                path_since: Some(1_760_000_100_000),
            },
            ContactRecord {
                public_key: bob_key.clone(),
                kind: ADV_TYPE_REPEATER,
                flags: 0,
                out_path_len: 0xff,
                out_path: "0".repeat(128),
                name: "HillRepeater".into(),
                last_advert: 1_760_000_050,
                lat: 0.0,
                lon: 0.0,
                last_mod: 1_760_000_050,
                last_heard_at: None,
                path_since: None,
            },
        ];
        let conv_alice = contact_conversation(&alice_key);
        let conv_ch0 = channel_conversation(0);
        snap.messages.insert(
            conv_alice.clone(),
            vec![
                MessageRecord {
                    room_author_prefix: None,
                    id: "m1".into(),
                    conversation: conv_alice.clone(),
                    direction: MessageDirection::In,
                    text: "Hello from Alice".into(),
                    sender_name: Some("Alice".into()),
                    timestamp: 1_760_000_200,
                    received_at: 1_760_000_200_100,
                    snr: Some(6.5),
                    hops: Some(1),
                    status: MessageStatus::Delivered,
                    ack_tag: None,
                    round_trip_ms: None,
                    error: None,
                    reactions: vec![],
                    attempt: 0,
                    echoes: vec![],
                    route_hex: None,
                    flood: false,
                    original: None,
                    sent_at: 1_760_000_200_000,
                    max_attempts: 0,
                    next_retry_at: None,
                    past_ack_tags: vec![],
                    past_stamps: vec![],
                    channel_fingerprint: None,
                },
                MessageRecord {
                    room_author_prefix: None,
                    id: "m2".into(),
                    conversation: conv_alice,
                    direction: MessageDirection::Out,
                    text: "Copy that!".into(),
                    sender_name: Some("BaseNode".into()),
                    timestamp: 1_760_000_260,
                    received_at: 1_760_000_260_000,
                    snr: None,
                    hops: Some(1),
                    status: MessageStatus::Delivered,
                    ack_tag: None,
                    round_trip_ms: Some(420),
                    error: None,
                    reactions: vec![],
                    attempt: 1,
                    echoes: vec![],
                    route_hex: Some("aa".into()),
                    flood: false,
                    original: None,
                    sent_at: 1_760_000_260_000,
                    max_attempts: 3,
                    next_retry_at: None,
                    past_ack_tags: vec![],
                    past_stamps: vec![],
                    channel_fingerprint: None,
                },
            ],
        );
        snap.messages.insert(
            conv_ch0.clone(),
            vec![MessageRecord {
                room_author_prefix: None,
                id: "m3".into(),
                conversation: conv_ch0,
                direction: MessageDirection::In,
                text: "CQ mesh".into(),
                sender_name: Some("Charlie".into()),
                timestamp: 1_760_000_300,
                received_at: 1_760_000_300_500,
                snr: Some(2.0),
                hops: Some(0),
                status: MessageStatus::Delivered,
                ack_tag: None,
                round_trip_ms: None,
                error: None,
                reactions: vec![],
                attempt: 0,
                echoes: vec![],
                route_hex: None,
                flood: true,
                original: None,
                sent_at: 1_760_000_300_000,
                max_attempts: 0,
                next_retry_at: None,
                past_ack_tags: vec![],
                past_stamps: vec![],
                channel_fingerprint: None,
            }],
        );
        (snap, priv_hex)
    }

    #[test]
    fn backup_export_parse_preview_and_snapshot_roundtrip() {
        let (snap, _priv_hex) = sample_snapshot();
        let now_ms = 1_760_001_000_000;
        let opts = BackupExportOptions::with_app_name("OmmeshCLI test");

        let json = export_backup_json(&snap, &opts, now_ms).unwrap();
        let parsed = parse_backup_str(&json).unwrap();
        assert_eq!(parsed.format, BACKUP_FORMAT);
        assert_eq!(parsed.radio.name, "BaseNode");
        assert!(parsed.key.is_some());
        assert_eq!(parsed.radio.channels.len(), 2);
        assert_eq!(parsed.history.messages.len(), 3);
        assert_eq!(parsed.radio.settings.ble_pin, Some(123_456));
        assert_eq!(parsed.radio.settings.region, Some(Some("#omsk".into())));

        // Preview against a brand-new radio that already has Public channel and Alice.
        let mut new_radio = SessionSnapshot::default();
        new_radio.self_info = Some(SelfInfoRecord {
            public_key: "cc".repeat(32),
            name: "NewRadio".into(),
            ..snap.self_info.clone().unwrap()
        });
        new_radio.device_info = snap.device_info.clone();
        new_radio.channels = vec![snap.channels[0].clone()];
        new_radio.contacts = vec![snap.contacts[0].clone()];

        let preview = preview_backup(&parsed, Some(&new_radio), now_ms);
        assert!(!preview.same_radio);
        assert!(preview.has_private_key);
        assert_eq!(preview.contacts_count, 2);
        assert_eq!(preview.contacts_existing, 1);
        assert_eq!(preview.contacts_to_add.len(), 1);
        assert_eq!(preview.contacts_to_add[0].name, "HillRepeater");
        assert_eq!(preview.channels_existing.len(), 1);
        assert_eq!(preview.channels_to_add.len(), 1);
        assert_eq!(preview.channels_to_add[0].name, "#ops");
        assert_eq!(preview.messages_count, 3);
        assert_eq!(preview.chats_count, 2);
        assert!(preview.available_parts.contains(&"key".to_string()));
        assert!(preview.available_parts.contains(&"chats".to_string()));

        let report = preview.format_report();
        assert!(report.contains("BaseNode"));
        assert!(report.contains("#ops"));

        // Materialize into SessionSnapshot for RuntimeCmd::RestoreBackup.
        let restored = backup_to_session_snapshot(&parsed, None, now_ms);
        assert_eq!(restored.contacts.len(), 2);
        assert_eq!(restored.channels.len(), 2);
        let restored_msg_count: usize = restored.messages.values().map(Vec::len).sum();
        assert_eq!(restored_msg_count, 3);
    }

    #[test]
    fn history_export_formats_and_conversation_filtering() {
        let (snap, _) = sample_snapshot();
        let now_ms = 1_760_001_000_000;

        // JSON filtered by contact name.
        let json_alice = export_history(
            &snap,
            HistoryExportFormat::Json,
            Some("Alice"),
            "OmmeshCLI test",
            now_ms,
        )
        .unwrap();
        let hist = parse_history_str(&json_alice).unwrap();
        assert_eq!(hist.messages.len(), 2);
        assert!(hist
            .messages
            .iter()
            .all(|m| matches!(m.chat, HistoryChat::Contact { .. })));

        // Markdown full export.
        let md = export_history(
            &snap,
            HistoryExportFormat::Markdown,
            None,
            "OmmeshCLI test",
            now_ms,
        )
        .unwrap();
        assert!(md.contains("# Ommesh Chat History — BaseNode"));
        assert!(md.contains("Hello from Alice"));
        assert!(md.contains("CQ mesh"));

        // Plain text filtered by channel name.
        let txt = export_history(
            &snap,
            HistoryExportFormat::Text,
            Some("Public"),
            "OmmeshCLI test",
            now_ms,
        )
        .unwrap();
        assert!(txt.contains("CQ mesh"));
        assert!(!txt.contains("Hello from Alice"));

        // Filenames.
        assert!(default_backup_filename("Base Node", now_ms, 0).starts_with("ommesh-backup-Base-Node-"));
        assert!(default_history_filename("Base Node", HistoryExportFormat::Markdown, now_ms, 0)
            .ends_with(".md"));
        assert!(default_history_filename("Base Node", HistoryExportFormat::Text, now_ms, 0)
            .ends_with(".txt"));
    }

    #[test]
    fn history_import_plans_and_detects_duplicates() {
        let (snap, _) = sample_snapshot();
        let now_ms = 1_760_001_000_000;

        let json = export_history(
            &snap,
            HistoryExportFormat::Json,
            None,
            "OmmeshCLI test",
            now_ms,
        )
        .unwrap();
        let parsed = parse_history_str(&json).unwrap();

        // Target has same radio and 1 existing message (m3 on Public).
        let mut target = snap.clone();
        target.messages.remove(&contact_conversation(&"11".repeat(32)));

        let preview = plan_history_import(&parsed, &target, now_ms).unwrap();
        assert_eq!(preview.messages_to_import, 3);
        assert_eq!(preview.new_messages, 2);
        assert_eq!(preview.duplicate_messages, 1);
        assert!(preview.format_report().contains("2 new, 1 already present"));

        let import_snap = import_plan_to_snapshot(&preview.plan);
        let imported_count: usize = import_snap.messages.values().map(Vec::len).sum();
        assert_eq!(imported_count, 3);
    }

    #[test]
    fn history_format_from_str() {
        assert_eq!("json".parse::<HistoryExportFormat>(), Ok(HistoryExportFormat::Json));
        assert_eq!("md".parse::<HistoryExportFormat>(), Ok(HistoryExportFormat::Markdown));
        assert_eq!("markdown".parse::<HistoryExportFormat>(), Ok(HistoryExportFormat::Markdown));
        assert_eq!("txt".parse::<HistoryExportFormat>(), Ok(HistoryExportFormat::Text));
        assert!("yaml".parse::<HistoryExportFormat>().is_err());
    }

    #[test]
    fn backup_and_history_file_io_and_error_validation() {
        let (snap, _) = sample_snapshot();
        let now_ms = 1_760_001_000_000;
        let opts = BackupExportOptions::with_app_name("OmmeshCLI test");

        let dir = std::env::temp_dir().join(format!("ommesh-cli-backup-test-{}", std::process::id()));
        let backup_path = dir.join("radio.json");
        let hist_path = dir.join("history.json");

        let written = write_backup_file(&backup_path, &snap, &opts, now_ms).unwrap();
        let loaded = read_backup_file(&backup_path).unwrap();
        assert_eq!(written.format, loaded.format);
        assert_eq!(written.version, loaded.version);
        assert_eq!(written.saved, loaded.saved);
        assert_eq!(written.by, loaded.by);
        assert_eq!(written.key, loaded.key);
        assert_eq!(written.radio, loaded.radio);
        assert_eq!(written.history.body(), loaded.history.body());
        assert_eq!(written.app, loaded.app);

        // A backup file can also be imported directly as a history file.
        let hist_from_backup = read_history_file(&backup_path).unwrap();
        assert_eq!(hist_from_backup.messages.len(), 3);

        let count = write_history_file(
            &hist_path,
            &snap,
            HistoryExportFormat::Json,
            Some("Alice"),
            "OmmeshCLI test",
            now_ms,
        )
        .unwrap();
        assert_eq!(count, 2);
        let loaded_hist = read_history_file(&hist_path).unwrap();
        assert_eq!(loaded_hist.messages.len(), 2);

        let _ = fs::remove_dir_all(&dir);

        // Validation errors: non-backup JSON and newer version.
        assert_eq!(
            parse_backup_str(r#"{"format":"other"}"#).unwrap_err().kind,
            BackupErrorKind::NotBackup
        );
        assert_eq!(
            parse_backup_str(r#"{"format":"ommesh-backup","version":99}"#)
                .unwrap_err()
                .kind,
            BackupErrorKind::Newer
        );

        // Importing history from another radio is rejected cleanly.
        let mut other = snap.clone();
        other.self_info.as_mut().unwrap().public_key = "dd".repeat(32);
        assert!(plan_history_import(&loaded_hist, &other, now_ms).is_err());

        // Conversation resolution errors on unknown query.
        assert!(resolve_conversation_filter(&snap, "nobody-here").is_err());
        assert_eq!(
            resolve_conversation_filter(&snap, "111111").unwrap(),
            contact_conversation(&"11".repeat(32))
        );
        assert_eq!(resolve_conversation_filter(&snap, "0").unwrap(), "ch:0");
    }
}
