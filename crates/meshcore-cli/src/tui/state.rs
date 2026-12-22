//! TUI application state, conversation ordering, and background BLE/Serial task results.

use std::collections::VecDeque;
use std::sync::mpsc::{self, Receiver, Sender};
use std::time::{Duration, Instant};

use meshcore_domain::cli::{suggest, CliContext, CliTarget, Suggestions};
use meshcore_protocol::codes::{ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM};
use meshcore_session::{
    channel_conversation, contact_conversation, ContactRecord, SessionSnapshot, SessionStatus,
};
use meshcore_transport::ble::{self, BleDevice, BlePairStart};
use meshcore_transport::serial::{self, SerialPortEntry};
use meshcore_transport::{parse_tcp_addr, TransportTarget};

use crate::runtime::{RuntimeCmd, RuntimeEvent, RuntimeHandle};
use crate::storage::CliConfig;

const MAX_TUI_LOGS: usize = 400;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Tab {
    Chats,
    Nodes,
    Console,
    Connect,
    Logs,
}

impl Tab {
    pub const ALL: &'static [Self] = &[
        Self::Chats,
        Self::Nodes,
        Self::Console,
        Self::Connect,
        Self::Logs,
    ];

    pub fn title(self) -> &'static str {
        match self {
            Self::Chats => "1:Chats",
            Self::Nodes => "2:Nodes",
            Self::Console => "3:Console",
            Self::Connect => "4:Connect",
            Self::Logs => "5:Logs",
        }
    }

    pub fn next(self) -> Self {
        let idx = Self::ALL.iter().position(|&t| t == self).unwrap_or(0);
        Self::ALL[(idx + 1) % Self::ALL.len()]
    }

    pub fn prev(self) -> Self {
        let idx = Self::ALL.iter().position(|&t| t == self).unwrap_or(0);
        Self::ALL[(idx + Self::ALL.len() - 1) % Self::ALL.len()]
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ConversationItem {
    Channel {
        index: u8,
        name: String,
        conv_id: String,
        unread: u32,
        last_preview: String,
    },
    Direct {
        key_hex: String,
        name: String,
        conv_id: String,
        unread: u32,
        last_preview: String,
    },
}

impl ConversationItem {
    pub fn conv_id(&self) -> &str {
        match self {
            Self::Channel { conv_id, .. } | Self::Direct { conv_id, .. } => conv_id,
        }
    }

    pub fn title(&self) -> String {
        match self {
            Self::Channel { index, name, .. } => format!("[{index}] {name}"),
            Self::Direct { name, .. } => name.clone(),
        }
    }

    pub fn unread(&self) -> u32 {
        match self {
            Self::Channel { unread, .. } | Self::Direct { unread, .. } => *unread,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ConsoleTarget {
    OwnRadio,
    Node { key_hex: String, name: String },
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ConnectRow {
    Demo,
    Tcp,
    Serial(SerialPortEntry),
    Ble(BleDevice),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Modal {
    None,
    Help,
    TcpInput {
        value: String,
    },
    NodeLogin {
        key_hex: String,
        name: String,
        password: String,
    },
    BlePin {
        address: String,
        name: String,
        pin: String,
    },
}

#[derive(Clone, Debug)]
pub enum BgEvent {
    BleScanDone(Result<Vec<BleDevice>, String>),
    BlePairStarted {
        address: String,
        result: Result<BlePairStart, String>,
    },
    BlePairFinished {
        address: String,
        result: Result<String, String>,
    },
}

pub struct AppState {
    pub cfg: CliConfig,
    pub tab: Tab,
    pub should_quit: bool,

    // Connection / session state
    pub snapshot: SessionSnapshot,
    pub connected_label: Option<String>,
    pub connecting_target: Option<TransportTarget>,
    pub last_error: Option<String>,

    // Chats state
    pub chat_selected: usize,
    pub chat_input: String,
    pub chat_input_active: bool,
    pub chat_scroll_from_bottom: u16,

    // Nodes state
    pub node_selected: usize,
    pub node_search: String,
    pub node_search_active: bool,

    // Console state
    pub console_target: ConsoleTarget,
    pub console_input: String,
    pub console_input_active: bool,
    pub console_history: Vec<String>,
    pub console_hist_pos: Option<usize>,
    pub console_scroll_from_bottom: u16,

    // Connect tab state
    pub serial_ports: Vec<SerialPortEntry>,
    pub ble_devices: Vec<BleDevice>,
    pub ble_scanning: bool,
    pub connect_selected: usize,

    // Logs state
    pub logs: VecDeque<String>,
    pub logs_scroll_from_bottom: u16,

    // Modals & status toast
    pub modal: Modal,
    pub toast: Option<(String, Instant)>,

    // Background worker channel for BLE scan / pair
    pub bg_tx: Sender<BgEvent>,
    pub bg_rx: Receiver<BgEvent>,
}

impl AppState {
    pub fn new(cfg: CliConfig, has_initial_target: bool) -> Self {
        let (bg_tx, bg_rx) = mpsc::channel();
        let serial_ports = serial::list_serial_ports();
        Self {
            cfg,
            tab: if has_initial_target {
                Tab::Chats
            } else {
                Tab::Connect
            },
            should_quit: false,
            snapshot: SessionSnapshot::default(),
            connected_label: None,
            connecting_target: None,
            last_error: None,
            chat_selected: 0,
            chat_input: String::new(),
            chat_input_active: false,
            chat_scroll_from_bottom: 0,
            node_selected: 0,
            node_search: String::new(),
            node_search_active: false,
            console_target: ConsoleTarget::OwnRadio,
            console_input: String::new(),
            console_input_active: false,
            console_history: Vec::new(),
            console_hist_pos: None,
            console_scroll_from_bottom: 0,
            serial_ports,
            ble_devices: Vec::new(),
            ble_scanning: false,
            connect_selected: 0,
            logs: VecDeque::with_capacity(MAX_TUI_LOGS),
            logs_scroll_from_bottom: 0,
            modal: Modal::None,
            toast: None,
            bg_tx,
            bg_rx,
        }
    }

    pub fn set_toast(&mut self, msg: impl Into<String>) {
        self.toast = Some((msg.into(), Instant::now() + Duration::from_secs(4)));
    }

    pub fn active_toast(&self) -> Option<&str> {
        self.toast
            .as_ref()
            .filter(|(_, until)| Instant::now() < *until)
            .map(|(s, _)| s.as_str())
    }

    pub fn push_log(&mut self, line: impl Into<String>) {
        if self.logs.len() >= MAX_TUI_LOGS {
            self.logs.pop_front();
        }
        self.logs.push_back(line.into());
    }

    pub fn is_typing(&self) -> bool {
        !matches!(self.modal, Modal::None | Modal::Help)
            || (self.tab == Tab::Chats && self.chat_input_active)
            || (self.tab == Tab::Nodes && self.node_search_active)
            || (self.tab == Tab::Console && self.console_input_active)
    }

    pub fn conversations(&self) -> Vec<ConversationItem> {
        let mut items = Vec::new();
        for ch in &self.snapshot.channels {
            let conv_id = channel_conversation(ch.index);
            let unread = self.snapshot.unread.get(&conv_id).copied().unwrap_or(0);
            let last_preview = self
                .snapshot
                .messages
                .get(&conv_id)
                .and_then(|v| v.last())
                .map(|m| m.text.clone())
                .unwrap_or_default();
            items.push(ConversationItem::Channel {
                index: ch.index,
                name: ch.name.clone(),
                conv_id,
                unread,
                last_preview,
            });
        }

        let mut directs: Vec<(i64, ConversationItem)> = self
            .snapshot
            .contacts
            .iter()
            .filter(|c| matches!(c.kind, ADV_TYPE_CHAT | ADV_TYPE_ROOM) || self.snapshot.messages.contains_key(&contact_conversation(&c.public_key)))
            .map(|c| {
                let conv_id = contact_conversation(&c.public_key);
                let unread = self.snapshot.unread.get(&conv_id).copied().unwrap_or(0);
                let last_msg = self.snapshot.messages.get(&conv_id).and_then(|v| v.last());
                let sort_ts = last_msg.map(|m| m.received_at).unwrap_or(0);
                let last_preview = last_msg.map(|m| m.text.clone()).unwrap_or_default();
                (
                    sort_ts,
                    ConversationItem::Direct {
                        key_hex: c.public_key.clone(),
                        name: c.name.clone(),
                        conv_id,
                        unread,
                        last_preview,
                    },
                )
            })
            .collect();
        directs.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.title().cmp(&b.1.title())));
        items.extend(directs.into_iter().map(|(_, item)| item));
        items
    }

    pub fn selected_conversation(&self) -> Option<ConversationItem> {
        let list = self.conversations();
        if list.is_empty() {
            return None;
        }
        let idx = self.chat_selected.min(list.len() - 1);
        Some(list[idx].clone())
    }

    pub fn filtered_nodes(&self) -> Vec<&ContactRecord> {
        let q = self.node_search.trim().to_lowercase();
        let mut nodes: Vec<&ContactRecord> = self
            .snapshot
            .contacts
            .iter()
            .filter(|c| {
                q.is_empty()
                    || c.name.to_lowercase().contains(&q)
                    || c.public_key.to_ascii_lowercase().contains(&q)
            })
            .collect();
        nodes.sort_by(|a, b| {
            let a_rep = a.kind == ADV_TYPE_REPEATER;
            let b_rep = b.kind == ADV_TYPE_REPEATER;
            b_rep.cmp(&a_rep).then_with(|| a.name.cmp(&b.name))
        });
        nodes
    }

    pub fn selected_node(&self) -> Option<ContactRecord> {
        let list = self.filtered_nodes();
        if list.is_empty() {
            return None;
        }
        let idx = self.node_selected.min(list.len() - 1);
        Some(list[idx].clone())
    }

    pub fn connect_rows(&self) -> Vec<ConnectRow> {
        let mut rows = vec![ConnectRow::Demo, ConnectRow::Tcp];
        for p in &self.serial_ports {
            rows.push(ConnectRow::Serial(p.clone()));
        }
        for d in &self.ble_devices {
            rows.push(ConnectRow::Ble(d.clone()));
        }
        rows
    }

    pub fn console_suggestions(&self) -> Suggestions {
        let (target, ctx) = match &self.console_target {
            ConsoleTarget::OwnRadio => (
                CliTarget::Radio,
                CliContext {
                    mcrs: self.snapshot.mcrs.clone(),
                    is_rs: self.snapshot.mcrs.is_some(),
                },
            ),
            ConsoleTarget::Node { key_hex, .. } => {
                let mcrs = self.snapshot.node_mcrs.get(key_hex).map(|r| {
                    meshcore_protocol::mcrs::McrsInfo {
                        version: r.version,
                        board: r.board,
                        role: r.role,
                        counter: r.counter,
                        caps: r.caps,
                        product_version: r.product_version.clone(),
                        features: Vec::new(),
                    }
                });
                let is_rs = mcrs.is_some();
                (CliTarget::Node, CliContext { mcrs, is_rs })
            }
        };
        suggest(&self.console_input, target, 6, Some(&ctx))
    }

    pub fn refresh_serial_ports(&mut self) {
        self.serial_ports = serial::list_serial_ports();
        self.set_toast(format!("Found {} serial port(s)", self.serial_ports.len()));
    }

    pub fn start_ble_scan(&mut self) {
        if self.ble_scanning {
            return;
        }
        self.ble_scanning = true;
        self.set_toast("Scanning Bluetooth LE (5s)...");
        let tx = self.bg_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-tui-ble-scan".into())
            .spawn(move || {
                let res = ble::scan(5_000);
                let _ = tx.send(BgEvent::BleScanDone(res));
            })
            .ok();
    }

    pub fn start_ble_pair(&mut self, address: String) {
        self.set_toast(format!("Pairing with {address}..."));
        let tx = self.bg_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-tui-ble-pair".into())
            .spawn(move || {
                let result = ble::begin_pair(address.clone());
                let _ = tx.send(BgEvent::BlePairStarted { address, result });
            })
            .ok();
    }

    pub fn submit_ble_pin(&mut self, address: String, pin: String) {
        self.set_toast(format!("Submitting PIN for {address}..."));
        let tx = self.bg_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-tui-ble-pin".into())
            .spawn(move || {
                let result = ble::submit_pin(address.clone(), pin);
                let _ = tx.send(BgEvent::BlePairFinished { address, result });
            })
            .ok();
    }

    pub fn connect_tcp_str(&mut self, raw: &str, rt: &RuntimeHandle) {
        match parse_tcp_addr(raw) {
            Ok((host, port)) => {
                self.cfg.default_tcp_host = host.clone();
                self.cfg.default_tcp_port = port;
                rt.send(RuntimeCmd::Connect(TransportTarget::Tcp { host, port }));
                self.set_toast(format!("Connecting to tcp:{raw}..."));
            }
            Err(err) => {
                self.set_toast(format!("TCP error: {err}"));
            }
        }
    }

    pub fn apply_runtime_event(&mut self, ev: RuntimeEvent, rt: &RuntimeHandle) {
        match ev {
            RuntimeEvent::Connecting { target } => {
                self.connecting_target = Some(target.clone());
                self.last_error = None;
                self.set_toast(format!("Connecting to {target}..."));
            }
            RuntimeEvent::Connected { label, .. } => {
                self.connected_label = Some(label.clone());
                self.connecting_target = None;
                self.last_error = None;
                self.set_toast(format!("Connected: {label}"));
                if self.tab == Tab::Connect {
                    self.tab = Tab::Chats;
                }
            }
            RuntimeEvent::Disconnected { reason } => {
                self.connected_label = None;
                self.connecting_target = None;
                if let Some(r) = reason {
                    self.set_toast(format!("Disconnected: {r}"));
                }
            }
            RuntimeEvent::Error(err) => {
                self.last_error = Some(err.clone());
                self.connecting_target = None;
                self.push_log(format!("ERROR: {err}"));
                self.set_toast(format!("Error: {err}"));
            }
            RuntimeEvent::Snapshot(snap) => {
                let was_ready = self.snapshot.status == SessionStatus::Ready;
                self.snapshot = *snap;
                let convs = self.conversations();
                if !convs.is_empty() && self.chat_selected >= convs.len() {
                    self.chat_selected = convs.len() - 1;
                }
                if !was_ready && self.snapshot.status == SessionStatus::Ready {
                    if let Some(first) = convs.first() {
                        rt.send(RuntimeCmd::Focus(Some(first.conv_id().to_string())));
                    }
                }
            }
            RuntimeEvent::MessageAdded(m) => {
                if self.tab == Tab::Chats {
                    if let Some(sel) = self.selected_conversation() {
                        if sel.conv_id() == m.conversation {
                            rt.send(RuntimeCmd::MarkRead(m.conversation));
                        }
                    }
                }
            }
            RuntimeEvent::MessageUpdated(_) => {}
            RuntimeEvent::Log(line) => self.push_log(line),
            RuntimeEvent::RoutingSnapshot(_)
            | RuntimeEvent::RecordedFrames(_)
            | RuntimeEvent::Alerts(_)
            | RuntimeEvent::SurveyAskResult { .. }
            | RuntimeEvent::SurveyCheckResult { .. } => {}
        }
    }

    pub fn apply_bg_event(&mut self, ev: BgEvent, rt: &RuntimeHandle) {
        match ev {
            BgEvent::BleScanDone(Ok(devices)) => {
                self.ble_scanning = false;
                let count = devices.len();
                self.ble_devices = devices;
                self.set_toast(format!("BLE scan done: {count} radio(s)"));
            }
            BgEvent::BleScanDone(Err(err)) => {
                self.ble_scanning = false;
                self.push_log(format!("BLE scan error: {err}"));
                self.set_toast(format!("BLE scan failed: {err}"));
            }
            BgEvent::BlePairStarted { address, result } => match result {
                Ok(BlePairStart::Paired { name }) => {
                    self.set_toast(format!("Paired with {name}; connecting..."));
                    rt.send(RuntimeCmd::Connect(TransportTarget::Ble {
                        address,
                        name: Some(name),
                    }));
                }
                Ok(BlePairStart::Pin { name }) => {
                    self.modal = Modal::BlePin {
                        address,
                        name,
                        pin: String::new(),
                    };
                }
                Err(err) => {
                    self.push_log(format!("BLE pair error: {err}"));
                    self.set_toast(format!("Pair failed: {err}"));
                }
            },
            BgEvent::BlePairFinished { address, result } => match result {
                Ok(name) => {
                    self.set_toast(format!("Paired with {name}; connecting..."));
                    rt.send(RuntimeCmd::Connect(TransportTarget::Ble {
                        address,
                        name: Some(name),
                    }));
                }
                Err(err) => {
                    self.push_log(format!("BLE PIN error: {err}"));
                    self.set_toast(format!("PIN failed: {err}"));
                }
            },
        }
    }
}
