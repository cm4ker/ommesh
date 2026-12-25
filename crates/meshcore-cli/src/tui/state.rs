//! TUI application state, 7-tab navigation, desktop-parity models, and background task results.

use std::collections::{BTreeMap, VecDeque};
use std::sync::mpsc::{self, Receiver, Sender};
use std::time::{Duration, Instant};

use meshcore_domain::cli::{suggest, CliContext, CliTarget, Suggestions};
use meshcore_domain::routing::{candidates_of_hash, RoutingContact, RoutingUiSnapshot};
use meshcore_protocol::codes::{
    ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM, CONTACT_FLAG_FAVOURITE, OUT_PATH_UNKNOWN,
};
use meshcore_protocol::mcrs::{
    is_meshcore_rs_version, parse_catchup_status, parse_spooler_acl, parse_spooler_stats,
    CatchupStatus, SpoolerStats, FEAT_SPOOLER,
};
use meshcore_session::session::AlertStatus;
use meshcore_session::{
    channel_conversation, contact_conversation, ContactRecord, MessageRecord, RecordedFrameRecord,
    SessionSnapshot, SessionStatus,
};
use meshcore_transport::ble::{self, BleDevice, BlePairStart};
use meshcore_transport::serial::{self, SerialJournal, SerialOptions, SerialPortEntry};
use meshcore_transport::{parse_tcp_addr, TransportTarget};

use crate::runtime::{now_ms, RuntimeCmd, RuntimeEvent, RuntimeHandle};
use crate::storage::{self, CliConfig, SavedRadio};
use crate::tools::backup::{BackupFile, BackupPreview, HistoryExportFormat};
use crate::tools::rf::{
    check_message_budget, radio_shape_from_self, ComposerTarget, LookalikeLevel,
    MessageBudgetCheck,
};
use crate::tools::tidy::{filter_and_sort_contacts, ContactQuery, FilteredContacts};

const MAX_TUI_LOGS: usize = 500;
const MAX_JOURNAL_LINES: usize = 400;

/// Standard quick reactions matching desktop `Reactions.tsx`.
pub const QUICK_REACTIONS: &[&str] = &["👍", "❤️", "😂", "🔥", "👀", "✅"];

/// Cleanup day thresholds cycled inside the Memory Tidy modal.
pub const TUI_TIDY_DAYS: &[u32] = &[7, 14, 30, 60, 90];

/// Silent node hiding thresholds cycled on the Mesh filter bar (`None` = Off).
pub const MESH_SILENT_OPTIONS: &[Option<u32>] = &[None, Some(7), Some(30), Some(90)];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Tab {
    Chats,
    Mesh,
    Console,
    Radio,
    Air,
    Connect,
    Logs,
}

impl Tab {
    pub const ALL: &'static [Self] = &[
        Self::Chats,
        Self::Mesh,
        Self::Console,
        Self::Radio,
        Self::Air,
        Self::Connect,
        Self::Logs,
    ];

    pub fn title(self) -> &'static str {
        match self {
            Self::Chats => "1:Chats",
            Self::Mesh => "2:Mesh",
            Self::Console => "3:Console",
            Self::Radio => "4:Radio",
            Self::Air => "5:Air",
            Self::Connect => "6:Connect",
            Self::Logs => "7:Logs",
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

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MeshSubView {
    Overview,
    RoutePing,
    Neighbours,
    StatsSensors,
    AccessInfo,
    Archive,
}

impl MeshSubView {
    pub const ALL: &'static [Self] = &[
        Self::Overview,
        Self::RoutePing,
        Self::Neighbours,
        Self::StatsSensors,
        Self::AccessInfo,
        Self::Archive,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Self::Overview => "Overview",
            Self::RoutePing => "Route & Ping",
            Self::Neighbours => "Neighbours",
            Self::StatsSensors => "Stats & Sensors",
            Self::AccessInfo => "Access & Info",
            Self::Archive => "Archive",
        }
    }

    pub fn next(self) -> Self {
        let idx = Self::ALL.iter().position(|&v| v == self).unwrap_or(0);
        Self::ALL[(idx + 1) % Self::ALL.len()]
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AirSubView {
    Packets,
    Frames,
}

impl AirSubView {
    pub fn toggle(self) -> Self {
        match self {
            Self::Packets => Self::Frames,
            Self::Frames => Self::Packets,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RadioMenuItem {
    // Identity
    RadioName,
    LatLon,
    OwnShareUri,
    SyncClock,
    SyncTimeZone,
    // LoRa RF
    ApplyPreset,
    CustomRf,
    TxPower,
    PathHashMode,
    SendTries,
    BatteryChemistry,
    // Network & Regions
    WifiRefresh,
    WifiToggle,
    WifiNetwork,
    FloodScope,
    RegionSurvey,
    // Radio Management
    AutoAddConfig,
    TuningParams,
    CustomVars,
    OwnStatsTelemetry,
    CompanionAlerts,
    // Security & Data
    SetBlePin,
    ExportPrivateKey,
    ExportBackup,
    RestoreBackup,
    ExportHistory,
    // Power
    RebootRadio,
    PowerOff,
    FactoryReset,
}

impl RadioMenuItem {
    pub const ALL: &'static [Self] = &[
        Self::RadioName,
        Self::LatLon,
        Self::OwnShareUri,
        Self::SyncClock,
        Self::SyncTimeZone,
        Self::ApplyPreset,
        Self::CustomRf,
        Self::TxPower,
        Self::PathHashMode,
        Self::SendTries,
        Self::BatteryChemistry,
        Self::WifiRefresh,
        Self::WifiToggle,
        Self::WifiNetwork,
        Self::FloodScope,
        Self::RegionSurvey,
        Self::AutoAddConfig,
        Self::TuningParams,
        Self::CustomVars,
        Self::OwnStatsTelemetry,
        Self::CompanionAlerts,
        Self::SetBlePin,
        Self::ExportPrivateKey,
        Self::ExportBackup,
        Self::RestoreBackup,
        Self::ExportHistory,
        Self::RebootRadio,
        Self::PowerOff,
        Self::FactoryReset,
    ];

    pub fn category(self) -> &'static str {
        match self {
            Self::RadioName
            | Self::LatLon
            | Self::OwnShareUri
            | Self::SyncClock
            | Self::SyncTimeZone => "Identity",
            Self::ApplyPreset
            | Self::CustomRf
            | Self::TxPower
            | Self::PathHashMode
            | Self::SendTries
            | Self::BatteryChemistry => "LoRa RF",
            Self::WifiRefresh
            | Self::WifiToggle
            | Self::WifiNetwork
            | Self::FloodScope
            | Self::RegionSurvey => "Network & Regions",
            Self::AutoAddConfig
            | Self::TuningParams
            | Self::CustomVars
            | Self::OwnStatsTelemetry
            | Self::CompanionAlerts => "Radio Management",
            Self::SetBlePin
            | Self::ExportPrivateKey
            | Self::ExportBackup
            | Self::RestoreBackup
            | Self::ExportHistory => "Security & Data",
            Self::RebootRadio | Self::PowerOff | Self::FactoryReset => "Power",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::RadioName => "Radio Name",
            Self::LatLon => "Location (Lat / Lon)",
            Self::OwnShareUri => "Own meshcore:// URI",
            Self::SyncClock => "Sync Radio Clock",
            Self::SyncTimeZone => "Sync Local Time Zone",
            Self::ApplyPreset => "LoRa Preset",
            Self::CustomRf => "Custom RF Parameters",
            Self::TxPower => "TX Power (dBm)",
            Self::PathHashMode => "Path Hash Mode",
            Self::SendTries => "Message Send Tries",
            Self::BatteryChemistry => "Battery Chemistry",
            Self::WifiRefresh => "Wi-Fi Refresh Status",
            Self::WifiToggle => "Wi-Fi Radio Enabled",
            Self::WifiNetwork => "Wi-Fi SSID & Password",
            Self::FloodScope => "Default Flood Scope",
            Self::RegionSurvey => "Region Survey",
            Self::AutoAddConfig => "Auto-Add Contacts Config",
            Self::TuningParams => "Tuning Params (RX/Airtime)",
            Self::CustomVars => "Custom Variables",
            Self::OwnStatsTelemetry => "Own Stats & Telemetry",
            Self::CompanionAlerts => "Companion Alerts (MCEP v4)",
            Self::SetBlePin => "Set BLE Pairing PIN",
            Self::ExportPrivateKey => "Export Private Key",
            Self::ExportBackup => "Export Backup JSON",
            Self::RestoreBackup => "Restore Backup JSON",
            Self::ExportHistory => "Export Chat History",
            Self::RebootRadio => "Reboot Radio",
            Self::PowerOff => "Power Off Radio",
            Self::FactoryReset => "Factory Reset Radio",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ConversationItem {
    Channel {
        index: u8,
        name: String,
        conv_id: String,
        unread: u32,
        unread_reactions: u32,
        pinned: bool,
        last_preview: String,
    },
    Direct {
        key_hex: String,
        name: String,
        kind: u8,
        out_path_len: u8,
        conv_id: String,
        unread: u32,
        unread_reactions: u32,
        pinned: bool,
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

    pub fn unread_reactions(&self) -> u32 {
        match self {
            Self::Channel {
                unread_reactions, ..
            }
            | Self::Direct {
                unread_reactions, ..
            } => *unread_reactions,
        }
    }

    pub fn pinned(&self) -> bool {
        match self {
            Self::Channel { pinned, .. } | Self::Direct { pinned, .. } => *pinned,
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
    Saved(SavedRadio),
    Demo,
    Tcp,
    Serial(SerialPortEntry),
    Ble(BleDevice),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NewChatMode {
    PasteShare,
    HashtagChannel,
    PrivateChannel,
}

impl NewChatMode {
    pub fn next(self) -> Self {
        match self {
            Self::PasteShare => Self::HashtagChannel,
            Self::HashtagChannel => Self::PrivateChannel,
            Self::PrivateChannel => Self::PasteShare,
        }
    }

    pub fn prev(self) -> Self {
        match self {
            Self::PasteShare => Self::PrivateChannel,
            Self::HashtagChannel => Self::PasteShare,
            Self::PrivateChannel => Self::HashtagChannel,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::PasteShare => "Paste Key / URI",
            Self::HashtagChannel => "#Hashtag Channel",
            Self::PrivateChannel => "Private Channel",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RadioEditKind {
    RadioName,
    LatLon,
    CustomRf,
    TxPower,
    WifiNetwork,
    FloodScope,
    AutoAddConfig,
    TuningParams,
    CustomVar,
    BlePin,
    RestoreBackupPath,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ConfirmAction {
    DangerousCli {
        target: ConsoleTarget,
        command: String,
    },
    RebootRadio,
    PowerOff,
    FactoryReset,
    DeleteMessage {
        conversation: String,
        message_id: String,
    },
    ClearConversation {
        conversation: String,
    },
    DeleteChannel {
        index: u8,
    },
    TidyRemoveAll {
        keys: Vec<String>,
    },
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum PaletteAction {
    SwitchTab(Tab),
    OpenChat(String),
    InspectNode(String),
    NewChat,
    WhoHears,
    OpenTidy,
    AdvertNearby,
    AdvertFlood,
    ScanBle,
    RefreshSerial,
    RefreshContacts,
    Resync,
    ExportBackup,
    ExportHistoryMarkdown,
    ToggleFrameRecording,
    RefreshOwnStats,
    Disconnect,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PaletteEntry {
    pub category: &'static str,
    pub label: String,
    pub detail: String,
    pub action: PaletteAction,
}

#[derive(Clone, Debug)]
pub enum Modal {
    None,
    Help,
    CommandPalette {
        query: String,
        selected: usize,
    },
    TcpInput {
        value: String,
    },
    NodeLogin {
        key_hex: String,
        name: String,
        password: String,
        relearn_flood: bool,
    },
    BlePin {
        address: String,
        name: String,
        pin: String,
    },
    SerialSettings {
        port_name: String,
        baud_idx: usize,
        custom_baud: String,
        editing_custom: bool,
        lines_idx: usize,
        field: usize,
        error: Option<String>,
    },
    PortJournal {
        port_name: String,
        options: SerialOptions,
        input: String,
        input_active: bool,
        dtr: bool,
        rts: bool,
        lines: VecDeque<String>,
        scroll_from_bottom: u16,
        filter: String,
        editing_filter: bool,
        status: String,
    },
    MessageDetails {
        conversation: String,
        message_id: String,
    },
    ReactionPicker {
        conversation: String,
        message_id: String,
        selected: usize,
    },
    NewChat {
        mode: NewChatMode,
        field: usize,
        input1: String,
        input2: String,
        error: Option<String>,
    },
    ChannelInfo {
        index: u8,
        name: String,
        secret: String,
        region: String,
        editing_region: bool,
    },
    WhoHears {
        selected: usize,
        survey_active: bool,
    },
    Tidy {
        days_idx: usize,
        selected: usize,
        view_removed: bool,
    },
    Los {
        target_name: String,
        target_key: String,
        from_lat: f64,
        from_lon: f64,
        to_lat: f64,
        to_lon: f64,
        from_h_m: f64,
        to_h_m: f64,
        freq_mhz: f64,
        focus_from_h: bool,
    },
    RenameContact {
        key_hex: String,
        current_name: String,
        value: String,
        error: Option<String>,
    },
    ShareContact {
        name: String,
        key_hex: String,
        uri: String,
    },
    RadioEdit {
        kind: RadioEditKind,
        title: String,
        hint: String,
        labels: Vec<String>,
        inputs: Vec<String>,
        field: usize,
        error: Option<String>,
    },
    BackupRestorePreview {
        path: String,
        backup: Box<BackupFile>,
        preview: Box<BackupPreview>,
    },
    PrivateKeyView {
        revealed: bool,
    },
    OwnUriView {
        uri: String,
    },
    Confirm {
        title: String,
        message: String,
        danger: bool,
        action: ConfirmAction,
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
    pub persist: bool,
    /// When `false` (in unit tests), hardware BLE/Serial background threads are not spawned.
    pub hardware_io_enabled: bool,
    pub tab: Tab,
    pub should_quit: bool,

    // Connection / session state
    pub snapshot: SessionSnapshot,
    pub routing_snapshot: RoutingUiSnapshot,
    pub alerts: AlertStatus,
    pub recorded_frames: Vec<RecordedFrameRecord>,
    pub recording_frames: bool,
    pub connected_label: Option<String>,
    pub connecting_target: Option<TransportTarget>,
    pub last_error: Option<String>,

    // 1:Chats state
    pub chat_selected: usize,
    pub chat_search: String,
    pub chat_search_active: bool,
    pub chat_input: String,
    pub chat_input_active: bool,
    pub chat_scroll_from_bottom: u16,
    pub chat_msg_selected: Option<usize>,
    pub chat_flood_next: bool,

    // 2:Mesh state
    pub mesh_selected: usize,
    pub mesh_search_active: bool,
    pub mesh_query: ContactQuery,
    pub mesh_spoolers_only: bool,
    pub mesh_subview: MeshSubView,
    pub mesh_detail_scroll: u16,

    // Unified Repeater · Spooler (`MCSP` v2.1) live TUI caches
    pub spooler_stats: BTreeMap<String, SpoolerStats>,
    pub spooler_acl: BTreeMap<String, Vec<String>>,
    pub catchup_status: Option<CatchupStatus>,
    pub catchup_peer_name: Option<String>,

    // 3:Console state
    pub console_target: ConsoleTarget,
    pub console_input: String,
    pub console_input_active: bool,
    pub console_history: Vec<String>,
    pub console_hist_pos: Option<usize>,
    pub console_scroll_from_bottom: u16,

    // 4:Radio state
    pub radio_selected: usize,
    pub radio_preset_idx: usize,
    pub history_format: HistoryExportFormat,

    // 5:Air state
    pub air_subview: AirSubView,
    pub air_scroll_from_bottom: u16,

    // 6:Connect state
    pub serial_ports: Vec<SerialPortEntry>,
    pub ble_devices: Vec<BleDevice>,
    pub ble_scanning: bool,
    pub connect_selected: usize,
    pub connect_auto_scanned: bool,
    pub active_journal: Option<SerialJournal>,

    // 7:Logs state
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
    pub fn new(cfg: CliConfig, has_initial_target: bool, persist: bool) -> Self {
        Self::new_inner(cfg, has_initial_target, persist, true)
    }

    #[cfg(test)]
    pub fn new_for_test(cfg: CliConfig, has_initial_target: bool) -> Self {
        Self::new_inner(cfg, has_initial_target, false, false)
    }

    fn new_inner(
        cfg: CliConfig,
        has_initial_target: bool,
        persist: bool,
        hardware_io_enabled: bool,
    ) -> Self {
        let (bg_tx, bg_rx) = mpsc::channel();
        let serial_ports = if hardware_io_enabled {
            serial::list_serial_ports()
        } else {
            Vec::new()
        };
        let mut mesh_query = ContactQuery::default();
        mesh_query.favourites_first = true;

        Self {
            cfg,
            persist,
            hardware_io_enabled,
            tab: if has_initial_target {
                Tab::Chats
            } else {
                Tab::Connect
            },
            should_quit: false,
            snapshot: SessionSnapshot::default(),
            routing_snapshot: RoutingUiSnapshot::default(),
            alerts: AlertStatus::default(),
            recorded_frames: Vec::new(),
            recording_frames: false,
            connected_label: None,
            connecting_target: None,
            last_error: None,
            chat_selected: 0,
            chat_search: String::new(),
            chat_search_active: false,
            chat_input: String::new(),
            chat_input_active: false,
            chat_scroll_from_bottom: 0,
            chat_msg_selected: None,
            chat_flood_next: false,
            mesh_selected: 0,
            mesh_search_active: false,
            mesh_query,
            mesh_spoolers_only: false,
            mesh_subview: MeshSubView::Overview,
            mesh_detail_scroll: 0,
            spooler_stats: BTreeMap::new(),
            spooler_acl: BTreeMap::new(),
            catchup_status: None,
            catchup_peer_name: None,
            console_target: ConsoleTarget::OwnRadio,
            console_input: String::new(),
            console_input_active: false,
            console_history: Vec::new(),
            console_hist_pos: None,
            console_scroll_from_bottom: 0,
            radio_selected: 0,
            radio_preset_idx: 0,
            history_format: HistoryExportFormat::Markdown,
            air_subview: AirSubView::Packets,
            air_scroll_from_bottom: 0,
            serial_ports,
            ble_devices: Vec::new(),
            ble_scanning: false,
            connect_selected: 0,
            connect_auto_scanned: false,
            active_journal: None,
            logs: VecDeque::with_capacity(MAX_TUI_LOGS),
            logs_scroll_from_bottom: 0,
            modal: Modal::None,
            toast: None,
            bg_tx,
            bg_rx,
        }
    }

    pub fn save_cfg(&mut self) {
        if !self.persist {
            return;
        }
        if let Err(err) = storage::save_config(&self.cfg) {
            self.push_log(format!("config save error: {err}"));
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

    pub fn is_disconnected(&self) -> bool {
        self.snapshot.status == SessionStatus::Disconnected
            && self.connecting_target.is_none()
            && self.connected_label.is_none()
    }

    pub fn is_typing(&self) -> bool {
        !matches!(self.modal, Modal::None | Modal::Help)
            || (self.tab == Tab::Chats && (self.chat_input_active || self.chat_search_active))
            || (self.tab == Tab::Mesh && self.mesh_search_active)
            || (self.tab == Tab::Console && self.console_input_active)
    }

    pub fn total_unread(&self) -> u32 {
        let msgs: u32 = self.snapshot.unread.values().sum();
        let rx: u32 = self.snapshot.unread_reaction_counts.values().sum();
        msgs.saturating_add(rx)
    }

    /// Triggers automatic BLE scan + USB Serial port refresh when entering `6:Connect`
    /// while disconnected (matching desktop `ConnectView` auto-scan behavior).
    pub fn maybe_auto_scan_connect(&mut self) {
        if self.tab == Tab::Connect && self.is_disconnected() && !self.connect_auto_scanned {
            self.connect_auto_scanned = true;
            if self.hardware_io_enabled {
                self.serial_ports = serial::list_serial_ports();
            }
            self.start_ble_scan();
        }
    }

    /// Drains live incoming lines from an active Port Journal modal, if open.
    pub fn drain_journal_lines(&mut self) {
        let Some(journal) = &self.active_journal else {
            return;
        };
        let mut received = Vec::new();
        while let Ok(line) = journal.lines.try_recv() {
            received.push(line);
            if received.len() >= 128 {
                break;
            }
        }
        if received.is_empty() {
            return;
        }
        if let Modal::PortJournal { lines, .. } = &mut self.modal {
            for line in received {
                if lines.len() >= MAX_JOURNAL_LINES {
                    lines.pop_front();
                }
                lines.push_back(line);
            }
        }
    }

    pub fn close_active_journal(&mut self) {
        if let Some(j) = self.active_journal.take() {
            j.close();
        }
    }

    // ---- 1:Chats helpers ----

    pub fn conversations(&self) -> Vec<ConversationItem> {
        let q = self.chat_search.trim().to_lowercase();
        let mut pinned_items = Vec::new();
        let mut normal_channels = Vec::new();
        let mut normal_directs: Vec<(i64, ConversationItem)> = Vec::new();

        for ch in &self.snapshot.channels {
            let conv_id = channel_conversation(ch.index);
            if !q.is_empty() && !ch.name.to_lowercase().contains(&q) {
                continue;
            }
            let unread = self.snapshot.unread.get(&conv_id).copied().unwrap_or(0);
            let unread_reactions = self
                .snapshot
                .unread_reaction_counts
                .get(&conv_id)
                .copied()
                .unwrap_or(0);
            let pinned = self.cfg.is_pinned(&conv_id);
            let last_preview = self
                .snapshot
                .messages
                .get(&conv_id)
                .and_then(|v| v.last())
                .map(|m| m.text.clone())
                .unwrap_or_default();
            let item = ConversationItem::Channel {
                index: ch.index,
                name: ch.name.clone(),
                conv_id,
                unread,
                unread_reactions,
                pinned,
                last_preview,
            };
            if pinned {
                pinned_items.push(item);
            } else {
                normal_channels.push(item);
            }
        }

        for c in &self.snapshot.contacts {
            let conv_id = contact_conversation(&c.public_key);
            let has_msgs = self
                .snapshot
                .messages
                .get(&conv_id)
                .is_some_and(|v| !v.is_empty());
            if !matches!(c.kind, ADV_TYPE_CHAT | ADV_TYPE_ROOM) && !has_msgs {
                continue;
            }
            if !q.is_empty()
                && !c.name.to_lowercase().contains(&q)
                && !c.public_key.to_ascii_lowercase().contains(&q)
            {
                continue;
            }
            let unread = self.snapshot.unread.get(&conv_id).copied().unwrap_or(0);
            let unread_reactions = self
                .snapshot
                .unread_reaction_counts
                .get(&conv_id)
                .copied()
                .unwrap_or(0);
            let pinned = self.cfg.is_pinned(&conv_id);
            let last_msg = self.snapshot.messages.get(&conv_id).and_then(|v| v.last());
            let sort_ts = last_msg.map(|m| m.received_at).unwrap_or(0);
            let last_preview = last_msg.map(|m| m.text.clone()).unwrap_or_default();
            let item = ConversationItem::Direct {
                key_hex: c.public_key.clone(),
                name: c.name.clone(),
                kind: c.kind,
                out_path_len: c.out_path_len,
                conv_id,
                unread,
                unread_reactions,
                pinned,
                last_preview,
            };
            if pinned {
                pinned_items.push(item);
            } else {
                normal_directs.push((sort_ts, item));
            }
        }

        normal_directs.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.title().cmp(&b.1.title())));
        let mut items = Vec::with_capacity(
            pinned_items.len() + normal_channels.len() + normal_directs.len(),
        );
        items.extend(pinned_items);
        items.extend(normal_channels);
        items.extend(normal_directs.into_iter().map(|(_, it)| it));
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

    pub fn current_chat_messages(&self) -> &[MessageRecord] {
        let Some(sel) = self.selected_conversation() else {
            return &[];
        };
        self.snapshot
            .messages
            .get(sel.conv_id())
            .map(Vec::as_slice)
            .unwrap_or(&[])
    }

    pub fn selected_chat_message(&self) -> Option<(String, MessageRecord)> {
        let sel = self.selected_conversation()?;
        let msgs = self.snapshot.messages.get(sel.conv_id())?;
        if msgs.is_empty() {
            return None;
        }
        let idx = self
            .chat_msg_selected
            .unwrap_or(msgs.len() - 1)
            .min(msgs.len() - 1);
        Some((sel.conv_id().to_string(), msgs[idx].clone()))
    }

    pub fn composer_budget(&self) -> Option<MessageBudgetCheck> {
        let sel = self.selected_conversation()?;
        let radio = self.snapshot.self_info.as_ref().map(radio_shape_from_self);
        let sender_name = self.snapshot.self_info.as_ref().map(|s| s.name.as_str());
        let (target, out_path_len) = match &sel {
            ConversationItem::Channel { .. } => (ComposerTarget::Channel, None),
            ConversationItem::Direct {
                kind, out_path_len, ..
            } => {
                let t = if *kind == ADV_TYPE_ROOM {
                    ComposerTarget::Room
                } else {
                    ComposerTarget::Direct
                };
                let hops = if self.chat_flood_next {
                    OUT_PATH_UNKNOWN
                } else {
                    *out_path_len
                };
                (t, Some(hops))
            }
        };
        Some(check_message_budget(
            &self.chat_input,
            target,
            sender_name,
            out_path_len,
            LookalikeLevel::Off,
            radio,
        ))
    }

    pub fn find_message(&self, conversation: &str, message_id: &str) -> Option<&MessageRecord> {
        self.snapshot
            .messages
            .get(conversation)?
            .iter()
            .find(|m| m.id == message_id)
    }

    // ---- 2:Mesh helpers ----

    /// True when a repeater advertises MCEP `FEAT_SPOOLER` (`0x18`) or reported active/pending archive stats.
    pub fn is_node_spooler(&self, key_hex: &str) -> bool {
        let is_repeater = self
            .snapshot
            .contacts
            .iter()
            .any(|c| c.public_key.eq_ignore_ascii_case(key_hex) && c.kind == ADV_TYPE_REPEATER);
        if !is_repeater {
            return false;
        }
        if self
            .snapshot
            .node_mcrs
            .get(key_hex)
            .is_some_and(|m| m.features.iter().any(|f| f.id == FEAT_SPOOLER && f.version >= 1))
        {
            return true;
        }
        self.spooler_stats
            .get(key_hex)
            .is_some_and(|s| s.enabled || s.needs_format)
    }

    pub fn filtered_mesh(&self) -> FilteredContacts {
        let now_secs = (now_ms() / 1000).max(0) as u32;
        let mut res = filter_and_sort_contacts(&self.snapshot, &self.mesh_query, &[], now_secs);
        if self.mesh_spoolers_only {
            let mut kept = Vec::new();
            let mut kept_idx = Vec::new();
            for (c, idx) in res.contacts.into_iter().zip(res.indices.into_iter()) {
                if self.is_node_spooler(&c.public_key) {
                    kept.push(c);
                    kept_idx.push(idx);
                }
            }
            res.contacts = kept;
            res.indices = kept_idx;
        }
        res
    }

    pub fn selected_node(&self) -> Option<ContactRecord> {
        let res = self.filtered_mesh();
        if res.contacts.is_empty() {
            return None;
        }
        let idx = self.mesh_selected.min(res.contacts.len() - 1);
        Some(res.contacts[idx].clone())
    }

    pub fn routing_contacts(&self) -> Vec<RoutingContact> {
        self.snapshot
            .contacts
            .iter()
            .map(|c| RoutingContact {
                public_key: c.public_key.clone(),
                name: c.name.clone(),
                node_type: c.kind,
                out_path_len: i32::from(c.out_path_len),
                out_path: c.out_path.clone(),
                path_since: c.path_since,
                lat: c.lat,
                lon: c.lon,
                last_advert: c.last_advert,
            })
            .collect()
    }

    pub fn resolve_hash_label(&self, hash: &str, exclude_key: Option<&str>) -> String {
        let rc = self.routing_contacts();
        let cands = candidates_of_hash(hash, &rc, exclude_key);
        match cands.len() {
            0 => hash.to_string(),
            1 => {
                let n = cands[0].name.trim();
                if n.is_empty() {
                    hash.to_string()
                } else {
                    format!("{n}({hash})")
                }
            }
            n => format!("{hash}[{n} matches]"),
        }
    }

    pub fn contact_name_by_key(&self, key_hex: &str) -> Option<&str> {
        let k = key_hex.to_ascii_lowercase();
        self.snapshot
            .contacts
            .iter()
            .find(|c| {
                let ck = c.public_key.to_ascii_lowercase();
                ck == k || ck.starts_with(&k)
            })
            .map(|c| c.name.as_str())
            .filter(|n| !n.is_empty())
    }

    pub fn is_contact_favourite(c: &ContactRecord) -> bool {
        (c.flags & CONTACT_FLAG_FAVOURITE) != 0
    }

    pub fn is_contact_flood_pinned(&self, key_hex: &str) -> bool {
        self.snapshot
            .routing
            .contacts
            .get(&key_hex.to_ascii_lowercase())
            .is_some_and(|p| p.flood)
    }

    // ---- 3:Console helpers ----

    pub fn console_suggestions(&self) -> Suggestions {
        let (target, ctx) = match &self.console_target {
            ConsoleTarget::OwnRadio => {
                let fw = self
                    .snapshot
                    .device_info
                    .as_ref()
                    .map(|d| d.firmware_version.as_str());
                (
                    CliTarget::Radio,
                    CliContext {
                        mcrs: self.snapshot.mcrs.clone(),
                        is_rs: self.snapshot.mcrs.is_some() || is_meshcore_rs_version(fw),
                    },
                )
            }
            ConsoleTarget::Node { key_hex, .. } => {
                let mcrs = self.snapshot.node_mcrs.get(key_hex).map(|r| {
                    meshcore_protocol::mcrs::McrsInfo {
                        version: r.version,
                        board: r.board,
                        role: r.role,
                        counter: r.counter,
                        caps: r.caps,
                        product_version: r.product_version.clone(),
                        features: r.features.clone(),
                    }
                });
                let owner_fw = self
                    .snapshot
                    .owner_info
                    .get(key_hex)
                    .map(|o| o.firmware.as_str());
                let is_rs = mcrs.is_some() || is_meshcore_rs_version(owner_fw);
                (CliTarget::Node, CliContext { mcrs, is_rs })
            }
        };
        suggest(&self.console_input, target, 6, Some(&ctx))
    }

    // ---- 6:Connect helpers ----

    pub fn connect_rows(&self) -> Vec<ConnectRow> {
        let mut rows = Vec::new();
        for saved in &self.cfg.saved_radios {
            rows.push(ConnectRow::Saved(saved.clone()));
        }
        rows.push(ConnectRow::Demo);
        rows.push(ConnectRow::Tcp);
        for p in &self.serial_ports {
            rows.push(ConnectRow::Serial(p.clone()));
        }
        for d in &self.ble_devices {
            rows.push(ConnectRow::Ble(d.clone()));
        }
        rows
    }

    pub fn refresh_serial_ports(&mut self) {
        if self.hardware_io_enabled {
            self.serial_ports = serial::list_serial_ports();
        }
        self.set_toast(format!("Found {} serial port(s)", self.serial_ports.len()));
    }

    pub fn start_ble_scan(&mut self) {
        if self.ble_scanning {
            return;
        }
        self.ble_scanning = true;
        self.set_toast("Scanning Bluetooth LE (5s)...");
        if !self.hardware_io_enabled {
            return;
        }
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
        if !self.hardware_io_enabled {
            return;
        }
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
        if !self.hardware_io_enabled {
            return;
        }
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
                self.save_cfg();
                rt.send(RuntimeCmd::Connect(TransportTarget::Tcp { host, port }));
                self.set_toast(format!("Connecting to tcp:{raw}..."));
            }
            Err(err) => {
                self.set_toast(format!("TCP error: {err}"));
            }
        }
    }

    // ---- Command Palette entries ----

    pub fn palette_entries(&self, query: &str) -> Vec<PaletteEntry> {
        let q = query.trim().to_lowercase();
        let mut all = Vec::new();

        // Quick actions
        let actions: &[(&str, &str, PaletteAction)] = &[
            ("New Chat / Join Channel", "Paste key/URI, #hashtag, or private channel", PaletteAction::NewChat),
            ("Who Hears Me? (Node Discover)", "Broadcast discovery probe and list respondents", PaletteAction::WhoHears),
            ("Memory Tidy / Clean Up Contacts", "Remove stale contacts or restore removed", PaletteAction::OpenTidy),
            ("Send Advert (Nearby / Zero-hop)", "Broadcast zero-hop advert packet", PaletteAction::AdvertNearby),
            ("Send Advert (Flood)", "Broadcast flood advert packet across mesh", PaletteAction::AdvertFlood),
            ("Scan Bluetooth LE Radios", "Discover nearby MeshCore BLE radios", PaletteAction::ScanBle),
            ("Refresh USB Serial Ports", "Re-enumerate connected USB serial ports", PaletteAction::RefreshSerial),
            ("Refresh Contacts", "Sync contacts table from companion radio", PaletteAction::RefreshContacts),
            ("Resync Radio Session", "Re-run full radio handshake & sync", PaletteAction::Resync),
            ("Export Backup JSON", "Save full ommesh-backup JSON to backups dir", PaletteAction::ExportBackup),
            ("Export Chat History (Markdown)", "Save chat history .md to backups dir", PaletteAction::ExportHistoryMarkdown),
            ("Toggle Frame Recording", "Start/stop companion protocol frame capture", PaletteAction::ToggleFrameRecording),
            ("Refresh Own Stats & Telemetry", "Request RF noise floor, air time & battery", PaletteAction::RefreshOwnStats),
            ("Disconnect Radio", "Close active transport link", PaletteAction::Disconnect),
        ];
        for (label, detail, action) in actions {
            all.push(PaletteEntry {
                category: "Action",
                label: (*label).to_string(),
                detail: (*detail).to_string(),
                action: action.clone(),
            });
        }

        // Tabs
        for &t in Tab::ALL {
            all.push(PaletteEntry {
                category: "Tab",
                label: format!("Go to {}", t.title()),
                detail: "Switch main workspace tab".into(),
                action: PaletteAction::SwitchTab(t),
            });
        }

        // Conversations
        for c in self.conversations() {
            let unread = c.unread();
            let detail = if unread > 0 {
                format!("{} · {unread} unread", c.conv_id())
            } else {
                c.conv_id().to_string()
            };
            all.push(PaletteEntry {
                category: "Chat",
                label: c.title(),
                detail,
                action: PaletteAction::OpenChat(c.conv_id().to_string()),
            });
        }

        // Contacts / Nodes
        for c in &self.snapshot.contacts {
            let short = crate::cli::short_key(&c.public_key);
            all.push(PaletteEntry {
                category: "Node",
                label: c.name.clone(),
                detail: format!(
                    "{} · {} · {short}",
                    crate::cli::contact_kind_label(c.kind),
                    crate::cli::format_hops(c.out_path_len)
                ),
                action: PaletteAction::InspectNode(c.public_key.clone()),
            });
        }

        if q.is_empty() {
            return all;
        }
        all.into_iter()
            .filter(|e| {
                e.label.to_lowercase().contains(&q)
                    || e.detail.to_lowercase().contains(&q)
                    || e.category.to_lowercase().contains(&q)
            })
            .collect()
    }

    // ---- Event handlers ----

    pub fn apply_runtime_event(&mut self, ev: RuntimeEvent, rt: &RuntimeHandle) {
        match ev {
            RuntimeEvent::Connecting { target } => {
                self.connecting_target = Some(target.clone());
                self.last_error = None;
                self.set_toast(format!("Connecting to {target}..."));
            }
            RuntimeEvent::Connected {
                target, label, ..
            } => {
                self.connected_label = Some(label.clone());
                self.connecting_target = None;
                self.last_error = None;
                self.connect_auto_scanned = false;
                if target != TransportTarget::Demo {
                    self.cfg.remember_radio(target, None, now_ms());
                }
                self.set_toast(format!("Connected: {label}"));
                if self.tab == Tab::Connect {
                    self.tab = Tab::Chats;
                }
                rt.send(RuntimeCmd::RequestAlerts);
                rt.send(RuntimeCmd::RequestRoutingSnapshot);
            }
            RuntimeEvent::Disconnected { reason } => {
                self.connected_label = None;
                self.connecting_target = None;
                self.connect_auto_scanned = false;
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
                // Extract any fresh Spooler/Catch-Up CLI replies automatically.
                for (key, entries) in &self.snapshot.consoles {
                    for entry in entries.iter().rev().take(6) {
                        let Some(reply) = entry.reply.as_deref() else {
                            continue;
                        };
                        if entry.command.trim() == "spooler stats" {
                            if let Some(st) = parse_spooler_stats(reply) {
                                self.spooler_stats.insert(key.clone(), st);
                                break;
                            }
                        }
                    }
                    for entry in entries.iter().rev().take(6) {
                        let Some(reply) = entry.reply.as_deref() else {
                            continue;
                        };
                        if entry.command.trim() == "spooler acl list" {
                            if let Some(acl) = parse_spooler_acl(reply) {
                                self.spooler_acl.insert(key.clone(), acl);
                                break;
                            }
                        }
                    }
                }
                for entry in self.snapshot.own_console.iter().rev().take(6) {
                    if entry.command.trim() == "catchup status" {
                        if let Some(st) = entry.reply.as_deref().and_then(parse_catchup_status) {
                            self.catchup_status = Some(st);
                            break;
                        }
                    }
                }
                let convs = self.conversations();
                if !convs.is_empty() && self.chat_selected >= convs.len() {
                    self.chat_selected = convs.len() - 1;
                }
                if !was_ready && self.snapshot.status == SessionStatus::Ready {
                    if let Some(first) = convs.first() {
                        rt.send(RuntimeCmd::Focus(Some(first.conv_id().to_string())));
                    }
                    rt.send(RuntimeCmd::RequestOwnStats);
                    rt.send(RuntimeCmd::RequestAlerts);
                    rt.send(RuntimeCmd::RequestRoutingSnapshot);
                }
            }
            RuntimeEvent::RoutingSnapshot(rs) => {
                self.routing_snapshot = *rs;
            }
            RuntimeEvent::RecordedFrames(frames) => {
                self.recorded_frames = frames;
            }
            RuntimeEvent::Alerts(alerts) => {
                self.alerts = alerts;
            }
            RuntimeEvent::SurveyAskResult { ok, replies } => {
                let count = replies.len();
                self.set_toast(if ok {
                    format!("Survey ask complete: {count} reply(ies)")
                } else {
                    "Survey ask completed with no replies".into()
                });
            }
            RuntimeEvent::SurveyCheckResult {
                key,
                ok,
                refused,
                snrs,
            } => {
                let short = crate::cli::short_key(&key);
                if refused {
                    self.set_toast(format!("Survey check {short}: refused"));
                } else if ok {
                    self.set_toast(format!("Survey check {short}: ok ({} SNR)", snrs.len()));
                } else {
                    self.set_toast(format!("Survey check {short}: no reply"));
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
