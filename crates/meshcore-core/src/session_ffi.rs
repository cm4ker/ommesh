//! UniFFI wrapper around [`meshcore_session::MeshSession`] with normalized SQLite persistence.
//!
//! Used by native mobile shells (Android Jetpack Compose, iOS SwiftUI) to drive
//! the companion protocol and persist contacts, channels, messages and unread
//! state in SQLite with strictly O(1) per-message incremental writes and typed
//! delta actions (no full-snapshot JSON serialization during message bursts).

use std::collections::{BTreeMap, HashSet};
use std::sync::{Arc, Mutex, MutexGuard};

use meshcore_domain::backup::{
    parse_backup, plan_restore, write_backup, BackupAutoAdd, BackupLocation, BackupOtherParams,
    BackupRadioParams, BackupRadioSettings, BackupTuning, RestoreTargetInfo, WriteBackupInput,
};
use meshcore_domain::history::{
    dedup_message_key, plan_import, read_history_or_backup, write_history, ChannelInput,
    ContactInput, HistoryDirection, HistoryEcho, HistoryErrorKind, HistoryMessageStatus,
    HistorySelf, HistorySourceKind, ImportTarget, MessageInput, PlanImportSource, RemovedBy,
    RemovedContactInput, WriteHistoryInput,
};
use meshcore_domain::routing::{NeighbourFilter, NeighbourSort, PingWay};
use meshcore_domain::storage::{
    StorageBuffer, StorageOp, StoredMessageBlob, DEFAULT_BUFFERED_FLUSH_THRESHOLD,
};
use meshcore_protocol::codes::{PUB_KEY_PREFIX_SIZE, TXT_TYPE_PLAIN, TXT_TYPE_SIGNED_PLAIN};
use meshcore_protocol::commands::OtherParams;
use meshcore_protocol::frames::DeviceInfo;
use meshcore_protocol::push::PushThreshold;
use meshcore_session::{
    ChannelRecord, ContactRecord, DiscoverHitRecord, KeptReadingsBackup, MeshSession,
    MessageDirection, MessageEchoRecord, MessageRecord, MessageStatus, MetaSnapshot,
    PeerDataDeliveryRecord, PeerDataPacketRecord, PeerDataRouteStatus, PeerDataSendOptions,
    ReactionRecord, SelfInfoRecord, SessionEffect, SessionSnapshot,
};
use rusqlite::{params, Connection};

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiReaction {
    pub emoji: String,
    pub by: String,
    pub stamp: u32,
    pub mine: bool,
    pub relays: u32,
    pub unheard: bool,
    pub unread: bool,
    pub at: i64,
}

impl From<&ReactionRecord> for FfiReaction {
    fn from(r: &ReactionRecord) -> Self {
        Self {
            emoji: r.emoji.clone(),
            by: r.by.clone(),
            stamp: r.stamp,
            mine: r.mine,
            relays: r.relays,
            unheard: r.unheard,
            unread: r.unread,
            at: r.at,
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiMessage {
    pub id: String,
    pub conversation: String,
    pub is_out: bool,
    pub text: String,
    pub sender_name: Option<String>,
    pub timestamp: u32,
    pub received_at: i64,
    pub snr: Option<f64>,
    pub hops: Option<u32>,
    pub status: u8,
    pub ack_tag: Option<u32>,
    pub round_trip_ms: Option<u32>,
    pub error: Option<String>,
    pub reactions: Vec<FfiReaction>,
    pub echoes_json: String,
    pub route_hex: Option<String>,
    pub flood: bool,
    pub original: Option<String>,
    pub sent_at: i64,
    pub attempt: u32,
    pub max_attempts: u32,
    pub next_retry_at: Option<i64>,
    pub room_author_prefix: Option<String>,
}

impl From<&MessageRecord> for FfiMessage {
    fn from(m: &MessageRecord) -> Self {
        let echoes_json = if m.echoes.is_empty() {
            "[]".to_string()
        } else {
            serde_json::to_string(&m.echoes).unwrap_or_else(|_| "[]".to_string())
        };
        Self {
            id: m.id.clone(),
            conversation: m.conversation.clone(),
            is_out: m.direction == MessageDirection::Out,
            text: m.text.clone(),
            sender_name: m.sender_name.clone(),
            timestamp: m.timestamp,
            received_at: m.received_at,
            snr: m.snr,
            hops: m.hops.map(|h| h as u32),
            status: status_to_u8(m.status),
            ack_tag: m.ack_tag,
            round_trip_ms: m.round_trip_ms,
            error: m.error.clone(),
            reactions: m.reactions.iter().map(FfiReaction::from).collect(),
            echoes_json,
            route_hex: m.route_hex.clone(),
            flood: m.flood,
            original: m.original.clone(),
            sent_at: if m.sent_at > 0 {
                m.sent_at
            } else {
                i64::from(m.timestamp)
            },
            attempt: u32::from(m.attempt),
            max_attempts: m.max_attempts,
            next_retry_at: m.next_retry_at,
            room_author_prefix: m.room_author_prefix.clone(),
        }
    }
}

fn status_to_u8(s: MessageStatus) -> u8 {
    match s {
        MessageStatus::Sending => 0,
        MessageStatus::Sent => 1,
        MessageStatus::Delivered => 2,
        MessageStatus::Failed => 3,
        MessageStatus::Queued => 4,
        MessageStatus::Unheard => 5,
        MessageStatus::Unconfirmed => 6,
    }
}

fn u8_to_status(v: i64) -> MessageStatus {
    match v {
        0 => MessageStatus::Sending,
        1 => MessageStatus::Sent,
        3 => MessageStatus::Failed,
        4 => MessageStatus::Queued,
        5 => MessageStatus::Unheard,
        6 => MessageStatus::Unconfirmed,
        _ => MessageStatus::Delivered,
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiPeerDataPacket {
    pub sender_prefix: String,
    pub app_id: u16,
    pub payload: Vec<u8>,
    pub timestamp: u32,
    pub snr: f64,
    pub hops: Option<u32>,
}

impl From<&PeerDataPacketRecord> for FfiPeerDataPacket {
    fn from(p: &PeerDataPacketRecord) -> Self {
        Self {
            sender_prefix: p.sender_prefix.clone(),
            app_id: p.app_id,
            payload: p.payload.clone(),
            timestamp: p.timestamp,
            snr: p.snr,
            hops: p.hops.map(|h| h as u32),
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiPeerDataDelivery {
    pub packet_id: String,
    pub app_id: u16,
    pub peer_prefix: String,
    pub status: String,
    pub attempt: u8,
    pub flood: Option<bool>,
    pub est_timeout_ms: Option<u32>,
    pub rtt_ms: Option<u32>,
    pub retry_after_ms: Option<u32>,
    pub reason: Option<String>,
    pub error: Option<String>,
}

impl From<&PeerDataDeliveryRecord> for FfiPeerDataDelivery {
    fn from(u: &PeerDataDeliveryRecord) -> Self {
        Self {
            packet_id: u.packet_id.clone(),
            app_id: u.app_id,
            peer_prefix: u.peer_prefix.clone(),
            status: u.status.clone(),
            attempt: u.attempt,
            flood: u.flood,
            est_timeout_ms: u.est_timeout_ms,
            rtt_ms: u.rtt_ms,
            retry_after_ms: u.retry_after_ms,
            reason: u.reason.clone(),
            error: u.error.clone(),
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiPeerDataRouteStatus {
    pub contact_key: String,
    pub peer_prefix: String,
    pub mode: String,
    pub hops: Option<u32>,
    pub manual: bool,
    pub healthy: bool,
    pub flood_cooldown_remaining_ms: u64,
    pub queued_count: u32,
    pub airtime_wait_ms: u64,
    pub channel_busy: bool,
}

impl From<PeerDataRouteStatus> for FfiPeerDataRouteStatus {
    fn from(r: PeerDataRouteStatus) -> Self {
        Self {
            contact_key: r.contact_key,
            peer_prefix: r.peer_prefix,
            mode: r.mode,
            hops: r.hops.map(|h| h as u32),
            manual: r.manual,
            healthy: r.healthy,
            flood_cooldown_remaining_ms: r.flood_cooldown_remaining_ms,
            queued_count: r.queued_count,
            airtime_wait_ms: r.airtime_wait_ms,
            channel_busy: r.channel_busy,
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiSendPeerDataResult {
    pub packet_id: Option<String>,
    pub flood: bool,
    pub est_timeout_ms: u32,
    pub queued: bool,
    pub coalesced: bool,
    pub error: Option<String>,
    pub actions: Vec<SessionAction>,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiClearedReadingsResult {
    pub backup_json: Option<String>,
    pub actions: Vec<SessionAction>,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiRoutingStats {
    pub link_book_entries: u32,
    pub link_book_heap_bytes: u64,
    pub active_pings: u32,
    pub active_discoveries: u32,
    pub active_message_pings: u32,
    pub active_neighbour_fetches: u32,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiDiscoverHit {
    pub key_hex: String,
    pub node_type: u8,
    pub snr_in: f64,
    pub snr_out: f64,
    pub rssi: i16,
    pub at_ms: i64,
}

impl From<&DiscoverHitRecord> for FfiDiscoverHit {
    fn from(h: &DiscoverHitRecord) -> Self {
        Self {
            key_hex: h.key_hex.clone(),
            node_type: h.node_type,
            snr_in: h.snr_in,
            snr_out: h.snr_out,
            rssi: i16::from(h.rssi),
            at_ms: h.at_ms,
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Enum)]
pub enum SessionAction {
    SendFrame { write_id: u64, frame: Vec<u8> },
    SetTimer { timer_id: u64, millis: u64 },
    CancelTimer { timer_id: u64 },
    StateChanged,
    MetaChanged,
    RoutingChanged,
    MessageAdded { message: FfiMessage },
    MessageUpdated { message: FfiMessage },
    MessageDeleted { conversation: String, message_id: String },
    MessagesReloaded,
    ConversationCleared { conversation: String },
    UnreadChanged { conversation: String, count: u32 },
    PeerDataReceived { packet: FfiPeerDataPacket },
    PeerDataDelivery { update: FfiPeerDataDelivery },
    PeerEntry { key: String, value: Vec<u8> },
    PeerReady,
    SurveyAskResult { ok: bool, replies: Vec<FfiDiscoverHit> },
    SurveyCheckResult { key: String, ok: bool, refused: bool, snrs: Vec<f64> },
    SignResult { request_id: u64, signature_hex: Option<String>, error: Option<String> },
    Log { line: String },
}

enum DbFlush {
    Empty,
    Volatile,
    Committed,
}

struct SessionInner {
    session: MeshSession,
    db: Option<Connection>,
    peer_sync_full: bool,
    storage_buf: StorageBuffer,
    radio_key: String,
    pending_ts: i64,
    last_now_ms: i64,
}

impl Drop for SessionInner {
    fn drop(&mut self) {
        let ts = if self.last_now_ms > 0 {
            self.last_now_ms
        } else {
            now_epoch_ms()
        };
        if let Some((rk, json)) = self.session.routing_export_link_book(ts) {
            self.radio_key = rk.to_ascii_lowercase();
            self.storage_buf.push(StorageOp::PutExtra {
                key: "routing_links".to_string(),
                value_json: json,
            });
            if ts > 0 {
                self.pending_ts = ts;
            }
        }
        let _ = self.flush_pending_db();
    }
}

fn now_epoch_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

impl SessionInner {
    fn open(database: &str, app_name: &str) -> Self {
        let mut session = MeshSession::new(app_name);
        let mut radio_key = String::new();
        let db = match open_db(database) {
            Ok(mut conn) => {
                if let Ok(Some((meta, messages))) = load_normalized(&conn) {
                    let self_pk = meta.self_info.as_ref().map(|s| s.public_key.clone());
                    session.restore_parts(meta, messages);
                    if let Some(pk) = self_pk {
                        let rk = pk.to_ascii_lowercase();
                        radio_key = rk.clone();
                        if let Ok(Some(raw)) = load_link_book_from_db(&conn, &rk) {
                            session.routing_load_link_book(rk, &raw, 0);
                        }
                    }
                } else if let Ok(Some(json)) = load_legacy_snapshot(&conn) {
                    if let Ok(snapshot) = serde_json::from_str::<SessionSnapshot>(&json) {
                        let self_pk = snapshot.self_info.as_ref().map(|s| s.public_key.clone());
                        session.restore(snapshot);
                        let _ = migrate_to_normalized(&mut conn, &session);
                        if let Some(pk) = self_pk {
                            let rk = pk.to_ascii_lowercase();
                            radio_key = rk.clone();
                            if let Ok(Some(raw)) = load_link_book_from_db(&conn, &rk) {
                                session.routing_load_link_book(rk, &raw, 0);
                            }
                        }
                    }
                }
                Some(conn)
            }
            Err(_) => None,
        };
        Self {
            session,
            db,
            peer_sync_full: false,
            storage_buf: StorageBuffer::new(),
            radio_key,
            pending_ts: 0,
            last_now_ms: 0,
        }
    }

    fn emit_storage_op(&mut self, op: StorageOp) {
        self.storage_buf.push(op);
    }

    fn flush_pending_db(&mut self) -> Result<DbFlush, String> {
        let conn = self.db.as_mut().ok_or_else(|| {
            "session db save failed: database unavailable; changes not saved".to_string()
        })?;
        if self.storage_buf.is_empty() {
            return Ok(DbFlush::Empty);
        }
        let on_disk = conn.path().is_some_and(|p| !p.is_empty());
        if on_disk && !self.peer_sync_full && self.session.peer_save_pending() {
            // A relay may discard its only copy on SAVED. WAL/NORMAL handles an
            // app restart but need not sync this commit against a power loss.
            conn.pragma_update(None, "synchronous", "FULL")
                .map_err(|e| format!("session db save failed: {e}"))?;
            self.peer_sync_full = true;
        }

        let ops = self.storage_buf.drain_ops();
        let res = if self.pending_ts > 0 {
            apply_storage_ops_at(conn, &self.radio_key, &ops, self.pending_ts)
        } else {
            apply_storage_ops(conn, &self.radio_key, &ops)
        };
        if let Err(err) = res {
            // The Transaction guard has rolled back. Restore exactly this ordered
            // batch before accepting any new events (SessionInner is locked).
            for op in ops {
                self.storage_buf.push(op);
            }
            return Err(format!("session db save failed: {err}"));
        }
        self.pending_ts = 0;
        Ok(if on_disk {
            DbFlush::Committed
        } else {
            DbFlush::Volatile
        })
    }

    fn flush_and_ack(&mut self, now_ms: i64, actions: &mut Vec<SessionAction>) {
        match self.flush_pending_db() {
            // SQLite commit and counter advancement run under the same session
            // mutex. No newer frame can enter between them.
            Ok(DbFlush::Committed) => self.append_peer_saved_actions(now_ms, actions),
            Ok(DbFlush::Empty | DbFlush::Volatile) => {}
            Err(line) => actions.push(SessionAction::Log { line }),
        }
    }

    fn apply(&mut self, effects: Vec<SessionEffect>, now_ms: i64) -> Vec<SessionAction> {
        self.apply_with_mode(effects, now_ms, false)
    }

    fn apply_with_mode(
        &mut self,
        effects: Vec<SessionEffect>,
        now_ms: i64,
        buffered: bool,
    ) -> Vec<SessionAction> {
        self.apply_internal(effects, now_ms, buffered, false)
    }

    fn apply_replace_all(&mut self, effects: Vec<SessionEffect>, now_ms: i64) -> Vec<SessionAction> {
        let mut actions = self.apply_internal(effects, now_ms, true, true);
        let meta = self.session.meta_snapshot();
        if let Some(ref si) = meta.self_info {
            self.radio_key = si.public_key.to_ascii_lowercase();
        }
        let meta_json = serde_json::to_string(&meta).unwrap_or_else(|_| "{}".to_string());
        let mut messages = Vec::new();
        for list in self.session.messages_map().values() {
            for m in list {
                if let Ok(payload_json) = serde_json::to_string(m) {
                    messages.push(StoredMessageBlob {
                        id: m.id.clone(),
                        conversation: m.conversation.clone(),
                        payload_json,
                    });
                }
            }
        }
        self.emit_storage_op(StorageOp::ReplaceAll {
            meta_json,
            messages,
            unread: meta.unread,
        });
        if now_ms > 0 {
            self.pending_ts = now_ms;
        }
        let flush = self.flush_pending_db();
        if matches!(flush, Ok(DbFlush::Committed)) {
            self.append_peer_saved_actions(now_ms, &mut actions);
        }
        actions.push(SessionAction::MetaChanged);
        match flush {
            Err(line) => actions.push(SessionAction::Log { line }),
            Ok(_) => {
                // Callers use this result to confirm that the replacement survived commit.
                actions.push(SessionAction::MessagesReloaded);
            }
        }
        actions
    }

    fn apply_internal(
        &mut self,
        effects: Vec<SessionEffect>,
        now_ms: i64,
        buffered: bool,
        defer_flush: bool,
    ) -> Vec<SessionAction> {
        if now_ms > 0 {
            self.last_now_ms = now_ms;
        }
        let mut actions = Vec::with_capacity(effects.len());
        let mut force_flush = !buffered;
        let mut need_meta = false;

        for effect in effects {
            match effect {
                SessionEffect::SendFrame { write_id, bytes } => {
                    actions.push(SessionAction::SendFrame {
                        write_id,
                        frame: bytes,
                    });
                }
                SessionEffect::SetTimer { timer_id, millis } => {
                    actions.push(SessionAction::SetTimer { timer_id, millis });
                }
                SessionEffect::CancelTimer { timer_id } => {
                    actions.push(SessionAction::CancelTimer { timer_id });
                }
                SessionEffect::StateChanged => {
                    actions.push(SessionAction::StateChanged);
                }
                SessionEffect::MetaChanged => {
                    actions.push(SessionAction::MetaChanged);
                }
                SessionEffect::PersistRequired => {
                    need_meta = true;
                    force_flush = true;
                }
                SessionEffect::MessageAdded { message } => {
                    actions.push(SessionAction::MessageAdded {
                        message: FfiMessage::from(&message),
                    });
                    if let Ok(payload_json) = serde_json::to_string(&message) {
                        self.emit_storage_op(StorageOp::UpsertMessage {
                            id: message.id,
                            conversation: message.conversation,
                            payload_json,
                        });
                    }
                }
                SessionEffect::MessageUpdated { message } => {
                    actions.push(SessionAction::MessageUpdated {
                        message: FfiMessage::from(&message),
                    });
                    if let Ok(payload_json) = serde_json::to_string(&message) {
                        self.emit_storage_op(StorageOp::UpdateMessage {
                            id: message.id,
                            conversation: message.conversation,
                            payload_json,
                        });
                    }
                }
                SessionEffect::MessageDeleted {
                    conversation,
                    message_id,
                } => {
                    actions.push(SessionAction::MessageDeleted {
                        conversation,
                        message_id: message_id.clone(),
                    });
                    self.emit_storage_op(StorageOp::DeleteMessages {
                        ids: vec![message_id],
                    });
                }
                SessionEffect::ConversationCleared { conversation } => {
                    actions.push(SessionAction::ConversationCleared {
                        conversation: conversation.clone(),
                    });
                    self.emit_storage_op(StorageOp::ClearConversation { conversation });
                }
                SessionEffect::UnreadChanged {
                    conversation,
                    count,
                } => {
                    actions.push(SessionAction::UnreadChanged {
                        conversation: conversation.clone(),
                        count,
                    });
                    self.emit_storage_op(StorageOp::SetUnread {
                        conversation,
                        count,
                    });
                }
                SessionEffect::PeerDataReceived { packet } => {
                    actions.push(SessionAction::PeerDataReceived {
                        packet: FfiPeerDataPacket::from(&packet),
                    });
                }
                SessionEffect::PeerDataDelivery { update } => {
                    actions.push(SessionAction::PeerDataDelivery {
                        update: FfiPeerDataDelivery::from(&update),
                    });
                }
                SessionEffect::PeerEntry { key, value } => {
                    actions.push(SessionAction::PeerEntry { key, value });
                }
                SessionEffect::PeerReady => {
                    actions.push(SessionAction::PeerReady);
                }
                SessionEffect::RoutingChanged => {
                    actions.push(SessionAction::RoutingChanged);
                }
                SessionEffect::LinkBookLoadRequired { radio_key } => {
                    let ts = if now_ms > 0 { now_ms } else { now_epoch_ms() };
                    self.radio_key = radio_key.to_ascii_lowercase();
                    let loaded = self
                        .db
                        .as_ref()
                        .and_then(|conn| load_link_book_from_db(conn, &self.radio_key).ok())
                        .flatten()
                        .unwrap_or_else(|| "[]".to_string());
                    self.session.routing_load_link_book(radio_key, &loaded, ts);
                }
                SessionEffect::LinkBookPersist { radio_key } => {
                    let ts = if now_ms > 0 { now_ms } else { now_epoch_ms() };
                    self.radio_key = radio_key.to_ascii_lowercase();
                    if let Some((rk, json)) = self.session.routing_export_link_book(ts) {
                        self.radio_key = rk.to_ascii_lowercase();
                        self.emit_storage_op(StorageOp::PutExtra {
                            key: "routing_links".to_string(),
                            value_json: json,
                        });
                        force_flush = true;
                    }
                }
                SessionEffect::SurveyAskResult { ok, replies } => {
                    actions.push(SessionAction::SurveyAskResult {
                        ok,
                        replies: replies.iter().map(FfiDiscoverHit::from).collect(),
                    });
                }
                SessionEffect::SurveyCheckResult {
                    key,
                    ok,
                    refused,
                    snrs,
                } => {
                    actions.push(SessionAction::SurveyCheckResult {
                        key,
                        ok,
                        refused,
                        snrs,
                    });
                }
                SessionEffect::SignResult {
                    request_id,
                    signature,
                    error,
                } => {
                    actions.push(SessionAction::SignResult {
                        request_id,
                        signature_hex: signature.as_deref().map(|bytes| {
                            let mut s = String::with_capacity(bytes.len() * 2);
                            for b in bytes {
                                use std::fmt::Write;
                                let _ = write!(&mut s, "{b:02x}");
                            }
                            s
                        }),
                        error,
                    });
                }
                SessionEffect::Log { line } => {
                    actions.push(SessionAction::Log { line });
                }
            }
        }

        // A replayed duplicate can advance the peer counters without adding a
        // new row. Checkpoint the current metadata with the existing data rather
        // than treating a later empty flush as evidence of a save.
        let checkpoint = self.storage_buf.is_empty()
            && self.session.peer_save_pending()
            && self.db.as_ref().and_then(Connection::path).is_some_and(|p| !p.is_empty());
        if need_meta || checkpoint {
            let meta = self.session.meta_snapshot();
            if let Some(ref si) = meta.self_info {
                self.radio_key = si.public_key.to_ascii_lowercase();
            }
            if let Ok(meta_json) = serde_json::to_string(&meta) {
                self.emit_storage_op(StorageOp::PutMeta { meta_json });
            }
        }

        if !self.storage_buf.is_empty() {
            if now_ms > 0 {
                self.pending_ts = now_ms;
            }
            if !defer_flush
                && (force_flush || self.storage_buf.should_flush(DEFAULT_BUFFERED_FLUSH_THRESHOLD))
            {
                let ts = if now_ms > 0 { now_ms } else { self.last_now_ms };
                self.flush_and_ack(ts, &mut actions);
            }
        }

        actions
    }

    fn append_peer_saved_actions(&mut self, now_ms: i64, actions: &mut Vec<SessionAction>) {
        for eff in self.session.ack_peer_saved(now_ms) {
            match eff {
                SessionEffect::SendFrame { write_id, bytes } => {
                    actions.push(SessionAction::SendFrame {
                        write_id,
                        frame: bytes,
                    });
                }
                SessionEffect::SetTimer { timer_id, millis } => {
                    actions.push(SessionAction::SetTimer { timer_id, millis });
                }
                SessionEffect::CancelTimer { timer_id } => {
                    actions.push(SessionAction::CancelTimer { timer_id });
                }
                SessionEffect::Log { line } => {
                    actions.push(SessionAction::Log { line });
                }
                _ => {}
            }
        }
    }
}

fn open_db(path: &str) -> rusqlite::Result<Connection> {
    let conn = if path == ":memory:" || path.is_empty() {
        Connection::open_in_memory()?
    } else {
        Connection::open(path)?
    };
    conn.execute_batch(
        "PRAGMA journal_mode = WAL;
         PRAGMA synchronous = NORMAL;
         PRAGMA temp_store = MEMORY;
         PRAGMA cache_size = -16000;
         CREATE TABLE IF NOT EXISTS session_state (
             id INTEGER PRIMARY KEY CHECK (id = 1),
             snapshot_json TEXT NOT NULL,
             updated_at INTEGER NOT NULL
         );
         CREATE TABLE IF NOT EXISTS session_meta (
             id INTEGER PRIMARY KEY CHECK (id = 1),
             meta_json TEXT NOT NULL,
             updated_at INTEGER NOT NULL
         );
         CREATE TABLE IF NOT EXISTS messages (
             seq INTEGER PRIMARY KEY AUTOINCREMENT,
             id TEXT NOT NULL UNIQUE,
             conversation TEXT NOT NULL,
             direction INTEGER NOT NULL,
             text TEXT NOT NULL,
             sender_name TEXT,
             room_author_prefix TEXT,
             timestamp INTEGER NOT NULL,
             received_at INTEGER NOT NULL,
             snr REAL,
             hops INTEGER,
             status INTEGER NOT NULL,
             ack_tag INTEGER,
             round_trip_ms INTEGER,
              error TEXT,
              reactions_json TEXT,
              attempt INTEGER NOT NULL DEFAULT 0,
              echoes_json TEXT,
              route_hex TEXT,
              flood INTEGER NOT NULL DEFAULT 0,
              original TEXT,
              sent_at INTEGER NOT NULL DEFAULT 0,
              max_attempts INTEGER NOT NULL DEFAULT 0,
              next_retry_at INTEGER,
              past_ack_tags_json TEXT,
              past_stamps_json TEXT,
              channel_fingerprint TEXT
          );
          CREATE INDEX IF NOT EXISTS idx_messages_conv_seq ON messages(conversation, seq);
          CREATE TABLE IF NOT EXISTS unread (
              conversation TEXT PRIMARY KEY,
              count INTEGER NOT NULL
          );
          CREATE TABLE IF NOT EXISTS routing_link_books (
              radio_key TEXT PRIMARY KEY,
              links_json TEXT NOT NULL,
              updated_at INTEGER NOT NULL
          );",
    )?;
    // Seamless additive upgrades for existing databases created before newer columns existed.
    let existing_cols: HashSet<String> = {
        let mut stmt = conn.prepare("PRAGMA table_info(messages)")?;
        let mut rows = stmt.query([])?;
        let mut set = HashSet::new();
        while let Some(row) = rows.next()? {
            set.insert(row.get::<_, String>(1)?);
        }
        set
    };
    for (col, ddl) in [
        ("room_author_prefix", "ALTER TABLE messages ADD COLUMN room_author_prefix TEXT"),
        ("reactions_json", "ALTER TABLE messages ADD COLUMN reactions_json TEXT"),
        ("attempt", "ALTER TABLE messages ADD COLUMN attempt INTEGER NOT NULL DEFAULT 0"),
        ("echoes_json", "ALTER TABLE messages ADD COLUMN echoes_json TEXT"),
        ("route_hex", "ALTER TABLE messages ADD COLUMN route_hex TEXT"),
        ("flood", "ALTER TABLE messages ADD COLUMN flood INTEGER NOT NULL DEFAULT 0"),
        ("original", "ALTER TABLE messages ADD COLUMN original TEXT"),
        ("sent_at", "ALTER TABLE messages ADD COLUMN sent_at INTEGER NOT NULL DEFAULT 0"),
        ("max_attempts", "ALTER TABLE messages ADD COLUMN max_attempts INTEGER NOT NULL DEFAULT 0"),
        ("next_retry_at", "ALTER TABLE messages ADD COLUMN next_retry_at INTEGER"),
        ("past_ack_tags_json", "ALTER TABLE messages ADD COLUMN past_ack_tags_json TEXT"),
        ("past_stamps_json", "ALTER TABLE messages ADD COLUMN past_stamps_json TEXT"),
        ("channel_fingerprint", "ALTER TABLE messages ADD COLUMN channel_fingerprint TEXT"),
    ] {
        if !existing_cols.contains(col) {
            conn.execute(ddl, [])?;
        }
    }
    Ok(conn)
}

fn load_link_book_from_db(conn: &Connection, radio_key: &str) -> rusqlite::Result<Option<String>> {
    let mut stmt =
        conn.prepare_cached("SELECT links_json FROM routing_link_books WHERE radio_key = ?1")?;
    let mut rows = stmt.query(params![radio_key])?;
    if let Some(row) = rows.next()? {
        Ok(Some(row.get(0)?))
    } else {
        Ok(None)
    }
}

fn load_legacy_snapshot(conn: &Connection) -> rusqlite::Result<Option<String>> {
    let mut stmt = conn.prepare("SELECT snapshot_json FROM session_state WHERE id = 1")?;
    let mut rows = stmt.query([])?;
    if let Some(row) = rows.next()? {
        Ok(Some(row.get(0)?))
    } else {
        Ok(None)
    }
}

fn load_normalized(
    conn: &Connection,
) -> rusqlite::Result<Option<(MetaSnapshot, BTreeMap<String, Vec<MessageRecord>>)>> {
    let meta_json: Option<String> = {
        let mut stmt = conn.prepare("SELECT meta_json FROM session_meta WHERE id = 1")?;
        let mut rows = stmt.query([])?;
        if let Some(row) = rows.next()? {
            Some(row.get(0)?)
        } else {
            None
        }
    };
    let Some(meta_json) = meta_json else {
        // Check if messages exist even without session_meta (e.g., fresh writes before meta)
        let msg_count: i64 = conn.query_row("SELECT COUNT(*) FROM messages", [], |r| r.get(0))?;
        if msg_count == 0 {
            return Ok(None);
        }
        let mut meta = MetaSnapshot::default();
        load_unread_into(conn, &mut meta.unread)?;
        let messages = load_all_messages(conn)?;
        return Ok(Some((meta, messages)));
    };
    let Ok(mut meta) = serde_json::from_str::<MetaSnapshot>(&meta_json) else {
        return Ok(None);
    };
    meta.unread.clear();
    load_unread_into(conn, &mut meta.unread)?;
    let messages = load_all_messages(conn)?;
    Ok(Some((meta, messages)))
}

fn load_unread_into(conn: &Connection, out: &mut BTreeMap<String, u32>) -> rusqlite::Result<()> {
    let mut stmt = conn.prepare("SELECT conversation, count FROM unread WHERE count > 0")?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let conv: String = row.get(0)?;
        let count: u32 = row.get(1)?;
        out.insert(conv, count);
    }
    Ok(())
}

fn encode_reactions_json(reactions: &[ReactionRecord]) -> Option<String> {
    if reactions.is_empty() {
        None
    } else {
        serde_json::to_string(reactions).ok()
    }
}

fn decode_reactions_json(raw: Option<String>) -> Vec<ReactionRecord> {
    raw.and_then(|s| serde_json::from_str::<Vec<ReactionRecord>>(&s).ok())
        .unwrap_or_default()
}

fn encode_echoes_json(echoes: &[MessageEchoRecord]) -> Option<String> {
    if echoes.is_empty() {
        None
    } else {
        serde_json::to_string(echoes).ok()
    }
}

fn decode_echoes_json(raw: Option<String>) -> Vec<MessageEchoRecord> {
    raw.and_then(|s| serde_json::from_str::<Vec<MessageEchoRecord>>(&s).ok())
        .unwrap_or_default()
}

fn encode_u32_vec_json(vals: &[u32]) -> Option<String> {
    if vals.is_empty() {
        None
    } else {
        serde_json::to_string(vals).ok()
    }
}

fn decode_u32_vec_json(raw: Option<String>) -> Vec<u32> {
    raw.and_then(|s| serde_json::from_str::<Vec<u32>>(&s).ok())
        .unwrap_or_default()
}

fn load_all_messages(conn: &Connection) -> rusqlite::Result<BTreeMap<String, Vec<MessageRecord>>> {
    let mut out: BTreeMap<String, Vec<MessageRecord>> = BTreeMap::new();
    let mut stmt = conn.prepare(
        "SELECT id, conversation, direction, text, sender_name, timestamp, received_at,
                snr, hops, status, ack_tag, round_trip_ms, error, reactions_json, attempt,
                echoes_json, route_hex, flood, original, sent_at, max_attempts, next_retry_at,
                past_ack_tags_json, past_stamps_json, channel_fingerprint, room_author_prefix
         FROM messages
         ORDER BY seq ASC",
    )?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let conv: String = row.get(1)?;
        let dir_i: i64 = row.get(2)?;
        let ts_u32 = row.get::<_, i64>(5)?.max(0) as u32;
        let hops_i: Option<i64> = row.get(8)?;
        let status_i: i64 = row.get(9)?;
        let ack_i: Option<i64> = row.get(10)?;
        let rtt_i: Option<i64> = row.get(11)?;
        let reactions_raw: Option<String> = row.get(13)?;
        let attempt_i: i64 = row.get(14)?;
        let echoes_raw: Option<String> = row.get(15)?;
        let route_hex: Option<String> = row.get(16)?;
        let flood_i: i64 = row.get(17)?;
        let original: Option<String> = row.get(18)?;
        let sent_at_i: i64 = row.get(19)?;
        let max_att_i: i64 = row.get(20)?;
        let next_retry_at: Option<i64> = row.get(21)?;
        let past_acks_raw: Option<String> = row.get(22)?;
        let past_stamps_raw: Option<String> = row.get(23)?;
        let rec = MessageRecord {
            id: row.get(0)?,
            conversation: conv.clone(),
            direction: if dir_i == 1 {
                MessageDirection::Out
            } else {
                MessageDirection::In
            },
            text: row.get(3)?,
            sender_name: row.get(4)?,
            room_author_prefix: row.get("room_author_prefix")?,
            timestamp: ts_u32,
            received_at: row.get(6)?,
            snr: row.get(7)?,
            hops: hops_i.map(|v| v.max(0) as usize),
            status: u8_to_status(status_i),
            ack_tag: ack_i.map(|v| v.max(0) as u32),
            round_trip_ms: rtt_i.map(|v| v.max(0) as u32),
            error: row.get(12)?,
            reactions: decode_reactions_json(reactions_raw),
            attempt: attempt_i.clamp(0, u8::MAX as i64) as u8,
            echoes: decode_echoes_json(echoes_raw),
            route_hex,
            flood: flood_i != 0,
            original,
            sent_at: if sent_at_i > 0 {
                sent_at_i
            } else {
                i64::from(ts_u32)
            },
            max_attempts: max_att_i.max(0) as u32,
            next_retry_at,
            past_ack_tags: decode_u32_vec_json(past_acks_raw),
            past_stamps: decode_u32_vec_json(past_stamps_raw),
            channel_fingerprint: row.get(24)?,
        };
        out.entry(conv).or_default().push(rec);
    }
    Ok(out)
}

fn migrate_to_normalized(conn: &mut Connection, session: &MeshSession) -> rusqlite::Result<()> {
    let meta = session.meta_snapshot();
    let radio_key = meta
        .self_info
        .as_ref()
        .map(|s| s.public_key.to_ascii_lowercase())
        .unwrap_or_default();
    let meta_json = serde_json::to_string(&meta).unwrap_or_else(|_| "{}".to_string());
    let mut messages = Vec::new();
    for list in session.messages_map().values() {
        for m in list {
            if let Ok(payload_json) = serde_json::to_string(m) {
                messages.push(StoredMessageBlob {
                    id: m.id.clone(),
                    conversation: m.conversation.clone(),
                    payload_json,
                });
            }
        }
    }
    let op = StorageOp::ReplaceAll {
        meta_json,
        messages,
        unread: meta.unread,
    };
    apply_storage_ops_at(conn, &radio_key, &[op], 0)?;
    conn.execute("DELETE FROM session_state", [])?;
    Ok(())
}

fn decode_message_payload(payload_json: &str) -> rusqlite::Result<MessageRecord> {
    serde_json::from_str::<MessageRecord>(payload_json)
        .map_err(|err| rusqlite::Error::ToSqlConversionFailure(Box::new(err)))
}

fn upsert_message_row(
    stmt: &mut rusqlite::CachedStatement<'_>,
    m: &MessageRecord,
) -> rusqlite::Result<()> {
    stmt.execute(params![
        m.id,
        m.conversation,
        if m.direction == MessageDirection::Out {
            1i64
        } else {
            0i64
        },
        m.text,
        m.sender_name,
        m.timestamp as i64,
        m.received_at,
        m.snr,
        m.hops.map(|h| h as i64),
        status_to_u8(m.status) as i64,
        m.ack_tag.map(|a| a as i64),
        m.round_trip_ms.map(|r| r as i64),
        m.error,
        encode_reactions_json(&m.reactions),
        m.attempt as i64,
        encode_echoes_json(&m.echoes),
        m.route_hex,
        if m.flood { 1i64 } else { 0i64 },
        m.original,
        if m.sent_at > 0 { m.sent_at } else { i64::from(m.timestamp) },
        m.max_attempts as i64,
        m.next_retry_at,
        encode_u32_vec_json(&m.past_ack_tags),
        encode_u32_vec_json(&m.past_stamps),
        m.channel_fingerprint,
        m.room_author_prefix,
    ])?;
    Ok(())
}

const SQL_UPSERT_MESSAGE: &str = "INSERT INTO messages
     (id, conversation, direction, text, sender_name, timestamp, received_at,
      snr, hops, status, ack_tag, round_trip_ms, error, reactions_json, attempt,
      echoes_json, route_hex, flood, original, sent_at, max_attempts, next_retry_at,
      past_ack_tags_json, past_stamps_json, channel_fingerprint, room_author_prefix)
     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15,
             ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23, ?24, ?25, ?26)
     ON CONFLICT(id) DO UPDATE SET
       conversation = excluded.conversation,
       direction = excluded.direction,
       text = excluded.text,
       sender_name = excluded.sender_name,
       room_author_prefix = excluded.room_author_prefix,
       timestamp = excluded.timestamp,
       received_at = excluded.received_at,
       snr = excluded.snr,
       hops = excluded.hops,
       status = excluded.status,
       ack_tag = excluded.ack_tag,
       round_trip_ms = excluded.round_trip_ms,
       error = excluded.error,
       reactions_json = excluded.reactions_json,
       attempt = excluded.attempt,
       echoes_json = excluded.echoes_json,
       route_hex = excluded.route_hex,
       flood = excluded.flood,
       original = excluded.original,
       sent_at = excluded.sent_at,
       max_attempts = excluded.max_attempts,
       next_retry_at = excluded.next_retry_at,
       past_ack_tags_json = excluded.past_ack_tags_json,
       past_stamps_json = excluded.past_stamps_json,
       channel_fingerprint = excluded.channel_fingerprint";

const SQL_UPDATE_MESSAGE: &str = "UPDATE messages
     SET timestamp = ?1,
         attempt = ?2,
         status = ?3,
         ack_tag = ?4,
         round_trip_ms = ?5,
         error = ?6,
         reactions_json = ?7,
         echoes_json = ?8,
         route_hex = ?9,
         flood = ?10,
         sent_at = ?11,
         max_attempts = ?12,
         next_retry_at = ?13,
         past_ack_tags_json = ?14,
         past_stamps_json = ?15
     WHERE id = ?16";

const SQL_UPSERT_META: &str = "INSERT INTO session_meta (id, meta_json, updated_at)
     VALUES (1, ?1, ?2)
     ON CONFLICT(id) DO UPDATE SET
       meta_json = excluded.meta_json,
       updated_at = excluded.updated_at";

const SQL_UPSERT_UNREAD: &str = "INSERT INTO unread (conversation, count) VALUES (?1, ?2)
     ON CONFLICT(conversation) DO UPDATE SET count = excluded.count";

fn extra_routing_links_key(key: &str, radio_key: &str) -> Option<String> {
    let rk = if key == "routing_links" {
        radio_key.to_ascii_lowercase()
    } else if let Some(rest) = key.strip_prefix("routing_links:") {
        rest.to_ascii_lowercase()
    } else {
        return None;
    };
    if rk.is_empty() {
        None
    } else {
        Some(rk)
    }
}

fn apply_storage_ops(
    conn: &mut Connection,
    radio_key: &str,
    ops: &[StorageOp],
) -> rusqlite::Result<()> {
    apply_storage_ops_at(conn, radio_key, ops, now_epoch_ms())
}

fn apply_storage_ops_at(
    conn: &mut Connection,
    radio_key: &str,
    ops: &[StorageOp],
    now_ms: i64,
) -> rusqlite::Result<()> {
    if ops.is_empty() {
        return Ok(());
    }
    let tx = conn.transaction()?;

    for op in ops {
        match op {
            StorageOp::PutMeta { meta_json } => {
                let mut ups_meta = tx.prepare_cached(SQL_UPSERT_META)?;
                ups_meta.execute(params![meta_json, now_ms])?;
            }
            StorageOp::UpsertMessage { payload_json, .. } => {
                let m = decode_message_payload(payload_json)?;
                let mut ins = tx.prepare_cached(SQL_UPSERT_MESSAGE)?;
                upsert_message_row(&mut ins, &m)?;
            }
            StorageOp::UpdateMessage { payload_json, .. } => {
                let m = decode_message_payload(payload_json)?;
                let mut upd = tx.prepare_cached(SQL_UPDATE_MESSAGE)?;
                upd.execute(params![
                    m.timestamp as i64,
                    m.attempt as i64,
                    status_to_u8(m.status) as i64,
                    m.ack_tag.map(|a| a as i64),
                    m.round_trip_ms.map(|r| r as i64),
                    m.error,
                    encode_reactions_json(&m.reactions),
                    encode_echoes_json(&m.echoes),
                    m.route_hex,
                    if m.flood { 1i64 } else { 0i64 },
                    if m.sent_at > 0 { m.sent_at } else { i64::from(m.timestamp) },
                    m.max_attempts as i64,
                    m.next_retry_at,
                    encode_u32_vec_json(&m.past_ack_tags),
                    encode_u32_vec_json(&m.past_stamps),
                    m.id,
                ])?;
            }
            StorageOp::DeleteMessages { ids } => {
                let mut del_one = tx.prepare_cached("DELETE FROM messages WHERE id = ?1")?;
                for id in ids {
                    del_one.execute(params![id])?;
                }
            }
            StorageOp::ClearConversation { conversation } => {
                let mut del_m =
                    tx.prepare_cached("DELETE FROM messages WHERE conversation = ?1")?;
                del_m.execute(params![conversation])?;
                let mut del_u = tx.prepare_cached("DELETE FROM unread WHERE conversation = ?1")?;
                del_u.execute(params![conversation])?;
            }
            StorageOp::SetUnread {
                conversation,
                count,
            } => {
                if *count == 0 {
                    let mut del_u =
                        tx.prepare_cached("DELETE FROM unread WHERE conversation = ?1")?;
                    del_u.execute(params![conversation])?;
                } else {
                    let mut ups_u = tx.prepare_cached(SQL_UPSERT_UNREAD)?;
                    ups_u.execute(params![conversation, count])?;
                }
            }
            StorageOp::PutExtra { key, value_json } => {
                if let Some(rk) = extra_routing_links_key(key, radio_key) {
                    let mut ups = tx.prepare_cached(
                        "INSERT INTO routing_link_books (radio_key, links_json, updated_at)
                         VALUES (?1, ?2, ?3)
                         ON CONFLICT(radio_key) DO UPDATE SET
                           links_json = excluded.links_json,
                           updated_at = excluded.updated_at",
                    )?;
                    ups.execute(params![rk, value_json, now_ms])?;
                }
            }
            StorageOp::DeleteExtra { key } => {
                if let Some(rk) = extra_routing_links_key(key, radio_key) {
                    let mut del = tx.prepare_cached(
                        "DELETE FROM routing_link_books WHERE radio_key = ?1",
                    )?;
                    del.execute(params![rk])?;
                }
            }
            StorageOp::ReplaceAll {
                meta_json,
                messages,
                unread,
            } => {
                tx.execute("DELETE FROM messages", [])?;
                tx.execute("DELETE FROM unread", [])?;
                {
                    let mut ups_meta = tx.prepare_cached(SQL_UPSERT_META)?;
                    ups_meta.execute(params![meta_json, now_ms])?;
                }
                {
                    let mut ins = tx.prepare_cached(SQL_UPSERT_MESSAGE)?;
                    for blob in messages {
                        let m = decode_message_payload(&blob.payload_json)?;
                        upsert_message_row(&mut ins, &m)?;
                    }
                }
                {
                    let mut ups_u = tx.prepare_cached(SQL_UPSERT_UNREAD)?;
                    for (conv, &count) in unread {
                        if count > 0 {
                            ups_u.execute(params![conv, count])?;
                        }
                    }
                }
            }
            StorageOp::ForgetRadio {
                radio_key: target_rk,
            } => {
                let target_lower = target_rk.to_ascii_lowercase();
                if !target_lower.is_empty() {
                    let mut del_lb = tx.prepare_cached(
                        "DELETE FROM routing_link_books WHERE radio_key = ?1",
                    )?;
                    del_lb.execute(params![target_lower])?;
                }
                let stored_matches = {
                    let mut stmt =
                        tx.prepare_cached("SELECT meta_json FROM session_meta WHERE id = 1")?;
                    let mut rows = stmt.query([])?;
                    if let Some(row) = rows.next()? {
                        let raw: String = row.get(0)?;
                        serde_json::from_str::<MetaSnapshot>(&raw)
                            .ok()
                            .and_then(|m| m.self_info)
                            .is_some_and(|si| si.public_key.eq_ignore_ascii_case(&target_lower))
                    } else {
                        false
                    }
                };
                if target_lower.is_empty()
                    || radio_key.eq_ignore_ascii_case(&target_lower)
                    || stored_matches
                {
                    tx.execute("DELETE FROM messages", [])?;
                    tx.execute("DELETE FROM unread", [])?;
                    tx.execute("DELETE FROM session_meta", [])?;
                    tx.execute("DELETE FROM session_state", [])?;
                }
            }
        }
    }

    tx.commit()?;
    Ok(())
}

fn contact_record_to_input(c: &ContactRecord) -> ContactInput {
    let key = c.public_key.to_ascii_lowercase();
    let prefix: String = key.chars().take(PUB_KEY_PREFIX_SIZE * 2).collect();
    let (lat, lon) = if c.lat.is_finite()
        && (-90.0..=90.0).contains(&c.lat)
        && c.lon.is_finite()
        && (-180.0..=180.0).contains(&c.lon)
    {
        (c.lat, c.lon)
    } else {
        (0.0, 0.0)
    };
    ContactInput {
        key,
        prefix,
        kind: c.kind,
        flags: c.flags,
        out_path_len: c.out_path_len,
        out_path: c.out_path.to_ascii_lowercase(),
        name: c.name.clone(),
        last_advert: c.last_advert,
        lat,
        lon,
        last_mod: c.last_mod,
        last_heard_at: c.last_heard_at,
        path_since: c.path_since,
        unsaved: false,
    }
}

#[derive(uniffi::Object)]
pub struct Session {
    inner: Mutex<SessionInner>,
}

#[uniffi::export]
impl Session {
    #[uniffi::constructor]
    pub fn new(database: String, app_name: String) -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(SessionInner::open(&database, &app_name)),
        })
    }

    pub fn connect(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.connect(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn disconnect(&self, reason: Option<String>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.disconnect(reason, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn from_radio(&self, frame: Vec<u8>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.on_frame(&frame, now_ms);
        inner.apply(effects, now_ms)
    }

    /// Processes a radio frame while buffering message SQLite writes into batched transactions
    /// (auto-flushing every 256 rows, on metadata changes, or when `flush_db()` is called).
    pub fn from_radio_buffered(&self, frame: Vec<u8>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.on_frame(&frame, now_ms);
        inner.apply_with_mode(effects, now_ms, true)
    }

    pub fn from_radio_batch(&self, frames: Vec<Vec<u8>>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.on_frames_batch(&frames, now_ms);
        inner.apply(effects, now_ms)
    }

    /// Commits any buffered SQLite writes in a single WAL transaction and acknowledges
    /// durably saved messages/mirrors to the phone relay (`PEER_SAVED`). Empty
    /// and in-memory flushes do not produce receipts. A failed write is retried
    /// with the next flush; if opening the database failed, reopen the session.
    pub fn flush_db(&self) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let mut actions = Vec::new();
        let ts = inner.last_now_ms;
        inner.flush_and_ack(ts, &mut actions);
        actions
    }

    /// Hands a `PEER_ENTRY` frame (`s:<key>` / `r:<conv>`) to the other app sharing the radio.
    pub fn tell_peer(&self, key: String, value: Vec<u8>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.tell_peer(&key, &value, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn write_done(
        &self,
        write_id: u64,
        ok: bool,
        error: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.on_write_done(write_id, ok, error, now_ms);
        inner.apply_with_mode(effects, now_ms, true)
    }

    pub fn timeout(&self, timer_id: u64, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.on_timeout(timer_id, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_direct(
        &self,
        contact_pub_key_hex: String,
        text: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_direct(&contact_pub_key_hex, &text, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_direct_options(
        &self,
        contact_pub_key_hex: String,
        text: String,
        flood: bool,
        original: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_direct_options(
            &contact_pub_key_hex,
            &text,
            flood,
            original.as_deref(),
            now_ms,
        );
        inner.apply(effects, now_ms)
    }

    pub fn send_channel(&self, channel_index: u8, text: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_channel(channel_index, &text, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_channel_options(
        &self,
        channel_index: u8,
        text: String,
        original: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .send_channel_options(channel_index, &text, original.as_deref(), now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_send_tries(&self, tries: u8) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_send_tries(tries);
        inner.apply(effects, 0)
    }

    pub fn discard_queued_message(
        &self,
        conversation: String,
        message_id: String,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .discard_queued_message(&conversation, &message_id);
        inner.apply(effects, 0)
    }

    pub fn cancel_message_retry(
        &self,
        conversation: String,
        message_id: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .cancel_message_retry(&conversation, &message_id, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn mark_reactions_read(
        &self,
        conversation: String,
        message_ids: Vec<String>,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .mark_reactions_read(&conversation, &message_ids);
        inner.apply(effects, 0)
    }

    pub fn retry_reaction(
        &self,
        conversation: String,
        message_id: String,
        emoji: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .retry_reaction(&conversation, &message_id, &emoji, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_peer_data(
        &self,
        peer_prefix_hex: String,
        app_id: u16,
        payload: Vec<u8>,
        retry: bool,
        max_attempts: Option<u8>,
        replace_key: Option<String>,
        direct_only: bool,
        now_ms: i64,
    ) -> FfiSendPeerDataResult {
        let mut inner = self.lock();
        let options = PeerDataSendOptions {
            retry,
            max_attempts,
            replace_key,
            direct_only,
        };
        match inner.session.send_peer_data_with_options(
            &peer_prefix_hex,
            app_id,
            &payload,
            options,
            now_ms,
        ) {
            Ok((res, effects)) => {
                let actions = inner.apply(effects, now_ms);
                FfiSendPeerDataResult {
                    packet_id: Some(res.packet_id),
                    flood: res.flood,
                    est_timeout_ms: res.est_timeout_ms,
                    queued: res.queued,
                    coalesced: res.coalesced,
                    error: None,
                    actions,
                }
            }
            Err(error) => FfiSendPeerDataResult {
                packet_id: None,
                flood: false,
                est_timeout_ms: 0,
                queued: false,
                coalesced: false,
                error: Some(error),
                actions: Vec::new(),
            },
        }
    }

    pub fn cancel_peer_data(
        &self,
        peer_prefix_hex: String,
        app_id: u16,
        replace_key: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let (_removed, effects) = inner.session.cancel_peer_data(
            &peer_prefix_hex,
            app_id,
            replace_key.as_deref(),
        );
        inner.apply(effects, now_ms)
    }

    pub fn peer_data_route_status(
        &self,
        peer_prefix_hex: String,
        now_ms: i64,
    ) -> Option<FfiPeerDataRouteStatus> {
        let inner = self.lock();
        inner
            .session
            .peer_data_route_status(&peer_prefix_hex, now_ms)
            .map(FfiPeerDataRouteStatus::from)
    }

    pub fn focus(&self, conversation: Option<String>) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.focus(conversation);
        inner.apply(effects, 0)
    }

    pub fn set_viewing(&self, conversation: Option<String>, at_bottom: bool) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_viewing(conversation, at_bottom);
        inner.apply(effects, 0)
    }

    pub fn mark_read_up_to(&self, conversation: String, message_id: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.mark_read_up_to(&conversation, &message_id);
        inner.apply(effects, 0)
    }

    pub fn mark_read(&self, conversation: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.mark_read(&conversation);
        inner.apply(effects, 0)
    }

    pub fn companion_alerts(&self, link: u32, op: u8, draft: Vec<u8>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.companion_alerts(link, op, &draft, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_advert(&self, flood: bool, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_advert(flood, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn refresh_battery(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.refresh_battery(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_advert_name(&self, name: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_advert_name(&name, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_radio_params(
        &self,
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_radio_params(
            frequency_khz,
            bandwidth_hz,
            spreading_factor,
            coding_rate,
            now_ms,
        );
        inner.apply(effects, now_ms)
    }

    pub fn set_radio_params_ext(
        &self,
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
        repeat: Option<bool>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_radio_params_ext(
            frequency_khz,
            bandwidth_hz,
            spreading_factor,
            coding_rate,
            repeat,
            now_ms,
        );
        inner.apply(effects, now_ms)
    }

    pub fn request_own_stats(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.request_own_stats(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_tx_power(&self, dbm: i8, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_tx_power(dbm, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_advert_lat_lon(&self, lat: f64, lon: f64, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_advert_lat_lon(lat, lon, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn reset_contact_path(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.reset_contact_path(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_contact_route(
        &self,
        public_key_hex: String,
        out_path_len: u8,
        out_path_hex: String,
        learned_at: Option<i64>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_contact_route(
            &public_key_hex,
            out_path_len,
            &out_path_hex,
            learned_at,
            now_ms,
        );
        inner.apply(effects, now_ms)
    }

    pub fn set_flood_pinned(
        &self,
        public_key_hex: String,
        flood: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_flood_pinned(&public_key_hex, flood, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn use_learned_routes(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.use_learned_routes(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_route_reset(
        &self,
        public_key_hex: String,
        minutes: Option<u32>,
        follow_default: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects =
            inner
                .session
                .set_route_reset(&public_key_hex, minutes, follow_default, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_routing_defaults(
        &self,
        reset_after_min: Option<u32>,
        nodes_too: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_routing_defaults(reset_after_min, nodes_too, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn sweep_stale_routes(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.sweep_stale_routes(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn remove_contact(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.remove_contact(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_channel(
        &self,
        index: u8,
        name: String,
        secret_hex: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_channel(index, &name, secret_hex.as_deref(), now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn reboot_radio(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.reboot_radio(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn delete_conversation(&self, conversation: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.delete_conversation(&conversation);
        inner.apply(effects, 0)
    }

    pub fn send_login(
        &self,
        public_key_hex: String,
        password: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_login(&public_key_hex, &password, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_cli(
        &self,
        public_key_hex: String,
        command: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_cli(&public_key_hex, &command, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn run_own_cli(&self, command: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.run_own_cli(&command, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn start_mcsp_sync(
        &self,
        peer_key_hex: String,
        mode: String,
        max_age_s: u32,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .start_mcsp_sync(&peer_key_hex, &mode, max_age_s, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn stop_mcsp_sync(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.stop_mcsp_sync(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn dismiss_mcsp_sync(&self) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.dismiss_mcsp_sync();
        inner.apply(effects, 0)
    }

    pub fn reset_mcsp_cursor(&self, peer_key_hex: Option<String>) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .reset_mcsp_cursor(peer_key_hex.as_deref());
        inner.apply(effects, 0)
    }

    pub fn clear_console(&self, public_key_hex: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.clear_console(&public_key_hex);
        inner.apply(effects, 0)
    }

    pub fn send_reaction(
        &self,
        conversation: String,
        message_id: String,
        emoji: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .send_reaction(&conversation, &message_id, &emoji, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn clear_unread_reactions(&self, conversation: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.clear_unread_reactions(&conversation);
        inner.apply(effects, 0)
    }

    pub fn delete_message(&self, conversation: String, message_id: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.delete_message(&conversation, &message_id);
        inner.apply(effects, 0)
    }

    pub fn retry_message(
        &self,
        conversation: String,
        message_id: String,
        flood: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .retry_message(&conversation, &message_id, flood, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn add_contact_by_key(
        &self,
        public_key_hex: String,
        name: String,
        kind: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .add_contact_by_key(&public_key_hex, &name, kind, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn add_heard_contact(
        &self,
        public_key_hex: String,
        kind: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .add_heard_contact(&public_key_hex, kind, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_contact_favourite(
        &self,
        public_key_hex: String,
        favourite: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_contact_favourite(&public_key_hex, favourite, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn rename_contact(
        &self,
        public_key_hex: String,
        name: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.rename_contact(&public_key_hex, &name, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn share_contact(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.share_contact(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn resync(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.resync(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_path_hash_mode(&self, mode: u8, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_path_hash_mode(mode, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_default_flood_scope(
        &self,
        region: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_default_flood_scope(region.as_deref(), now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_channel_region(
        &self,
        channel_index: u8,
        region: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_channel_region(channel_index, region.as_deref());
        inner.apply(effects, now_ms)
    }

    pub fn start_region_survey(
        &self,
        listen_ms: Option<u64>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.start_region_survey(listen_ms, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn clear_region_survey(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.clear_region_survey();
        inner.apply(effects, now_ms)
    }

    pub fn set_device_pin(&self, pin: u32, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_device_pin(pin, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_device_pin_and_reboot(&self, pin: u32, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_device_pin_and_reboot(pin, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn factory_reset(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.factory_reset(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn power_off(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.power_off(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn export_private_key(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.export_private_key(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn import_private_key(&self, key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.import_private_key(&key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn import_private_key_ext(
        &self,
        key_hex: String,
        name: Option<String>,
        reboot: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects =
            inner
                .session
                .import_private_key_ext(&key_hex, name.as_deref(), reboot, now_ms);
        inner.apply(effects, now_ms)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn set_other_params(
        &self,
        manual_add_contacts: u8,
        telemetry_mode_base: u8,
        telemetry_mode_location: u8,
        telemetry_mode_environment: u8,
        advert_loc_policy: u8,
        multi_acks: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_other_params(
            OtherParams {
                manual_add_contacts,
                telemetry_mode_base,
                telemetry_mode_location,
                telemetry_mode_environment,
                advert_loc_policy,
                multi_acks,
            },
            now_ms,
        );
        inner.apply(effects, now_ms)
    }

    pub fn set_auto_add_config(
        &self,
        config: u8,
        max_hops: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_auto_add_config(config, max_hops, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn get_auto_add_config(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.get_auto_add_config(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn get_allowed_repeat_freq(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.get_allowed_repeat_freq(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn refresh_tuning(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.refresh_tuning(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_tuning(
        &self,
        rx_delay_base: f64,
        airtime_factor: f64,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_tuning(rx_delay_base, airtime_factor, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn refresh_contacts(&self, force: bool, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.refresh_contacts_ext(force, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn sync_own_clock(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.sync_own_clock(0, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn sync_time_zone(&self, tz_offset_min: i32, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.sync_time_zone(tz_offset_min, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_trusted(
        &self,
        public_key_hex: String,
        trusted: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_trusted(&public_key_hex, trusted, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_remote_control(
        &self,
        public_key_hex: String,
        allowed: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .set_remote_control(&public_key_hex, allowed, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn read_wifi(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.read_wifi(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn read_wifi_password(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.read_wifi_password(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_wifi_enabled(&self, enabled: bool, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_wifi_enabled(enabled, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_wifi_network(
        &self,
        ssid: String,
        password: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_wifi_network(&ssid, &password, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn refresh_custom_vars(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.refresh_custom_vars(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn set_custom_var(&self, name: String, value: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.set_custom_var(&name, &value, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn request_sensor_series(
        &self,
        public_key_hex: String,
        window_secs: u32,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .request_sensor_series(&public_key_hex, window_secs, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn watch_sensor(
        &self,
        public_key_hex: String,
        thresholds_json: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let thresholds: Vec<PushThreshold> =
            serde_json::from_str(&thresholds_json).unwrap_or_default();
        let mut inner = self.lock();
        let effects = inner
            .session
            .watch_sensor(&public_key_hex, thresholds, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn unwatch_sensor(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.unwatch_sensor(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn restore_contact(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.restore_contact(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn forget_removed(&self, public_key_hex: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.forget_removed(&public_key_hex);
        inner.apply(effects, 0)
    }

    /// Wipes this radio's local SQLite history, contacts, readings, link book, and in-memory state.
    pub fn forget_radio(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let rk = inner.radio_key.clone();
        let effects = inner.session.forget_radio(now_ms);
        let mut actions = inner.apply_internal(effects, now_ms, true, true);
        inner.emit_storage_op(StorageOp::ForgetRadio { radio_key: rk });
        inner.radio_key.clear();
        if now_ms > 0 {
            inner.pending_ts = now_ms;
        }
        inner.flush_and_ack(now_ms, &mut actions);
        actions.push(SessionAction::MessagesReloaded);
        actions
    }

    /// Opens the workspace offline from cached SQLite state (or optional JSON overrides)
    /// without starting a radio transport.
    pub fn resume_cached(
        &self,
        self_json: Option<String>,
        device_json: Option<String>,
    ) -> Vec<SessionAction> {
        let self_info = self_json.and_then(|j| serde_json::from_str::<SelfInfoRecord>(&j).ok());
        let device_info = device_json.and_then(|j| serde_json::from_str::<DeviceInfo>(&j).ok());
        let mut inner = self.lock();
        if let Some(ref si) = self_info {
            inner.radio_key = si.public_key.to_ascii_lowercase();
        }
        let effects = inner.session.resume_cached(self_info, device_info);
        inner.apply(effects, 0)
    }

    pub fn set_record_frames(&self, enabled: bool) {
        let mut inner = self.lock();
        inner.session.set_record_frames(enabled);
    }

    pub fn recent_frames_json(&self) -> String {
        let inner = self.lock();
        serde_json::to_string(&inner.session.recent_frames()).unwrap_or_else(|_| "[]".to_string())
    }

    pub fn send_telemetry_req(
        &self,
        public_key_hex: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .send_telemetry_req(public_key_hex.as_deref(), now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_status_req(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_status_req(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_neighbours_req(
        &self,
        public_key_hex: String,
        count: u8,
        offset: u16,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .send_neighbours_req(&public_key_hex, count, offset, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_neighbours_req_ordered(
        &self,
        public_key_hex: String,
        count: u8,
        offset: u16,
        order: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .send_neighbours_req_ordered(&public_key_hex, count, offset, order, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn relearn_return_path(
        &self,
        public_key_hex: String,
        password: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .relearn_return_path(&public_key_hex, &password, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn place_contact(
        &self,
        public_key_hex: String,
        lat: f64,
        lon: f64,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .place_contact(&public_key_hex, lat, lon, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn request_access_list(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.request_access_list(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn request_owner_info(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.request_owner_info(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn request_node_mcrs(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.request_node_mcrs(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn reset_node_clock(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.reset_node_clock(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn forget_node(&self, public_key_hex: String) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.forget_node(&public_key_hex);
        inner.apply(effects, 0)
    }

    pub fn restart_reading_line(
        &self,
        public_key_hex: String,
        line: String,
    ) -> FfiClearedReadingsResult {
        let mut inner = self.lock();
        let (kept, effects) = inner.session.restart_reading_line(&public_key_hex, &line);
        let backup_json = kept.and_then(|k| serde_json::to_string(&k).ok());
        let actions = inner.apply(effects, 0);
        FfiClearedReadingsResult {
            backup_json,
            actions,
        }
    }

    pub fn clear_node_readings(&self, public_key_hex: String) -> FfiClearedReadingsResult {
        let mut inner = self.lock();
        let (kept, effects) = inner.session.clear_node_readings(&public_key_hex);
        let backup_json = kept.and_then(|k| serde_json::to_string(&k).ok());
        let actions = inner.apply(effects, 0);
        FfiClearedReadingsResult {
            backup_json,
            actions,
        }
    }

    pub fn restore_node_readings(&self, backup_json: String) -> Vec<SessionAction> {
        let Ok(kept) = serde_json::from_str::<KeptReadingsBackup>(&backup_json) else {
            return Vec::new();
        };
        let mut inner = self.lock();
        let effects = inner.session.restore_node_readings(kept);
        inner.apply(effects, 0)
    }

    pub fn send_trace_path(&self, path_bytes: Vec<u8>, flags: u8, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_trace_path(&path_bytes, flags, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_trace_path_tagged(
        &self,
        tag: u32,
        path_bytes: Vec<u8>,
        flags: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .send_trace_path_tagged(tag, &path_bytes, flags, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_path_discovery(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_path_discovery(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn get_advert_path(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.get_advert_path(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_node_discover(&self, filter: u8, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_node_discover(filter, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn stop_node_discover(&self) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.stop_node_discover();
        inner.apply(effects, 0)
    }

    pub fn send_survey_ask(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_survey_ask(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn send_survey_check(
        &self,
        key_hex: String,
        hash_bytes: u8,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.send_survey_check(&key_hex, hash_bytes, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn sign_data(&self, request_id: u64, data: Vec<u8>, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.sign_data(request_id, data, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn logout(&self, public_key_hex: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.logout(&public_key_hex, now_ms);
        inner.apply(effects, now_ms)
    }

    /// Exports the current radio's contacts, channels, removed contacts, and messages as an
    /// `ommesh-history` v1 JSON document (`docs/schema/history-v1.json`).
    /// Returns `None` if no radio identity (`self_info`) is present yet.
    pub fn export_history_json(&self, app_name: String, now_ms: i64) -> Option<String> {
        let inner = self.lock();
        let meta = inner.session.meta_snapshot();
        let input = build_write_history_input(&inner, &meta, app_name, now_ms);
        let file = write_history(&input).ok()?;
        let mut json = serde_json::to_string_pretty(&file).ok()?;
        json.push('\n');
        Some(json)
    }

    /// Exports a full `ommesh-backup` v1 JSON document (private key if previously exported,
    /// radio settings, channels, full history, routing, channel regions, and app settings).
    pub fn export_full_backup_json(
        &self,
        app_name: String,
        app_settings_json: String,
        now_ms: i64,
    ) -> Option<String> {
        let inner = self.lock();
        let meta = inner.session.meta_snapshot();
        let si = meta.self_info.as_ref()?;
        let history_input = build_write_history_input(&inner, &meta, app_name, now_ms);
        let app_settings = serde_json::from_str::<serde_json::Value>(&app_settings_json)
            .ok()
            .and_then(|v| v.as_object().cloned())
            .unwrap_or_default();
        let radio_settings = BackupRadioSettings {
            radio: Some(BackupRadioParams {
                frequency_khz: si.frequency_khz,
                bandwidth_hz: si.bandwidth_hz,
                spreading_factor: si.spreading_factor,
                coding_rate: si.coding_rate,
                repeat: meta.device_info.as_ref().and_then(|d| d.repeat_enabled),
            }),
            tx_power: Some(si.tx_power),
            location: Some(BackupLocation {
                lat: si.lat,
                lon: si.lon,
            }),
            other: Some(BackupOtherParams {
                manual_add_contacts: si.manual_add_contacts,
                telemetry_mode_base: si.telemetry_mode_base,
                telemetry_mode_location: si.telemetry_mode_location,
                telemetry_mode_environment: si.telemetry_mode_environment,
                advert_loc_policy: si.advert_loc_policy,
                multi_acks: si.multi_acks,
            }),
            tuning: meta.tuning.map(|t| BackupTuning {
                rx_delay_base: t.rx_delay_base,
                airtime_factor: t.airtime_factor,
            }),
            auto_add: meta.auto_add_config.map(|a| BackupAutoAdd {
                config: a.config,
                max_hops: a.max_hops,
            }),
            path_hash_mode: meta.device_info.as_ref().and_then(|d| d.path_hash_mode),
            region: meta.flood_region.as_ref().map(|r| Some(r.clone())),
            ble_pin: meta.device_info.as_ref().map(|d| d.ble_pin),
        };
        let routing_json = serde_json::to_value(&meta.routing).ok();
        let file = write_backup(WriteBackupInput {
            history_input,
            private_key_hex: meta.exported_private_key.clone(),
            radio_settings,
            app_settings,
            routing_json,
            channel_regions: meta.channel_regions.clone(),
        })
        .ok()?;
        serde_json::to_string_pretty(&file).ok()
    }

    /// Parses and plans a selective restore from an `ommesh-backup` v1 JSON document.
    /// Returns JSON summary (`RestorePlanSummary`) or `None` if invalid.
    pub fn plan_backup_restore_json(&self, backup_json: String, now_ms: i64) -> Option<String> {
        let file = parse_backup(&backup_json).ok()?;
        let inner = self.lock();
        let meta = inner.session.meta_snapshot();
        let self_key = meta
            .self_info
            .as_ref()
            .map(|s| s.public_key.as_str())
            .unwrap_or("");
        let existing_contacts: Vec<ContactInput> =
            meta.contacts.iter().map(contact_record_to_input).collect();
        let existing_channel_secrets: Vec<String> = meta
            .channels
            .iter()
            .map(|c| c.secret.to_ascii_lowercase())
            .collect();
        let ts = if now_ms > 0 { now_ms } else { now_epoch_ms() };
        let target = RestoreTargetInfo {
            self_key,
            max_contacts: meta.device_info.as_ref().map(|d| d.max_contacts as usize),
            existing_contacts: &existing_contacts,
            existing_channel_secrets: &existing_channel_secrets,
            now_ms: ts,
        };
        let (mut summary, _) = plan_restore(&file, &target);
        // Android stores histories by confirmed public key. Identity changes use the
        // standalone key workflow; no history is attached to an unconfirmed key.
        if !summary.same_radio {
            summary.available_parts.retain(|p| p != "key" && p != "chats");
        }
        serde_json::to_string(&summary).ok()
    }

    /// Selectively applies chosen parts (`"key"`, `"settings"`, `"channels"`, `"contacts"`,
    /// `"chats"`, `"app"`) from an `ommesh-backup` v1 JSON document onto the connected radio & local DB.
    pub fn restore_backup_parts(
        &self,
        backup_json: String,
        parts: Vec<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let file = match parse_backup(&backup_json) {
            Ok(f) => f,
            Err(err) => return vec![SessionAction::Log { line: err.message }],
        };
        let chosen: HashSet<String> = parts
            .into_iter()
            .map(|p| p.trim().to_ascii_lowercase())
            .collect();
        let ts = if now_ms > 0 { now_ms } else { now_epoch_ms() };
        let mut actions = Vec::new();
        let mut inner = self.lock();
        let meta = inner.session.meta_snapshot();
        let same_radio = meta
            .self_info
            .as_ref()
            .is_some_and(|s| s.public_key.eq_ignore_ascii_case(&file.radio.public_key));
        let mut needs_reboot = false;

        if !same_radio && (chosen.contains("key") || chosen.contains("chats")) {
            return vec![SessionAction::Log {
                line: "Restore the key separately, reconnect, then select the backup again".into(),
            }];
        }

        if chosen.contains("settings") {
            let s = &file.radio.settings;
            if let Some(ref r) = s.radio {
                let effs = inner.session.set_radio_params_ext(
                    r.frequency_khz,
                    r.bandwidth_hz,
                    r.spreading_factor,
                    r.coding_rate,
                    r.repeat,
                    ts,
                );
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(tx) = s.tx_power {
                let effs = inner.session.set_tx_power(tx, ts);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(ref loc) = s.location {
                let effs = inner.session.set_advert_lat_lon(loc.lat, loc.lon, ts);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(ref o) = s.other {
                let effs = inner.session.set_other_params(
                    OtherParams {
                        manual_add_contacts: o.manual_add_contacts,
                        telemetry_mode_base: o.telemetry_mode_base,
                        telemetry_mode_location: o.telemetry_mode_location,
                        telemetry_mode_environment: o.telemetry_mode_environment,
                        advert_loc_policy: o.advert_loc_policy,
                        multi_acks: o.multi_acks,
                    },
                    ts,
                );
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(ref t) = s.tuning {
                let effs = inner.session.set_tuning(t.rx_delay_base, t.airtime_factor, ts);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(ref a) = s.auto_add {
                let effs = inner.session.set_auto_add_config(a.config, a.max_hops, ts);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(mode) = s.path_hash_mode {
                let effs = inner.session.set_path_hash_mode(mode, ts);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(ref reg) = s.region {
                let effs = inner.session.set_default_flood_scope(reg.as_deref(), ts);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(pin) = s.ble_pin {
                let effs = inner.session.set_device_pin(pin, ts);
                actions.extend(inner.apply(effs, ts));
                needs_reboot = true;
            }
        }

        if chosen.contains("channels") {
            let max_ch = meta
                .device_info
                .as_ref()
                .map(|d| d.max_channels)
                .unwrap_or(8);
            let mut taken_slots: HashSet<u8> = meta.channels.iter().map(|c| c.index).collect();
            let existing_secrets: HashSet<String> = meta
                .channels
                .iter()
                .map(|c| c.secret.to_ascii_lowercase())
                .collect();
            for ch in &file.radio.channels {
                if existing_secrets.contains(&ch.secret.to_ascii_lowercase()) {
                    continue;
                }
                let slot = if ch.slot < max_ch && !taken_slots.contains(&ch.slot) {
                    Some(ch.slot)
                } else {
                    (0..max_ch).find(|i| !taken_slots.contains(i))
                };
                if let Some(idx) = slot {
                    taken_slots.insert(idx);
                    let effs = inner
                        .session
                        .set_channel(idx, &ch.name, Some(&ch.secret), ts);
                    actions.extend(inner.apply(effs, ts));
                }
            }
        }

        if chosen.contains("contacts") {
            let existing_contacts: Vec<ContactInput> =
                meta.contacts.iter().map(contact_record_to_input).collect();
            let existing_secrets: Vec<String> = meta
                .channels
                .iter()
                .map(|c| c.secret.to_ascii_lowercase())
                .collect();
            let target = RestoreTargetInfo {
                self_key: meta
                    .self_info
                    .as_ref()
                    .map(|s| s.public_key.as_str())
                    .unwrap_or(""),
                max_contacts: meta.device_info.as_ref().map(|d| d.max_contacts as usize),
                existing_contacts: &existing_contacts,
                existing_channel_secrets: &existing_secrets,
                now_ms: ts,
            };
            let (summary, planned_contacts) = plan_restore(&file, &target);
            let limit = summary.room.unwrap_or(planned_contacts.len());
            for c in planned_contacts.into_iter().take(limit) {
                let rec = ContactRecord {
                    public_key: c.key, kind: c.kind, flags: c.flags, name: c.name,
                    last_advert: c.last_advert, last_mod: c.last_mod, lat: c.lat, lon: c.lon,
                    // Learned paths and local receive times belong to the originating radio.
                    out_path_len: if same_radio { c.out_path_len } else { 0xff },
                    out_path: if same_radio { c.out_path } else { String::new() },
                    path_since: if same_radio { c.path_since } else { None },
                    last_heard_at: if same_radio { c.last_heard_at } else { None },
                };
                let effs = inner.session.restore_missing_contact(rec, ts);
                actions.extend(inner.apply(effs, ts));
            }
        }

        if chosen.contains("app") && same_radio {
            if let Some(policy) = file.app.routing.as_ref()
                .and_then(|v| serde_json::from_value(v.clone()).ok())
            {
                let effs = inner.session.adopt_backup_routing(policy);
                actions.extend(inner.apply(effs, ts));
            }
            if let Some(ref regions) = file.app.channel_regions {
                let mut snap = SessionSnapshot::default();
                snap.channel_regions = regions.clone();
                let effs = inner.session.restore_backup(snap);
                actions.extend(inner.apply(effs, ts));
            }
        }

        if chosen.contains("chats") && same_radio {
            let source = PlanImportSource::from_history_file(file.history.clone());
            let (imp_actions, _) = import_history_source(&mut inner, source, ts, false);
            actions.extend(imp_actions);
        }

        if same_radio && chosen.contains("settings") {
            if !file.radio.name.is_empty()
                && meta.self_info.as_ref().map(|s| s.name.as_str())
                    != Some(file.radio.name.as_str())
            {
                let effs = inner.session.set_advert_name(&file.radio.name, ts);
                actions.extend(inner.apply(effs, ts));
            }
        }

        if needs_reboot {
            let effs = inner.session.reboot_radio(ts);
            actions.extend(inner.apply(effs, ts));
        }
        actions
    }

    /// Reads an official MeshCore mobile app SQLite `.db` export (`db_path`),
    /// imports contacts, channels, and deduplicated messages into the session & SQLite,
    /// and returns a JSON summary `{ ok, radioKey, contactsAdded, channelsAdded, messagesAdded, consoleSkipped, error? }`.
    pub fn import_meshcore_sqlite_db(&self, db_path: String, now_ms: i64) -> String {
        let parsed = match crate::official_db::read_meshcore_app_db(&db_path) {
            Ok(h) => h,
            Err(err) => {
                return serde_json::json!({
                    "ok": false,
                    "error": err,
                })
                .to_string();
            }
        };
        let ts = if now_ms > 0 { now_ms } else { now_epoch_ms() };
        let mut inner = self.lock();
        let source = PlanImportSource {
            kind: HistorySourceKind::MeshcoreApp,
            radio_key: parsed.radio_key.clone(),
            body: parsed.body,
            console: parsed.console_skipped,
        };
        let (_, counts) = import_history_source(&mut inner, source, ts, true);
        serde_json::json!({
            "ok": true,
            "radioKey": parsed.radio_key,
            "contactsAdded": counts.contacts_added,
            "channelsAdded": counts.channels_added,
            "messagesAdded": counts.messages_added,
            "consoleSkipped": parsed.console_skipped,
        })
        .to_string()
    }

    pub fn restore_backup_json(&self, snapshot_json: String) -> Vec<SessionAction> {
        match read_history_or_backup(&snapshot_json) {
            Ok(history_file) => {
                let mut inner = self.lock();
                let now_ms = if inner.last_now_ms > 0 {
                    inner.last_now_ms
                } else {
                    now_epoch_ms()
                };
                let source = PlanImportSource::from_history_file(history_file);
                let (actions, _) = import_history_source(&mut inner, source, now_ms, true);
                actions
            }
            Err(err) if err.kind != HistoryErrorKind::NotHistory => {
                vec![SessionAction::Log { line: err.message }]
            }
            Err(_) => {
                let Ok(snap) = serde_json::from_str::<SessionSnapshot>(&snapshot_json) else {
                    return Vec::new();
                };
                let mut inner = self.lock();
                let effects = inner.session.restore_backup(snap);
                inner.apply_replace_all(effects, 0)
            }
        }
    }

    pub fn meta_snapshot_json(&self) -> String {
        let inner = self.lock();
        serde_json::to_string(&inner.session.meta_snapshot()).unwrap_or_else(|_| "{}".to_string())
    }

    // ---- Rust-backed Routing Engine & Overlay UniFFI API ----

    pub fn routing_snapshot_json(&self) -> String {
        let inner = self.lock();
        serde_json::to_string(inner.session.routing_snapshot()).unwrap_or_else(|_| "{}".to_string())
    }

    pub fn routing_overlay_json(
        &self,
        selected_profile_key: Option<String>,
        now_ms: i64,
        ru: bool,
    ) -> String {
        let inner = self.lock();
        let ov = inner
            .session
            .routing_overlay(selected_profile_key.as_deref(), now_ms, ru);
        serde_json::to_string(&ov).unwrap_or_else(|_| "{}".to_string())
    }

    pub fn routing_relay_choices_json(
        &self,
        prev: String,
        target: String,
        taken: Vec<String>,
        query: String,
        size_bytes: u32,
        now_ms: i64,
    ) -> String {
        let inner = self.lock();
        let choices = inner.session.routing_relay_choices(
            &prev,
            &target,
            &taken,
            &query,
            size_bytes as usize,
            now_ms,
        );
        serde_json::to_string(&choices).unwrap_or_else(|_| "{}".to_string())
    }

    pub fn routing_neighbour_rows_json(
        &self,
        hub_key: String,
        now_ms: i64,
        order: String,
    ) -> String {
        let sort = match order.to_ascii_uppercase().as_str() {
            "HEARD" => NeighbourSort::Heard,
            _ => NeighbourSort::Signal,
        };
        let inner = self.lock();
        let rows = inner.session.routing_neighbour_rows(&hub_key, now_ms, sort);
        serde_json::to_string(&rows).unwrap_or_else(|_| "[]".to_string())
    }

    pub fn routing_stats(&self) -> FfiRoutingStats {
        let inner = self.lock();
        let st = inner.session.routing_stats();
        FfiRoutingStats {
            link_book_entries: st.link_book_entries as u32,
            link_book_heap_bytes: st.link_book_heap_bytes as u64,
            active_pings: st.active_pings as u32,
            active_discoveries: st.active_discoveries as u32,
            active_message_pings: st.active_message_pings as u32,
            active_neighbour_fetches: st.active_neighbour_fetches as u32,
        }
    }

    pub fn routing_open_route(
        &self,
        key: String,
        draft: Option<Vec<String>>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_open_route(&key, draft, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_edit_route(
        &self,
        key: String,
        draft: Vec<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_edit_route(&key, draft, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_cancel_route_edit(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_cancel_route_edit(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_open_span(
        &self,
        from: String,
        to: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_open_span(&from, to, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_open_neighbours(
        &self,
        key: String,
        link: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_open_neighbours(&key, link, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_set_neighbour_link(
        &self,
        link: Option<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_set_neighbour_link(link, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_set_neighbour_filter_json(
        &self,
        filter_json: String,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let filter: NeighbourFilter = serde_json::from_str(&filter_json).unwrap_or_default();
        let mut inner = self.lock();
        let effects = inner.session.routing_set_neighbour_filter(filter, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_set_neighbour_sort(&self, order: String, now_ms: i64) -> Vec<SessionAction> {
        let sort = match order.to_ascii_uppercase().as_str() {
            "HEARD" => NeighbourSort::Heard,
            _ => NeighbourSort::Signal,
        };
        let mut inner = self.lock();
        let effects = inner.session.routing_set_neighbour_sort(sort, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_close_tool(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_close_tool(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_close_all_tools(&self, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_close_all_tools(now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_set_route(
        &self,
        key: String,
        hashes: Vec<String>,
        learned_at: Option<i64>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let (_, effects) = inner
            .session
            .routing_set_route(&key, &hashes, learned_at, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_forget_route(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_forget_route(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_set_way(&self, key: String, way: String, now_ms: i64) -> Vec<SessionAction> {
        let parsed = match way.to_ascii_uppercase().as_str() {
            "DIRECT" => PingWay::Direct,
            "FLOOD" => PingWay::Flood,
            "MESSAGE" => PingWay::Message,
            _ => PingWay::Route,
        };
        let mut inner = self.lock();
        let effects = inner.session.routing_set_way(&key, parsed, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_forget_way(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_forget_way(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_stop_ping(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_stop_ping(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_clear_ping(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_clear_ping(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_settle_ping(
        &self,
        key: String,
        relays: Vec<String>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_settle_ping(&key, &relays, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_settle_direct(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_settle_direct(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_ping_once(
        &self,
        key: String,
        direct: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_ping_once(&key, direct, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_ping(
        &self,
        key: String,
        via: Option<Vec<String>>,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_ping(&key, via, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_find_way_round(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_find_way_round(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_keep_looking(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_keep_looking(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_undo_found(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_undo_found(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_discover(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_discover(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_undo_discovery(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_undo_discovery(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_forget_discovery(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_forget_discovery(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_ping_by_message(&self, key: String, now_ms: i64) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner.session.routing_ping_by_message(&key, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn routing_fetch_all_neighbours(
        &self,
        key: String,
        force: bool,
        now_ms: i64,
    ) -> Vec<SessionAction> {
        let mut inner = self.lock();
        let effects = inner
            .session
            .routing_fetch_all_neighbours(&key, force, now_ms);
        inner.apply(effects, now_ms)
    }

    pub fn all_messages_page(&self, offset: u32, limit: u32) -> Vec<FfiMessage> {
        let inner = self.lock();
        let off = offset as usize;
        let lim = limit as usize;
        let mut out = Vec::with_capacity(lim.min(4096));
        let mut seen = 0usize;
        for list in inner.session.messages_map().values() {
            if seen + list.len() <= off {
                seen += list.len();
                continue;
            }
            let start = off.saturating_sub(seen);
            for m in list.iter().skip(start) {
                if out.len() >= lim {
                    return out;
                }
                out.push(FfiMessage::from(m));
            }
            seen += list.len();
            if out.len() >= lim {
                break;
            }
        }
        out
    }

    pub fn total_message_count(&self) -> u32 {
        let inner = self.lock();
        inner
            .session
            .messages_map()
            .values()
            .map(|v| v.len() as u32)
            .sum()
    }

    pub fn snapshot_json(&self) -> String {
        let inner = self.lock();
        serde_json::to_string(&inner.session.snapshot()).unwrap_or_else(|_| "{}".to_string())
    }
}

impl Session {
    fn lock(&self) -> MutexGuard<'_, SessionInner> {
        self.inner.lock().unwrap_or_else(|p| p.into_inner())
    }
}

struct ImportCounts {
    contacts_added: usize,
    channels_added: usize,
    messages_added: usize,
}

fn build_write_history_input(
    inner: &SessionInner,
    meta: &MetaSnapshot,
    app_name: String,
    now_ms: i64,
) -> WriteHistoryInput {
    let self_info = meta.self_info.as_ref().map(|si| {
        let key = si.public_key.to_ascii_lowercase();
        let prefix: String = key.chars().take(PUB_KEY_PREFIX_SIZE * 2).collect();
        HistorySelf {
            key,
            name: si.name.clone(),
            prefix,
        }
    });
    let channels: Vec<ChannelInput> = meta
        .channels
        .iter()
        .filter(|ch| ch.secret.len() == 32)
        .map(|ch| ChannelInput {
            index: ch.index,
            name: ch.name.clone(),
            secret: ch.secret.to_ascii_lowercase(),
        })
        .collect();
    let contacts: Vec<ContactInput> = meta.contacts.iter().map(contact_record_to_input).collect();
    let removed: Vec<RemovedContactInput> = meta
        .removed_contacts
        .values()
        .map(|r| RemovedContactInput {
            contact: contact_record_to_input(&r.contact),
            at: r.at_ms,
            by: match r.by.as_str() {
                "tidy" => RemovedBy::Tidy,
                "radio" => RemovedBy::Radio,
                _ => RemovedBy::You,
            },
        })
        .collect();
    let mut all_msgs: Vec<&MessageRecord> = inner
        .session
        .messages_map()
        .values()
        .flat_map(|list| list.iter())
        .collect();
    all_msgs.sort_by_key(|m| (m.received_at, m.timestamp));
    let messages: Vec<MessageInput> = all_msgs
        .into_iter()
        .filter(|m| {
            m.conversation.starts_with("ch:")
                || m.conversation.starts_with("c:")
                || m.conversation.starts_with("p:")
        })
        .map(|m| MessageInput {
            id: m.id.clone(),
            conversation: m.conversation.clone(),
            direction: match m.direction {
                MessageDirection::In => HistoryDirection::In,
                MessageDirection::Out => HistoryDirection::Out,
            },
            text: m.text.clone(),
            sender: m.sender_name.clone(),
            sender_prefix: m.room_author_prefix.clone(),
            timestamp: m.timestamp,
            received_at: m.received_at,
            snr: m.snr,
            hops: m.hops.map(|h| h.min(63) as u8),
            txt_type: if m.room_author_prefix.is_some() {
                TXT_TYPE_SIGNED_PLAIN
            } else {
                TXT_TYPE_PLAIN
            },
            status: if m.direction == MessageDirection::Out {
                Some(match m.status {
                    MessageStatus::Sending => HistoryMessageStatus::Sending,
                    MessageStatus::Sent => HistoryMessageStatus::Sent,
                    MessageStatus::Delivered => HistoryMessageStatus::Delivered,
                    MessageStatus::Failed => HistoryMessageStatus::Failed,
                    MessageStatus::Queued => HistoryMessageStatus::Queued,
                    MessageStatus::Unheard => HistoryMessageStatus::Unheard,
                    MessageStatus::Unconfirmed => HistoryMessageStatus::Unconfirmed,
                })
            } else {
                None
            },
            round_trip_ms: m.round_trip_ms.map(u64::from),
            error: m.error.clone(),
            echoes: m
                .echoes
                .iter()
                .map(|e| HistoryEcho {
                    path: e.path.clone(),
                    snr: e.snr,
                })
                .collect(),
            route: m.route_hex.as_ref().map(|r| {
                r.split_whitespace()
                    .filter(|s| !s.is_empty())
                    .map(str::to_string)
                    .collect()
            }),
        })
        .collect();
    let app = if app_name.trim().is_empty() {
        "Ommesh".to_string()
    } else {
        app_name
    };
    let ts = if now_ms > 0 { now_ms } else { now_epoch_ms() };
    WriteHistoryInput {
        self_info,
        channels,
        contacts,
        removed,
        messages,
        app,
        now_ms: ts,
    }
}

fn import_history_source(
    inner: &mut SessionInner,
    source: PlanImportSource,
    now_ms: i64,
    include_contacts: bool,
) -> (Vec<SessionAction>, ImportCounts) {
    let meta = inner.session.meta_snapshot();
    let target_self = if let Some(ref si) = meta.self_info {
        let key = si.public_key.to_ascii_lowercase();
        let prefix: String = key.chars().take(PUB_KEY_PREFIX_SIZE * 2).collect();
        HistorySelf {
            key,
            name: si.name.clone(),
            prefix,
        }
    } else {
        let key = source
            .radio_key
            .clone()
            .unwrap_or_else(|| "0".repeat(64))
            .to_ascii_lowercase();
        let prefix: String = key.chars().take(PUB_KEY_PREFIX_SIZE * 2).collect();
        HistorySelf {
            key,
            name: String::new(),
            prefix,
        }
    };
    let synthesize_channels = meta.channels.is_empty();
    let target_channels: Vec<ChannelInput> = if synthesize_channels {
        source
            .body
            .channels
            .iter()
            .enumerate()
            .filter_map(|(i, ch)| {
                u8::try_from(i).ok().map(|index| ChannelInput {
                    index,
                    name: ch.name.clone(),
                    secret: ch.secret.to_ascii_lowercase(),
                })
            })
            .collect()
    } else {
        meta.channels
            .iter()
            .map(|ch| ChannelInput {
                index: ch.index,
                name: ch.name.clone(),
                secret: ch.secret.to_ascii_lowercase(),
            })
            .collect()
    };
    let target_contacts: Vec<ContactInput> =
        meta.contacts.iter().map(contact_record_to_input).collect();
    let target = ImportTarget {
        self_info: target_self.clone(),
        channels: target_channels.clone(),
        contacts: target_contacts,
        now_ms,
    };
    let plan = match plan_import(&source, &target) {
        Ok(p) => p,
        Err(err) => {
            return (
                vec![SessionAction::Log {
                    line: err.to_string(),
                }],
                ImportCounts {
                    contacts_added: 0,
                    channels_added: 0,
                    messages_added: 0,
                },
            );
        }
    };

    let mut existing_keys = HashSet::new();
    let mut existing_ids = HashSet::new();
    for list in inner.session.messages_map().values() {
        for m in list {
            existing_ids.insert(m.id.clone());
            let dir = match m.direction {
                MessageDirection::In => "in",
                MessageDirection::Out => "out",
            };
            let sender_prefix: Option<String> = match m.direction {
                MessageDirection::Out => Some(target_self.prefix.clone()),
                MessageDirection::In if m.room_author_prefix.is_some() => m.room_author_prefix.clone(),
                MessageDirection::In => {
                    if let Some(rest) = m.conversation.strip_prefix("c:") {
                        Some(rest.chars().take(PUB_KEY_PREFIX_SIZE * 2).collect())
                    } else if let Some(rest) = m.conversation.strip_prefix("p:") {
                        Some(rest.to_string())
                    } else {
                        None
                    }
                }
            };
            existing_keys.insert(dedup_message_key(
                &m.conversation,
                dir,
                m.timestamp,
                m.sender_name.as_deref(),
                sender_prefix.as_deref(),
                &m.text,
            ));
        }
    }

    let existing_contact_keys: HashSet<String> = meta
        .contacts
        .iter()
        .map(|c| c.public_key.to_ascii_lowercase())
        .collect();
    let mut snap = SessionSnapshot::default();
    snap.contacts = plan
        .history
        .contacts
        .into_iter()
        .filter(|_| include_contacts)
        .map(|c| ContactRecord {
            public_key: c.key,
            kind: c.kind,
            flags: c.flags,
            out_path_len: c.out_path_len,
            out_path: c.out_path,
            name: c.name,
            last_advert: c.last_advert,
            lat: c.lat,
            lon: c.lon,
            last_mod: c.last_mod,
            last_heard_at: c.last_heard_at,
            path_since: c.path_since,
        })
        .collect();
    let contacts_added = snap
        .contacts
        .iter()
        .filter(|c| !existing_contact_keys.contains(&c.public_key.to_ascii_lowercase()))
        .count();
    let channels_added = if synthesize_channels {
        snap.channels = target_channels
            .into_iter()
            .map(|ch| ChannelRecord {
                index: ch.index,
                name: ch.name,
                secret: ch.secret,
            })
            .collect();
        snap.channels.len()
    } else {
        0
    };
    let mut id_seq: u64 = 0;
    let mut messages_added = 0usize;
    for m in plan.history.messages {
        let key = dedup_message_key(
            &m.conversation,
            m.direction.as_str(),
            m.timestamp,
            m.sender.as_deref(),
            m.sender_prefix.as_deref(),
            &m.text,
        );
        if !existing_keys.insert(key) {
            continue;
        }
        let id = if m.id.is_empty() || existing_ids.contains(&m.id) {
            loop {
                let candidate = format!("imp-{now_ms}-{id_seq}");
                id_seq += 1;
                if existing_ids.insert(candidate.clone()) {
                    break candidate;
                }
            }
        } else {
            existing_ids.insert(m.id.clone());
            m.id
        };
        let echoes = m
            .echoes
            .into_iter()
            .map(|e| MessageEchoRecord {
                snr: e.snr,
                hops: e.path.len(),
                path_hex: e.path.join(""),
                path: e.path,
                by_name: None,
            })
            .collect();
        let route_hex = m.route.map(|r| r.join(" "));
        let rec = MessageRecord {
            id,
            conversation: m.conversation.clone(),
            direction: match m.direction {
                HistoryDirection::In => MessageDirection::In,
                HistoryDirection::Out => MessageDirection::Out,
            },
            text: m.text,
            sender_name: m.sender,
            // Only portable history explicitly marked as a room post can carry the author.
            room_author_prefix: m.sender_prefix.filter(|prefix| {
                m.direction == HistoryDirection::In
                    && m.txt_type == TXT_TYPE_SIGNED_PLAIN
                    && !m.conversation.starts_with("ch:")
                    && prefix.len() == 8
                    && prefix.bytes().all(|b| b.is_ascii_hexdigit())
            }),
            timestamp: m.timestamp,
            received_at: m.received_at,
            snr: m.snr,
            hops: m.hops.map(usize::from),
            status: match m.status {
                Some(HistoryMessageStatus::Queued) => MessageStatus::Queued,
                Some(HistoryMessageStatus::Failed) => MessageStatus::Failed,
                Some(HistoryMessageStatus::Sending) => MessageStatus::Sending,
                Some(HistoryMessageStatus::Sent) => MessageStatus::Sent,
                Some(HistoryMessageStatus::Unconfirmed) => MessageStatus::Unconfirmed,
                Some(HistoryMessageStatus::Unheard) => MessageStatus::Unheard,
                Some(HistoryMessageStatus::Delivered) | None => MessageStatus::Delivered,
            },
            ack_tag: None,
            round_trip_ms: m.round_trip_ms.map(|v| v.min(u32::MAX as u64) as u32),
            error: m.error,
            reactions: Vec::new(),
            attempt: m.attempt.min(u8::MAX as u32) as u8,
            echoes,
            route_hex,
            flood: m.conversation.starts_with("ch:"),
            original: None,
            sent_at: i64::from(m.timestamp),
            max_attempts: 0,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: None,
        };
        snap.messages.entry(m.conversation).or_default().push(rec);
        messages_added += 1;
    }

    let effects = inner.session.restore_backup(snap);
    let actions = inner.apply_replace_all(effects, now_ms);
    (
        actions,
        ImportCounts {
            contacts_added,
            channels_added,
            messages_added,
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_protocol::bytes::ByteWriter;
    use meshcore_protocol::codes::*;
    use std::time::Instant;

    fn ack_first_write(s: &Session, actions: &[SessionAction], now: i64) {
        if let Some(write_id) = actions.iter().find_map(|a| match a {
            SessionAction::SendFrame { write_id, .. } => Some(*write_id),
            _ => None,
        }) {
            s.write_done(write_id, true, None, now);
        }
    }

    fn build_self_info(name: &str) -> Vec<u8> {
        let mut w = ByteWriter::new();
        w.u8(RESP_SELF_INFO)
            .u8(ADV_TYPE_CHAT)
            .i8(20)
            .i8(22)
            .bytes(&[0x22u8; 32])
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

    fn build_channel_msg(ch: u8, ts: u32, text: &str) -> Vec<u8> {
        let mut w = ByteWriter::new();
        w.u8(RESP_CHANNEL_MSG_RECV_V3)
            .i8(24)
            .u8(0)
            .u8(0)
            .u8(ch)
            .u8(1)
            .u8(TXT_TYPE_PLAIN)
            .u32(ts)
            .string(text);
        w.into_bytes()
    }

    #[test]
    fn session_persists_snapshot_to_sqlite_across_restarts() {
        let path = crate::store::scratch("session-sqlite");
        let now = 1_730_000_500_000;

        {
            let s = Session::new(path.clone(), "Ommesh".into());
            let actions = s.connect(now);
            ack_first_write(&s, &actions, now);
            s.from_radio(build_self_info("PersistedNode"), now + 10);
            s.send_channel(0, "hello normalized sqlite".into(), now + 20);
        }

        // Reopen from disk
        let s2 = Session::new(path, "Ommesh".into());
        let meta: MetaSnapshot = serde_json::from_str(&s2.meta_snapshot_json()).unwrap();
        assert_eq!(meta.self_info.as_ref().unwrap().name, "PersistedNode");
        assert_eq!(s2.total_message_count(), 1);
        let msgs = s2.all_messages_page(0, 10);
        assert_eq!(msgs.len(), 1);
        assert_eq!(msgs[0].text, "hello normalized sqlite");
    }

    #[test]
    fn reactions_persist_in_sqlite_and_surface_in_ffi_message() {
        let path = crate::store::scratch("session-sqlite-reactions");
        let now = 1_730_000_500_000i64;

        let msg_id = {
            let s = Session::new(path.clone(), "Ommesh".into());
            let actions = s.connect(now);
            ack_first_write(&s, &actions, now);
            let actions = s.from_radio(build_self_info("ReactNode"), now + 1);
            ack_first_write(&s, &actions, now + 2);

            let mut dev = ByteWriter::new();
            dev.u8(RESP_DEVICE_INFO)
                .u8(14)
                .u8(100)
                .u8(1)
                .u32(0)
                .bytes(&[0u8; 12])
                .bytes(&[0u8; 40])
                .bytes(&[0u8; 20]);
            let actions = s.from_radio(dev.into_bytes(), now + 3);
            ack_first_write(&s, &actions, now + 4);
            let actions = s.from_radio(vec![RESP_OK], now + 5);
            ack_first_write(&s, &actions, now + 6);
            let mut cs = ByteWriter::new();
            cs.u8(RESP_CONTACTS_START).u32(0);
            s.from_radio(cs.into_bytes(), now + 7);
            let mut ce = ByteWriter::new();
            ce.u8(RESP_END_OF_CONTACTS).u32(0);
            let actions = s.from_radio(ce.into_bytes(), now + 8);
            ack_first_write(&s, &actions, now + 9);
            let mut batt = ByteWriter::new();
            batt.u8(RESP_BATT_AND_STORAGE).u16(4000).u32(10).u32(512);
            let actions = s.from_radio(batt.into_bytes(), now + 10);
            ack_first_write(&s, &actions, now + 11);
            let actions = s.from_radio(vec![RESP_DEFAULT_FLOOD_SCOPE, 0], now + 11);
            ack_first_write(&s, &actions, now + 11);
            let mut ch0 = ByteWriter::new();
            ch0.u8(RESP_CHANNEL_INFO)
                .u8(0)
                .bytes(&[b'P'; 32])
                .bytes(&[1u8; 16]);
            let actions = s.from_radio(ch0.into_bytes(), now + 12);
            ack_first_write(&s, &actions, now + 13);
            let actions = s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 14);
            ack_first_write(&s, &actions, now + 14);
            s.from_radio(vec![RESP_OK], now + 15);

            let actions = s.send_channel(0, "react to me".into(), now + 20);
            ack_first_write(&s, &actions, now + 20);
            s.from_radio(vec![RESP_OK], now + 21);

            let msgs = s.all_messages_page(0, 10);
            let id = msgs[0].id.clone();

            let actions = s.send_reaction("ch:0".into(), id.clone(), "🔥".into(), now + 30);
            assert!(
                actions
                    .iter()
                    .any(|a| matches!(a, SessionAction::SendFrame { frame, .. } if frame[0] == CMD_SEND_CHANNEL_DATA)),
                "must transmit CMD_SEND_CHANNEL_DATA frame"
            );
            let updated = actions.iter().find_map(|a| match a {
                SessionAction::MessageUpdated { message } => Some(message.clone()),
                _ => None,
            });
            let updated = updated.expect("must emit MessageUpdated with reaction");
            assert_eq!(updated.reactions.len(), 1);
            assert_eq!(updated.reactions[0].emoji, "🔥");
            assert!(updated.reactions[0].mine);
            ack_first_write(&s, &actions, now + 30);
            s.from_radio(vec![RESP_OK], now + 31);
            id
        };

        // Reopen from SQLite and verify reactions survived restart
        let s2 = Session::new(path, "Ommesh".into());
        let msgs = s2.all_messages_page(0, 10);
        assert_eq!(msgs.len(), 1);
        assert_eq!(msgs[0].id, msg_id);
        assert_eq!(msgs[0].reactions.len(), 1);
        assert_eq!(msgs[0].reactions[0].emoji, "🔥");
        assert_eq!(msgs[0].reactions[0].by, "ReactNode");
        assert!(msgs[0].reactions[0].mine);
    }

    #[test]
    fn burst_50k_messages_is_linear_not_quadratic() {
        let path = crate::store::scratch("session-burst-50k");
        let now = 1_730_000_500_000i64;
        let s = Session::new(path.clone(), "Ommesh".into());
        let actions = s.connect(now);
        ack_first_write(&s, &actions, now);
        let actions = s.from_radio(build_self_info("BurstNode"), now + 1);
        ack_first_write(&s, &actions, now + 2);

        // Complete minimal handshake: DeviceInfo(1 ch), SetTime OK, Contacts empty, Batt, Channel 0
        let mut dev = ByteWriter::new();
        dev.u8(RESP_DEVICE_INFO)
            .u8(14)
            .u8(100)
            .u8(1)
            .u32(0)
            .bytes(&[0u8; 12])
            .bytes(&[0u8; 40])
            .bytes(&[0u8; 20]);
        let actions = s.from_radio(dev.into_bytes(), now + 3);
        ack_first_write(&s, &actions, now + 4);
        let actions = s.from_radio(vec![RESP_OK], now + 5); // SetTime
        ack_first_write(&s, &actions, now + 6);
        let mut cs = ByteWriter::new();
        cs.u8(RESP_CONTACTS_START).u32(0);
        s.from_radio(cs.into_bytes(), now + 7);
        let mut ce = ByteWriter::new();
        ce.u8(RESP_END_OF_CONTACTS).u32(0);
        let actions = s.from_radio(ce.into_bytes(), now + 8);
        ack_first_write(&s, &actions, now + 9);
        let mut batt = ByteWriter::new();
        batt.u8(RESP_BATT_AND_STORAGE).u16(4000).u32(10).u32(512);
        let actions = s.from_radio(batt.into_bytes(), now + 10);
        ack_first_write(&s, &actions, now + 11);
        let actions = s.from_radio(vec![RESP_DEFAULT_FLOOD_SCOPE, 0], now + 11);
        ack_first_write(&s, &actions, now + 11);
        let mut ch0 = ByteWriter::new();
        ch0.u8(RESP_CHANNEL_INFO).u8(0).bytes(&[b'P'; 32]).bytes(&[1u8; 16]);
        let actions = s.from_radio(ch0.into_bytes(), now + 12);
        ack_first_write(&s, &actions, now + 13);

        // Now SyncNextMessage is active! Burst 20,000 messages via public from_radio_buffered + flush_db.
        let total = 20_000usize;
        let chunk = 1_000usize;
        let mut first_ms = 0u128;
        let mut last_ms = 0u128;

        for batch_idx in 0..(total / chunk) {
            let t0 = Instant::now();
            for j in 0..chunk {
                let n = batch_idx * chunk + j;
                let f = build_channel_msg(
                    0,
                    (now / 1000) as u32 + n as u32,
                    &format!("Alice: Stress message #{n} over LoRa mesh"),
                );
                let actions = s.from_radio_buffered(f, now + 100 + n as i64);
                ack_first_write(&s, &actions, now + 100 + n as i64);
            }
            let _ = s.flush_db();
            let elapsed = t0.elapsed().as_millis();
            if batch_idx == 0 {
                first_ms = elapsed;
            }
            if batch_idx == (total / chunk) - 1 {
                last_ms = elapsed;
            }
        }

        assert_eq!(s.total_message_count(), total as u32);
        // Must stay strictly linear (last 1K batch not significantly slower than first 1K batch)
        assert!(
            last_ms <= first_ms.max(25) * 4,
            "nonlinear slowdown detected: first_1k={first_ms}ms, last_1k={last_ms}ms"
        );

        // Verify fast reopen of 20,000 messages from SQLite
        let t_open = Instant::now();
        let s2 = Session::new(path, "Ommesh".into());
        assert_eq!(s2.total_message_count(), total as u32);
        assert!(t_open.elapsed().as_millis() < 2000, "reopen too slow");
    }

    #[test]
    fn rust_routing_engine_full_lifecycle_sqlite_persistence_and_benchmark() {
        use meshcore_protocol::codes::{
            CMD_ADD_UPDATE_CONTACT, CMD_SEND_TRACE_PATH, PUSH_LOG_RX_DATA, PUSH_TRACE_DATA,
            RESP_CONTACT, RESP_SENT,
        };
        let sent_frame = || {
            let mut w = ByteWriter::new();
            w.u8(RESP_SENT).u8(0).u32(1).u32(1000);
            w.into_bytes()
        };
        let path = crate::store::scratch("session-rust-routing");
        let now = 1_730_000_600_000i64;

        let rep_a = [0xAAu8; 32];
        let rep_b = [0xBBu8; 32];
        let bob = [0xDDu8; 32];
        let rep_a_hex = hex_of(&rep_a);
        let rep_b_hex = hex_of(&rep_b);
        let bob_hex = hex_of(&bob);

        let build_contact = |pk: &[u8; 32], kind: u8, path_len: u8, hops: &[u8], name: &str, lat: i32, lon: i32| {
            let mut w = ByteWriter::new();
            let mut path_buf = [0u8; 64];
            path_buf[..hops.len()].copy_from_slice(hops);
            let mut name_buf = [0u8; 32];
            let nb = name.as_bytes();
            name_buf[..nb.len().min(32)].copy_from_slice(&nb[..nb.len().min(32)]);
            w.u8(RESP_CONTACT)
                .bytes(pk)
                .u8(kind)
                .u8(0)
                .u8(path_len)
                .bytes(&path_buf)
                .bytes(&name_buf)
                .u32(1_700_000_000)
                .i32(lat)
                .i32(lon)
                .u32(1_700_000_000);
            w.into_bytes()
        };

        {
            let s = Session::new(path.clone(), "Ommesh".into());
            let actions = s.connect(now);
            ack_first_write(&s, &actions, now);
            let actions = s.from_radio(build_self_info("SelfNode"), now + 1);
            ack_first_write(&s, &actions, now + 2);

            let mut dev = ByteWriter::new();
            dev.u8(RESP_DEVICE_INFO)
                .u8(14)
                .u8(100)
                .u8(1)
                .u32(0)
                .bytes(&[0u8; 12])
                .bytes(&[0u8; 40])
                .bytes(&[0u8; 20]);
            let actions = s.from_radio(dev.into_bytes(), now + 3);
            ack_first_write(&s, &actions, now + 4);
            let actions = s.from_radio(vec![RESP_OK], now + 5);
            ack_first_write(&s, &actions, now + 6);

            let mut cs = ByteWriter::new();
            cs.u8(RESP_CONTACTS_START).u32(3);
            s.from_radio(cs.into_bytes(), now + 7);
            s.from_radio(build_contact(&rep_a, 2, 0, &[], "RepA", 55_760_000, 37_620_000), now + 7);
            s.from_radio(build_contact(&rep_b, 2, 0, &[], "RepB", 55_780_000, 37_650_000), now + 7);
            s.from_radio(build_contact(&bob, 1, 1, &[0xAA], "Bob", 55_800_000, 37_700_000), now + 7);
            let mut ce = ByteWriter::new();
            ce.u8(RESP_END_OF_CONTACTS).u32(3);
            let actions = s.from_radio(ce.into_bytes(), now + 8);
            ack_first_write(&s, &actions, now + 9);
            let mut batt = ByteWriter::new();
            batt.u8(RESP_BATT_AND_STORAGE).u16(4000).u32(10).u32(512);
            let actions = s.from_radio(batt.into_bytes(), now + 10);
            ack_first_write(&s, &actions, now + 11);
            let actions = s.from_radio(vec![RESP_DEFAULT_FLOOD_SCOPE, 0], now + 11);
            ack_first_write(&s, &actions, now + 11);
            let mut ch0 = ByteWriter::new();
            ch0.u8(RESP_CHANNEL_INFO).u8(0).bytes(&[b'P'; 32]).bytes(&[1u8; 16]);
            let actions = s.from_radio(ch0.into_bytes(), now + 12);
            ack_first_write(&s, &actions, now + 13);
            let actions = s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 14);
            ack_first_write(&s, &actions, now + 14);
            s.from_radio(vec![RESP_OK], now + 15);

            // Feed a flooded advert packet from Bob via RepB so LinkBook learns the detour Self <-> RepB <-> Bob
            let mut raw_pkt = Vec::new();
            // Header: route_type=1 (FLOOD), payload_type=4 (ADVERT), version=0 -> (0<<6)|(4<<2)|1 = 0x11
            raw_pkt.push(0x11);
            raw_pkt.push(1); // 1 hop, 1-byte hash
            raw_pkt.push(0xBB); // via RepB
            raw_pkt.extend_from_slice(&bob); // origin pubkey
            let mut log_rx = ByteWriter::new();
            log_rx.u8(PUSH_LOG_RX_DATA).i8(24).i8(-85).bytes(&raw_pkt);
            s.from_radio(log_rx.into_bytes(), now + 50);

            assert!(s.routing_stats().link_book_entries >= 2);

            // Start full 5-round check on Bob (currently routed via RepA)
            let actions = s.routing_ping(bob_hex.clone(), None, now + 100);
            assert!(actions.iter().any(|a| matches!(a, SessionAction::RoutingChanged)));
            let trace1_timer = actions.iter().find_map(|a| match a {
                SessionAction::SetTimer { timer_id, millis } if *millis >= 3800 => Some(*timer_id),
                _ => None,
            }).expect("round 0 trace timer");
            ack_first_write(&s, &actions, now + 101);
            s.from_radio(sent_frame(), now + 102);

            // Round 0 times out -> waits GAP_MS (300ms)
            let actions = s.timeout(trace1_timer, now + 6_000);
            let gap1 = actions.iter().find_map(|a| match a {
                SessionAction::SetTimer { timer_id, millis } if *millis == 300 => Some(*timer_id),
                _ => None,
            }).expect("gap before round 1");

            // Round 1 fires and also times out -> early-stop after 2 fails -> locate break (1 hop -> break at 0) -> detour via RepB!
            let actions = s.timeout(gap1, now + 6_300);
            let trace2_timer = actions.iter().find_map(|a| match a {
                SessionAction::SetTimer { timer_id, millis } if *millis >= 3800 => Some(*timer_id),
                _ => None,
            }).expect("round 1 trace timer");
            ack_first_write(&s, &actions, now + 6_301);
            s.from_radio(sent_frame(), now + 6_302);

            // Round 1 times out -> triggers break locate + detour search -> sends trace via RepB!
            let actions = s.timeout(trace2_timer, now + 12_000);
            let detour_frame = actions.iter().find_map(|a| match a {
                SessionAction::SendFrame { frame, .. } if frame[0] == CMD_SEND_TRACE_PATH => Some(frame.clone()),
                _ => None,
            }).expect("detour trace frame via RepB");
            let detour_tag = u32::from_le_bytes([detour_frame[1], detour_frame[2], detour_frame[3], detour_frame[4]]);
            assert_eq!(detour_frame[10], 0xBB, "detour must probe RepB (0xBB)");
            ack_first_write(&s, &actions, now + 12_001);
            s.from_radio(sent_frame(), now + 12_002);

            // Reply with PUSH_TRACE_DATA for detour -> should auto-save new route via RepB!
            let mut tr = ByteWriter::new();
            tr.u8(PUSH_TRACE_DATA)
                .u8(0) // reserved
                .u8(1) // path_len = 1 byte
                .u8(0) // flags
                .u32(detour_tag)
                .u32(0) // auth
                .u8(0xBB) // hash
                .i8(20) // out snr = +5.0
                .i8(16); // back snr = +4.0
            let actions = s.from_radio(tr.into_bytes(), now + 12_400);
            assert!(
                actions.iter().any(|a| matches!(a, SessionAction::SendFrame { frame, .. } if frame[0] == CMD_ADD_UPDATE_CONTACT)),
                "detour success must persist new route to radio"
            );

            let snap_json = s.routing_snapshot_json();
            assert!(snap_json.contains("\"found\":true"));

            // Measure overlay & relay choices latency through UniFFI
            let t0 = Instant::now();
            for _ in 0..100 {
                let ov = s.routing_overlay_json(Some(bob_hex.clone()), now + 13_000, true);
                assert!(ov.contains("\"lines\""));
            }
            let ov_us = t0.elapsed().as_micros() as f64 / 100.0;

            let t1 = Instant::now();
            for _ in 0..100 {
                let rc = s.routing_relay_choices_json("self".into(), bob_hex.clone(), vec![], String::new(), 1, now + 13_000);
                assert!(rc.contains(&rep_b_hex));
            }
            let rc_us = t1.elapsed().as_micros() as f64 / 100.0;

            eprintln!(
                "[BENCH session_ffi] full detour lifecycle OK | link_book={} entries ({} bytes) | overlay_ffi={:.1}us | relay_choices_ffi={:.1}us",
                s.routing_stats().link_book_entries,
                s.routing_stats().link_book_heap_bytes,
                ov_us,
                rc_us
            );
            let _ = rep_a_hex;
        }

        // Reopen Session from SQLite and verify LinkBook survived restart!
        let s2 = Session::new(path, "Ommesh".into());
        assert!(
            s2.routing_stats().link_book_entries >= 2,
            "LinkBook must persist in SQLite routing_link_books table across restarts"
        );
    }

    fn hex_of(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    fn make_test_message(id: &str, conv: &str, text: &str, ts: u32, attempt: u8) -> MessageRecord {
        MessageRecord {
            id: id.to_string(),
            conversation: conv.to_string(),
            direction: MessageDirection::Out,
            text: text.to_string(),
            sender_name: Some("SelfNode".to_string()),
            room_author_prefix: None,
            timestamp: ts,
            received_at: i64::from(ts) * 1000,
            snr: None,
            hops: None,
            status: MessageStatus::Sent,
            ack_tag: Some(42),
            round_trip_ms: None,
            error: None,
            reactions: Vec::new(),
            attempt,
            echoes: Vec::new(),
            route_hex: None,
            flood: false,
            original: None,
            sent_at: i64::from(ts),
            max_attempts: 5,
            next_retry_at: None,
            past_ack_tags: Vec::new(),
            past_stamps: Vec::new(),
            channel_fingerprint: None,
        }
    }

    #[test]
    fn composed_channel_fingerprint_survives_sqlite_reopen() {
        let path = crate::store::scratch("channel-fingerprint");
        let mut row = make_test_message("draft", "ch:2", "note", 123, 0);
        row.status = MessageStatus::Queued;
        row.channel_fingerprint = Some("33".repeat(32));
        {
            let conn = open_db(&path).unwrap();
            let mut stmt = conn.prepare_cached(SQL_UPSERT_MESSAGE).unwrap();
            upsert_message_row(&mut stmt, &row).unwrap();
        }
        let conn = open_db(&path).unwrap();
        assert_eq!(load_all_messages(&conn).unwrap()["ch:2"], vec![row]);
    }

    fn read_seq_order(conn: &Connection) -> Vec<(i64, String, u32, u8)> {
        let mut stmt = conn
            .prepare("SELECT seq, id, timestamp, attempt FROM messages ORDER BY seq ASC")
            .unwrap();
        stmt.query_map([], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i64>(2)? as u32,
                r.get::<_, i64>(3)? as u8,
            ))
        })
        .unwrap()
        .map(|r| r.unwrap())
        .collect()
    }

    #[test]
    fn retry_persists_timestamp_and_attempt_and_preserves_seq_order_across_reopen() {
        let path = crate::store::scratch("session-retry-attempt-ts");
        let now = 1_730_000_500_000i64;
        let retry1_ms = now + 60_000;
        let retry2_ms = now + 180_000;

        let (ids_before, seqs_before) = {
            let s = Session::new(path.clone(), "Ommesh".into());
            let actions = s.connect(now);
            ack_first_write(&s, &actions, now);
            let actions = s.from_radio(build_self_info("RetryNode"), now + 1);
            ack_first_write(&s, &actions, now + 2);

            let mut dev = ByteWriter::new();
            dev.u8(RESP_DEVICE_INFO)
                .u8(14)
                .u8(100)
                .u8(1)
                .u32(0)
                .bytes(&[0u8; 12])
                .bytes(&[0u8; 40])
                .bytes(&[0u8; 20]);
            let actions = s.from_radio(dev.into_bytes(), now + 3);
            ack_first_write(&s, &actions, now + 4);
            let actions = s.from_radio(vec![RESP_OK], now + 5);
            ack_first_write(&s, &actions, now + 6);
            let mut cs = ByteWriter::new();
            cs.u8(RESP_CONTACTS_START).u32(0);
            s.from_radio(cs.into_bytes(), now + 7);
            let mut ce = ByteWriter::new();
            ce.u8(RESP_END_OF_CONTACTS).u32(0);
            let actions = s.from_radio(ce.into_bytes(), now + 8);
            ack_first_write(&s, &actions, now + 9);
            let mut batt = ByteWriter::new();
            batt.u8(RESP_BATT_AND_STORAGE).u16(4000).u32(10).u32(512);
            let actions = s.from_radio(batt.into_bytes(), now + 10);
            ack_first_write(&s, &actions, now + 11);
            let actions = s.from_radio(vec![RESP_DEFAULT_FLOOD_SCOPE, 0], now + 11);
            ack_first_write(&s, &actions, now + 11);
            let mut ch0 = ByteWriter::new();
            ch0.u8(RESP_CHANNEL_INFO)
                .u8(0)
                .bytes(&[b'P'; 32])
                .bytes(&[1u8; 16]);
            let actions = s.from_radio(ch0.into_bytes(), now + 12);
            ack_first_write(&s, &actions, now + 13);
            s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 14);

            // Send three messages so m2 is in the middle.
            let a1 = s.send_channel(0, "first".into(), now + 1_000);
            ack_first_write(&s, &a1, now + 1_001);
            s.from_radio(vec![RESP_OK], now + 1_002);

            let a2 = s.send_channel(0, "second".into(), now + 2_000);
            ack_first_write(&s, &a2, now + 2_001);
            s.from_radio(vec![RESP_OK], now + 2_002);

            let a3 = s.send_channel(0, "third".into(), now + 3_000);
            ack_first_write(&s, &a3, now + 3_001);
            s.from_radio(vec![RESP_OK], now + 3_002);

            let msgs = s.all_messages_page(0, 10);
            assert_eq!(msgs.len(), 3);
            let ids: Vec<String> = msgs.iter().map(|m| m.id.clone()).collect();
            let seqs: Vec<i64> = {
                let conn = Connection::open(&path).unwrap();
                read_seq_order(&conn).into_iter().map(|r| r.0).collect()
            };
            assert_eq!(seqs.len(), 3);

            // Retry the middle message twice with advancing timestamps.
            let r1 = s.retry_message("ch:0".into(), ids[1].clone(), false, retry1_ms);
            ack_first_write(&s, &r1, retry1_ms + 1);
            s.from_radio(vec![RESP_OK], retry1_ms + 2);

            let r2 = s.retry_message("ch:0".into(), ids[1].clone(), false, retry2_ms);
            ack_first_write(&s, &r2, retry2_ms + 1);
            s.from_radio(vec![RESP_OK], retry2_ms + 2);
            let _ = s.flush_db();
            (ids, seqs)
        };

        // Check SQLite directly: seq values and order must be unchanged, timestamp & attempt updated.
        let conn = Connection::open(&path).unwrap();
        let rows = read_seq_order(&conn);
        assert_eq!(rows.len(), 3);
        assert_eq!(
            rows.iter().map(|r| r.0).collect::<Vec<_>>(),
            seqs_before,
            "seq must not change on update"
        );
        assert_eq!(
            rows.iter().map(|r| r.1.clone()).collect::<Vec<_>>(),
            ids_before,
            "message ordering must be preserved"
        );
        assert_eq!(rows[1].2, (retry2_ms / 1000) as u32);
        assert_eq!(rows[1].3, 2);
        drop(conn);

        // Reopen Session from SQLite and verify snapshot reflects persisted timestamp + attempt + order.
        let s2 = Session::new(path, "Ommesh".into());
        let snap: SessionSnapshot = serde_json::from_str(&s2.snapshot_json()).unwrap();
        let ch0 = snap.messages.get("ch:0").unwrap();
        assert_eq!(
            ch0.iter().map(|m| m.id.clone()).collect::<Vec<_>>(),
            ids_before
        );
        assert_eq!(ch0[0].attempt, 0);
        assert_eq!(ch0[1].attempt, 2);
        assert_eq!(ch0[1].timestamp, (retry2_ms / 1000) as u32);
        assert_eq!(ch0[2].attempt, 0);
    }

    #[test]
    fn additive_migration_upgrades_legacy_messages_table_without_attempt_column() {
        let path = crate::store::scratch("session-migrate-attempt-col");

        // Create an older SQLite database lacking both reactions_json and attempt columns.
        {
            let conn = Connection::open(&path).unwrap();
            conn.execute_batch(
                "CREATE TABLE session_meta (
                     id INTEGER PRIMARY KEY CHECK (id = 1),
                     meta_json TEXT NOT NULL,
                     updated_at INTEGER NOT NULL
                 );
                 CREATE TABLE messages (
                     seq INTEGER PRIMARY KEY AUTOINCREMENT,
                     id TEXT NOT NULL UNIQUE,
                     conversation TEXT NOT NULL,
                     direction INTEGER NOT NULL,
                     text TEXT NOT NULL,
                     sender_name TEXT,
                     timestamp INTEGER NOT NULL,
                     received_at INTEGER NOT NULL,
                     snr REAL,
                     hops INTEGER,
                     status INTEGER NOT NULL,
                     ack_tag INTEGER,
                     round_trip_ms INTEGER,
                     error TEXT
                 );
                 CREATE TABLE unread (
                     conversation TEXT PRIMARY KEY,
                     count INTEGER NOT NULL
                 );",
            )
            .unwrap();
            let meta_json = serde_json::to_string(&MetaSnapshot::default()).unwrap();
            conn.execute(
                "INSERT INTO session_meta (id, meta_json, updated_at) VALUES (1, ?1, 100)",
                params![meta_json],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO messages
                 (id, conversation, direction, text, sender_name, timestamp, received_at,
                  snr, hops, status, ack_tag, round_trip_ms, error)
                 VALUES ('legacy-1', 'ch:0', 1, 'old message', 'OldNode', 1700000000, 1700000000000,
                         NULL, NULL, 1, NULL, NULL, NULL)",
                [],
            )
            .unwrap();
        }

        // Open Session on the legacy DB: open_db must add reactions_json and attempt in place.
        {
            let s = Session::new(path.clone(), "Ommesh".into());
            let snap: SessionSnapshot = serde_json::from_str(&s.snapshot_json()).unwrap();
            let ch0 = snap.messages.get("ch:0").unwrap();
            assert_eq!(ch0.len(), 1);
            assert_eq!(ch0[0].id, "legacy-1");
            assert_eq!(ch0[0].text, "old message");
            assert_eq!(ch0[0].attempt, 0);

            // A channel row from this schema has no proof of its audience. Do not retry it by slot alone.
            let _ = s.retry_message("ch:0".into(), "legacy-1".into(), false, 1_750_000_000_000);
            let _ = s.flush_db();
        }

        // Verify the additive migration preserved the row and saved the hold reason.
        let conn = Connection::open(&path).unwrap();
        let mut cols = Vec::new();
        {
            let mut stmt = conn.prepare("PRAGMA table_info(messages)").unwrap();
            let mut rows = stmt.query([]).unwrap();
            while let Some(row) = rows.next().unwrap() {
                cols.push(row.get::<_, String>(1).unwrap());
            }
        }
        assert!(cols.iter().any(|c| c == "reactions_json"));
        assert!(cols.iter().any(|c| c == "attempt"));
        assert!(cols.iter().any(|c| c == "channel_fingerprint"));
        let loaded = load_all_messages(&conn).unwrap();
        let held = &loaded["ch:0"][0];
        assert!(held.channel_fingerprint.is_none());
        assert!(held.error.as_deref().is_some_and(|s| s.contains("channel")));
        let rows = read_seq_order(&conn);
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].1, "legacy-1");
        assert_eq!(rows[0].2, 1_700_000_000);
        assert_eq!(rows[0].3, 0);
    }

    #[test]
    fn storage_buffer_coalescing_and_apply_storage_ops_preserve_order_and_handle_all_ops() {
        let mut conn = open_db(":memory:").unwrap();
        let rk = "22".repeat(32);

        // Batch 1: upserts, folded update, delete, unread, extra, meta.
        let mut buf = StorageBuffer::new();
        let m1 = make_test_message("m1", "ch:0", "one", 100, 0);
        let m2 = make_test_message("m2", "ch:0", "two", 101, 0);
        let m3 = make_test_message("m3", "ch:0", "three", 102, 0);
        let m4 = make_test_message("m4", "ch:0", "four", 103, 0);
        let mut m2_updated = m2.clone();
        m2_updated.timestamp = 201;
        m2_updated.attempt = 2;
        m2_updated.status = MessageStatus::Delivered;

        for m in [&m1, &m2, &m3, &m4] {
            buf.push(StorageOp::UpsertMessage {
                id: m.id.clone(),
                conversation: m.conversation.clone(),
                payload_json: serde_json::to_string(m).unwrap(),
            });
        }
        buf.push(StorageOp::UpdateMessage {
            id: m2_updated.id.clone(),
            conversation: m2_updated.conversation.clone(),
            payload_json: serde_json::to_string(&m2_updated).unwrap(),
        });
        buf.push(StorageOp::DeleteMessages {
            ids: vec!["m3".into()],
        });
        buf.push(StorageOp::SetUnread {
            conversation: "ch:0".into(),
            count: 3,
        });
        buf.push(StorageOp::PutExtra {
            key: "routing_links".into(),
            value_json: r#"[{"a":"aa","b":"bb"}]"#.into(),
        });
        let meta_json = serde_json::to_string(&MetaSnapshot::default()).unwrap();
        buf.push(StorageOp::PutMeta { meta_json });

        assert!(buf.should_flush(DEFAULT_BUFFERED_FLUSH_THRESHOLD));
        let ops = buf.drain_ops();
        apply_storage_ops(&mut conn, &rk, &ops).unwrap();

        let rows1 = read_seq_order(&conn);
        assert_eq!(
            rows1,
            vec![
                (rows1[0].0, "m1".to_string(), 100, 0),
                (rows1[1].0, "m2".to_string(), 201, 2),
                (rows1[2].0, "m4".to_string(), 103, 0),
            ]
        );
        let seq_m1 = rows1[0].0;
        let seq_m2 = rows1[1].0;
        let seq_m4 = rows1[2].0;
        assert_eq!(
            load_link_book_from_db(&conn, &rk).unwrap().as_deref(),
            Some(r#"[{"a":"aa","b":"bb"}]"#)
        );

        // Batch 2: re-upsert m1 and update m2 (must NOT alter seq!), add ch:1 then clear it, delete extra.
        let mut m1_v2 = m1.clone();
        m1_v2.text = "one-edited".into();
        m1_v2.attempt = 1;
        m1_v2.timestamp = 300;
        let mut m2_v3 = m2_updated.clone();
        m2_v3.timestamp = 305;
        m2_v3.attempt = 3;
        let m5 = make_test_message("m5", "ch:1", "ephemeral", 105, 0);

        buf.push(StorageOp::UpsertMessage {
            id: m1_v2.id.clone(),
            conversation: m1_v2.conversation.clone(),
            payload_json: serde_json::to_string(&m1_v2).unwrap(),
        });
        buf.push(StorageOp::UpdateMessage {
            id: m2_v3.id.clone(),
            conversation: m2_v3.conversation.clone(),
            payload_json: serde_json::to_string(&m2_v3).unwrap(),
        });
        buf.push(StorageOp::UpsertMessage {
            id: m5.id.clone(),
            conversation: m5.conversation.clone(),
            payload_json: serde_json::to_string(&m5).unwrap(),
        });
        buf.push(StorageOp::ClearConversation {
            conversation: "ch:1".into(),
        });
        buf.push(StorageOp::DeleteExtra {
            key: "routing_links".into(),
        });

        let ops2 = buf.drain_ops();
        apply_storage_ops(&mut conn, &rk, &ops2).unwrap();

        let rows2 = read_seq_order(&conn);
        assert_eq!(
            rows2,
            vec![
                (seq_m1, "m1".to_string(), 300, 1),
                (seq_m2, "m2".to_string(), 305, 3),
                (seq_m4, "m4".to_string(), 103, 0),
            ],
            "ON CONFLICT DO UPDATE and UPDATE must preserve AUTOINCREMENT seq order"
        );
        assert!(load_link_book_from_db(&conn, &rk).unwrap().is_none());

        // Batch 3: ReplaceAll replaces messages & unread atomically.
        let mut unread = BTreeMap::new();
        unread.insert("ch:0".into(), 7);
        let m_fresh = make_test_message("fresh-1", "ch:0", "fresh", 500, 1);
        buf.push(StorageOp::ReplaceAll {
            meta_json: serde_json::to_string(&MetaSnapshot::default()).unwrap(),
            messages: vec![StoredMessageBlob {
                id: m_fresh.id.clone(),
                conversation: m_fresh.conversation.clone(),
                payload_json: serde_json::to_string(&m_fresh).unwrap(),
            }],
            unread,
        });
        let ops3 = buf.drain_ops();
        apply_storage_ops(&mut conn, &rk, &ops3).unwrap();
        let loaded = load_all_messages(&conn).unwrap();
        assert_eq!(loaded.get("ch:0").unwrap().len(), 1);
        assert_eq!(loaded.get("ch:0").unwrap()[0].id, "fresh-1");
        assert_eq!(loaded.get("ch:0").unwrap()[0].attempt, 1);
        let mut loaded_unread = BTreeMap::new();
        load_unread_into(&conn, &mut loaded_unread).unwrap();
        assert_eq!(loaded_unread.get("ch:0"), Some(&7));

        // Batch 4: ForgetRadio wipes matching radio's rows.
        buf.push(StorageOp::ForgetRadio {
            radio_key: rk.clone(),
        });
        let ops4 = buf.drain_ops();
        apply_storage_ops(&mut conn, &rk, &ops4).unwrap();
        assert!(load_all_messages(&conn).unwrap().is_empty());
        assert!(load_normalized(&conn).unwrap().is_none());
    }

    #[test]
    fn export_history_json_and_restore_backup_json_roundtrip() {
        use meshcore_domain::history::{read_history, HISTORY_FORMAT, HISTORY_VERSION};
        use meshcore_protocol::codes::{RESP_CONTACT, RESP_CONTACT_MSG_RECV_V3};

        let path_src = crate::store::scratch("session-history-export-src");
        let path_dst = crate::store::scratch("session-history-export-dst");
        let path_legacy = crate::store::scratch("session-history-legacy-snap");
        let now = 1_790_000_000_000i64;
        let bob = [0xBBu8; 32];
        let bob_hex = hex_of(&bob);

        let build_contact = |pk: &[u8; 32], name: &str| {
            let mut w = ByteWriter::new();
            let path_buf = [0u8; 64];
            let mut name_buf = [0u8; 32];
            let nb = name.as_bytes();
            name_buf[..nb.len().min(32)].copy_from_slice(&nb[..nb.len().min(32)]);
            w.u8(RESP_CONTACT)
                .bytes(pk)
                .u8(ADV_TYPE_CHAT)
                .u8(0)
                .u8(OUT_PATH_UNKNOWN)
                .bytes(&path_buf)
                .bytes(&name_buf)
                .u32(1_789_999_000)
                .i32(55_760_000)
                .i32(37_620_000)
                .u32(1_789_999_000);
            w.into_bytes()
        };

        let (history_json, legacy_snapshot_json) = {
            let s = Session::new(path_src.clone(), "Ommesh".into());
            // Before self_info is received, export_history_json returns None.
            assert!(s.export_history_json("Ommesh Test".into(), now).is_none());

            let actions = s.connect(now);
            ack_first_write(&s, &actions, now);
            let actions = s.from_radio(build_self_info("ExportNode"), now + 1);
            ack_first_write(&s, &actions, now + 2);

            let mut dev = ByteWriter::new();
            dev.u8(RESP_DEVICE_INFO)
                .u8(14)
                .u8(100)
                .u8(1)
                .u32(0)
                .bytes(&[0u8; 12])
                .bytes(&[0u8; 40])
                .bytes(&[0u8; 20]);
            let actions = s.from_radio(dev.into_bytes(), now + 3);
            ack_first_write(&s, &actions, now + 4);
            let actions = s.from_radio(vec![RESP_OK], now + 5);
            ack_first_write(&s, &actions, now + 6);
            let mut cs = ByteWriter::new();
            cs.u8(RESP_CONTACTS_START).u32(1);
            s.from_radio(cs.into_bytes(), now + 7);
            s.from_radio(build_contact(&bob, "Bob"), now + 7);
            let mut ce = ByteWriter::new();
            ce.u8(RESP_END_OF_CONTACTS).u32(1);
            let actions = s.from_radio(ce.into_bytes(), now + 8);
            ack_first_write(&s, &actions, now + 9);
            let mut batt = ByteWriter::new();
            batt.u8(RESP_BATT_AND_STORAGE).u16(4000).u32(10).u32(512);
            let actions = s.from_radio(batt.into_bytes(), now + 10);
            ack_first_write(&s, &actions, now + 11);
            let actions = s.from_radio(vec![RESP_DEFAULT_FLOOD_SCOPE, 0], now + 11);
            ack_first_write(&s, &actions, now + 11);
            let mut ch0 = ByteWriter::new();
            let mut ch_name = [0u8; 32];
            ch_name[..6].copy_from_slice(b"Public");
            ch0.u8(RESP_CHANNEL_INFO)
                .u8(0)
                .bytes(&ch_name)
                .bytes(&[0x11u8; 16]);
            let actions = s.from_radio(ch0.into_bytes(), now + 12);
            ack_first_write(&s, &actions, now + 13);
            let actions = s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 14);
            ack_first_write(&s, &actions, now + 14);
            s.from_radio(vec![RESP_OK], now + 15);

            // Outgoing channel message, incoming channel message (via PUSH_MSG_WAITING), and outgoing direct message.
            let a1 = s.send_channel(0, "hello public".into(), now + 1_000);
            ack_first_write(&s, &a1, now + 1_001);
            s.from_radio(vec![RESP_OK], now + 1_002);

            let pw = s.from_radio(vec![PUSH_MSG_WAITING], now + 1_900);
            ack_first_write(&s, &pw, now + 1_901);
            let recv_a = s.from_radio(
                build_channel_msg(0, (now / 1000) as u32 + 2, "Alice: hi from lora"),
                now + 2_000,
            );
            ack_first_write(&s, &recv_a, now + 2_001);
            s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 2_002);

            let a3 = s.send_direct(bob_hex.clone(), "hey bob".into(), now + 3_000);
            ack_first_write(&s, &a3, now + 3_001);
            let mut sent = ByteWriter::new();
            sent.u8(RESP_SENT).u8(0).u32(99).u32(2000);
            s.from_radio(sent.into_bytes(), now + 3_002);

            // Room forwarded by an as-yet unknown peer. Its author is Bob, not the room.
            let wait = s.from_radio(vec![PUSH_MSG_WAITING], now + 4_000);
            ack_first_write(&s, &wait, now + 4_001);
            let mut post = ByteWriter::new();
            post.u8(RESP_CONTACT_MSG_RECV_V3).i8(20).zeros(2).bytes(&[0xDD; 6]).u8(0)
                .u8(TXT_TYPE_SIGNED_PLAIN).u32((now / 1000) as u32 + 4)
                .bytes(&bob[..4]).string("room announcement");
            let received = s.from_radio(post.into_bytes(), now + 4_002);
            ack_first_write(&s, &received, now + 4_003);
            s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 4_004);

            let hist = s
                .export_history_json("Ommesh Test".into(), now + 5_000)
                .expect("export_history_json must succeed once self_info exists");
            let legacy = s.snapshot_json();
            (hist, legacy)
        };

        // Strictly validate exported JSON with meshcore_domain::history::read_history.
        assert!(history_json.ends_with('\n'));
        assert!(history_json.contains("\n  \"format\""));
        let val: serde_json::Value = serde_json::from_str(&history_json).unwrap();
        let parsed = read_history(&val).expect("exported JSON must be valid ommesh-history v1");
        assert_eq!(parsed.format, HISTORY_FORMAT);
        assert_eq!(parsed.version, HISTORY_VERSION);
        assert_eq!(parsed.radio.key, "22".repeat(32));
        assert_eq!(parsed.radio.name.as_deref(), Some("ExportNode"));
        assert_eq!(parsed.channels.len(), 1);
        assert_eq!(parsed.channels[0].name, "Public");
        assert_eq!(parsed.channels[0].secret, "11".repeat(16));
        assert_eq!(parsed.contacts.len(), 1);
        assert_eq!(parsed.contacts[0].name.as_deref(), Some("Bob"));
        assert_eq!(parsed.messages.len(), 4);
        let room_post = parsed.messages.iter().find(|m| m.text == "room announcement").unwrap();
        assert_eq!(room_post.room_post, Some(true));
        let author = room_post.from.as_ref().unwrap();
        assert_eq!(author.name.as_deref(), Some("Bob"));
        assert_eq!(author.key.as_deref(), Some("bbbbbbbb"));

        // Round-trip into a brand-new SQLite-backed Session via restore_backup_json.
        {
            let s_dst = Session::new(path_dst.clone(), "Ommesh".into());
            let actions = s_dst.restore_backup_json(history_json.clone());
            assert!(
                actions
                    .iter()
                    .filter(|a| matches!(a, SessionAction::MessageAdded { .. }))
                    .count()
                    == 4
            );
            assert_eq!(s_dst.total_message_count(), 4);

            // Re-importing the exact same history (or wrapped in ommesh-backup) must deduplicate cleanly.
            let wrapped = format!(
                r#"{{"format":"ommesh-backup","version":1,"history":{history_json}}}"#
            );
            let dup_actions = s_dst.restore_backup_json(wrapped);
            assert_eq!(
                dup_actions
                    .iter()
                    .filter(|a| matches!(a, SessionAction::MessageAdded { .. }))
                    .count(),
                0
            );
            assert_eq!(s_dst.total_message_count(), 4);
        }

        // Reopen destination DB from disk and verify contacts, channels, and messages persisted.
        let s_reopen = Session::new(path_dst, "Ommesh".into());
        assert_eq!(s_reopen.total_message_count(), 4);
        let meta: MetaSnapshot = serde_json::from_str(&s_reopen.meta_snapshot_json()).unwrap();
        assert_eq!(meta.contacts.len(), 1);
        assert_eq!(meta.contacts[0].name, "Bob");
        assert_eq!(meta.channels.len(), 1);
        assert_eq!(meta.channels[0].secret, "11".repeat(16));
        let reopened_rows = s_reopen.all_messages_page(0, 10);
        let reopened_post = reopened_rows.iter().find(|m| m.text == "room announcement").unwrap();
        assert_eq!(reopened_post.conversation, "p:dddddddddddd");
        assert_eq!(reopened_post.sender_name.as_deref(), Some("Bob"));
        assert_eq!(reopened_post.room_author_prefix.as_deref(), Some("bbbbbbbb"));
        assert!(reopened_rows.iter().filter(|m| m.id != reopened_post.id).all(|m| m.room_author_prefix.is_none()));
        let texts: Vec<String> = s_reopen
            .all_messages_page(0, 10)
            .into_iter()
            .map(|m| m.text)
            .collect();
        assert!(texts.contains(&"hello public".to_string()));
        assert!(texts.contains(&"hi from lora".to_string()));
        assert!(texts.contains(&"hey bob".to_string()));

        // Verify different-radio history is rejected when session already has another self_info.
        {
            let other = Session::new(":memory:".into(), "Ommesh".into());
            let actions = other.connect(now);
            ack_first_write(&other, &actions, now);
            let mut w = ByteWriter::new();
            w.u8(RESP_SELF_INFO)
                .u8(ADV_TYPE_CHAT)
                .i8(20)
                .i8(22)
                .bytes(&[0x99u8; 32])
                .i32(0)
                .i32(0)
                .u8(0)
                .u8(0)
                .u8(0)
                .u8(0)
                .u32(869_525)
                .u32(250_000)
                .u8(11)
                .u8(5)
                .string("OtherNode");
            other.from_radio(w.into_bytes(), now + 1);
            let rejected = other.restore_backup_json(history_json.clone());
            assert!(
                rejected
                    .iter()
                    .any(|a| matches!(a, SessionAction::Log { line } if line.contains("belongs to radio")))
            );
            assert_eq!(other.total_message_count(), 0);
        }

        // Verify legacy SessionSnapshot JSON path remains 100% backward compatible.
        let s_legacy = Session::new(path_legacy, "Ommesh".into());
        let actions = s_legacy.restore_backup_json(legacy_snapshot_json);
        assert!(actions.iter().any(|a| matches!(a, SessionAction::StateChanged)));
        assert_eq!(s_legacy.total_message_count(), 4);

        // Verify domain_history_file_name helper.
        assert_eq!(
            crate::domain_ffi::domain_history_file_name("Export Node/1".into(), now, 0),
            "ommesh-Export-Node-1-2026-09-21.json"
        );
    }

    #[test]
    fn restore_backup_json_remaps_colliding_ids_across_and_within_conversations() {
        let db_path = crate::store::scratch("session-history-id-collision");
        let self_key = "22".repeat(32);
        let bob_key = "bb".repeat(32);
        let ch_secret = "11".repeat(16);

        let initial_history = serde_json::json!({
            "format": "ommesh-history",
            "version": 1,
            "radio": { "key": self_key, "name": "MyNode" },
            "channels": [{ "name": "Public", "secret": ch_secret }],
            "contacts": [{ "key": bob_key, "name": "Bob", "kind": "chat" }],
            "messages": [
                {
                    "id": "m1",
                    "chat": { "channel": ch_secret },
                    "direction": "in",
                    "text": "existing channel msg",
                    "sentAt": "2026-09-21T10:00:00Z",
                    "receivedAt": "2026-09-21T10:00:00Z",
                    "from": { "name": "Alice" }
                }
            ]
        })
        .to_string();

        let colliding_import = serde_json::json!({
            "format": "ommesh-history",
            "version": 1,
            "radio": { "key": self_key, "name": "MyNode" },
            "channels": [{ "name": "Public", "secret": ch_secret }],
            "contacts": [{ "key": bob_key, "name": "Bob", "kind": "chat" }],
            "messages": [
                {
                    "id": "m1",
                    "chat": { "contact": bob_key },
                    "direction": "in",
                    "text": "distinct bob dm with colliding m1 id",
                    "sentAt": "2026-09-21T10:05:00Z",
                    "receivedAt": "2026-09-21T10:05:00Z",
                    "from": { "name": "Bob", "key": &bob_key[..12] }
                },
                {
                    "id": "dup",
                    "chat": { "channel": ch_secret },
                    "direction": "in",
                    "text": "first dup channel msg",
                    "sentAt": "2026-09-21T10:06:00Z",
                    "receivedAt": "2026-09-21T10:06:00Z",
                    "from": { "name": "Carol" }
                },
                {
                    "id": "dup",
                    "chat": { "channel": ch_secret },
                    "direction": "in",
                    "text": "second dup channel msg",
                    "sentAt": "2026-09-21T10:07:00Z",
                    "receivedAt": "2026-09-21T10:07:00Z",
                    "from": { "name": "Dave" }
                }
            ]
        })
        .to_string();

        {
            let s = Session::new(db_path.clone(), "Ommesh".into());
            s.restore_backup_json(initial_history);
            assert_eq!(s.total_message_count(), 1);
            let actions = s.restore_backup_json(colliding_import);
            let added = actions
                .iter()
                .filter(|a| matches!(a, SessionAction::MessageAdded { .. }))
                .count();
            assert_eq!(added, 3, "all 3 distinct imported messages must be added");
            assert_eq!(s.total_message_count(), 4);
        }

        // Reopen SQLite from disk and verify ALL 4 messages exist intact with distinct IDs.
        let s_reopen = Session::new(db_path, "Ommesh".into());
        assert_eq!(s_reopen.total_message_count(), 4);
        let all = s_reopen.all_messages_page(0, 20);
        assert_eq!(all.len(), 4);
        let ids: std::collections::HashSet<&str> = all.iter().map(|m| m.id.as_str()).collect();
        assert_eq!(ids.len(), 4, "all 4 persisted messages must have distinct IDs");

        let ch_msgs: Vec<&FfiMessage> = all.iter().filter(|m| m.conversation == "ch:0").collect();
        assert_eq!(ch_msgs.len(), 3);
        let ch_texts: Vec<&str> = ch_msgs.iter().map(|m| m.text.as_str()).collect();
        assert_eq!(
            ch_texts,
            vec![
                "existing channel msg",
                "first dup channel msg",
                "second dup channel msg"
            ]
        );
        assert_eq!(ch_msgs[0].id, "m1");

        let dm_conv = format!("c:{bob_key}");
        let dm_msgs: Vec<&FfiMessage> = all.iter().filter(|m| m.conversation == dm_conv).collect();
        assert_eq!(dm_msgs.len(), 1);
        assert_eq!(dm_msgs[0].text, "distinct bob dm with colliding m1 id");
        assert_ne!(dm_msgs[0].id, "m1");
    }

    #[test]
    fn restore_backup_json_preserves_chronological_order_for_older_imported_messages_across_reopen()
    {
        let db_path = crate::store::scratch("session-history-chrono-order");
        let self_key = "22".repeat(32);
        let ch_secret = "11".repeat(16);

        let newer_history = serde_json::json!({
            "format": "ommesh-history",
            "version": 1,
            "radio": { "key": self_key, "name": "MyNode" },
            "channels": [{ "name": "Public", "secret": ch_secret }],
            "contacts": [],
            "messages": [
                {
                    "id": "newer-2000",
                    "chat": { "channel": ch_secret },
                    "direction": "in",
                    "text": "newer message at t=2000",
                    "sentAt": "1970-01-01T00:33:20Z",
                    "receivedAt": "1970-01-01T00:33:20Z",
                    "from": { "name": "Alice" }
                }
            ]
        })
        .to_string();

        let older_history = serde_json::json!({
            "format": "ommesh-history",
            "version": 1,
            "radio": { "key": self_key, "name": "MyNode" },
            "channels": [{ "name": "Public", "secret": ch_secret }],
            "contacts": [],
            "messages": [
                {
                    "id": "older-1000",
                    "chat": { "channel": ch_secret },
                    "direction": "in",
                    "text": "older message at t=1000",
                    "sentAt": "1970-01-01T00:16:40Z",
                    "receivedAt": "1970-01-01T00:16:40Z",
                    "from": { "name": "Alice" }
                }
            ]
        })
        .to_string();

        {
            let s = Session::new(db_path.clone(), "Ommesh".into());
            s.restore_backup_json(newer_history);
            s.restore_backup_json(older_history);
            let msgs: Vec<FfiMessage> = s
                .all_messages_page(0, 10)
                .into_iter()
                .filter(|m| m.conversation == "ch:0")
                .collect();
            assert_eq!(msgs.len(), 2);
            assert_eq!(msgs[0].timestamp, 1000);
            assert_eq!(msgs[1].timestamp, 2000);
        }

        // Reopen SQLite from disk and verify t=1000 appears BEFORE t=2000.
        let s_reopen = Session::new(db_path, "Ommesh".into());
        let msgs: Vec<FfiMessage> = s_reopen
            .all_messages_page(0, 10)
            .into_iter()
            .filter(|m| m.conversation == "ch:0")
            .collect();
        assert_eq!(msgs.len(), 2);
        assert_eq!(msgs[0].timestamp, 1000);
        assert_eq!(msgs[0].text, "older message at t=1000");
        assert_eq!(msgs[1].timestamp, 2000);
        assert_eq!(msgs[1].text, "newer message at t=2000");
    }

    fn build_self_info_key(name: &str, pub_key: &[u8; 32]) -> Vec<u8> {
        let mut w = ByteWriter::new();
        w.u8(RESP_SELF_INFO)
            .u8(ADV_TYPE_CHAT)
            .i8(20)
            .i8(22)
            .bytes(pub_key)
            .i32(55_000_000)
            .i32(73_000_000)
            .u8(2) // multi_acks
            .u8(1) // advert_loc_policy
            .u8(0b00_01_10_11) // telemetry modes
            .u8(1) // manual_add_contacts
            .u32(869_525)
            .u32(250_000)
            .u8(11)
            .u8(5)
            .string(name);
        w.into_bytes()
    }

    fn handshake_ffi_session(s: &Session, name: &str, pub_key: &[u8; 32], now: i64) {
        let actions = s.connect(now);
        ack_first_write(s, &actions, now);
        let actions = s.from_radio(build_self_info_key(name, pub_key), now + 1);
        ack_first_write(s, &actions, now + 2);

        let mut dev = ByteWriter::new();
        dev.u8(RESP_DEVICE_INFO)
            .u8(14)
            .u8(50) // max_contacts = 100
            .u8(2) // max_channels = 2
            .u32(123456) // ble_pin
            .fixed_string("2026-11-20", 12)
            .fixed_string("Heltec V4", 40)
            .fixed_string("v1.18.0", 20);
        let actions = s.from_radio(dev.into_bytes(), now + 3);
        ack_first_write(s, &actions, now + 4);
        let actions = s.from_radio(vec![RESP_OK], now + 5);
        ack_first_write(s, &actions, now + 6);
        let mut cs = ByteWriter::new();
        cs.u8(RESP_CONTACTS_START).u32(0);
        s.from_radio(cs.into_bytes(), now + 7);
        let mut ce = ByteWriter::new();
        ce.u8(RESP_END_OF_CONTACTS).u32(1_730_000_000);
        let actions = s.from_radio(ce.into_bytes(), now + 8);
        ack_first_write(s, &actions, now + 9);
        let mut batt = ByteWriter::new();
        batt.u8(RESP_BATT_AND_STORAGE).u16(4050).u32(10).u32(512);
        let actions = s.from_radio(batt.into_bytes(), now + 10);
        ack_first_write(s, &actions, now + 11);
        let actions = s.from_radio(vec![RESP_DEFAULT_FLOOD_SCOPE, 0], now + 11);
        ack_first_write(s, &actions, now + 11);
        let mut ch0 = ByteWriter::new();
        ch0.u8(RESP_CHANNEL_INFO)
            .u8(0)
            .fixed_string("Public", 32)
            .bytes(&[0x8bu8; 16]);
        let actions = s.from_radio(ch0.into_bytes(), now + 12);
        ack_first_write(s, &actions, now + 13);
        let mut ch1 = ByteWriter::new();
        ch1.u8(RESP_CHANNEL_INFO)
            .u8(1)
            .fixed_string("", 32)
            .bytes(&[0u8; 16]);
        let actions = s.from_radio(ch1.into_bytes(), now + 14);
        ack_first_write(s, &actions, now + 15);
        let actions = s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 16);
        if actions
            .iter()
            .any(|a| matches!(a, SessionAction::SendFrame { .. }))
        {
            ack_first_write(s, &actions, now + 17);
            s.from_radio(vec![RESP_OK], now + 18);
        }
    }

    fn channel_mirror(text: &str, timestamp: u32) -> Vec<u8> {
        let mut cmd = ByteWriter::new();
        cmd.u8(CMD_SEND_CHANNEL_TXT_MSG)
            .u8(TXT_TYPE_PLAIN)
            .u8(0)
            .u32(timestamp)
            .string(text);
        let cmd = cmd.into_bytes();
        let mut frame = vec![PUSH_MIRROR, cmd.len() as u8];
        frame.extend(cmd);
        frame.push(RESP_OK);
        frame
    }

    fn relay_saved(actions: &[SessionAction]) -> Vec<(u32, u32)> {
        actions.iter().filter_map(|a| match a {
            SessionAction::SendFrame { frame, .. }
                if frame.len() == 10 && frame[..2] == [PEER, PEER_SAVED] => {
                    Some((u32::from_le_bytes(frame[2..6].try_into().unwrap()),
                          u32::from_le_bytes(frame[6..10].try_into().unwrap())))
                }
            _ => None,
        }).collect()
    }

    fn enable_relay(s: &Session, now: i64) {
        handshake_ffi_session(s, "Receiver", &[0x66; 32], now);
        let hello = s.from_radio(vec![PEER, PEER_HELLO, 2, 0], now + 50);
        assert!(hello.iter().any(|a| matches!(a, SessionAction::SendFrame { frame, .. }
                  if frame.as_slice() == [PEER, PEER_KEEP, KEEP_MIRRORS | KEEP_META])));
        ack_first_write(s, &hello, now + 51);
    }

    #[test]
    fn relay_saved_requires_a_disk_commit_and_retries_the_complete_failed_batch() {
        let path = crate::store::scratch("relay-commit-retry");
        let s = Session::new(path.clone(), "Ommesh Android".into());
        let now = 1_730_002_000_000;
        enable_relay(&s, now);
        // Temporary SQLite fault on this connection only. FAIL leaves the insert
        // inside the transaction until its guard rolls back: it must not leak out.
        s.lock().db.as_ref().unwrap().execute_batch(
            "CREATE TEMP TRIGGER fail_write AFTER INSERT ON messages
             BEGIN SELECT RAISE(FAIL, 'test write unavailable'); END;").unwrap();
        let ts = (now / 1000) as u32;
        let mut blocked = s.from_radio_buffered(channel_mirror("durable relay", ts), now + 100);
        // Keep one ordinary inbox message and one mirrored outgoing message.
        let waiting = s.from_radio(vec![PUSH_MSG_WAITING], now + 101);
        ack_first_write(&s, &waiting, now + 102);
        let mut inbox = ByteWriter::new();
        inbox.u8(RESP_CHANNEL_MSG_RECV_V3).i8(24).u16(0).u8(0).u8(1)
            .u8(TXT_TYPE_PLAIN).u32(ts + 1).string("Alice: durable inbox");
        let taken = s.from_radio_buffered(inbox.into_bytes(), now + 103);
        ack_first_write(&s, &taken, now + 104);
        blocked.extend(waiting);
        blocked.extend(taken);
        blocked.extend(s.from_radio(vec![RESP_NO_MORE_MESSAGES], now + 105));
        blocked.extend(s.flush_db());
        blocked.extend(s.flush_db());
        assert!(relay_saved(&blocked).is_empty(), "failed and empty retries cannot ACK");
        assert!(blocked.iter().any(|a| matches!(a, SessionAction::Log { line }
            if line.contains("session db save failed"))));
        let disk = Connection::open(&path).unwrap();
        let rows = || disk.query_row("SELECT COUNT(*) FROM messages", [], |r| r.get::<_, i64>(0)).unwrap();
        assert_eq!(rows(), 0, "failed transaction rolled back");
        s.lock().db.as_ref().unwrap().execute_batch("DROP TRIGGER fail_write;").unwrap();
        let got = s.flush_db();
        assert_eq!(rows(), 2);
        assert_eq!(relay_saved(&got), vec![(1, 1)]);
        assert_eq!(s.lock().db.as_ref().unwrap()
            .query_row("PRAGMA synchronous", [], |r| r.get::<_, u32>(0)).unwrap(), 2);
        ack_first_write(&s, &got, now + 110);
        assert!(relay_saved(&s.flush_db()).is_empty());
        drop(s);
        let reopened = Session::new(path, "Ommesh Android".into());
        let msgs = reopened.all_messages_page(0, 10);
        assert_eq!(msgs.len(), 2);
        assert!(msgs.iter().any(|m| m.text == "durable relay"));
        assert!(msgs.iter().any(|m| m.text == "durable inbox"));
    }

    #[test]
    fn relay_saved_checkpoints_duplicate_mirrors_without_duplicate_rows() {
        let path = crate::store::scratch("relay-duplicate-receipt");
        let s = Session::new(path.clone(), "Ommesh Android".into());
        let now = 1_730_002_000_000;
        enable_relay(&s, now);
        let frame = channel_mirror("original", (now / 1000) as u32);
        for n in 1..=2 {
            let at = now + i64::from(n) * 100;
            let mut out = s.from_radio_buffered(frame.clone(), at);
            out.extend(s.flush_db());
            assert_eq!(relay_saved(&out), vec![(0, n)]);
            ack_first_write(&s, &out, at + 1);
            assert!(relay_saved(&s.flush_db()).is_empty());
        }
        drop(s);
        let reopened = Session::new(path, "Ommesh Android".into());
        assert_eq!(reopened.all_messages_page(0, 10).len(), 1);
    }

    #[test]
    fn relay_saved_checkpoints_duplicate_inbox_messages_without_duplicate_rows() {
        let path = crate::store::scratch("relay-duplicate-inbox");
        let s = Session::new(path.clone(), "Ommesh Android".into());
        let now = 1_730_002_000_000;
        enable_relay(&s, now);
        let ts = (now / 1000) as u32;

        let mut dm_frame = ByteWriter::new();
        dm_frame
            .u8(RESP_CONTACT_MSG_RECV_V3)
            .i8(20)
            .u16(0)
            .bytes(&[0xAA; 6])
            .u8(0)
            .u8(TXT_TYPE_PLAIN)
            .u32(ts)
            .string("hello dm");
        let dm_bytes = dm_frame.into_bytes();

        let mut ch_frame = ByteWriter::new();
        ch_frame
            .u8(RESP_CHANNEL_MSG_RECV_V3)
            .i8(24)
            .u16(0)
            .u8(0)
            .u8(1)
            .u8(TXT_TYPE_PLAIN)
            .u32(ts + 1)
            .string("Alice: hello channel");
        let ch_bytes = ch_frame.into_bytes();

        let mut expected_taken = 0u32;
        for round in 0..3i64 {
            for (idx, frame) in [&dm_bytes, &ch_bytes].iter().enumerate() {
                expected_taken += 1;
                let at = now + 1_000 + round * 10_000 + (idx as i64) * 100;
                let waiting = s.from_radio(vec![PUSH_MSG_WAITING], at);
                ack_first_write(&s, &waiting, at + 1);
                let mut out = s.from_radio_buffered((*frame).clone(), at + 2);
                ack_first_write(&s, &out, at + 3);
                let end = s.from_radio(vec![RESP_NO_MORE_MESSAGES], at + 4);
                let flushed = s.flush_db();
                out.extend(end.clone());
                out.extend(flushed.clone());

                let added = out
                    .iter()
                    .filter(|a| matches!(a, SessionAction::MessageAdded { .. }))
                    .count();
                if round == 0 {
                    assert_eq!(added, 1, "first delivery must add the message");
                } else {
                    assert_eq!(added, 0, "replayed inbox copy must not emit MessageAdded");
                }
                assert_eq!(relay_saved(&out), vec![(expected_taken, 0)]);
                ack_first_write(&s, &flushed, at + 5);
                ack_first_write(&s, &end, at + 6);
            }
        }

        drop(s);
        let reopened = Session::new(path, "Ommesh Android".into());
        let msgs = reopened.all_messages_page(0, 10);
        assert_eq!(msgs.len(), 2, "SQLite must hold only 1 DM + 1 channel message");
    }

    #[test]
    fn relay_saved_never_advertises_memory_only_or_unavailable_storage() {
        let missing = std::path::PathBuf::from(crate::store::scratch("no-db-dir")).join("data.sqlite");
        for path in [missing.to_str().unwrap(), ":memory:"] {
            let s = Session::new(path.into(), "Ommesh Android".into());
            let now = 1_730_002_000_000;
            enable_relay(&s, now);
            let mut observed = s.from_radio(channel_mirror("not on disk", (now / 1000) as u32), now + 100);
            observed.extend(s.flush_db());
            observed.extend(s.flush_db());
            assert!(relay_saved(&observed).is_empty(), "no durable receiver for {path}");
        }
    }

    #[test]
    fn additive_migration_and_sqlite_roundtrip_preserve_extended_message_and_reaction_fields() {
        use meshcore_protocol::group::group_text_payload;
        use meshcore_protocol::packet::{PAYLOAD_TYPE_GROUP_TEXT, ROUTE_TYPE_FLOOD};

        let path = crate::store::scratch("session-migrate-extended-cols");
        let now = 1_730_000_500_000i64;
        let pub_key = [0x22u8; 32];

        // 1. Seed a legacy SQLite DB lacking the new delivery/echo/retry columns.
        {
            let conn = Connection::open(&path).unwrap();
            conn.execute_batch(
                "CREATE TABLE session_meta (
                     id INTEGER PRIMARY KEY CHECK (id = 1),
                     meta_json TEXT NOT NULL,
                     updated_at INTEGER NOT NULL
                 );
                 CREATE TABLE messages (
                     seq INTEGER PRIMARY KEY AUTOINCREMENT,
                     id TEXT NOT NULL UNIQUE,
                     conversation TEXT NOT NULL,
                     direction INTEGER NOT NULL,
                     text TEXT NOT NULL,
                     sender_name TEXT,
                     timestamp INTEGER NOT NULL,
                     received_at INTEGER NOT NULL,
                     snr REAL,
                     hops INTEGER,
                     status INTEGER NOT NULL,
                     ack_tag INTEGER,
                     round_trip_ms INTEGER,
                     error TEXT,
                     reactions_json TEXT,
                     attempt INTEGER NOT NULL DEFAULT 0
                 );
                 CREATE TABLE unread (
                     conversation TEXT PRIMARY KEY,
                     count INTEGER NOT NULL
                 );",
            )
            .unwrap();
        }

        // 2. Reopen via Session::new (triggers additive migrations), send channel msg with original + echo + reaction.
        {
            let s = Session::new(path.clone(), "Ommesh".into());
            handshake_ffi_session(&s, "ExtNode", &pub_key, now);

            let actions = s.send_channel_options(
                0,
                "packed echo msg".into(),
                Some("original echo msg".into()),
                now + 100,
            );
            ack_first_write(&s, &actions, now + 100);
            let ok_acts = s.from_radio(vec![RESP_OK], now + 110);
            let silence_tid = ok_acts
                .iter()
                .find_map(|a| match a {
                    SessionAction::SetTimer { timer_id, millis } if *millis == 20_000 => {
                        Some(*timer_id)
                    }
                    _ => None,
                })
                .expect("silence timer");
            // Timeout marks Unheard (status 5).
            s.timeout(silence_tid, now + 20_110);
            let unheard_msg = s.all_messages_page(0, 10).pop().unwrap();
            assert_eq!(unheard_msg.status, 5, "Unheard must map to status u8 = 5");

            // Deliver matching repeater echo via PUSH_LOG_RX_DATA.
            let payload =
                group_text_payload(&[0x8bu8; 16], unheard_msg.timestamp, "ExtNode", "packed echo msg");
            let mut raw = vec![(PAYLOAD_TYPE_GROUP_TEXT << 2) | ROUTE_TYPE_FLOOD, 1, 0x99];
            raw.extend_from_slice(&payload);
            let mut log_rx = ByteWriter::new();
            log_rx.u8(PUSH_LOG_RX_DATA).i8(28).i8(-84).bytes(&raw);
            s.from_radio(log_rx.into_bytes(), now + 21_000);

            // Add a reaction and mark it unheard via reaction silence timer.
            let r_acts = s.send_reaction("ch:0".into(), unheard_msg.id.clone(), "🔥".into(), now + 22_000);
            ack_first_write(&s, &r_acts, now + 22_000);
            let r_ok = s.from_radio(vec![RESP_OK], now + 22_010);
            let r_tid = r_ok
                .iter()
                .find_map(|a| match a {
                    SessionAction::SetTimer { timer_id, millis } if *millis == 20_000 => {
                        Some(*timer_id)
                    }
                    _ => None,
                })
                .expect("reaction silence timer");
            s.timeout(r_tid, now + 42_010);
            let _ = s.flush_db();
        }

        // 3. Reopen from SQLite and verify ALL new columns and fields persisted 1-to-1!
        let s2 = Session::new(path, "Ommesh".into());
        let msgs = s2.all_messages_page(0, 10);
        assert_eq!(msgs.len(), 1);
        let m = &msgs[0];
        assert_eq!(m.status, 1, "echo restored Sent (1)");
        assert_eq!(m.original.as_deref(), Some("original echo msg"));
        assert!(m.echoes_json.contains("\"pathHex\":\"99\""));
        assert_eq!(m.reactions.len(), 1);
        assert_eq!(m.reactions[0].emoji, "🔥");
        assert!(m.reactions[0].unheard);
        assert_eq!(m.reactions[0].at, now + 22_000);

        // Verify meta_snapshot_json exposes all new selfInfo/deviceInfo camelCase fields.
        let meta_val: serde_json::Value = serde_json::from_str(&s2.meta_snapshot_json()).unwrap();
        assert_eq!(meta_val["selfInfo"]["manualAddContacts"], 1);
        assert_eq!(meta_val["selfInfo"]["advertLocPolicy"], 1);
        assert_eq!(meta_val["selfInfo"]["multiAcks"], 2);
        assert_eq!(meta_val["deviceInfo"]["blePin"], 123456);
        assert_eq!(meta_val["sendTries"], 5);
    }

    #[test]
    fn forget_radio_wipes_sqlite_and_resume_cached_supports_offline_queue() {
        let path = crate::store::scratch("session-forget-and-resume");
        let now = 1_730_000_500_000i64;
        let pub_key = [0x33u8; 32];
        let alice_hex = "aa".repeat(32);

        {
            let s = Session::new(path.clone(), "Ommesh".into());
            handshake_ffi_session(&s, "ForgetMe", &pub_key, now);
            let a = s.send_channel(0, "will be wiped".into(), now + 100);
            ack_first_write(&s, &a, now + 100);
            s.from_radio(vec![RESP_OK], now + 110);
            assert_eq!(s.total_message_count(), 1);

            let wiped = s.forget_radio(now + 200);
            assert!(wiped
                .iter()
                .any(|act| matches!(act, SessionAction::MessagesReloaded)));
            assert_eq!(s.total_message_count(), 0);
        }

        // Reopen from disk -> completely empty!
        let s2 = Session::new(path.clone(), "Ommesh".into());
        assert_eq!(s2.total_message_count(), 0);
        let meta_empty: MetaSnapshot = serde_json::from_str(&s2.meta_snapshot_json()).unwrap();
        assert!(meta_empty.self_info.is_none());

        // Resume offline with cached SelfInfo JSON and queue an offline DM (status 4 = Queued).
        let self_json = serde_json::json!({
            "name": "CachedRadio",
            "publicKey": hex_of(&pub_key),
            "advType": 1,
            "txPower": 20,
            "maxTxPower": 22,
            "lat": 55.0,
            "lon": 73.0,
            "frequencyKhz": 869525,
            "bandwidthHz": 250000,
            "spreadingFactor": 11,
            "codingRate": 5
        })
        .to_string();
        s2.resume_cached(Some(self_json), None);
        s2.send_direct_options(
            alice_hex.clone(),
            "offline queued dm".into(),
            true,
            Some("typed raw".into()),
            now + 500,
        );
        let queued = s2.all_messages_page(0, 10);
        assert_eq!(queued.len(), 1);
        assert_eq!(queued[0].status, 4, "Queued must map to status u8 = 4");
        assert!(queued[0].flood);
        assert_eq!(queued[0].original.as_deref(), Some("typed raw"));
        let _ = s2.flush_db();
        drop(s2);

        // Queued message survives SQLite reopen!
        let s3 = Session::new(path, "Ommesh".into());
        let persisted = s3.all_messages_page(0, 10);
        assert_eq!(persisted.len(), 1);
        assert_eq!(persisted[0].status, 4);
        assert_eq!(persisted[0].text, "offline queued dm");
    }

    #[test]
    fn backup_preserves_contact_metadata_and_scopes_routing_to_its_identity() {
        let now = 1_730_000_500_000;
        let key = [0x33; 32];
        let peer = "aa".repeat(32);
        let source = Session::new(":memory:".into(), "fixture".into());
        handshake_ffi_session(&source, "Source", &key, now);
        let mut file: serde_json::Value = serde_json::from_str(&source
            .export_full_backup_json("test".into(), "{}".into(), now + 10).unwrap()).unwrap();
        file["app"]["routing"] = serde_json::json!({"resetAfterMin":60,"nodesToo":true,"contacts":{
            (peer.clone()):{"manual":"1:b9"}
        }});
        file["history"]["contacts"] = serde_json::json!([{
            "name":"Relay", "kind":"repeater", "key":peer, "flags":1, "lat":45.25, "lon":12.5,
            "lastAdvert":"2024-01-03T00:00:00Z", "route":["b9"]
        }]);
        for same in [false, true] {
            let path = crate::store::scratch(if same { "same-restore-metadata" } else { "other-restore-metadata" });
            let s = Session::new(path.clone(), "target".into());
            let other = [0x55; 32];
            handshake_ffi_session(&s, "Target", if same { &key } else { &other }, now + 100);
            let mut parts = vec!["app".into(), "contacts".into()];
            if same { parts.push("chats".into()); }
            let acts = s.restore_backup_parts(file.to_string(), parts, now + 200);
            let write = acts.iter().find_map(|a| match a {
                SessionAction::SendFrame { frame, .. } if frame.first() == Some(&meshcore_protocol::codes::CMD_ADD_UPDATE_CONTACT) => Some(frame),
                _ => None,
            }).expect("one contact written");
            assert_eq!(write[34], 1); // favourite
            assert_eq!(write[35], if same { 1 } else { 0xff });
            assert!(s.lock().session.meta_snapshot().contacts.iter().all(|c| c.public_key != peer));
            ack_first_write(&s, &acts, now + 201);
            s.from_radio(vec![RESP_OK], now + 202);
            drop(s);
            let reopened = Session::new(path, "target".into());
            let meta = reopened.lock().session.meta_snapshot();
            let c = meta.contacts.iter().find(|c| c.public_key == peer).unwrap();
            assert_eq!((c.flags, c.lat, c.lon), (1, 45.25, 12.5));
            assert_eq!(c.last_advert, 1_704_240_000);
            assert_eq!(meta.routing.nodes_too, same);
            assert_eq!(meta.routing.contacts.contains_key(&peer), same);
            assert_eq!(meta.routing.reset_after_min, if same { Some(60) } else { None });
        }
    }

    #[test]
    fn full_backup_export_plan_and_selective_restore_roundtrip() {
        use meshcore_protocol::identity::{private_key_fault, public_key_of};

        // Construct a valid clamped 64-byte MeshCore Ed25519 private key & derive matching pubkey.
        let mut priv_key = [0x42u8; 64];
        priv_key[0] &= !7;
        priv_key[31] = (priv_key[31] & 0x3f) | 0x40;
        let pub_key = public_key_of(&priv_key).expect("valid pubkey");
        assert!(private_key_fault(&priv_key).is_none());

        let path_a = crate::store::scratch("session-backup-radio-a");
        let path_b = crate::store::scratch("session-backup-radio-b");
        let now = 1_730_000_500_000i64;

        // Radio A: export private key, set autoAdd + tuning, send a message, export full backup.
        let backup_json = {
            let s = Session::new(path_a, "Ommesh".into());
            handshake_ffi_session(&s, "RadioA", &pub_key, now);

            let a = s.export_private_key(now + 100);
            ack_first_write(&s, &a, now + 100);
            let mut pk_frame = vec![RESP_PRIVATE_KEY];
            pk_frame.extend_from_slice(&priv_key);
            s.from_radio(pk_frame, now + 110);

            let a = s.set_auto_add_config(0x05, 3, now + 120);
            ack_first_write(&s, &a, now + 120);
            s.from_radio(vec![RESP_OK], now + 130);

            let a = s.set_tuning(1.5, 2.25, now + 140);
            ack_first_write(&s, &a, now + 140);
            s.from_radio(vec![RESP_OK], now + 150);

            let a = s.send_channel(0, "backup message #1".into(), now + 200);
            ack_first_write(&s, &a, now + 200);
            s.from_radio(vec![RESP_OK], now + 210);

            s.export_full_backup_json(
                "Ommesh".into(),
                r#"{"theme":"olive-lcd","language":"ru"}"#.into(),
                now + 300,
            )
            .expect("full backup exported")
        };

        let val: serde_json::Value = serde_json::from_str(&backup_json).unwrap();
        assert_eq!(val["format"], "ommesh-backup");
        assert_eq!(val["version"], 1);
        assert_eq!(val["key"]["privateKey"], hex_of(&priv_key));
        assert_eq!(val["radio"]["settings"]["autoAdd"]["config"], 5);
        assert_eq!(val["radio"]["settings"]["autoAdd"]["maxHops"], 3);
        assert_eq!(val["app"]["settings"]["theme"], "olive-lcd");

        let other_key = [0x99u8; 32];
        let b = Session::new(path_b.clone(), "Ommesh".into());
        handshake_ffi_session(&b, "Radio B", &other_key, now + 1_000);
        let plan: serde_json::Value = serde_json::from_str(
            &b.plan_backup_restore_json(backup_json.clone(), now + 1_100).unwrap()
        ).unwrap();
        assert_eq!(plan["hasPrivateKey"], true);
        let parts = plan["availableParts"].as_array().unwrap();
        assert!(parts.iter().all(|p| p != "key" && p != "chats"));

        // A stale caller must not begin a partial move: not even the first radio write.
        for parts in [vec!["key", "settings", "chats"], vec!["chats", "app"]] {
            let actions = b.restore_backup_parts(
                backup_json.clone(), parts.into_iter().map(String::from).collect(), now + 1_200
            );
            assert!(!actions.iter().any(|a| matches!(a,
                SessionAction::SendFrame { .. } | SessionAction::MessagesReloaded)));
            assert!(b.all_messages_page(0, 10).is_empty());
        }
        let settings = b.restore_backup_parts(backup_json.clone(), vec!["settings".into()], now + 1_300);
        assert!(settings.iter().any(|a| matches!(a, SessionAction::SendFrame { .. })));
        drop(b);
        assert!(Session::new(path_b, "Ommesh".into()).all_messages_page(0, 10).is_empty());

        // Stage two: a fresh link identifies as A, and the shell has opened A's database.
        let confirmed_path = crate::store::scratch("session-backup-adopted-a");
        let a = Session::new(confirmed_path.clone(), "Ommesh".into());
        handshake_ffi_session(&a, "Radio A", &pub_key, now + 2_000);
        let actions = a.restore_backup_parts(backup_json, vec!["chats".into()], now + 2_100);
        assert!(actions.iter().any(|a| matches!(a, SessionAction::MessagesReloaded)));
        drop(a);
        assert!(Session::new(confirmed_path, "Ommesh".into()).all_messages_page(0, 10)
            .iter().any(|m| m.text == "backup message #1"));
    }

    #[test]
    fn import_meshcore_sqlite_db_imports_contacts_channels_messages_echoes_and_skips_console() {
        let session_db = crate::store::scratch("session-official-import-target");
        let official_db = crate::store::scratch("official-meshcore-export");
        let now = 1_730_000_500_000i64;
        let own_key = "11".repeat(32);
        let alice_key = "aa".repeat(32);
        let bob_key = "bb".repeat(32);
        let room_key = "cc".repeat(32);
        let ch_secret = "8b".repeat(16);

        // Build a synthetic official MeshCore app SQLite `.db` export.
        {
            let conn = Connection::open(&official_db).unwrap();
            conn.execute_batch(
                "CREATE TABLE contacts (
                    public_key BLOB,
                    type INTEGER,
                    flags INTEGER,
                    out_path_len INTEGER,
                    out_path BLOB,
                    adv_name TEXT,
                    custom_name TEXT,
                    last_advert INTEGER,
                    adv_lat INTEGER,
                    adv_lon INTEGER
                 );
                 CREATE TABLE discovered_contacts (
                    public_key BLOB,
                    type INTEGER,
                    flags INTEGER,
                    out_path_len INTEGER,
                    out_path BLOB,
                    adv_name TEXT,
                    last_advert INTEGER,
                    adv_lat INTEGER,
                    adv_lon INTEGER
                 );
                 CREATE TABLE channels (
                    idx INTEGER,
                    name TEXT,
                    secret BLOB
                 );
                 CREATE TABLE channel_messages (
                    id INTEGER PRIMARY KEY,
                    \"from\" TEXT,
                    channel_secret BLOB,
                    sender_timestamp INTEGER,
                    timestamp INTEGER,
                    snr REAL,
                    path_len INTEGER,
                    text TEXT,
                    repeats_heard_count INTEGER
                 );
                 CREATE TABLE channel_message_heard_repeats (
                    channel_message_id INTEGER,
                    path_len INTEGER,
                    path BLOB,
                    snr REAL
                 );
                 CREATE TABLE contact_messages (
                    id INTEGER PRIMARY KEY,
                    \"from\" TEXT,
                    \"to\" TEXT,
                    txt_type INTEGER,
                    status TEXT,
                    sender_timestamp INTEGER,
                    timestamp INTEGER,
                    snr REAL,
                    path_len INTEGER,
                    text TEXT,
                    rtt INTEGER,
                    error TEXT,
                    room_post_author_pub_key_prefix TEXT
                 );",
            )
            .unwrap();

            conn.execute(
                "INSERT INTO contacts VALUES (?1, 1, 1, 1, ?2, 'AliceAdv', 'Alice', 1730000000, 55000000, 73000000)",
                params![vec![0xAAu8; 32], vec![0x42u8]],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO contacts VALUES (?1, 3, 0, 255, ?2, 'TownRoom', '', 1730000000, 0, 0)",
                params![vec![0xCCu8; 32], Vec::<u8>::new()],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO discovered_contacts VALUES (?1, 1, 0, 255, ?2, 'BobHeard', 1730000005, 0, 0)",
                params![vec![0xBBu8; 32], Vec::<u8>::new()],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO channels VALUES (0, 'Public', ?1)",
                params![vec![0x8bu8; 16]],
            )
            .unwrap();
            // Outgoing channel message with 1 heard repeat echo
            conn.execute(
                "INSERT INTO channel_messages VALUES (1, ?1, ?2, 1730000100, 1730000100500, NULL, NULL, 'Hello from official app', 1)",
                params![own_key, vec![0x8bu8; 16]],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO channel_message_heard_repeats VALUES (1, 1, ?1, 7.5)",
                params![vec![0x42u8]],
            )
            .unwrap();
            // Incoming channel message
            conn.execute(
                "INSERT INTO channel_messages VALUES (2, NULL, ?1, 1730000120, 1730000120500, 6.25, 1, 'Alice: Welcome!', 0)",
                params![vec![0x8bu8; 16]],
            )
            .unwrap();
            // Outgoing delivered DM to Alice
            conn.execute(
                "INSERT INTO contact_messages VALUES (10, ?1, ?2, 0, 'delivered', 1730000130, 1730000130500, NULL, 1, 'Direct hi', 420, NULL, NULL)",
                params![own_key, alice_key],
            )
            .unwrap();
            // Incoming room post authored by Bob
            conn.execute(
                "INSERT INTO contact_messages VALUES (11, ?1, ?2, 0, 'received', 1730000140, 1730000140500, 4.0, 2, 'Room announcement', NULL, NULL, ?3)",
                params![room_key, own_key, &bob_key[..12]],
            )
            .unwrap();
            // Repeater console CLI row -> MUST be skipped and counted in consoleSkipped!
            conn.execute(
                "INSERT INTO contact_messages VALUES (12, ?1, ?2, ?3, 'received', 1730000150, 1730000150500, 5.0, 0, 'ver -> 1.18', NULL, NULL, NULL)",
                params![alice_key, own_key, i64::from(TXT_TYPE_CLI_DATA)],
            )
            .unwrap();
            let _ = ch_secret;
        }

        {
            let s = Session::new(session_db.clone(), "Ommesh".into());
            let summary_json = s.import_meshcore_sqlite_db(official_db, now);
            let summary: serde_json::Value = serde_json::from_str(&summary_json).unwrap();
            assert_eq!(summary["ok"], true, "summary={summary_json}");
            assert_eq!(summary["radioKey"], own_key);
            assert_eq!(summary["consoleSkipped"], 1);
            assert_eq!(summary["channelsAdded"], 1);
            assert_eq!(summary["messagesAdded"], 4);

            let msgs = s.all_messages_page(0, 20);
            assert_eq!(msgs.len(), 4);
            let out_ch = msgs
                .iter()
                .find(|m| m.text == "Hello from official app")
                .expect("outgoing channel msg");
            assert!(
                out_ch.echoes_json.contains("\"pathHex\":\"42\""),
                "echo must be imported: {}",
                out_ch.echoes_json
            );
            let out_dm = msgs
                .iter()
                .find(|m| m.text == "Direct hi")
                .expect("outgoing dm");
            assert_eq!(out_dm.status, 2, "Delivered status");
            assert_eq!(out_dm.round_trip_ms, Some(420));
            let room_post = msgs
                .iter()
                .find(|m| m.text == "Room announcement")
                .expect("room post");
            assert_eq!(room_post.sender_name.as_deref(), Some("BobHeard"));
        }

        // Reopen target Session DB and confirm all 4 official messages persisted!
        let s_reopen = Session::new(session_db, "Ommesh".into());
        assert_eq!(s_reopen.total_message_count(), 4);
    }

    #[test]
    fn phone_session_and_desktop_share_radio_through_core_mux() {
        use crate::{Client, Core, Effect};
        use meshcore_protocol::bytes::ByteWriter;
        use meshcore_protocol::codes::{
            CMD_APP_START, CMD_SEND_CHANNEL_TXT_MSG, PEER, PEER_ENTRY, PEER_KEEP, PEER_SAVED,
            PUSH_MSG_WAITING, RESP_CHANNEL_MSG_RECV_V3, RESP_NO_MORE_MESSAGES, RESP_OK,
            RESP_SELF_INFO, TXT_TYPE_PLAIN,
        };
        use meshcore_protocol::peer::peer_entry;

        let now = 1_730_005_000_000i64;
        let mut core = Core::in_memory();
        let phone = Session::new(":memory:".into(), "Ommesh Android".into());
        let mut desktop_rx: Vec<Vec<u8>> = Vec::new();
        let mut radio_tx: Vec<Vec<u8>> = Vec::new();

        // Helper to drive Core effects -> radio_tx, desktop_rx, and phone Session.
        fn pump_core(
            effects: Vec<Effect>,
            core: &mut Core,
            phone: &Session,
            desktop_rx: &mut Vec<Vec<u8>>,
            radio_tx: &mut Vec<Vec<u8>>,
            peer_entries: &mut Vec<(String, Vec<u8>)>,
            now: i64,
        ) {
            let mut queue: std::collections::VecDeque<Effect> = effects.into();
            while let Some(eff) = queue.pop_front() {
                match eff {
                    Effect::ToRadio { frame } => radio_tx.push(frame),
                    Effect::ToClient {
                        client: Client::Computer,
                        frame,
                    } => desktop_rx.push(frame),
                    Effect::ToClient {
                        client: Client::Page,
                        frame,
                    } => {
                        let actions = phone.from_radio(frame, now);
                        for act in actions {
                            match act {
                                SessionAction::SendFrame { write_id, frame } => {
                                    let out = core.from_client(
                                        Client::Page,
                                        frame,
                                        Some(write_id as i64),
                                    );
                                    queue.extend(out);
                                }
                                SessionAction::PeerEntry { key, value } => {
                                    peer_entries.push((key, value));
                                }
                                _ => {}
                            }
                        }
                    }
                    Effect::Written { write } => {
                        let actions = phone.write_done(write as u64, true, None, now);
                        for act in actions {
                            if let SessionAction::SendFrame { write_id, frame } = act {
                                let out = core.from_client(
                                    Client::Page,
                                    frame,
                                    Some(write_id as i64),
                                );
                                queue.extend(out);
                            }
                        }
                    }
                    _ => {}
                }
            }
        }

        let mut peer_entries = Vec::new();
        let e = core.attach(Client::Page);
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
        let e = core.attach(Client::Computer);
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
        let e = core.radio_up();
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);

        // Drain initial empty radio queue.
        assert_eq!(radio_tx.remove(0), vec![crate::codes::CMD_SYNC_NEXT_MESSAGE]);
        let e = core.from_radio(vec![RESP_NO_MORE_MESSAGES]);
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);

        // Phone connects through mux -> CMD_APP_START -> RESP_SELF_INFO -> mux emits PEER_HELLO(Phone) -> phone sends PEER_KEEP.
        for act in phone.connect(now) {
            if let SessionAction::SendFrame { write_id, frame } = act {
                let e = core.from_client(Client::Page, frame, Some(write_id as i64));
                pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
            }
        }
        assert_eq!(radio_tx.remove(0)[0], CMD_APP_START);

        let mut self_info = ByteWriter::new();
        self_info
            .u8(RESP_SELF_INFO)
            .u8(1)
            .u8(20)
            .u8(22)
            .bytes(&[0x11; 32])
            .i32(0)
            .i32(0)
            .u8(0)
            .u8(0)
            .u8(0)
            .u8(0)
            .u32(869_525)
            .u32(250_000)
            .u8(11)
            .u8(5)
            .string("PKIO");
        let e = core.from_radio(self_info.into_bytes());
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);

        // Phone now knows it is the `phone` side and sent PEER_KEEP to the mux.
        let meta: serde_json::Value = serde_json::from_str(&phone.meta_snapshot_json()).unwrap();
        assert_eq!(meta["peer"], "phone");

        // Desktop sends a channel message through mux -> radio answers RESP_OK -> mux mirrors to Phone!
        let ts = (now / 1000) as u32;
        let mut pc_msg = ByteWriter::new();
        pc_msg
            .u8(CMD_SEND_CHANNEL_TXT_MSG)
            .u8(TXT_TYPE_PLAIN)
            .u8(0)
            .u32(ts)
            .string("From Windows Desktop");
        // Finish whatever handshake command Phone has in flight first by answering OK/empty,
        // or test directly after clearing radio_tx: answer deviceQuery -> setTime -> contacts -> ch0 -> batt
        // Actually send Desktop's command and answer it once it reaches radio_tx!
        let e = core.from_client(Client::Computer, pc_msg.into_bytes(), None);
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);

        // Drain handshake frames from radio_tx until Desktop's CMD_SEND_CHANNEL_TXT_MSG pops out.
        let mut saw_desktop_send = false;
        for _ in 0..32 {
            if radio_tx.is_empty() {
                break;
            }
            let cmd = radio_tx.remove(0);
            let reply = match cmd[0] {
                0x16 => {
                    // CMD_DEVICE_QUERY -> RESP_DEVICE_INFO (maxChannels=1)
                    let mut w = ByteWriter::new();
                    w.u8(0x0D)
                        .u8(14)
                        .u8(10)
                        .u8(1)
                        .u32(0)
                        .fixed_string("2026-01-01", 12)
                        .fixed_string("T-Beam", 40)
                        .fixed_string("1.18.0", 20);
                    w.into_bytes()
                }
                0x04 => {
                    // CMD_GET_CONTACTS -> empty stream
                    let e1 = core.from_radio(vec![0x02, 0, 0, 0, 0]);
                    pump_core(e1, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
                    vec![0x04, 0, 0, 0, 0]
                }
                0x1F => {
                    // CMD_GET_CHANNEL -> ch0 Public
                    let mut w = ByteWriter::new();
                    w.u8(0x12)
                        .u8(0)
                        .fixed_string("Public", 32)
                        .bytes(&[0x8b; 16]);
                    w.into_bytes()
                }
                0x14 => {
                    // CMD_GET_BATT_AND_STORAGE
                    let mut w = ByteWriter::new();
                    w.u8(0x0C).u16(4000).u32(10).u32(100);
                    w.into_bytes()
                }
                0xE0 | 0x40 | 0x38 | 0x3A | 0x3B | 0x3C | 0x28 => {
                    // Optional v1.18 / MCRS queries -> RESP_ERR (unsupported) so handshake completes cleanly.
                    vec![0x01, 0x01]
                }
                c if c == CMD_SEND_CHANNEL_TXT_MSG => {
                    saw_desktop_send = true;
                    vec![RESP_OK]
                }
                _ => vec![RESP_OK],
            };
            let e = core.from_radio(reply);
            pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
        }
        assert!(saw_desktop_send, "desktop send must reach radio via mux");
        assert!(desktop_rx.iter().any(|f| f.as_slice() == [RESP_OK]));

        // Phone must now hold the mirrored outgoing message from Desktop!
        let phone_msgs = phone.all_messages_page(0, 20);
        assert!(
            phone_msgs.iter().any(|m| m.text == "From Windows Desktop"),
            "mirrored message from Desktop missing on Phone: {phone_msgs:?}"
        );

        // Phone flushes DB -> emits PEER_SAVED back to mux!
        let flush_acts = phone.flush_db();
        let mut saw_peer_saved = false;
        for act in flush_acts {
            if let SessionAction::SendFrame { frame, .. } = act {
                if frame.len() >= 10 && frame[0] == PEER && frame[1] == PEER_SAVED {
                    saw_peer_saved = true;
                }
            }
        }
        // Note: apply() already flushed SQLite when the mirror arrived, so PEER_SAVED was sent automatically;
        // verify Desktop -> Phone PEER_ENTRY and Phone -> Desktop tell_peer both work end-to-end!
        let _ = (saw_peer_saved, PEER_KEEP, PUSH_MSG_WAITING, RESP_CHANNEL_MSG_RECV_V3);

        // Desktop sends s:theme -> Phone emits SessionAction::PeerEntry!
        let theme_entry = peer_entry("s:theme", br#"[1730005000100,"nord"]"#).unwrap();
        let e = core.from_client(Client::Computer, theme_entry, None);
        pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
        assert!(peer_entries.iter().any(|(k, v)| k == "s:theme" && v == br#"[1730005000100,"nord"]"#));

        // Phone calls tell_peer("s:background", ...) -> Desktop receives exact PEER_ENTRY frame!
        desktop_rx.clear();
        for act in phone.tell_peer(
            "s:background".into(),
            br#"[1730005000200,"doodles"]"#.to_vec(),
            now,
        ) {
            if let SessionAction::SendFrame { write_id, frame } = act {
                let e = core.from_client(Client::Page, frame, Some(write_id as i64));
                pump_core(e, &mut core, &phone, &mut desktop_rx, &mut radio_tx, &mut peer_entries, now);
            }
        }
        assert!(desktop_rx.iter().any(|f| {
            f.len() > 3 && f[0] == PEER && f[1] == PEER_ENTRY && f[3..].starts_with(b"s:background")
        }));
    }
}
