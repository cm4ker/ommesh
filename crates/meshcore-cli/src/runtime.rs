//! Dedicated session runtime driving sans-IO `MeshSession` against any `meshcore-transport`.
//!
//! Designed with a clean command/event boundary (`RuntimeCmd` / `RuntimeEvent`) so both the
//! interactive TUI and one-shot CLI commands share one engine—and a future background daemon
//! can expose the exact same message contract over IPC.

use std::collections::{HashMap, VecDeque};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use meshcore_session::{MeshSession, MessageRecord, SessionEffect, SessionSnapshot, SessionStatus};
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
    Connect(TransportTarget),
    Disconnect,
    Focus(Option<String>),
    MarkRead(String),
    SendDirect {
        key_hex: String,
        text: String,
    },
    SendChannel {
        index: u8,
        text: String,
    },
    SendReaction {
        conversation: String,
        message_id: String,
        emoji: String,
    },
    SendAdvert {
        flood: bool,
    },
    RefreshBattery,
    RefreshContacts,
    Resync,
    SetAdvertName(String),
    SetTxPower(i8),
    SetRadioParams {
        frequency_khz: u32,
        bandwidth_hz: u32,
        spreading_factor: u8,
        coding_rate: u8,
    },
    SetChannel {
        index: u8,
        name: String,
        secret_hex: Option<String>,
    },
    SendLogin {
        key_hex: String,
        password: String,
    },
    SendCli {
        key_hex: String,
        command: String,
    },
    RunOwnCli {
        command: String,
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
    SendNodeDiscover {
        filter: u8,
    },
    SendTracePath {
        path_bytes: Vec<u8>,
    },
    ResetContactPath {
        key_hex: String,
    },
    SetContactFavourite {
        key_hex: String,
        favourite: bool,
    },
    RemoveContact {
        key_hex: String,
    },
    RebootRadio,
    Shutdown,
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
    Transport { gen: u64, ev: TransportEvent },
    OpenDone { gen: u64, target: TransportTarget, result: Result<OpenedTransport, String> },
}

struct RuntimeWorker {
    app_name: String,
    persist: bool,
    evt_tx: Sender<RuntimeEvent>,
    session: MeshSession,
    transport: Option<OpenedTransport>,
    active_radio_id: Option<String>,
    active_target: Option<TransportTarget>,
    conn_gen: u64,
    timers: HashMap<u64, Instant>,
    persist_due: Option<Instant>,
    logs: VecDeque<String>,
}

impl RuntimeWorker {
    fn new(app_name: String, persist: bool, evt_tx: Sender<RuntimeEvent>) -> Self {
        let session = MeshSession::new(app_name.clone());
        Self {
            app_name,
            persist,
            evt_tx,
            session,
            transport: None,
            active_radio_id: None,
            active_target: None,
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

    fn emit_snapshot(&self) {
        let snap = self.session.snapshot();
        let _ = self.evt_tx.send(RuntimeEvent::Snapshot(Box::new(snap)));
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
                SessionEffect::StateChanged | SessionEffect::MetaChanged | SessionEffect::RoutingChanged => {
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
                InternalMsg::OpenDone { gen, target, result } => {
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

                            // Reset session and restore persisted snapshot for this radio if available.
                            self.session = MeshSession::new(self.app_name.clone());
                            if self.persist && radio_id != "demo" {
                                if let Some(saved) = storage::load_session(&radio_id) {
                                    self.session.restore(saved);
                                    self.emit_log(format!(
                                        "Restored cached session for {radio_id}"
                                    ));
                                }
                            }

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

                            if self.persist && target != TransportTarget::Demo {
                                let mut cfg = storage::load_config();
                                cfg.last_target = Some(target);
                                let _ = storage::save_config(&cfg);
                            }

                            let effs = self.session.connect(now_ms());
                            self.apply_effects(effs);
                            self.emit_snapshot();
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
            RuntimeCmd::Focus(conv) => {
                let effs = self.session.focus(conv);
                self.apply_effects(effs);
            }
            RuntimeCmd::MarkRead(conv) => {
                let effs = self.session.mark_read(&conv);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendDirect { key_hex, text } => {
                let effs = self.session.send_direct(&key_hex, &text, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendChannel { index, text } => {
                let effs = self.session.send_channel(index, &text, now);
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
            RuntimeCmd::SendAdvert { flood } => {
                let effs = self.session.send_advert(flood, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshBattery => {
                let effs = self.session.refresh_battery(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RefreshContacts => {
                let effs = self.session.refresh_contacts(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::Resync => {
                let effs = self.session.resync(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetAdvertName(name) => {
                let effs = self.session.set_advert_name(&name, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetTxPower(dbm) => {
                let effs = self.session.set_tx_power(dbm, now);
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
            RuntimeCmd::SendLogin { key_hex, password } => {
                let effs = self.session.send_login(&key_hex, &password, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendCli { key_hex, command } => {
                let effs = self.session.send_cli(&key_hex, &command, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RunOwnCli { command } => {
                let effs = self.session.run_own_cli(&command, now);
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
            RuntimeCmd::SendNodeDiscover { filter } => {
                let effs = self.session.send_node_discover(filter, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SendTracePath { path_bytes } => {
                let effs = self.session.send_trace_path(&path_bytes, 0, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::ResetContactPath { key_hex } => {
                let effs = self.session.reset_contact_path(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::SetContactFavourite { key_hex, favourite } => {
                let effs = self.session.set_contact_favourite(&key_hex, favourite, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RemoveContact { key_hex } => {
                let effs = self.session.remove_contact(&key_hex, now);
                self.apply_effects(effs);
            }
            RuntimeCmd::RebootRadio => {
                let effs = self.session.reboot_radio(now);
                self.apply_effects(effs);
            }
            RuntimeCmd::Shutdown => {}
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
        // Once Ready + battery is populated, allow a short settle window (150ms) for queued messages.
        let wait = if let Some(since) = ready_since {
            let settle_until = since + Duration::from_millis(200);
            if now >= settle_until {
                return Ok((rt, latest));
            }
            settle_until.saturating_duration_since(now)
        } else {
            deadline.saturating_duration_since(now).min(Duration::from_millis(100))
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
}

