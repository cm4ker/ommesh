//! Dedicated session runtime driving sans-IO `MeshSession` against any `meshcore-transport`.
//!
//! Designed with a clean command/event boundary (`RuntimeCmd` / `RuntimeEvent`) so both the
//! interactive TUI and one-shot CLI commands share one engine—and a future background daemon
//! can expose the exact same message contract over IPC.

use std::collections::{HashMap, VecDeque};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use meshcore_domain::routing::RoutingUiSnapshot;
use meshcore_protocol::commands::OtherParams;
use meshcore_protocol::push::PushThreshold;
use meshcore_session::session::AlertStatus;
use meshcore_session::{
    ContactRecord, DiscoverHitRecord, MeshSession, MessageRecord, RecordedFrameRecord,
    RoutingConfigRecord, SessionEffect, SessionSnapshot, SessionStatus,
};
use meshcore_transport::{OpenedTransport, TransportEvent, TransportTarget};

use crate::storage;

const MAX_LOG_LINES: usize = 500;
const PERSIST_DEBOUNCE: Duration = Duration::from_millis(800);

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[allow(dead_code)]
#[derive(Clone, Debug)]
pub enum RuntimeCmd {
    // ---- Connection & Lifecycle ----
    Connect(TransportTarget),
    Disconnect,
    SendAdvert {
        flood: bool,
    },
    RefreshBattery,
    Resync,
    Shutdown,

    // ---- Messaging ----
    Focus(Option<String>),
    SetViewing {
        conversation: Option<String>,
        at_bottom: bool,
    },
    MarkRead(String),
    MarkReadUpTo {
        conversation: String,
        message_id: String,
    },
    SendDirect {
        key_hex: String,
        text: String,
    },
    SendDirectOptions {
        key_hex: String,
        text: String,
        flood: bool,
        original: Option<String>,
    },
    SendChannel {
        index: u8,
        text: String,
    },
    SendChannelOptions {
        index: u8,
        text: String,
        original: Option<String>,
    },
    SendReaction {
        conversation: String,
        message_id: String,
        emoji: String,
    },
    RetryReaction {
        conversation: String,
        message_id: String,
        emoji: String,
    },
    RetryMessage {
        conversation: String,
        message_id: String,
        flood: bool,
    },
    DiscardQueuedMessage {
        conversation: String,
        message_id: String,
    },
    CancelMessageRetry {
        conversation: String,
        message_id: String,
    },
    DeleteMessage {
        conversation: String,
        message_id: String,
    },
    DeleteConversation {
        conversation: String,
    },
    ClearUnreadReactions {
        conversation: String,
    },
    MarkReactionsRead {
        conversation: String,
        message_ids: Vec<String>,
    },
    SetSendTries(u8),

    // ---- Contacts & Channels ----
    AddContactByKey {
        key_hex: String,
        name: String,
        kind: u8,
    },
    AddHeardContact {
        key_hex: String,
        kind: u8,
    },
    RenameContact {
        key_hex: String,
        name: String,
    },
    PlaceContact {
        key_hex: String,
        lat: f64,
        lon: f64,
    },
    SetContactFavourite {
        key_hex: String,
        favourite: bool,
    },
    SetTrusted {
        key_hex: String,
        trusted: bool,
    },
    SetRemoteControl {
        key_hex: String,
        allowed: bool,
    },
    ShareContact {
        key_hex: String,
    },
    RemoveContact {
        key_hex: String,
    },
    RestoreContact {
        key_hex: String,
    },
    ForgetRemoved {
        key_hex: String,
    },
    SetChannel {
        index: u8,
        name: String,
        secret_hex: Option<String>,
    },
    SetChannelRegion {
        index: u8,
        region: Option<String>,
    },
    RefreshContacts,
    RefreshContactsExt {
        force: bool,
    },

    // ---- Routing / Mesh Tools ----
    SendNodeDiscover {
        filter: u8,
    },
    StopNodeDiscover,
    SendTracePath {
        path_bytes: Vec<u8>,
    },
    SendTracePathWithFlags {
        path_bytes: Vec<u8>,
        flags: u8,
    },
    SendPathDiscovery {
        key_hex: String,
    },
    GetAdvertPath {
        key_hex: String,
    },
    SetContactPath {
        key_hex: String,
        out_path_len: u8,
        out_path_hex: String,
    },
    SetContactRoute {
        key_hex: String,
        out_path_len: u8,
        out_path_hex: String,
        learned_at: Option<i64>,
    },
    ResetContactPath {
        key_hex: String,
    },
    SetFloodPinned {
        key_hex: String,
        flood: bool,
    },
    UseLearnedRoutes {
        key_hex: String,
    },
    SetRouteReset {
        key_hex: String,
        minutes: Option<u32>,
        follow_default: bool,
    },
    SetRoutingDefaults {
        reset_after_min: Option<u32>,
        nodes_too: bool,
    },
    SweepStaleRoutes,
    RoutingPingOnce {
        key_hex: String,
        direct: bool,
    },
    RoutingPing {
        key_hex: String,
        via: Option<Vec<String>>,
    },
    RoutingStopPing {
        key_hex: String,
    },
    RoutingFindWayRound {
        key_hex: String,
    },
    RoutingKeepLooking {
        key_hex: String,
    },
    RoutingDiscover {
        key_hex: String,
    },
    RoutingFetchAllNeighbours {
        key_hex: String,
        force: bool,
    },
    RequestRoutingSnapshot,
    SendSurveyAsk,
    SendSurveyCheck {
        key_hex: String,
        hash_bytes: u8,
    },
    StartRegionSurvey {
        listen_ms: Option<u64>,
    },
    ClearRegionSurvey,

    // ---- Radio Settings & Admin ----
    SetAdvertName(String),
    SetAdvertLatLon {
        lat: f64,
        lon: f64,
    },
    SetRadioParams {
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
    },
    SetRadioParamsExt {
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
        repeat: Option<bool>,
    },
    SetTxPower(i8),
    SetOtherParams(OtherParams),
    SetPathHashMode(u8),
    SetAutoAddConfig {
        config: u8,
        max_hops: u8,
    },
    GetAutoAddConfig,
    GetAllowedRepeatFreq,
    RefreshTuning,
    SetTuning {
        rx_delay_base: f64,
        airtime_factor: f64,
    },
    RefreshCustomVars,
    SetCustomVar {
        name: String,
        value: String,
    },
    ReadWifi,
    ReadWifiPassword,
    SetWifiEnabled(bool),
    SetWifiNetwork {
        ssid: String,
        password: String,
    },
    SyncOwnClock {
        slack_secs: u32,
    },
    SyncTimeZone {
        tz_offset_min: i32,
    },
    SetDeviceTime {
        unix_secs: u32,
    },
    SetDefaultFloodScope {
        region: Option<String>,
    },
    SetDevicePin(u32),
    SetDevicePinAndReboot(u32),
    ExportPrivateKey,
    ImportPrivateKey {
        key_hex: String,
    },
    ImportPrivateKeyExt {
        key_hex: String,
        name: Option<String>,
        reboot: bool,
    },
    RequestOwnStats,
    SendOwnTelemetryReq,
    RequestAlerts,
    CompanionAlerts {
        link: u32,
        op: u8,
        draft: Vec<u8>,
    },
    PowerOff,
    RebootRadio,
    FactoryReset,
    ForgetRadio,
    SetRecordFrames(bool),
    RequestRecordedFrames,
    RunOwnCli {
        command: String,
    },
    ClearOwnConsole,

    // ---- Remote Nodes & Sensors ----
    SendLogin {
        key_hex: String,
        password: String,
    },
    RelearnReturnPath {
        key_hex: String,
        password: String,
    },
    Logout {
        key_hex: String,
    },
    SendCli {
        key_hex: String,
        command: String,
    },
    ClearConsole {
        key_hex: String,
    },
    ResetNodeClock {
        key_hex: String,
    },
    SendStatusReq {
        key_hex: String,
    },
    SendTelemetryReq {
        key_hex: String,
    },
    SendNeighboursReq {
        key_hex: String,
    },
    SendNeighboursReqOrdered {
        key_hex: String,
        count: u8,
        offset: u16,
        order: u8,
    },
    RequestAccessList {
        key_hex: String,
    },
    RequestOwnerInfo {
        key_hex: String,
    },
    RequestNodeMcrs {
        key_hex: String,
    },
    RequestSensorSeries {
        key_hex: String,
        window_secs: u32,
    },
    WatchSensor {
        key_hex: String,
        thresholds: Vec<PushThreshold>,
    },
    UnwatchSensor {
        key_hex: String,
    },
    ForgetNode {
        key_hex: String,
    },
    ClearNodeReadings {
        key_hex: String,
    },

    // ---- Backup ----
    RestoreBackup(SessionSnapshot),
    AdoptBackupRouting(RoutingConfigRecord),
    RestoreMissingContact(ContactRecord),
}

#[allow(dead_code)]
#[derive(Clone, Debug)]
pub enum RuntimeEvent {
    Connecting {
        target: TransportTarget,
    },
    Connected {
        target: TransportTarget,
        label: String,
        radio_id: String,
    },
    Disconnected {
        reason: Option<String>,
    },
    Error(String),
    Snapshot(Box<SessionSnapshot>),
    RoutingSnapshot(Box<RoutingUiSnapshot>),
    RecordedFrames(Vec<RecordedFrameRecord>),
    Alerts(AlertStatus),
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
    MessageAdded(MessageRecord),
    MessageUpdated(MessageRecord),
    Log(String),
}

pub struct RuntimeHandle {
    pub cmd_tx: Sender<RuntimeCmd>,
    pub evt_rx: Receiver<RuntimeEvent>,
}

impl RuntimeHandle {
    pub fn send(&self, cmd: RuntimeCmd) {
        let _ = self.cmd_tx.send(cmd);
    }

    pub fn shutdown(&self) {
        let _ = self.cmd_tx.send(RuntimeCmd::Shutdown);
    }
}

pub fn spawn_runtime(app_name: String, persist: bool) -> RuntimeHandle {
    let (cmd_tx, cmd_rx) = mpsc::channel::<RuntimeCmd>();
    let (evt_tx, evt_rx) = mpsc::channel::<RuntimeEvent>();

    std::thread::Builder::new()
        .name("ommesh-runtime".into())
        .spawn(move || {
            let mut worker = RuntimeWorker::new(app_name, persist, evt_tx);
            worker.run(cmd_rx);
        })
        .expect("spawn ommesh runtime thread");

    RuntimeHandle { cmd_tx, evt_rx }
}

enum InternalMsg {
    Cmd(RuntimeCmd),
    Transport {
        gen: u64,
        ev: TransportEvent,
    },
    OpenDone {
        gen: u64,
        target: TransportTarget,
        result: Result<OpenedTransport, String>,
    },
}

struct RuntimeWorker {
    app_name: String,
    persist: bool,
    evt_tx: Sender<RuntimeEvent>,
    session: MeshSession,
    transport: Option<OpenedTransport>,
    active_radio_id: Option<String>,
    active_target: Option<TransportTarget>,
    remembered_name: Option<String>,
    last_alerts: AlertStatus,
    conn_gen: u64,
    timers: HashMap<u64, Instant>,
    persist_due: Option<Instant>,
    logs: VecDeque<String>,
}

impl RuntimeWorker {
    fn new(app_name: String, persist: bool, evt_tx: Sender<RuntimeEvent>) -> Self {
        let session = MeshSession::new(app_name.clone());
        let last_alerts = session.meta_snapshot().alerts;
        Self {
            app_name,
            persist,
            evt_tx,
            session,
            transport: None,
            active_radio_id: None,
            active_target: None,
            remembered_name: None,
            last_alerts,
            conn_gen: 0,
            timers: HashMap::new(),
            persist_due: None,
            logs: VecDeque::with_capacity(MAX_LOG_LINES),
        }
    }

    fn emit_log(&mut self, line: impl Into<String>) {
        let line = line.into();
        if self.logs.len() >= MAX_LOG_LINES {
            self.logs.pop_front();
        }
        self.logs.push_back(line.clone());
        let _ = self.evt_tx.send(RuntimeEvent::Log(line));
    }

    fn emit_snapshot(&mut self) {
        let snap = self.session.snapshot();
        if self.persist {
            if let (Some(target), Some(self_info)) = (&self.active_target, &snap.self_info) {
                if *target != TransportTarget::Demo
                    && !self_info.name.is_empty()
                    && self.remembered_name.as_deref() != Some(self_info.name.as_str())
                {
                    let mut cfg = storage::load_config();
                    cfg.remember_radio(target.clone(), Some(self_info.name.clone()), now_ms());
                    let _ = storage::save_config(&cfg);
                    self.remembered_name = Some(self_info.name.clone());
                }
            }
        }
        let _ = self.evt_tx.send(RuntimeEvent::Snapshot(Box::new(snap)));
    }

    fn emit_alerts_if_changed(&mut self) {
        let alerts = self.session.meta_snapshot().alerts;
        if alerts != self.last_alerts {
            self.last_alerts = alerts.clone();
            let _ = self.evt_tx.send(RuntimeEvent::Alerts(alerts));
        }
    }

    fn emit_routing_snapshot(&self) {
        let snap = self.session.routing_snapshot().clone();
        let _ = self
            .evt_tx
            .send(RuntimeEvent::RoutingSnapshot(Box::new(snap)));
    }

    fn persist_now(&mut self) {
        self.persist_due = None;
        if !self.persist {
            return;
        }
        let Some(radio_id) = self.active_radio_id.as_deref() else {
            return;
        };
        if radio_id == "demo" {
            return;
        }
        let snap = self.session.snapshot();
        if let Err(err) = storage::save_session(radio_id, &snap) {
            self.emit_log(format!("persist error: {err}"));
        }
    }

    fn apply_effects(&mut self, effects: Vec<SessionEffect>) {
        let mut emit_snap = false;
        let mut emit_routing = false;
        let mut check_alerts = false;
        let now_inst = Instant::now();

        for eff in effects {
            match eff {
                SessionEffect::SendFrame { write_id, bytes } => {
                    if let Some(tr) = &self.transport {
                        tr.handle.send_frame(write_id, bytes);
                    } else {
                        let more = self.session.on_write_done(
                            write_id,
                            false,
                            Some("Not connected".into()),
                            now_ms(),
                        );
                        self.apply_effects(more);
                    }
                }
                SessionEffect::SetTimer { timer_id, millis } => {
                    self.timers
                        .insert(timer_id, now_inst + Duration::from_millis(millis));
                }
                SessionEffect::CancelTimer { timer_id } => {
                    self.timers.remove(&timer_id);
                }
                SessionEffect::StateChanged => {
                    emit_snap = true;
                    check_alerts = true;
                }
                SessionEffect::MetaChanged => {
                    emit_snap = true;
                    check_alerts = true;
                }
                SessionEffect::RoutingChanged => {
                    emit_snap = true;
                    emit_routing = true;
                }
                SessionEffect::LinkBookLoadRequired { radio_key } => {
                    if self.persist && self.active_radio_id.as_deref() != Some("demo") {
                        if let Some(raw_json) = storage::load_link_book(&radio_key) {
                            self.session.routing_load_link_book(
                                radio_key.clone(),
                                &raw_json,
                                now_ms(),
                            );
                            emit_routing = true;
                            self.emit_log(format!(
                                "Loaded link book for {}",
                                &radio_key[..radio_key.len().min(8)]
                            ));
                        }
                    }
                }
                SessionEffect::LinkBookPersist { radio_key } => {
                    if self.persist && self.active_radio_id.as_deref() != Some("demo") {
                        if let Some((exported_key, raw_json)) =
                            self.session.routing_export_link_book(now_ms())
                        {
                            let key = if exported_key.is_empty() {
                                radio_key
                            } else {
                                exported_key
                            };
                            if let Err(err) = storage::save_link_book(&key, &raw_json) {
                                self.emit_log(format!("link book persist error: {err}"));
                            }
                        }
                    }
                }
                SessionEffect::SurveyAskResult { ok, replies } => {
                    let _ = self
                        .evt_tx
                        .send(RuntimeEvent::SurveyAskResult { ok, replies });
                    emit_snap = true;
                }
                SessionEffect::SurveyCheckResult {
                    key,
                    ok,
                    refused,
                    snrs,
                } => {
                    let _ = self.evt_tx.send(RuntimeEvent::SurveyCheckResult {
                        key,
                        ok,
                        refused,
                        snrs,
                    });
                    emit_snap = true;
                }
                SessionEffect::PersistRequired => {
                    if self.persist && self.persist_due.is_none() {
                        self.persist_due = Some(now_inst + PERSIST_DEBOUNCE);
                    }
                }
                SessionEffect::MessageAdded { message } => {
                    let _ = self.evt_tx.send(RuntimeEvent::MessageAdded(message));
                    emit_snap = true;
                }
                SessionEffect::MessageUpdated { message } => {
                    let _ = self.evt_tx.send(RuntimeEvent::MessageUpdated(message));
                    emit_snap = true;
                }
                SessionEffect::MessageDeleted { .. }
                | SessionEffect::ConversationCleared { .. }
                | SessionEffect::UnreadChanged { .. } => {
                    emit_snap = true;
                }
                SessionEffect::Log { line } => {
                    self.emit_log(line);
                }
                _ => {}
            }
        }
        if emit_snap {
            self.emit_snapshot();
        }
        if check_alerts {
            self.emit_alerts_if_changed();
        }
        if emit_routing {
            self.emit_routing_snapshot();
        }
    }

    fn close_current(&mut self, reason: Option<String>, emit_event: bool) {
        self.persist_now();
        self.timers.clear();
        if let Some(tr) = self.transport.take() {
            tr.handle.close();
        }
        let effs = self.session.disconnect(reason.clone(), now_ms());
        self.apply_effects(effs);
        if emit_event {
            let _ = self.evt_tx.send(RuntimeEvent::Disconnected { reason });
        }
        self.emit_snapshot();
        self.emit_alerts_if_changed();
    }

    fn next_deadline(&self) -> Option<Instant> {
        let mut earliest: Option<Instant> = self.persist_due;
        for &when in self.timers.values() {
            earliest = Some(match earliest {
                Some(prev) => prev.min(when),
                None => when,
            });
        }
        earliest
    }

    fn fire_due_timers(&mut self) {
        let now_inst = Instant::now();
        if let Some(due) = self.persist_due {
            if now_inst >= due {
                self.persist_now();
            }
        }
        let due_ids: Vec<u64> = self
            .timers
            .iter()
            .filter_map(|(&id, &when)| if now_inst >= when { Some(id) } else { None })
            .collect();
        for id in due_ids {
            self.timers.remove(&id);
            let effs = self.session.on_timeout(id, now_ms());
            self.apply_effects(effs);
        }
    }

    fn run(&mut self, cmd_rx: Receiver<RuntimeCmd>) {
        let (mux_tx, mux_rx) = mpsc::channel::<InternalMsg>();

        // Forward external RuntimeCmds into the unified mux channel.
        {
            let mux_tx = mux_tx.clone();
            std::thread::Builder::new()
                .name("ommesh-cmd-fwd".into())
                .spawn(move || {
                    while let Ok(cmd) = cmd_rx.recv() {
                        let is_shutdown = matches!(cmd, RuntimeCmd::Shutdown);
                        if mux_tx.send(InternalMsg::Cmd(cmd)).is_err() || is_shutdown {
                            break;
                        }
                    }
                })
                .expect("spawn cmd forwarder");
        }

        loop {
            self.fire_due_timers();

            let msg = match self.next_deadline() {
                Some(deadline) => {
                    let wait = deadline.saturating_duration_since(Instant::now());
                    match mux_rx.recv_timeout(wait.max(Duration::from_millis(5))) {
                        Ok(m) => Some(m),
                        Err(RecvTimeoutError::Timeout) => None,
                        Err(RecvTimeoutError::Disconnected) => break,
                    }
                }
                None => match mux_rx.recv_timeout(Duration::from_millis(200)) {
                    Ok(m) => Some(m),
                    Err(RecvTimeoutError::Timeout) => None,
                    Err(RecvTimeoutError::Disconnected) => break,
                },
            };

            let Some(msg) = msg else {
                continue;
            };

            match msg {
                InternalMsg::Cmd(RuntimeCmd::Shutdown) => {
                    self.close_current(Some("Shutdown".into()), false);
                    break;
                }
                InternalMsg::Cmd(cmd) => self.handle_cmd(cmd, &mux_tx),
                InternalMsg::OpenDone {
                    gen,
                    target,
                    result,
                } => {
                    if gen != self.conn_gen {
                        if let Ok(tr) = result {
                            tr.handle.close();
                        }
                        continue;
                    }
                    match result {
                        Ok(opened) => {
                            let label = opened.handle.label.clone();
                            let radio_id = opened.handle.radio_id.clone();
                            let events_rx = opened.events.clone();
                            self.transport = Some(opened);
                            self.active_radio_id = Some(radio_id.clone());
                            self.active_target = Some(target.clone());
                            self.remembered_name = None;

                            // Reset session and restore persisted snapshot for this radio if available.
                            self.session = MeshSession::new(self.app_name.clone());
                            let mut cfg = if self.persist {
                                Some(storage::load_config())
                            } else {
                                None
                            };
                            if let Some(ref c) = cfg {
                                let _ = self.session.set_send_tries(c.send_tries);
                            }
                            if self.persist && radio_id != "demo" {
                                if let Some(saved) = storage::load_session(&radio_id) {
                                    self.session.restore(saved);
                                    self.emit_log(format!(
                                        "Restored cached session for {radio_id}"
                                    ));
                                }
                            }
                            self.last_alerts = AlertStatus::default();

                            // Forward transport events into mux channel.
                            let mux_tx = mux_tx.clone();
                            std::thread::Builder::new()
                                .name("ommesh-tr-fwd".into())
                                .spawn(move || {
                                    while let Ok(ev) = events_rx.recv_blocking() {
                                        let closed = matches!(ev, TransportEvent::Closed(_));
                                        if mux_tx
                                            .send(InternalMsg::Transport { gen, ev })
                                            .is_err()
                                            || closed
                                        {
                                            break;
                                        }
                                    }
                                })
                                .ok();

                            let _ = self.evt_tx.send(RuntimeEvent::Connected {
                                target: target.clone(),
                                label: label.clone(),
                                radio_id: radio_id.clone(),
                            });
                            self.emit_log(format!("Connected: {label}"));

                            if let Some(ref mut c) = cfg {
                                if target != TransportTarget::Demo {
                                    c.remember_radio(target, None, now_ms());
                                    let _ = storage::save_config(c);
                                }
                            }

                            let effs = self.session.connect(now_ms());
                            self.apply_effects(effs);
                            self.emit_snapshot();
                            self.emit_alerts_if_changed();
                            self.emit_routing_snapshot();
                        }
                        Err(err) => {
                            self.emit_log(format!("Connect failed ({target}): {err}"));
                            let _ = self.evt_tx.send(RuntimeEvent::Error(err));
                            let _ = self.evt_tx.send(RuntimeEvent::Disconnected {
                                reason: Some("Connect failed".into()),
                            });
                        }
                    }
                }
                InternalMsg::Transport { gen, ev } => {
                    if gen != self.conn_gen {
                        continue;
                    }
                    match ev {
                        TransportEvent::Frame(bytes) => {
                            let effs = self.session.on_frame(&bytes, now_ms());
                            self.apply_effects(effs);
                        }
                        TransportEvent::WriteDone {
                            write_id,
                            ok,
                            error,
                        } => {
                            let effs = self.session.on_write_done(write_id, ok, error, now_ms());
                            self.apply_effects(effs);
                        }
                        TransportEvent::Log(line) => {
                            self.emit_log(line);
                        }
                        TransportEvent::Closed(reason) => {
                            self.emit_log(format!("Link closed: {reason}"));
                            self.close_current(Some(reason), true);
                        }
                    }
                }
            }
        }
    }

    fn handle_cmd(&mut self, cmd: RuntimeCmd, mux_tx: &Sender<InternalMsg>) {
        let now = now_ms();
        match cmd {
            // ---- Connection & Lifecycle ----
            RuntimeCmd::Connect(target) => {
                self.close_current(None, false);
                self.conn_gen = self.conn_gen.wrapping_add(1);
                let gen = self.conn_gen;
                self.emit_log(format!("Opening transport: {target} ..."));
                let _ = self.evt_tx.send(RuntimeEvent::Connecting {
                    target: target.clone(),
                });
                let mux_tx = mux_tx.clone();
                std::thread::Builder::new()
                    .name("ommesh-open".into())
                    .spawn(move || {
                        let result = target.open();
                        let _ = mux_tx.send(InternalMsg::OpenDone {
                            gen,
                            target,
                            result,
                        });
                    })
                    .ok();
            }
            RuntimeCmd::Disconnect => {
                self.conn_gen = self.conn_gen.wrapping_add(1);
                self.close_current(Some("Disconnected by user".into()), true);
            }
            RuntimeCmd::SendAdvert { flood } => {
                let effs = self.session.send_advert(flood, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshBattery => {
                let effs = self.session.refresh_battery(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::Resync => {
                let effs = self.session.resync(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::Shutdown => {}

            // ---- Messaging ----
            RuntimeCmd::Focus(conv) => {
                let effs = self.session.focus(conv);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetViewing {
                conversation,
                at_bottom,
            } => {
                let effs = self.session.set_viewing(conversation, at_bottom);
                self.apply_effects(effs);
            }
            RuntimeCmd::MarkRead(conv) => {
                let effs = self.session.mark_read(&conv);
                self.apply_effects(effs);
            }
            RuntimeCmd::MarkReadUpTo {
                conversation,
                message_id,
            } => {
                let effs = self.session.mark_read_up_to(&conversation, &message_id);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendDirect { key_hex, text } => {
                let effs = self.session.send_direct(&key_hex, &text, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendDirectOptions {
                key_hex,
                text,
                flood,
                original,
            } => {
                let effs = self.session.send_direct_options(
                    &key_hex,
                    &text,
                    flood,
                    original.as_deref(),
                    now,
                );
                self.apply_effects(effs);
            }
            RuntimeCmd::SendChannel { index, text } => {
                let effs = self.session.send_channel(index, &text, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendChannelOptions {
                index,
                text,
                original,
            } => {
                let effs =
                    self.session
                        .send_channel_options(index, &text, original.as_deref(), now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendReaction {
                conversation,
                message_id,
                emoji,
            } => {
                let effs = self
                    .session
                    .send_reaction(&conversation, &message_id, &emoji, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RetryReaction {
                conversation,
                message_id,
                emoji,
            } => {
                let effs = self
                    .session
                    .retry_reaction(&conversation, &message_id, &emoji, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RetryMessage {
                conversation,
                message_id,
                flood,
            } => {
                let effs = self
                    .session
                    .retry_message(&conversation, &message_id, flood, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::DiscardQueuedMessage {
                conversation,
                message_id,
            } => {
                let effs = self
                    .session
                    .discard_queued_message(&conversation, &message_id);
                self.apply_effects(effs);
            }
            RuntimeCmd::CancelMessageRetry {
                conversation,
                message_id,
            } => {
                let effs = self
                    .session
                    .cancel_message_retry(&conversation, &message_id, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::DeleteMessage {
                conversation,
                message_id,
            } => {
                let effs = self.session.delete_message(&conversation, &message_id);
                self.apply_effects(effs);
            }
            RuntimeCmd::DeleteConversation { conversation } => {
                let effs = self.session.delete_conversation(&conversation);
                self.apply_effects(effs);
            }
            RuntimeCmd::ClearUnreadReactions { conversation } => {
                let effs = self.session.clear_unread_reactions(&conversation);
                self.apply_effects(effs);
            }
            RuntimeCmd::MarkReactionsRead {
                conversation,
                message_ids,
            } => {
                let effs = self.session.mark_reactions_read(&conversation, &message_ids);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetSendTries(tries) => {
                let effs = self.session.set_send_tries(tries);
                self.apply_effects(effs);
            }

            // ---- Contacts & Channels ----
            RuntimeCmd::AddContactByKey {
                key_hex,
                name,
                kind,
            } => {
                let effs = self.session.add_contact_by_key(&key_hex, &name, kind, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::AddHeardContact { key_hex, kind } => {
                let effs = self.session.add_heard_contact(&key_hex, kind, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RenameContact { key_hex, name } => {
                let effs = self.session.rename_contact(&key_hex, &name, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::PlaceContact { key_hex, lat, lon } => {
                let effs = self.session.place_contact(&key_hex, lat, lon, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetContactFavourite { key_hex, favourite } => {
                let effs = self.session.set_contact_favourite(&key_hex, favourite, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetTrusted { key_hex, trusted } => {
                let effs = self.session.set_trusted(&key_hex, trusted, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetRemoteControl { key_hex, allowed } => {
                let effs = self.session.set_remote_control(&key_hex, allowed, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ShareContact { key_hex } => {
                let effs = self.session.share_contact(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RemoveContact { key_hex } => {
                let effs = self.session.remove_contact(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RestoreContact { key_hex } => {
                let effs = self.session.restore_contact(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ForgetRemoved { key_hex } => {
                let effs = self.session.forget_removed(&key_hex);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetChannel {
                index,
                name,
                secret_hex,
            } => {
                let effs = self
                    .session
                    .set_channel(index, &name, secret_hex.as_deref(), now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetChannelRegion { index, region } => {
                let effs = self.session.set_channel_region(index, region.as_deref());
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshContacts => {
                let effs = self.session.refresh_contacts(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshContactsExt { force } => {
                let effs = self.session.refresh_contacts_ext(force, now);
                self.apply_effects(effs);
            }

            // ---- Routing / Mesh Tools ----
            RuntimeCmd::SendNodeDiscover { filter } => {
                let effs = self.session.send_node_discover(filter, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::StopNodeDiscover => {
                let effs = self.session.stop_node_discover();
                self.apply_effects(effs);
            }
            RuntimeCmd::SendTracePath { path_bytes } => {
                let effs = self.session.send_trace_path(&path_bytes, 0, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendTracePathWithFlags { path_bytes, flags } => {
                let effs = self.session.send_trace_path(&path_bytes, flags, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendPathDiscovery { key_hex } => {
                let effs = self.session.send_path_discovery(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::GetAdvertPath { key_hex } => {
                let effs = self.session.get_advert_path(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetContactPath {
                key_hex,
                out_path_len,
                out_path_hex,
            } => {
                let effs =
                    self.session
                        .set_contact_path(&key_hex, out_path_len, &out_path_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetContactRoute {
                key_hex,
                out_path_len,
                out_path_hex,
                learned_at,
            } => {
                let effs = self.session.set_contact_route(
                    &key_hex,
                    out_path_len,
                    &out_path_hex,
                    learned_at,
                    now,
                );
                self.apply_effects(effs);
            }
            RuntimeCmd::ResetContactPath { key_hex } => {
                let effs = self.session.reset_contact_path(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetFloodPinned { key_hex, flood } => {
                let effs = self.session.set_flood_pinned(&key_hex, flood, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::UseLearnedRoutes { key_hex } => {
                let effs = self.session.use_learned_routes(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetRouteReset {
                key_hex,
                minutes,
                follow_default,
            } => {
                let effs =
                    self.session
                        .set_route_reset(&key_hex, minutes, follow_default, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetRoutingDefaults {
                reset_after_min,
                nodes_too,
            } => {
                let effs = self
                    .session
                    .set_routing_defaults(reset_after_min, nodes_too, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SweepStaleRoutes => {
                let effs = self.session.sweep_stale_routes(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingPingOnce { key_hex, direct } => {
                let effs = self.session.routing_ping_once(&key_hex, direct, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingPing { key_hex, via } => {
                let effs = self.session.routing_ping(&key_hex, via, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingStopPing { key_hex } => {
                let effs = self.session.routing_stop_ping(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingFindWayRound { key_hex } => {
                let effs = self.session.routing_find_way_round(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingKeepLooking { key_hex } => {
                let effs = self.session.routing_keep_looking(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingDiscover { key_hex } => {
                let effs = self.session.routing_discover(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RoutingFetchAllNeighbours { key_hex, force } => {
                let effs = self.session.routing_fetch_all_neighbours(&key_hex, force, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestRoutingSnapshot => {
                self.emit_routing_snapshot();
            }
            RuntimeCmd::SendSurveyAsk => {
                let effs = self.session.send_survey_ask(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendSurveyCheck {
                key_hex,
                hash_bytes,
            } => {
                let effs = self.session.send_survey_check(&key_hex, hash_bytes, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::StartRegionSurvey { listen_ms } => {
                let effs = self.session.start_region_survey(listen_ms, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ClearRegionSurvey => {
                let effs = self.session.clear_region_survey();
                self.apply_effects(effs);
            }

            // ---- Radio Settings & Admin ----
            RuntimeCmd::SetAdvertName(name) => {
                let effs = self.session.set_advert_name(&name, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetAdvertLatLon { lat, lon } => {
                let effs = self.session.set_advert_lat_lon(lat, lon, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetRadioParams {
                frequency_khz,
                bandwidth_hz,
                spreading_factor,
                coding_rate,
            } => {
                let effs = self.session.set_radio_params(
                    frequency_khz,
                    bandwidth_hz,
                    spreading_factor,
                    coding_rate,
                    now,
                );
                self.apply_effects(effs);
            }
            RuntimeCmd::SetRadioParamsExt {
                frequency_khz,
                bandwidth_hz,
                spreading_factor,
                coding_rate,
                repeat,
            } => {
                let effs = self.session.set_radio_params_ext(
                    frequency_khz,
                    bandwidth_hz,
                    spreading_factor,
                    coding_rate,
                    repeat,
                    now,
                );
                self.apply_effects(effs);
            }
            RuntimeCmd::SetTxPower(dbm) => {
                let effs = self.session.set_tx_power(dbm, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetOtherParams(params) => {
                let effs = self.session.set_other_params(params, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetPathHashMode(mode) => {
                let effs = self.session.set_path_hash_mode(mode, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetAutoAddConfig { config, max_hops } => {
                let effs = self.session.set_auto_add_config(config, max_hops, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::GetAutoAddConfig => {
                let effs = self.session.get_auto_add_config(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::GetAllowedRepeatFreq => {
                let effs = self.session.get_allowed_repeat_freq(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshTuning => {
                let effs = self.session.refresh_tuning(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetTuning {
                rx_delay_base,
                airtime_factor,
            } => {
                let effs = self.session.set_tuning(rx_delay_base, airtime_factor, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshCustomVars => {
                let effs = self.session.refresh_custom_vars(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetCustomVar { name, value } => {
                let effs = self.session.set_custom_var(&name, &value, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ReadWifi => {
                let effs = self.session.read_wifi(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ReadWifiPassword => {
                let effs = self.session.read_wifi_password(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetWifiEnabled(on) => {
                let effs = self.session.set_wifi_enabled(on, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetWifiNetwork { ssid, password } => {
                let effs = self.session.set_wifi_network(&ssid, &password, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SyncOwnClock { slack_secs } => {
                let effs = self.session.sync_own_clock(slack_secs, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SyncTimeZone { tz_offset_min } => {
                let effs = self.session.sync_time_zone(tz_offset_min, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetDeviceTime { unix_secs } => {
                let effs = self.session.set_device_time(unix_secs, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetDefaultFloodScope { region } => {
                let effs = self
                    .session
                    .set_default_flood_scope(region.as_deref(), now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetDevicePin(pin) => {
                let effs = self.session.set_device_pin(pin, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetDevicePinAndReboot(pin) => {
                let effs = self.session.set_device_pin_and_reboot(pin, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ExportPrivateKey => {
                let effs = self.session.export_private_key(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ImportPrivateKey { key_hex } => {
                let effs = self.session.import_private_key(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ImportPrivateKeyExt {
                key_hex,
                name,
                reboot,
            } => {
                let effs =
                    self.session
                        .import_private_key_ext(&key_hex, name.as_deref(), reboot, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestOwnStats => {
                let effs = self.session.request_own_stats(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendOwnTelemetryReq => {
                let effs = self.session.send_telemetry_req(None, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestAlerts => {
                let alerts = self.session.meta_snapshot().alerts;
                self.last_alerts = alerts.clone();
                let _ = self.evt_tx.send(RuntimeEvent::Alerts(alerts));
            }
            RuntimeCmd::CompanionAlerts { link, op, draft } => {
                let effs = self.session.companion_alerts(link, op, &draft, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::PowerOff => {
                let effs = self.session.power_off(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RebootRadio => {
                let effs = self.session.reboot_radio(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::FactoryReset => {
                let effs = self.session.factory_reset(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ForgetRadio => {
                let radio_key = self
                    .session
                    .meta_snapshot()
                    .self_info
                    .map(|s| s.public_key);
                let radio_id = self.active_radio_id.clone();
                self.persist_due = None;
                self.timers.clear();
                if let Some(tr) = self.transport.take() {
                    tr.handle.close();
                }
                self.conn_gen = self.conn_gen.wrapping_add(1);
                let effs = self.session.forget_radio(now);
                self.apply_effects(effs);
                if self.persist {
                    if let Some(ref rid) = radio_id {
                        if rid != "demo" {
                            storage::delete_session(rid);
                            let mut cfg = storage::load_config();
                            if cfg.forget_radio(rid) {
                                let _ = storage::save_config(&cfg);
                            }
                        }
                    }
                    if let Some(ref rk) = radio_key {
                        storage::delete_link_book(rk);
                    }
                }
                self.active_radio_id = None;
                self.active_target = None;
                self.remembered_name = None;
                let _ = self.evt_tx.send(RuntimeEvent::Disconnected {
                    reason: Some("Radio forgotten".into()),
                });
                self.emit_snapshot();
                self.emit_alerts_if_changed();
            }
            RuntimeCmd::SetRecordFrames(enabled) => {
                self.session.set_record_frames(enabled);
                self.emit_log(format!(
                    "Frame recording {}",
                    if enabled { "enabled" } else { "disabled" }
                ));
            }
            RuntimeCmd::RequestRecordedFrames => {
                let frames = self.session.recent_frames();
                let _ = self.evt_tx.send(RuntimeEvent::RecordedFrames(frames));
            }
            RuntimeCmd::RunOwnCli { command } => {
                let effs = self.session.run_own_cli(&command, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ClearOwnConsole => {
                let effs = self.session.clear_own_console();
                self.apply_effects(effs);
            }

            // ---- Remote Nodes & Sensors ----
            RuntimeCmd::SendLogin { key_hex, password } => {
                let effs = self.session.send_login(&key_hex, &password, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RelearnReturnPath { key_hex, password } => {
                let effs = self.session.relearn_return_path(&key_hex, &password, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::Logout { key_hex } => {
                let effs = self.session.logout(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendCli { key_hex, command } => {
                let effs = self.session.send_cli(&key_hex, &command, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ClearConsole { key_hex } => {
                let effs = self.session.clear_console(&key_hex);
                self.apply_effects(effs);
            }
            RuntimeCmd::ResetNodeClock { key_hex } => {
                let effs = self.session.reset_node_clock(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendStatusReq { key_hex } => {
                let effs = self.session.send_status_req(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendTelemetryReq { key_hex } => {
                let effs = self.session.send_telemetry_req(Some(&key_hex), now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendNeighboursReq { key_hex } => {
                let effs = self.session.send_neighbours_req(&key_hex, 20, 0, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendNeighboursReqOrdered {
                key_hex,
                count,
                offset,
                order,
            } => {
                let effs = self
                    .session
                    .send_neighbours_req_ordered(&key_hex, count, offset, order, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestAccessList { key_hex } => {
                let effs = self.session.request_access_list(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestOwnerInfo { key_hex } => {
                let effs = self.session.request_owner_info(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestNodeMcrs { key_hex } => {
                let effs = self.session.request_node_mcrs(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RequestSensorSeries {
                key_hex,
                window_secs,
            } => {
                let effs = self
                    .session
                    .request_sensor_series(&key_hex, window_secs, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::WatchSensor {
                key_hex,
                thresholds,
            } => {
                let effs = self.session.watch_sensor(&key_hex, thresholds, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::UnwatchSensor { key_hex } => {
                let effs = self.session.unwatch_sensor(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ForgetNode { key_hex } => {
                let effs = self.session.forget_node(&key_hex);
                self.apply_effects(effs);
            }
            RuntimeCmd::ClearNodeReadings { key_hex } => {
                let (_kept, effs) = self.session.clear_node_readings(&key_hex);
                self.apply_effects(effs);
            }

            // ---- Backup ----
            RuntimeCmd::RestoreBackup(snapshot) => {
                let effs = self.session.restore_backup(snapshot);
                self.apply_effects(effs);
            }
            RuntimeCmd::AdoptBackupRouting(policy) => {
                let effs = self.session.adopt_backup_routing(policy);
                self.apply_effects(effs);
            }
            RuntimeCmd::RestoreMissingContact(rec) => {
                let effs = self.session.restore_missing_contact(rec, now);
                self.apply_effects(effs);
            }
        }
    }
}

/// Connects to `target` and blocks until `SessionStatus::Ready` (or error/timeout).
/// Returns `(handle, initial_snapshot)` ready for one-shot CLI operations.
pub fn connect_and_wait_ready(
    target: TransportTarget,
    app_name: String,
    persist: bool,
    timeout: Duration,
) -> Result<(RuntimeHandle, SessionSnapshot), String> {
    let rt = spawn_runtime(app_name, persist);
    rt.send(RuntimeCmd::Connect(target.clone()));

    let deadline = Instant::now() + timeout;
    let mut latest = SessionSnapshot::default();
    let mut ready_since: Option<Instant> = None;

    loop {
        let now = Instant::now();
        if now >= deadline {
            if latest.status == SessionStatus::Ready {
                return Ok((rt, latest));
            }
            rt.shutdown();
            return Err(format!("Timed out waiting for handshake with {target}"));
        }
        // Once Ready + battery is populated, allow a short settle window (200ms) for queued messages.
        let wait = if let Some(since) = ready_since {
            let settle_until = since + Duration::from_millis(200);
            if now >= settle_until {
                return Ok((rt, latest));
            }
            settle_until.saturating_duration_since(now)
        } else {
            deadline
                .saturating_duration_since(now)
                .min(Duration::from_millis(100))
        };

        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::Snapshot(snap)) => {
                latest = *snap;
                if latest.status == SessionStatus::Ready && latest.battery.is_some() {
                    ready_since.get_or_insert_with(Instant::now);
                }
            }
            Ok(RuntimeEvent::Error(err)) => {
                rt.shutdown();
                return Err(err);
            }
            Ok(RuntimeEvent::Disconnected { reason }) => {
                rt.shutdown();
                return Err(reason.unwrap_or_else(|| "Disconnected during handshake".into()));
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {
                if let Some(since) = ready_since {
                    if Instant::now() >= since + Duration::from_millis(200) {
                        return Ok((rt, latest));
                    }
                }
            }
            Err(RecvTimeoutError::Disconnected) => {
                return Err("Runtime exited unexpectedly".into());
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_protocol::alerts;
    use meshcore_protocol::codes::{ADV_TYPE_CHAT, AUTO_ADD_CHAT, AUTO_ADD_REPEATER};
    use meshcore_protocol::push::{PushThreshold, PushableType};
    use meshcore_session::{contact_conversation, MessageDirection, MessageStatus};

    #[test]
    fn runtime_connects_to_demo_and_delivers_direct_message() {
        let (rt, snap) = connect_and_wait_ready(
            TransportTarget::Demo,
            "OmmeshCliTest".into(),
            false,
            Duration::from_secs(5),
        )
        .expect("demo handshake succeeds");

        assert_eq!(snap.status, SessionStatus::Ready);
        assert!(snap.self_info.is_some());
        assert!(!snap.contacts.is_empty());
        assert!(!snap.channels.is_empty());

        let alice = snap
            .contacts
            .iter()
            .find(|c| c.name == "Alice")
            .expect("Alice in demo contacts");
        let conv = contact_conversation(&alice.public_key);

        rt.send(RuntimeCmd::SendDirect {
            key_hex: alice.public_key.clone(),
            text: "ping from cli test".into(),
        });

        let deadline = Instant::now() + Duration::from_secs(5);
        let mut delivered = false;
        while Instant::now() < deadline {
            match rt.evt_rx.recv_timeout(Duration::from_millis(100)) {
                Ok(RuntimeEvent::MessageUpdated(m))
                    if m.conversation == conv
                        && m.direction == MessageDirection::Out
                        && m.status == MessageStatus::Delivered =>
                {
                    delivered = true;
                    break;
                }
                Ok(_) => {}
                Err(RecvTimeoutError::Timeout) => {}
                Err(RecvTimeoutError::Disconnected) => break,
            }
        }
        rt.shutdown();
        assert!(delivered, "expected Demo radio to ACK direct message");
    }

    #[test]
    fn runtime_expanded_commands_work_end_to_end_against_demo() {
        let (rt, initial) = connect_and_wait_ready(
            TransportTarget::Demo,
            "OmmeshCliParityTest".into(),
            false,
            Duration::from_secs(5),
        )
        .expect("demo handshake succeeds");

        let hill = initial
            .contacts
            .iter()
            .find(|c| c.name == "Hill Repeater")
            .expect("Hill Repeater")
            .clone();
        let sensor = initial
            .contacts
            .iter()
            .find(|c| c.name == "Weather sensor")
            .expect("Weather sensor")
            .clone();
        let ch1_secret = initial
            .channels
            .iter()
            .find(|c| c.index == 1)
            .expect("channel 1")
            .secret
            .to_ascii_lowercase();
        let hill_hash = u8::from_str_radix(&hill.public_key[..2], 16).unwrap();

        // Turn on frame recording, then exercise radio settings, Wi-Fi, stats, routing, remote CLI & sensors.
        rt.send(RuntimeCmd::SetRecordFrames(true));
        rt.send(RuntimeCmd::SetSendTries(3));
        rt.send(RuntimeCmd::RunOwnCli {
            command: "ver".into(),
        });
        rt.send(RuntimeCmd::ReadWifi);
        rt.send(RuntimeCmd::RequestOwnStats);
        rt.send(RuntimeCmd::SetTuning {
            rx_delay_base: 0.4,
            airtime_factor: 1.5,
        });
        rt.send(RuntimeCmd::RefreshTuning);
        rt.send(RuntimeCmd::SetCustomVar {
            name: "cli".into(),
            value: "parity".into(),
        });
        rt.send(RuntimeCmd::RefreshCustomVars);
        rt.send(RuntimeCmd::SetAutoAddConfig {
            config: AUTO_ADD_CHAT | AUTO_ADD_REPEATER,
            max_hops: 2,
        });
        rt.send(RuntimeCmd::GetAutoAddConfig);
        rt.send(RuntimeCmd::GetAllowedRepeatFreq);
        rt.send(RuntimeCmd::ExportPrivateKey);
        rt.send(RuntimeCmd::AddContactByKey {
            key_hex: "aa".repeat(32),
            name: "New Peer".into(),
            kind: ADV_TYPE_CHAT,
        });
        rt.send(RuntimeCmd::SetTrusted {
            key_hex: hill.public_key.clone(),
            trusted: true,
        });
        rt.send(RuntimeCmd::SetChannelRegion {
            index: 1,
            region: Some("#omsk".into()),
        });
        rt.send(RuntimeCmd::SendLogin {
            key_hex: hill.public_key.clone(),
            password: "admin".into(),
        });
        rt.send(RuntimeCmd::SendCli {
            key_hex: hill.public_key.clone(),
            command: "stats".into(),
        });
        rt.send(RuntimeCmd::SendTracePath {
            path_bytes: vec![hill_hash],
        });
        rt.send(RuntimeCmd::SendPathDiscovery {
            key_hex: hill.public_key.clone(),
        });
        rt.send(RuntimeCmd::GetAdvertPath {
            key_hex: hill.public_key.clone(),
        });
        rt.send(RuntimeCmd::RequestAccessList {
            key_hex: hill.public_key.clone(),
        });
        rt.send(RuntimeCmd::RequestOwnerInfo {
            key_hex: hill.public_key.clone(),
        });
        rt.send(RuntimeCmd::RequestSensorSeries {
            key_hex: sensor.public_key.clone(),
            window_secs: 3600,
        });
        rt.send(RuntimeCmd::WatchSensor {
            key_hex: sensor.public_key.clone(),
            thresholds: vec![PushThreshold {
                channel: 2,
                kind: PushableType::Temperature,
                delta: 0.5,
            }],
        });
        rt.send(RuntimeCmd::SetFloodPinned {
            key_hex: sensor.public_key.clone(),
            flood: true,
        });
        rt.send(RuntimeCmd::RequestRoutingSnapshot);
        rt.send(RuntimeCmd::RequestRecordedFrames);
        rt.send(RuntimeCmd::RequestAlerts);

        let deadline = Instant::now() + Duration::from_secs(6);
        let mut latest = initial;
        let mut got_routing = false;
        let mut got_recorded = false;
        let mut alerts_requested = false;
        let mut got_alert_report = false;

        while Instant::now() < deadline {
            match rt.evt_rx.recv_timeout(Duration::from_millis(80)) {
                Ok(RuntimeEvent::Snapshot(s)) => {
                    latest = *s;
                }
                Ok(RuntimeEvent::RoutingSnapshot(_)) => {
                    got_routing = true;
                }
                Ok(RuntimeEvent::RecordedFrames(frames)) => {
                    if !frames.is_empty() {
                        got_recorded = true;
                    } else {
                        rt.send(RuntimeCmd::RequestRecordedFrames);
                    }
                }
                Ok(RuntimeEvent::Alerts(a)) => {
                    if a.discovery == "supported" && !alerts_requested {
                        alerts_requested = true;
                        rt.send(RuntimeCmd::CompanionAlerts {
                            link: a.link,
                            op: alerts::GET,
                            draft: Vec::new(),
                        });
                    }
                    if a.report.is_some() {
                        got_alert_report = true;
                    }
                }
                Ok(_) => {}
                Err(RecvTimeoutError::Timeout) => {
                    if !got_recorded {
                        rt.send(RuntimeCmd::RequestRecordedFrames);
                    }
                }
                Err(RecvTimeoutError::Disconnected) => break,
            }

            let remote_cli_ok = latest
                .consoles
                .get(&hill.public_key)
                .is_some_and(|list| list.iter().any(|e| e.command == "stats" && e.status == "done"));
            let ready = latest.send_tries == 3
                && latest
                    .own_console
                    .iter()
                    .any(|e| e.command == "ver" && e.status == "done")
                && latest.wifi_state.as_ref().and_then(|w| w.ip.as_ref()).is_some()
                && latest.own_stats.noise_floor.is_some()
                && latest.tuning.is_some()
                && latest.custom_vars.get("cli").map(String::as_str) == Some("parity")
                && latest.auto_add_config.is_some()
                && latest.allowed_repeat_freqs.as_ref().is_some_and(|r| !r.is_empty())
                && latest.exported_private_key.is_some()
                && latest.contacts.iter().any(|c| c.public_key == "aa".repeat(32))
                && latest.channel_regions.get(&ch1_secret).map(String::as_str) == Some("omsk")
                && remote_cli_ok
                && latest.last_trace.is_some()
                && latest.last_path_discovery.is_some()
                && latest.advert_paths.contains_key(&hill.public_key)
                && latest.access_lists.contains_key(&hill.public_key)
                && latest.owner_info.contains_key(&hill.public_key)
                && latest.sensor_series.contains_key(&sensor.public_key)
                && latest
                    .sensor_watches
                    .get(&sensor.public_key)
                    .is_some_and(|w| w.state == "on")
                && got_routing
                && got_recorded;

            if ready && got_alert_report {
                break;
            }
        }

        // Also test ClearOwnConsole and ClearConsole.
        rt.send(RuntimeCmd::ClearOwnConsole);
        rt.send(RuntimeCmd::ClearConsole {
            key_hex: hill.public_key.clone(),
        });
        let clear_deadline = Instant::now() + Duration::from_secs(2);
        let mut cleared = false;
        while Instant::now() < clear_deadline {
            if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(Duration::from_millis(50))
            {
                if s.own_console.is_empty() && !s.consoles.contains_key(&hill.public_key) {
                    cleared = true;
                    break;
                }
            }
        }

        rt.shutdown();

        assert_eq!(latest.send_tries, 3);
        assert!(
            latest
                .own_console
                .iter()
                .any(|e| e.command == "ver" && e.status == "done"),
            "expected own CLI ver reply"
        );
        assert!(latest.wifi_state.as_ref().and_then(|w| w.ip.as_ref()).is_some(), "expected wifi_state");
        assert!(latest.own_stats.noise_floor.is_some(), "expected own_stats");
        assert!(latest.tuning.is_some(), "expected tuning");
        assert_eq!(latest.custom_vars.get("cli").map(String::as_str), Some("parity"), "expected custom_vars");
        assert!(latest.auto_add_config.is_some(), "expected auto_add_config");
        assert!(
            latest.allowed_repeat_freqs.as_ref().is_some_and(|r| !r.is_empty()),
            "expected allowed_repeat_freqs"
        );
        assert!(latest.exported_private_key.is_some(), "expected exported_private_key");
        assert!(
            latest.contacts.iter().any(|c| c.public_key == "aa".repeat(32)),
            "expected added contact"
        );
        assert_eq!(
            latest.channel_regions.get(&ch1_secret).map(String::as_str),
            Some("omsk"),
            "expected channel_regions"
        );
        assert!(
            latest
                .consoles
                .get(&hill.public_key)
                .is_some_and(|list| list.iter().any(|e| e.command == "stats" && e.status == "done")),
            "expected remote CLI stats reply"
        );
        assert!(latest.last_trace.is_some(), "expected last_trace");
        assert!(latest.last_path_discovery.is_some(), "expected last_path_discovery");
        assert!(latest.advert_paths.contains_key(&hill.public_key), "expected advert_paths");
        assert!(latest.access_lists.contains_key(&hill.public_key), "expected access_lists");
        assert!(latest.owner_info.contains_key(&hill.public_key), "expected owner_info");
        assert!(latest.sensor_series.contains_key(&sensor.public_key), "expected sensor_series");
        assert!(
            latest
                .sensor_watches
                .get(&sensor.public_key)
                .is_some_and(|w| w.state == "on"),
            "expected sensor_watches on"
        );
        assert!(got_routing, "expected RoutingSnapshot event");
        assert!(got_recorded, "expected RecordedFrames event with recorded frames");
        assert!(got_alert_report, "expected CompanionAlerts report via Alerts event");
        assert!(cleared, "expected ClearOwnConsole + ClearConsole to clear consoles");
    }
}
