//! Sans-IO command/response client over a MeshCore companion transport.
//!
//! Mirrors `packages/meshcore/src/client.ts`: commands are queued one at a time,
//! pushes (0x80+) are routed independently, stray answers from another app
//! sharing the radio are detected and filtered, and streaming answers (such as
//! `getContacts`) reset their timeout on every frame.

use std::collections::VecDeque;
use std::fmt;

use meshcore_protocol::{
    codes::{
        error_name, is_push_code, APP_PROTOCOL_VERSION, ERR_TABLE_FULL, TXT_TYPE_CLI_COMMAND,
        TXT_TYPE_CLI_DATA, TXT_TYPE_PLAIN,
    },
    commands,
    frames::{decode_frame, Frame},
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

pub const DEFAULT_TIMEOUT_MS: u64 = 8_000;
pub const SAVING_TIMEOUT_MS: u64 = 30_000;
pub const CONTACTS_TIMEOUT_MS: u64 = 20_000;
pub const CONTACT_READS: usize = 4;
pub const LATE_ANSWER_MS: i64 = 60_000;
pub const OPENING_MS: i64 = 5_000;
pub const SHARED_MS: i64 = 5 * 60_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct RequestId(pub u64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum FrameKind {
    Ok,
    Err,
    ContactsStart,
    Contact,
    EndOfContacts,
    SelfInfo,
    Sent,
    ContactMessage,
    ChannelMessage,
    ChannelData,
    CurrTime,
    NoMoreMessages,
    ExportContact,
    BattAndStorage,
    DeviceInfo,
    PrivateKey,
    Disabled,
    ChannelInfo,
    SignStart,
    Signature,
    CustomVars,
    AdvertPath,
    TuningParams,
    StatsCore,
    StatsRadio,
    StatsPackets,
    AutoAddConfig,
    AllowedRepeatFreq,
    DefaultFloodScope,
    CliReply,
    Mcrs,
}

impl FrameKind {
    pub fn of(frame: &Frame) -> Option<Self> {
        Some(match frame {
            Frame::Ok => FrameKind::Ok,
            Frame::Err { .. } => FrameKind::Err,
            Frame::ContactsStart { .. } => FrameKind::ContactsStart,
            Frame::Contact { .. } => FrameKind::Contact,
            Frame::EndOfContacts { .. } => FrameKind::EndOfContacts,
            Frame::SelfInfo { .. } => FrameKind::SelfInfo,
            Frame::Sent { .. } => FrameKind::Sent,
            Frame::ContactMessage { .. } => FrameKind::ContactMessage,
            Frame::ChannelMessage { .. } => FrameKind::ChannelMessage,
            Frame::ChannelData { .. } => FrameKind::ChannelData,
            Frame::CurrTime { .. } => FrameKind::CurrTime,
            Frame::NoMoreMessages => FrameKind::NoMoreMessages,
            Frame::ExportContact { .. } => FrameKind::ExportContact,
            Frame::BattAndStorage { .. } => FrameKind::BattAndStorage,
            Frame::DeviceInfo { .. } => FrameKind::DeviceInfo,
            Frame::PrivateKey { .. } => FrameKind::PrivateKey,
            Frame::Disabled => FrameKind::Disabled,
            Frame::ChannelInfo { .. } => FrameKind::ChannelInfo,
            Frame::SignStart { .. } => FrameKind::SignStart,
            Frame::Signature { .. } => FrameKind::Signature,
            Frame::CustomVars { .. } => FrameKind::CustomVars,
            Frame::AdvertPath { .. } => FrameKind::AdvertPath,
            Frame::TuningParams { .. } => FrameKind::TuningParams,
            Frame::StatsCore { .. } => FrameKind::StatsCore,
            Frame::StatsRadio { .. } => FrameKind::StatsRadio,
            Frame::StatsPackets { .. } => FrameKind::StatsPackets,
            Frame::AutoAddConfig { .. } => FrameKind::AutoAddConfig,
            Frame::AllowedRepeatFreq { .. } => FrameKind::AllowedRepeatFreq,
            Frame::DefaultFloodScope { .. } => FrameKind::DefaultFloodScope,
            Frame::CliReply { .. } => FrameKind::CliReply,
            Frame::Mcrs { .. } => FrameKind::Mcrs,
            _ => return None,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum ClientError {
    MeshCore { code: u8, command: String, message: String },
    Timeout { command: String, millis: u64 },
    TransportClosed { reason: Option<String> },
    Overlap { command: String },
    Protocol { message: String },
}

impl ClientError {
    pub fn meshcore(code: u8, command: impl Into<String>) -> Self {
        let command = command.into();
        let message = format!("{command}: {}", error_name(code));
        ClientError::MeshCore {
            code,
            command,
            message,
        }
    }
}

impl fmt::Display for ClientError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ClientError::MeshCore { message, .. } => f.write_str(message),
            ClientError::Timeout { command, millis } => {
                write!(f, "{command}: no answer in {millis} ms")
            }
            ClientError::TransportClosed { reason: Some(r) } => write!(f, "link closed: {r}"),
            ClientError::TransportClosed { reason: None } => f.write_str("link closed"),
            ClientError::Overlap { command } => {
                write!(f, "{command}: another app on the radio asked at the same time")
            }
            ClientError::Protocol { message } => f.write_str(message),
        }
    }
}

impl std::error::Error for ClientError {}

/// Whether the radio refused a send for want of a free packet.
pub fn no_room(error: &ClientError) -> bool {
    matches!(
        error,
        ClientError::MeshCore { code, command, .. }
            if *code == ERR_TABLE_FULL && command.starts_with("send") && command != "sendAnonReq"
    )
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", content = "value", rename_all = "camelCase")]
pub enum AcceptRule {
    #[default]
    Any,
    ContactsStream,
    SentAckTag(u32),
    ContactKey(Vec<u8>),
    ChannelIndex(u8),
    McrsSub(u8),
    AlertOp(u8), // v1 serialized request specs remain valid
    VersionedAlertOp { schema: u8, op: u8 },
    ReminderOp(u8),
}

impl AcceptRule {
    fn matches(&self, frame: &Frame, collected_len: usize, relayed: bool) -> bool {
        match self {
            AcceptRule::Any => true,
            AcceptRule::ContactsStream => {
                collected_len > 0 || matches!(frame, Frame::ContactsStart { .. })
            }
            AcceptRule::SentAckTag(tag) => {
                matches!(frame, Frame::Sent { ack_tag, .. } if relayed || ack_tag == tag)
            }
            AcceptRule::ContactKey(key) => {
                matches!(frame, Frame::Contact { contact } if contact.public_key == *key)
            }
            AcceptRule::ChannelIndex(idx) => {
                matches!(frame, Frame::ChannelInfo { index, .. } if index == idx)
            }
            AcceptRule::AlertOp(op) => matches!(frame, Frame::Mcrs { payload, .. }
                if payload.starts_with(&[meshcore_protocol::alerts::SUB, meshcore_protocol::alerts::V1, *op])),
            AcceptRule::VersionedAlertOp { schema, op } => matches!(frame, Frame::Mcrs { payload, .. }
                if payload.starts_with(&[meshcore_protocol::alerts::SUB, *schema, *op])),
            AcceptRule::ReminderOp(op) => matches!(frame, Frame::Mcrs { payload, .. }
                if payload.starts_with(&[meshcore_protocol::alerts::REMINDER_SUB, meshcore_protocol::alerts::REMINDER_SCHEMA, *op])),
            AcceptRule::McrsSub(expected) => {
                matches!(frame, Frame::Mcrs { sub, .. } if sub == expected)
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RequestSpec {
    pub name: String,
    pub bytes: Vec<u8>,
    #[serde(default)]
    pub expect: Option<Vec<FrameKind>>,
    #[serde(default)]
    pub accepts: AcceptRule,
    #[serde(default)]
    pub cut_by: Option<Vec<FrameKind>>,
    /// If set, stream continues until this kind arrives (e.g. `EndOfContacts`).
    #[serde(default)]
    pub stream_until: Option<FrameKind>,
    #[serde(default)]
    pub timeout_ms: Option<u64>,
    #[serde(default)]
    pub fire_and_forget: bool,
    #[serde(default)]
    pub answerless: bool,
}

impl RequestSpec {
    pub fn one(name: impl Into<String>, bytes: Vec<u8>, kind: FrameKind) -> Self {
        Self {
            name: name.into(),
            bytes,
            expect: Some(vec![kind]),
            accepts: AcceptRule::Any,
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: false,
        }
    }

    pub fn ok(name: impl Into<String>, bytes: Vec<u8>) -> Self {
        Self::one(name, bytes, FrameKind::Ok)
    }

    pub fn fire_and_forget(name: impl Into<String>, bytes: Vec<u8>, timeout_ms: u64) -> Self {
        Self {
            name: name.into(),
            bytes,
            expect: None,
            accepts: AcceptRule::Any,
            cut_by: None,
            stream_until: None,
            timeout_ms: Some(timeout_ms),
            fire_and_forget: true,
            answerless: false,
        }
    }

    pub fn answerless(name: impl Into<String>, bytes: Vec<u8>) -> Self {
        Self {
            name: name.into(),
            bytes,
            expect: None,
            accepts: AcceptRule::Any,
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: true,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "effect", rename_all = "camelCase")]
pub enum ClientEffect {
    SendFrame { id: RequestId, bytes: Vec<u8> },
    SetTimer { id: RequestId, generation: u64, millis: u64 },
    CancelTimer { id: RequestId, generation: u64 },
    Push { frame: Frame },
    Stray { frame: Frame, late: bool },
    Refused { command: String, code: u8 },
    Completed { id: RequestId, frames: Vec<Frame> },
    Failed { id: RequestId, error: ClientError },
    Closed { reason: Option<String> },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ClientConfig {
    pub timeout_ms: u64,
    pub saving_timeout_ms: u64,
}

impl Default for ClientConfig {
    fn default() -> Self {
        Self {
            timeout_ms: DEFAULT_TIMEOUT_MS,
            saving_timeout_ms: SAVING_TIMEOUT_MS,
        }
    }
}

struct Pending {
    id: RequestId,
    spec: RequestSpec,
    timeout_ms: u64,
    contested: bool,
    collected: Vec<Frame>,
    timer_gen: Option<u64>,
}

/// Computes the firmware's 4-byte `ackTag` for a direct plain text command (`composeMsgPacket`).
pub fn text_tag(cmd_bytes: &[u8], self_key: Option<&[u8]>) -> Option<u32> {
    let txt_type = *cmd_bytes.get(1)?;
    if txt_type == TXT_TYPE_CLI_DATA || txt_type == TXT_TYPE_CLI_COMMAND {
        return Some(0);
    }
    if txt_type != TXT_TYPE_PLAIN || cmd_bytes.len() < 13 {
        return None;
    }
    let self_key = self_key?;
    let text = &cmd_bytes[13..];
    let end = text.iter().position(|&b| b == 0).unwrap_or(text.len());
    let mut hasher = Sha256::new();
    hasher.update(&cmd_bytes[3..7]);
    hasher.update([cmd_bytes[2] & 3]);
    hasher.update(&text[..end]);
    hasher.update(self_key);
    let digest = hasher.finalize();
    Some(u32::from_le_bytes([digest[0], digest[1], digest[2], digest[3]]))
}

pub struct MeshCoreClient {
    config: ClientConfig,
    next_id: u64,
    next_timer_gen: u64,
    queue: VecDeque<Pending>,
    in_flight: Option<Pending>,
    closed: bool,
    closed_reason: Option<String>,
    opened_at: i64,
    timed_out_at: Option<i64>,
    stray_at: Option<i64>,
    self_key: Option<Vec<u8>>,
    relayed: bool,
}

impl MeshCoreClient {
    pub fn new(opened_at_ms: i64, config: ClientConfig) -> Self {
        Self {
            config: ClientConfig {
                timeout_ms: config.timeout_ms,
                saving_timeout_ms: config.saving_timeout_ms.max(config.timeout_ms),
            },
            next_id: 1,
            next_timer_gen: 1,
            queue: VecDeque::new(),
            in_flight: None,
            closed: false,
            closed_reason: None,
            opened_at: opened_at_ms,
            timed_out_at: None,
            stray_at: None,
            self_key: None,
            relayed: false,
        }
    }

    pub fn is_closed(&self) -> bool {
        self.closed
    }

    pub fn is_busy(&self) -> bool {
        self.in_flight.is_some() || !self.queue.is_empty()
    }

    /// Total number of unfinished requests (active in-flight plus queued).
    pub fn in_flight_count(&self) -> usize {
        usize::from(self.in_flight.is_some()) + self.queue.len()
    }

    /// Number of requests waiting in the queue behind the currently active request.
    pub fn queued_count(&self) -> usize {
        self.queue.len()
    }

    /// Whether another app's stray answer was heard within `SHARED_MS`.
    pub fn is_shared(&self, now_ms: i64) -> bool {
        self.stray_at
            .map(|at| now_ms - at < SHARED_MS)
            .unwrap_or(false)
    }

    pub fn is_relayed(&self) -> bool {
        self.relayed
    }

    pub fn set_relayed(&mut self, relayed: bool) {
        self.relayed = relayed;
    }

    pub fn mark_relayed(&mut self) {
        self.relayed = true;
    }

    pub fn self_key(&self) -> Option<&[u8]> {
        self.self_key.as_deref()
    }

    pub fn set_self_key(&mut self, key: Option<Vec<u8>>) {
        self.self_key = key;
    }

    pub fn timeout_ms(&self) -> u64 {
        self.config.timeout_ms
    }

    pub fn saving_timeout_ms(&self) -> u64 {
        self.config.saving_timeout_ms
    }

    /// Enqueues a raw `RequestSpec`, applying the `SHARED_MS` / `relayed` rule to `AcceptRule::SentAckTag`
    /// so an app alone on the radio or behind a phone relay does not over-filter `Sent` frames.
    pub fn enqueue_raw(&mut self, mut spec: RequestSpec, now_ms: i64) -> (RequestId, Vec<ClientEffect>) {
        if matches!(spec.accepts, AcceptRule::SentAckTag(_))
            && (self.relayed || !self.is_shared(now_ms))
        {
            spec.accepts = AcceptRule::Any;
        }
        self.enqueue(spec)
    }

    pub fn enqueue(&mut self, spec: RequestSpec) -> (RequestId, Vec<ClientEffect>) {
        let id = RequestId(self.next_id);
        self.next_id += 1;
        let mut effects = Vec::new();
        if self.closed {
            effects.push(ClientEffect::Failed {
                id,
                error: ClientError::TransportClosed {
                    reason: self.closed_reason.clone(),
                },
            });
            return (id, effects);
        }
        let timeout_ms = spec.timeout_ms.unwrap_or(self.config.timeout_ms);
        self.queue.push_back(Pending {
            id,
            spec,
            timeout_ms,
            contested: false,
            collected: Vec::new(),
            timer_gen: None,
        });
        self.pump(&mut effects);
        (id, effects)
    }

    pub fn on_write_done(&mut self, id: RequestId) -> Vec<ClientEffect> {
        let mut effects = Vec::new();
        let Some(pending) = self.in_flight.as_mut() else {
            return effects;
        };
        if pending.id != id {
            return effects;
        }
        if pending.spec.answerless {
            self.finish(None, &mut effects);
        } else {
            self.arm_timer(&mut effects);
        }
        effects
    }

    pub fn on_write_error(&mut self, id: RequestId, message: String) -> Vec<ClientEffect> {
        let mut effects = Vec::new();
        if self.in_flight.as_ref().map(|p| p.id) == Some(id) {
            self.finish(Some(ClientError::Protocol { message }), &mut effects);
        }
        effects
    }

    pub fn on_frame(&mut self, bytes: &[u8], now_ms: i64) -> Vec<ClientEffect> {
        let mut effects = Vec::new();
        let frame = decode_frame(bytes);

        if let Frame::Unknown { code, .. } = &frame {
            if *code >= 0x80 && is_push_code(*code as u8) {
                return effects;
            }
            let name = self
                .in_flight
                .as_ref()
                .map(|p| p.spec.name.as_str())
                .unwrap_or("nothing");
            let msg = format!("unrecognised response 0x{:x} to {name}", code);
            self.finish(Some(ClientError::Protocol { message: msg }), &mut effects);
            return effects;
        }

        if frame.is_push() {
            if matches!(frame, Frame::PeerHello { .. }) {
                self.relayed = true;
            }
            effects.push(ClientEffect::Push { frame });
            return effects;
        }

        if let Frame::SelfInfo { info } = &frame {
            if self
                .in_flight
                .as_ref()
                .map(|p| p.spec.name == "appStart")
                .unwrap_or(false)
            {
                self.self_key = Some(info.public_key.clone());
            }
        }

        let Some(kind) = FrameKind::of(&frame) else {
            return effects;
        };

        // An error arriving mid-stream belongs to another app; mark stream contested.
        if kind == FrameKind::Err {
            if let Some(pending) = self.in_flight.as_mut() {
                if !pending.collected.is_empty() {
                    pending.contested = true;
                    self.emit_stray(frame, now_ms, &mut effects);
                    return effects;
                }
            }
        }

        let is_stray = match &self.in_flight {
            None => true,
            Some(pending) => {
                if pending.spec.answerless {
                    true
                } else if kind == FrameKind::Err {
                    false
                } else {
                    let expect_ok = pending
                        .spec
                        .expect
                        .as_ref()
                        .map(|list| list.contains(&kind))
                        .unwrap_or(true);
                    let accepts_ok = pending.spec.accepts.matches(
                        &frame,
                        pending.collected.len(),
                        self.relayed,
                    );
                    !(expect_ok && accepts_ok)
                }
            }
        };

        if is_stray {
            let cut = self
                .in_flight
                .as_ref()
                .map(|p| {
                    !p.collected.is_empty()
                        && p.spec
                            .cut_by
                            .as_ref()
                            .map(|list| list.contains(&kind))
                            .unwrap_or(false)
                })
                .unwrap_or(false);
            self.emit_stray(frame, now_ms, &mut effects);
            if cut {
                let name = self.in_flight.as_ref().unwrap().spec.name.clone();
                self.finish(Some(ClientError::Overlap { command: name }), &mut effects);
            }
            return effects;
        }

        if let Frame::Err { code } = frame {
            let command = self.in_flight.as_ref().unwrap().spec.name.clone();
            effects.push(ClientEffect::Refused {
                command: command.clone(),
                code,
            });
            self.finish(Some(ClientError::meshcore(code, command)), &mut effects);
            return effects;
        }

        let done = {
            let pending = self.in_flight.as_mut().unwrap();
            pending.collected.push(frame);
            match pending.spec.stream_until {
                Some(end_kind) => kind == end_kind,
                None => true,
            }
        };

        if done {
            self.finish(None, &mut effects);
        } else {
            self.arm_timer(&mut effects);
        }
        effects
    }

    pub fn on_timeout(&mut self, id: RequestId, generation: u64, now_ms: i64) -> Vec<ClientEffect> {
        let mut effects = Vec::new();
        let matches = self
            .in_flight
            .as_ref()
            .map(|p| p.id == id && p.timer_gen == Some(generation))
            .unwrap_or(false);
        if !matches {
            return effects;
        }
        let pending = self.in_flight.as_mut().unwrap();
        pending.timer_gen = None;
        if pending.spec.fire_and_forget {
            self.finish(None, &mut effects);
        } else {
            self.timed_out_at = Some(now_ms);
            let err = ClientError::Timeout {
                command: pending.spec.name.clone(),
                millis: pending.timeout_ms,
            };
            self.finish(Some(err), &mut effects);
        }
        effects
    }

    pub fn on_close(&mut self, reason: Option<String>) -> Vec<ClientEffect> {
        let mut effects = Vec::new();
        if self.closed {
            return effects;
        }
        self.closed = true;
        self.closed_reason = reason.clone();
        let err = ClientError::TransportClosed {
            reason: reason.clone(),
        };
        if let Some(pending) = self.in_flight.take() {
            if let Some(generation) = pending.timer_gen {
                effects.push(ClientEffect::CancelTimer {
                    id: pending.id,
                    generation,
                });
            }
            if pending.spec.fire_and_forget {
                effects.push(ClientEffect::Completed {
                    id: pending.id,
                    frames: pending.collected,
                });
            } else {
                effects.push(ClientEffect::Failed {
                    id: pending.id,
                    error: err.clone(),
                });
            }
        }
        while let Some(queued) = self.queue.pop_front() {
            effects.push(ClientEffect::Failed {
                id: queued.id,
                error: err.clone(),
            });
        }
        effects.push(ClientEffect::Closed { reason });
        effects
    }

    // ---- typed command helpers ----

    pub fn enqueue_tell(&mut self, bytes: Vec<u8>) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec::answerless("tell", bytes))
    }

    pub fn enqueue_device_query(&mut self) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec::one(
            "deviceQuery",
            commands::device_query(APP_PROTOCOL_VERSION),
            FrameKind::DeviceInfo,
        ))
    }

    pub fn enqueue_app_start(&mut self, app_name: &str) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec::one(
            "appStart",
            commands::app_start(app_name),
            FrameKind::SelfInfo,
        ))
    }

    pub fn enqueue_get_contacts(&mut self, since: Option<u32>) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec {
            name: "getContacts".into(),
            bytes: commands::get_contacts(since),
            expect: Some(vec![
                FrameKind::ContactsStart,
                FrameKind::Contact,
                FrameKind::EndOfContacts,
            ]),
            accepts: AcceptRule::ContactsStream,
            cut_by: Some(vec![FrameKind::SelfInfo]),
            stream_until: Some(FrameKind::EndOfContacts),
            timeout_ms: Some(CONTACTS_TIMEOUT_MS),
            fire_and_forget: false,
            answerless: false,
        })
    }

    pub fn enqueue_send_text_message(
        &mut self,
        cmd_bytes: Vec<u8>,
        now_ms: i64,
    ) -> (RequestId, Vec<ClientEffect>) {
        let tag = text_tag(&cmd_bytes, self.self_key.as_deref());
        self.enqueue_sent("sendTextMessage", cmd_bytes, tag, now_ms)
    }

    pub fn enqueue_sent(
        &mut self,
        name: &str,
        bytes: Vec<u8>,
        tag: Option<u32>,
        now_ms: i64,
    ) -> (RequestId, Vec<ClientEffect>) {
        let accepts = match tag {
            Some(t) if !self.relayed && self.is_shared(now_ms) => AcceptRule::SentAckTag(t),
            _ => AcceptRule::Any,
        };
        self.enqueue(RequestSpec {
            name: name.into(),
            bytes,
            expect: Some(vec![FrameKind::Sent]),
            accepts,
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: false,
        })
    }

    pub fn enqueue_sync_next_message(&mut self) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec {
            name: "syncNextMessage".into(),
            bytes: commands::sync_next_message(),
            expect: Some(vec![
                FrameKind::ContactMessage,
                FrameKind::ChannelMessage,
                FrameKind::ChannelData,
                FrameKind::NoMoreMessages,
            ]),
            accepts: AcceptRule::Any,
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: false,
        })
    }

    pub fn enqueue_get_channel(&mut self, index: u8) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec {
            name: "getChannel".into(),
            bytes: commands::get_channel(index),
            expect: Some(vec![FrameKind::ChannelInfo]),
            accepts: AcceptRule::ChannelIndex(index),
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: false,
        })
    }

    pub fn enqueue_get_contact_by_key(&mut self, public_key: Vec<u8>) -> (RequestId, Vec<ClientEffect>) {
        let bytes = commands::get_contact_by_key(&public_key).unwrap_or_default();
        self.enqueue(RequestSpec {
            name: "getContactByKey".into(),
            bytes,
            expect: Some(vec![FrameKind::Contact]),
            accepts: AcceptRule::ContactKey(public_key),
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: false,
        })
    }

    pub fn enqueue_saving_ok(&mut self, name: &str, bytes: Vec<u8>) -> (RequestId, Vec<ClientEffect>) {
        let mut spec = RequestSpec::ok(name, bytes);
        spec.timeout_ms = Some(self.config.saving_timeout_ms);
        self.enqueue(spec)
    }

    pub fn enqueue_reboot(&mut self) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec::fire_and_forget(
            "reboot",
            commands::reboot(),
            1500,
        ))
    }

    pub fn enqueue_mcrs(&mut self, sub: u8, payload: Option<&[u8]>) -> (RequestId, Vec<ClientEffect>) {
        self.enqueue(RequestSpec {
            name: "mcrs".into(),
            bytes: commands::mcrs_command(sub, payload),
            expect: Some(vec![FrameKind::Mcrs]),
            accepts: match (sub, payload) {
                (meshcore_protocol::alerts::SUB, Some([meshcore_protocol::alerts::V1, op, ..])) => AcceptRule::AlertOp(*op),
                (meshcore_protocol::alerts::SUB, Some([schema, op, ..])) => AcceptRule::VersionedAlertOp { schema: *schema, op: *op },
                (meshcore_protocol::alerts::REMINDER_SUB, Some([meshcore_protocol::alerts::REMINDER_SCHEMA, op, ..])) if *op <= 1 => AcceptRule::ReminderOp(*op),
                _ => AcceptRule::McrsSub(sub),
            },
            cut_by: None,
            stream_until: None,
            timeout_ms: None,
            fire_and_forget: false,
            answerless: false,
        })
    }

    // ---- internals ----

    fn emit_stray(&mut self, frame: Frame, now_ms: i64, effects: &mut Vec<ClientEffect>) {
        self.stray_at = Some(now_ms);
        let late = self
            .timed_out_at
            .map(|t| now_ms - t < LATE_ANSWER_MS)
            .unwrap_or(false)
            || now_ms - self.opened_at < OPENING_MS;
        effects.push(ClientEffect::Stray { frame, late });
    }

    fn arm_timer(&mut self, effects: &mut Vec<ClientEffect>) {
        let Some(pending) = self.in_flight.as_mut() else {
            return;
        };
        if let Some(old) = pending.timer_gen.take() {
            effects.push(ClientEffect::CancelTimer {
                id: pending.id,
                generation: old,
            });
        }
        let gen = self.next_timer_gen;
        self.next_timer_gen += 1;
        pending.timer_gen = Some(gen);
        effects.push(ClientEffect::SetTimer {
            id: pending.id,
            generation: gen,
            millis: pending.timeout_ms,
        });
    }

    fn finish(&mut self, mut error: Option<ClientError>, effects: &mut Vec<ClientEffect>) {
        let Some(pending) = self.in_flight.take() else {
            return;
        };
        if let Some(generation) = pending.timer_gen {
            effects.push(ClientEffect::CancelTimer {
                id: pending.id,
                generation,
            });
        }
        if error.is_none() && pending.contested {
            error = Some(ClientError::Overlap {
                command: pending.spec.name,
            });
        }
        match error {
            Some(err) => effects.push(ClientEffect::Failed {
                id: pending.id,
                error: err,
            }),
            None => effects.push(ClientEffect::Completed {
                id: pending.id,
                frames: pending.collected,
            }),
        }
        self.pump(effects);
    }

    fn pump(&mut self, effects: &mut Vec<ClientEffect>) {
        if self.in_flight.is_some() || self.closed {
            return;
        }
        let Some(next) = self.queue.pop_front() else {
            return;
        };
        effects.push(ClientEffect::SendFrame {
            id: next.id,
            bytes: next.spec.bytes.clone(),
        });
        self.in_flight = Some(next);
    }
}
