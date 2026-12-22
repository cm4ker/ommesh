//! `ommesh` — Cross-platform CLI and interactive TUI client for MeshCore LoRa radios.

mod cli;
mod runtime;
mod storage;
#[allow(dead_code)]
mod tools;
mod tui;

use std::path::PathBuf;
use std::process::ExitCode;

use clap::{Args, Parser, Subcommand};
use meshcore_transport::{parse_tcp_addr, SerialLines, SerialOptions, TransportTarget};

pub fn parse_on_off(raw: &str) -> Result<bool, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "on" | "true" | "1" | "yes" | "enable" | "enabled" => Ok(true),
        "off" | "false" | "0" | "no" | "disable" | "disabled" => Ok(false),
        other => Err(format!(
            "Invalid toggle '{other}' (expected on or off)"
        )),
    }
}

#[derive(Parser, Debug)]
#[command(
    name = "ommesh",
    version,
    about = "MeshCore LoRa companion CLI & interactive TUI client (BLE, USB Serial, TCP, Demo)"
)]
pub struct Cli {
    #[command(flatten)]
    pub conn: ConnectionArgs,

    /// Emit machine-readable JSON (or NDJSON for streaming commands)
    #[arg(long, global = true)]
    pub json: bool,

    /// Handshake / command timeout in seconds
    #[arg(long, global = true, default_value_t = 20)]
    pub timeout: u64,

    /// Do not read or write cached session state or config on disk
    #[arg(long, global = true)]
    pub no_save: bool,

    #[command(subcommand)]
    pub command: Option<Commands>,
}

#[derive(Args, Debug, Clone, Default)]
pub struct ConnectionArgs {
    /// Connect to the built-in scripted Demo radio (no hardware required)
    #[arg(long, conflicts_with_all = ["serial", "tcp", "ble", "target"])]
    pub demo: bool,

    /// Connect via USB Serial port (e.g. COM5, /dev/ttyUSB0, /dev/cu.usbmodem101)
    #[arg(long, short = 's', env = "OMMESH_SERIAL", conflicts_with_all = ["tcp", "ble", "target"])]
    pub serial: Option<String>,

    /// Connect via TCP / Wi-Fi (host or host:port, default port 5000)
    #[arg(long, short = 't', env = "OMMESH_TCP", conflicts_with_all = ["ble", "target"])]
    pub tcp: Option<String>,

    /// Connect via Bluetooth LE address or device name (e.g. AABBCCDDEEFF)
    #[arg(long, short = 'b', env = "OMMESH_BLE", conflicts_with = "target")]
    pub ble: Option<String>,

    /// Target URI: demo | serial:<port>[@baud[,lines]] | tcp:<host[:port]> | ble:<addr>
    #[arg(long, env = "OMMESH_TARGET")]
    pub target: Option<String>,

    /// Serial baud rate override (300..=4000000 excluding 1200; default 115200 or saved per-port preference)
    #[arg(long, global = true, env = "OMMESH_BAUD")]
    pub baud: Option<u32>,

    /// Serial DTR/RTS line policy (auto | off-off | off-on | on-off | on-on)
    #[arg(long, global = true, env = "OMMESH_LINES")]
    pub lines: Option<SerialLines>,
}

impl ConnectionArgs {
    /// Returns `true` if the user explicitly passed a transport target flag.
    pub fn has_explicit_target(&self) -> bool {
        self.demo
            || self.serial.is_some()
            || self.tcp.is_some()
            || self.ble.is_some()
            || self.target.is_some()
    }

    /// Computes effective serial options for `port_name`, starting from `base` (or saved config
    /// preferences when `base` is `None`) and applying CLI `--baud` / `--lines` overrides.
    pub fn effective_serial_options(
        &self,
        port_name: &str,
        base: Option<SerialOptions>,
        cfg: &storage::CliConfig,
    ) -> Result<SerialOptions, String> {
        let mut opts = base.unwrap_or_else(|| cfg.serial_options_for(port_name));
        if let Some(baud) = self.baud {
            opts.baud = baud;
        }
        if let Some(lines) = self.lines {
            opts.lines = lines;
        }
        opts.validate()?;
        Ok(opts)
    }

    pub fn resolve(&self, cfg: &storage::CliConfig) -> Result<Option<TransportTarget>, String> {
        // Validate explicit --baud even if combined with non-serial targets so bad baud fails early.
        if let Some(baud) = self.baud {
            SerialOptions::new(baud, self.lines.unwrap_or_default()).validate()?;
        }

        if self.demo {
            return Ok(Some(TransportTarget::Demo));
        }
        if let Some(port) = &self.serial {
            let port_name = port.trim().to_string();
            if port_name.is_empty() {
                return Err("Serial port name cannot be empty".into());
            }
            let opts = self.effective_serial_options(&port_name, None, cfg)?;
            return Ok(Some(TransportTarget::Serial {
                port_name,
                options: (!opts.is_default()).then_some(opts),
            }));
        }
        if let Some(raw) = &self.tcp {
            let (host, port) = parse_tcp_addr(raw)?;
            return Ok(Some(TransportTarget::Tcp { host, port }));
        }
        if let Some(addr) = &self.ble {
            let address = addr.trim().to_string();
            if address.is_empty() {
                return Err("BLE address cannot be empty".into());
            }
            return Ok(Some(TransportTarget::Ble {
                address,
                name: None,
            }));
        }
        if let Some(uri) = &self.target {
            let parsed: TransportTarget = uri.parse()?;
            return Ok(Some(self.apply_serial_overrides(parsed, cfg)?));
        }

        // Auto-connect fallback: cfg.last_target, then cfg.saved_radios.first().
        let fallback = cfg
            .last_target
            .clone()
            .or_else(|| cfg.saved_radios.first().map(|r| r.target.clone()));
        match fallback {
            Some(t) => Ok(Some(self.apply_serial_overrides(t, cfg)?)),
            None => Ok(None),
        }
    }

    fn apply_serial_overrides(
        &self,
        target: TransportTarget,
        cfg: &storage::CliConfig,
    ) -> Result<TransportTarget, String> {
        match target {
            TransportTarget::Serial { port_name, options } => {
                let opts = self.effective_serial_options(&port_name, options, cfg)?;
                Ok(TransportTarget::Serial {
                    port_name,
                    options: (!opts.is_default()).then_some(opts),
                })
            }
            other => Ok(other),
        }
    }
}

#[derive(Subcommand, Debug)]
pub enum Commands {
    /// Launch the interactive terminal UI (default when no subcommand is given)
    Tui,

    /// Scan for Bluetooth LE radios and/or USB Serial ports
    Scan {
        /// Scan Bluetooth LE devices only
        #[arg(id = "scan_ble", long = "ble")]
        ble: bool,
        /// List USB Serial ports only
        #[arg(id = "scan_serial", long = "serial")]
        serial: bool,
        /// BLE scan duration in seconds
        #[arg(long, default_value_t = 5)]
        seconds: u64,
    },

    /// Pair with a Bluetooth LE radio (supports interactive PIN on Windows)
    Pair {
        /// BLE MAC address (e.g. AABBCCDDEEFF or AA:BB:CC:DD:EE:FF)
        address: String,
        /// 6-digit PIN (if omitted, prompts interactively when required)
        #[arg(long)]
        pin: Option<String>,
    },

    /// Manage saved radios, auto-connect, and per-port serial settings
    Radios {
        #[command(subcommand)]
        action: Option<RadiosCommand>,
    },

    /// Stream raw serial Port Journal lines (respects --baud and --lines)
    Journal {
        /// Serial port name (e.g. COM5, /dev/ttyUSB0)
        port: String,
        /// Stop after N seconds (0 = stream until Ctrl+C)
        #[arg(long, default_value_t = 0)]
        seconds: u64,
    },

    /// Show full radio summary: identity, LoRa RF, firmware, battery, counts, region, Wi-Fi, stats
    Status,

    /// List, add, edit, share, remove, restore, or tidy contacts
    Contacts {
        #[command(flatten)]
        list: ContactListArgs,
        #[command(subcommand)]
        action: Option<ContactsCommand>,
    },

    /// List, create, delete, set region on, or share channels
    Channels {
        #[command(subcommand)]
        action: Option<ChannelsCommand>,
    },

    /// Show message history for a contact (name/key prefix) or channel (index/#name)
    Messages {
        /// Contact name/public-key prefix or channel index/name
        target: String,
        /// Maximum number of recent messages to display
        #[arg(long, short = 'n', default_value_t = 30)]
        limit: usize,
        /// Filter messages by case-insensitive substring
        #[arg(long)]
        search: Option<String>,
    },

    /// Send a direct message or channel message
    Send {
        /// Recipient contact (name or hex key prefix) or channel (index or #name)
        target: String,
        /// Message text
        #[arg(required = true, num_args = 1..)]
        text: Vec<String>,
        /// Force treating target as a channel
        #[arg(long, short = 'c')]
        channel: bool,
        /// Force flood routing for this direct message
        #[arg(long)]
        flood: bool,
        /// Wait for delivery ACK (direct) or send confirmation
        #[arg(long, short = 'w')]
        wait: bool,
    },

    /// Send or toggle an emoji reaction on a message
    React {
        /// Contact name/key prefix or channel index/name
        target: String,
        /// Message ID (exact, unique prefix, or "last")
        msg_id: String,
        /// Emoji reaction (e.g. 👍, ❤️, 🔥)
        emoji: String,
    },

    /// Manage individual messages or clear a conversation
    Msg {
        #[command(subcommand)]
        action: MsgCommand,
    },

    /// Stream live incoming messages (and optional air packets / recorded frames) until Ctrl+C
    Listen {
        /// Also stream decoded RF air packets
        #[arg(long)]
        air: bool,
        /// Enable protocol frame recording and stream recorded frames
        #[arg(long)]
        frames: bool,
    },

    /// Broadcast an advertisement packet
    Advert {
        /// Send flood advert instead of zero-hop
        #[arg(long)]
        flood: bool,
    },

    /// Local companion radio settings, diagnostics, and admin commands
    Radio {
        #[command(subcommand)]
        action: RadioCommand,
    },

    /// Remote node / repeater / sensor administration and telemetry
    Node {
        #[command(subcommand)]
        action: NodeCommand,
    },

    /// Mesh routing inspection, manual paths, trace, ping, and detour search
    Route {
        #[command(subcommand)]
        action: RouteCommand,
    },

    /// Active mesh reachability and region surveys
    Survey {
        #[command(subcommand)]
        action: SurveyCommand,
    },

    /// Export, preview, or restore full `ommesh-backup` v1 files
    Backup {
        #[command(subcommand)]
        action: BackupCommand,
    },

    /// Export, preview, or import chat history (JSON, Markdown, plain text)
    History {
        #[command(subcommand)]
        action: HistoryCommand,
    },

    /// Capture live RF air packets and 1-minute channel activity metrics
    Air {
        /// Capture duration in seconds
        #[arg(long, default_value_t = 5)]
        seconds: u64,
    },

    /// Record and inspect raw companion protocol frames
    Frames {
        /// Capture duration in seconds
        #[arg(long, default_value_t = 3)]
        seconds: u64,
    },

    /// Offline RF, line-of-sight, message byte-budget, and URI tools (no radio required)
    Tools {
        #[command(subcommand)]
        action: ToolsCommand,
    },

    /// Pull missed offline messages from a Repeater · Spooler (`MCSP` v2.1)
    Catchup {
        #[command(subcommand)]
        action: Option<CatchupCommand>,
    },

    /// Inspect or administer a remote Repeater · Spooler offline archive
    Spooler {
        #[command(subcommand)]
        action: SpoolerCommand,
    },
}

#[derive(Subcommand, Debug)]
pub enum CatchupCommand {
    /// Read live companion catch-up status (`catchup status`)
    Status,
    /// Start catch-up against a repeater-spooler (by contact name, hex prefix, or default)
    Start {
        /// Repeater-spooler name or hex key prefix (optional)
        peer: Option<String>,
    },
    /// Stop the active companion catch-up session
    Stop,
    /// Retry deferred catch-up items awaiting a missing contact/channel key
    Retry,
}

#[derive(Subcommand, Debug)]
pub enum SpoolerCommand {
    /// Show repeater archive statistics (`spooler stats`)
    Stats { node: String },
    /// Enable repeater message archive (`set spooler on`)
    On { node: String },
    /// Disable repeater message archive (`set spooler off`)
    Off { node: String },
    /// Set archive access mode (`public` or `acl`)
    Mode { node: String, mode: String },
    /// Set message retention TTL in hours (`1..720`)
    Ttl { node: String, hours: u32 },
    /// Format dedicated archive flash partition (`spooler format`, requires `--yes`)
    Format {
        node: String,
        #[arg(long)]
        yes: bool,
    },
    /// Clear all stored messages and advance archive epoch (`spooler clear`, requires `--yes`)
    Clear {
        node: String,
        #[arg(long)]
        yes: bool,
    },
    /// Manage read-only Spooler ACL entries (`spooler acl ...`)
    Acl {
        node: String,
        #[command(subcommand)]
        action: Option<SpoolerAclCommand>,
    },
}

#[derive(Subcommand, Debug)]
pub enum SpoolerAclCommand {
    /// List allowed client prefixes
    List,
    /// Add a contact (by name or 64-hex key) to the read-only Spooler ACL
    Add { target: String },
    /// Remove a contact (by name or 64-hex key) from the read-only Spooler ACL
    Del { target: String },
}

#[derive(Subcommand, Debug)]
pub enum RadiosCommand {
    /// List saved radios, auto-connect setting, and per-port serial overrides
    List,
    /// Forget a saved radio by radio ID, target string, or name
    Forget { id: String },
    /// Toggle automatic reconnect on TUI startup
    AutoConnect {
        #[arg(action = clap::ArgAction::Set, value_parser = parse_on_off, value_name = "on|off")]
        enabled: bool,
    },
    /// Save per-port serial baud / DTR-RTS options (use global --baud and --lines flags)
    SerialSet {
        /// Serial port name (e.g. COM5, /dev/ttyUSB0)
        port: String,
        /// Reset port options back to defaults (115200, auto)
        #[arg(long)]
        reset: bool,
    },
}

#[derive(Subcommand, Debug)]
pub enum MsgCommand {
    /// Retry sending a message (optionally over flood)
    Retry {
        target: String,
        msg_id: String,
        #[arg(long)]
        flood: bool,
    },
    /// Cancel pending retries or discard a queued message
    Cancel { target: String, msg_id: String },
    /// Delete a single message locally
    Delete { target: String, msg_id: String },
    /// Clear all local messages in a conversation
    Clear { target: String },
}

#[derive(Subcommand, Debug)]
pub enum ChannelsCommand {
    /// List configured channels
    List,
    /// Create or join a `#hashtag` or private channel
    Create {
        /// Channel name (prefix with `#` for public hashtag channel) or `meshcore://channel/add?...` URI
        name_or_tag: String,
        /// Explicit channel slot index (defaults to next free slot)
        #[arg(long)]
        slot: Option<u8>,
        /// Explicit 32-hex (16-byte) private channel secret
        #[arg(long, conflicts_with = "random")]
        secret: Option<String>,
        /// Generate a random 16-byte private channel secret
        #[arg(long, conflicts_with = "secret")]
        random: bool,
    },
    /// Clear / delete a channel slot (slot 0 is protected)
    Delete { slot: u8 },
    /// Inspect, set, or clear a channel's flood region
    Region {
        /// Channel slot index or channel name
        slot: String,
        /// Region name (e.g. `#omsk` or `*` for unscoped)
        #[arg(conflicts_with = "clear")]
        region_name: Option<String>,
        /// Clear per-channel override so it follows the radio's default flood region
        #[arg(long, conflicts_with = "region_name")]
        clear: bool,
    },
    /// Display `meshcore://` share URI and secret for a channel
    Share {
        /// Channel slot index or channel name
        slot: String,
    },
}

#[derive(Args, Debug, Clone, Default)]
pub struct ContactListArgs {
    /// Filter by role/group: all | chat | repeater | room | sensor | favourites | yours
    #[arg(long)]
    pub kind: Option<String>,
    /// Sort order: heard | name | hops | near
    #[arg(long)]
    pub sort: Option<String>,
    /// Hide silent infrastructure nodes unheard for >= N days
    #[arg(long)]
    pub silent_days: Option<u32>,
    /// Substring search against name or public key
    #[arg(long)]
    pub search: Option<String>,
}

#[derive(Subcommand, Debug)]
pub enum ContactsCommand {
    /// List contacts with filtering and sorting
    List(ContactListArgs),
    /// Add a contact by 64-hex public key or `meshcore://` share URI
    Add {
        /// 64-hex public key or `meshcore://` contact/advert URI
        key_or_uri: String,
        /// Override contact display name
        #[arg(long)]
        name: Option<String>,
    },
    /// Rename an existing contact
    Rename { node: String, name: String },
    /// Set manual coordinates for a contact
    Place {
        node: String,
        #[arg(allow_hyphen_values = true)]
        lat: f64,
        #[arg(allow_hyphen_values = true)]
        lon: f64,
    },
    /// Mark or unmark a contact as favourite
    Fav {
        node: String,
        #[arg(action = clap::ArgAction::Set, value_parser = parse_on_off, value_name = "on|off")]
        enabled: bool,
    },
    /// Allow or disallow telemetry trust flags for a contact
    Trust {
        node: String,
        #[arg(action = clap::ArgAction::Set, value_parser = parse_on_off, value_name = "on|off")]
        enabled: bool,
    },
    /// Allow or disallow remote CLI control from a contact
    Remote {
        node: String,
        #[arg(action = clap::ArgAction::Set, value_parser = parse_on_off, value_name = "on|off")]
        enabled: bool,
    },
    /// Print a contact's `meshcore://` share URI and optionally broadcast on air
    Share {
        node: String,
        /// Only print the URI without broadcasting on air
        #[arg(long)]
        uri_only: bool,
    },
    /// Remove a contact from the radio (archived for 90 days)
    Remove { node: String },
    /// List recently removed contacts available to restore
    Removed,
    /// Restore a previously removed contact by public key prefix or name
    Restore { key_prefix: String },
    /// Permanently forget a removed contact from the archive
    ForgetRemoved { key_prefix: String },
    /// Preview or apply radio contact-memory clean-up of silent contacts
    Tidy {
        /// Remove contacts unheard for >= N days (0 = evaluate all saved contacts)
        #[arg(long, default_value_t = 30)]
        days: u32,
        /// Actually remove eligible contacts from the radio (omit for dry-run preview)
        #[arg(long)]
        apply: bool,
    },
}

#[derive(Subcommand, Debug)]
pub enum NodeCommand {
    /// Log in to a remote repeater or room server
    Login {
        /// Contact name or public key prefix
        node: String,
        /// Password (empty string for guest)
        #[arg(default_value = "")]
        password: String,
        /// Flood-relearn return path while logging in
        #[arg(long)]
        relearn: bool,
    },
    /// Log out from a remote node
    Logout { node: String },
    /// Send a remote CLI command to a repeater/node and wait for its reply
    Cli {
        /// Contact name or public key prefix
        node: String,
        /// Command text to run on the remote node
        #[arg(required = true, num_args = 1..)]
        command: Vec<String>,
    },
    /// Clear saved console output for a remote node
    ClearConsole { node: String },
    /// Request remote node status / statistics
    Status {
        /// Contact name or public key prefix
        node: String,
    },
    /// Request LPP telemetry from a remote node/sensor
    Telemetry {
        /// Contact name or public key prefix
        node: String,
    },
    /// Request neighbours list from a remote repeater
    Neighbours {
        /// Contact name or public key prefix
        node: String,
        /// Page through all neighbours via the routing engine
        #[arg(long)]
        all: bool,
    },
    /// Request a remote node's access control list
    Access { node: String },
    /// Request a remote node's firmware and owner info
    Owner { node: String },
    /// Request a remote node's MCRS / MCEP capability record
    Mcrs { node: String },
    /// Ask a remote node to sync/reset its clock
    ResetClock { node: String },
    /// Request aggregated sensor min/max/avg series (MeshCore 1.18)
    SensorSeries {
        node: String,
        /// Time window in hours
        #[arg(long, default_value_t = 24)]
        hours: u32,
    },
    /// Subscribe to (or stop) threshold-triggered push readings from a sensor
    Watch {
        node: String,
        /// Cancel active sensor watch subscription
        #[arg(long)]
        off: bool,
    },
    /// Forget cached remote node state (logins, stats, readings, console)
    Forget { node: String },
    /// Broadcast a node-discover control probe and list respondents
    Discover {
        /// Role filter bitmask (0 = all repeaters/rooms)
        #[arg(long, default_value_t = 0)]
        filter: u8,
        /// Listen duration in seconds
        #[arg(long, default_value_t = 4)]
        seconds: u64,
    },
}

#[derive(Subcommand, Debug)]
pub enum RouteCommand {
    /// Inspect a contact's current route, policy, and cached advert path
    Show { node: String },
    /// Manually set a contact's outgoing relay path (`direct` or hex relay hashes e.g. `aa,bb` or `aabb`)
    Set { node: String, path_hex: String },
    /// Reset a contact's path back to flood discovery
    Reset { node: String },
    /// Pin or unpin flood routing for a contact
    Flood {
        node: String,
        #[arg(action = clap::ArgAction::Set, value_parser = parse_on_off, value_name = "on|off")]
        enabled: bool,
    },
    /// Configure per-contact learned route auto-reset (`<minutes>`, `never`, or `default`)
    AutoReset { node: String, value: String },
    /// View or update global learned route expiration defaults
    Defaults {
        /// Auto-reset learned routes after N minutes (or `never` / `0`)
        #[arg(long)]
        reset_after: Option<String>,
        /// Apply global auto-reset limit to repeaters/sensors too (`on` | `off`)
        #[arg(long, value_parser = parse_on_off, value_name = "on|off")]
        nodes_too: Option<bool>,
    },
    /// Sweep all stale or flood-pinned learned routes
    Sweep,
    /// Send a trace-path probe through hex relay hashes (e.g. `aa,bb` or `aabb`)
    Trace { path_hex: String },
    /// Trigger active path discovery to a contact
    PathDiscover { node: String },
    /// Query the radio's stored advert path for a contact
    AdvertPath { node: String },
    /// Ping a contact's route via the routing engine
    Ping {
        node: String,
        /// Run a single quick probe instead of multi-round ping
        #[arg(long, conflicts_with = "rounds")]
        once: bool,
        /// Stop after N ping rounds
        #[arg(long)]
        rounds: Option<usize>,
    },
    /// Search the passive link graph and probe alternative detour routes
    FindDetour { node: String },
}

#[derive(Subcommand, Debug)]
pub enum SurveyCommand {
    /// Ask which nodes directly hear this radio (`Who Hears Me?`)
    Ask,
    /// Survey nearby repeaters for the flood regions they carry
    Regions {
        /// Optional discovery listen window in seconds (defaults to firmware 10s)
        #[arg(long)]
        seconds: Option<u64>,
    },
}

#[derive(Subcommand, Debug)]
pub enum RadioCommand {
    /// Set this radio's advertised name
    Name { name: String },
    /// Set this radio's advertised latitude and longitude
    Coords {
        #[arg(allow_hyphen_values = true)]
        lat: f64,
        #[arg(allow_hyphen_values = true)]
        lon: f64,
    },
    /// Set LoRa transmit power in dBm
    TxPower {
        #[arg(allow_hyphen_values = true)]
        dbm: i8,
    },
    /// Apply a canonical LoRa preset (eu-uk, eu-narrow, us, anz, oms)
    Preset { id: String },
    /// List canonical LoRa presets (offline)
    Presets,
    /// Configure custom LoRa RF parameters
    Rf {
        #[arg(long)]
        freq_khz: u32,
        #[arg(long)]
        bw_hz: u32,
        #[arg(long)]
        sf: u8,
        #[arg(long)]
        cr: u8,
        /// Optional repeater forwarding toggle (`on` | `off`)
        #[arg(long, value_parser = parse_on_off, value_name = "on|off")]
        repeat: Option<bool>,
    },
    /// Set path hash width mode: 0 (1-byte), 1 (2-byte), or 2 (3-byte)
    PathHashMode { mode: u8 },
    /// Set message delivery retry count (1..=20, persisted in local config)
    SendTries { tries: u8 },
    /// View or set local battery discharge chemistry curve (offline)
    Chemistry {
        /// liion | linear | lifepo4 | naion | lto1s | lto2s | none
        chemistry: Option<String>,
    },
    /// Query companion radio core, RF, and packet statistics
    Stats,
    /// Query the companion radio's own LPP telemetry sensors
    Telemetry,
    /// Synchronize the companion radio's UTC clock to host time
    ClockSync,
    /// Synchronize the companion radio's screen timezone offset to host timezone
    TzSync,
    /// Inspect or update contact auto-add configuration
    AutoAdd {
        #[command(subcommand)]
        action: Option<AutoAddCommand>,
    },
    /// Inspect or update LoRa tuning parameters (rx delay / airtime factor)
    Tuning {
        #[command(subcommand)]
        action: Option<TuningCommand>,
    },
    /// List or set radio custom variables
    Vars {
        #[command(subcommand)]
        action: Option<VarsCommand>,
    },
    /// Inspect or configure companion Wi-Fi settings
    Wifi {
        #[command(subcommand)]
        action: Option<WifiCommand>,
    },
    /// Inspect, set, or clear the default flood scope region
    FloodScope {
        #[command(subcommand)]
        action: Option<FloodScopeCommand>,
    },
    /// Set BLE pairing PIN (0 disables PIN, or 100000..=999999)
    Pin {
        pin: u32,
        /// Automatically reboot the radio after updating PIN
        #[arg(long)]
        reboot: bool,
    },
    /// Export or import the companion radio's 64-byte private identity key
    Key {
        #[command(subcommand)]
        action: Option<KeyCommand>,
    },
    /// Inspect, preview, or silence MCEP v4 companion alerts
    Alerts {
        #[command(subcommand)]
        action: Option<AlertsCommand>,
    },
    /// Run a CLI command on the connected companion radio itself (firmware v14+)
    Cli {
        #[arg(required = true, num_args = 1..)]
        command: Vec<String>,
    },
    /// Power off the connected radio (requires --yes)
    PowerOff {
        #[arg(long)]
        yes: bool,
    },
    /// Reboot the connected radio
    Reboot,
    /// Factory-reset the connected radio (requires --yes)
    FactoryReset {
        #[arg(long)]
        yes: bool,
    },
}

#[derive(Subcommand, Debug)]
pub enum AutoAddCommand {
    /// Fetch current auto-add config bitmask and max hops
    Get,
    /// Set auto-add config bitmask and max hops
    Set {
        #[arg(long)]
        config: u8,
        #[arg(long)]
        max_hops: u8,
    },
}

#[derive(Subcommand, Debug)]
pub enum TuningCommand {
    /// Fetch current tuning parameters
    Get,
    /// Set RX delay base and airtime factor
    Set {
        #[arg(long)]
        rx_delay: f64,
        #[arg(long)]
        airtime: f64,
    },
}

#[derive(Subcommand, Debug)]
pub enum VarsCommand {
    /// List custom variables on the radio
    List,
    /// Set a custom variable key/value pair
    Set { key: String, value: String },
}

#[derive(Subcommand, Debug)]
pub enum WifiCommand {
    /// Read current Wi-Fi SSID, enabled flag, status, and IP
    Status,
    /// Enable Wi-Fi on the companion radio
    On,
    /// Disable Wi-Fi on the companion radio
    Off,
    /// Set Wi-Fi SSID and password
    Set { ssid: String, password: String },
    /// Read saved Wi-Fi password from the radio
    Password,
}

#[derive(Subcommand, Debug)]
pub enum FloodScopeCommand {
    /// Show the radio's current default flood region
    Get,
    /// Set the radio's default flood region (e.g. `#omsk`)
    Set { region: String },
    /// Clear default flood scope (unscoped / global)
    Clear,
}

#[derive(Subcommand, Debug)]
pub enum KeyCommand {
    /// Export the radio's 128-hex private key (when enabled in firmware)
    Export,
    /// Import a 128-hex expanded Ed25519 private key
    Import {
        hex: String,
        /// Optional new radio name after import
        #[arg(long)]
        name: Option<String>,
        /// Automatically reboot after importing key
        #[arg(long)]
        reboot: bool,
    },
}

#[derive(Subcommand, Debug)]
pub enum AlertsCommand {
    /// Read MCEP v4 companion alert capabilities and current profile
    Status,
    /// Trigger an alert preview on the companion radio
    Test,
    /// Silence an active companion alert
    Silence,
}

#[derive(Subcommand, Debug)]
pub enum BackupCommand {
    /// Export a full `ommesh-backup` v1 JSON file
    Export {
        /// Output path (defaults to local backups directory)
        path: Option<PathBuf>,
        /// Request private key export from radio if firmware allows
        #[arg(long)]
        include_key: bool,
    },
    /// Validate and preview a backup file (works offline or diffs against connected radio)
    Preview { path: PathBuf },
    /// Restore a backup file onto the connected radio (requires --yes)
    Restore {
        path: PathBuf,
        #[arg(long)]
        yes: bool,
    },
}

#[derive(Subcommand, Debug)]
pub enum HistoryCommand {
    /// Export chat history to JSON (`ommesh-history` v1), Markdown, or plain text
    Export {
        /// Output path (defaults to local backups directory)
        path: Option<PathBuf>,
        /// Export format: json | md | txt
        #[arg(long, default_value = "json")]
        format: String,
        /// Restrict export to a single conversation (contact name/key, channel index/#name, or conv ID)
        #[arg(id = "history_target", long = "target", alias = "conv")]
        target: Option<String>,
    },
    /// Inspect a history (or backup) file and show duplicate counts when connected
    Preview { path: PathBuf },
    /// Import chat history into the connected radio session (requires --yes)
    Import {
        path: PathBuf,
        #[arg(long)]
        yes: bool,
    },
}

#[derive(Subcommand, Debug)]
pub enum ToolsCommand {
    /// Compute LoRa packet time-on-air, 1% duty wait, and protocol timeout budgets (offline)
    Airtime {
        /// Payload length in bytes
        #[arg(long, default_value_t = 64)]
        bytes: usize,
        /// Carrier frequency in kHz (optional, used to match presets)
        #[arg(long)]
        freq_khz: Option<u32>,
        /// LoRa bandwidth in Hz (default 250000)
        #[arg(long, default_value_t = 250_000)]
        bw_hz: u32,
        /// Spreading factor 5..=12 (default 11)
        #[arg(long, default_value_t = 11)]
        sf: u8,
        /// Coding rate denominator 5..=8 (default 5)
        #[arg(long, default_value_t = 5)]
        cr: u8,
    },
    /// Compute Earth-curvature + 1st Fresnel line-of-sight and LoRa link budget (offline)
    Los {
        /// Origin coordinates (`lat,lon`, `geo:...`, or map URL)
        #[arg(allow_hyphen_values = true)]
        from: String,
        /// Destination coordinates (`lat,lon`, `geo:...`, or map URL)
        #[arg(allow_hyphen_values = true)]
        to: String,
        /// Origin antenna height above ground in metres
        #[arg(long, default_value_t = 2.0)]
        h1: f64,
        /// Destination antenna height above ground in metres
        #[arg(long, default_value_t = 2.0)]
        h2: f64,
        /// Carrier frequency in MHz
        #[arg(long, default_value_t = 869.525)]
        freq_mhz: f64,
    },
    /// Check message UTF-8 byte budget, AES blocks, airtime, and multipart splits (offline)
    Budget {
        /// Message text to analyze
        #[arg(required = true, num_args = 1..)]
        text: Vec<String>,
        /// Calculate against channel message ceiling instead of direct message
        #[arg(long)]
        channel: bool,
        /// Optional sender name for channel `Name: ` prefix accounting
        #[arg(long)]
        sender: Option<String>,
    },
    /// Parse and validate a `meshcore://` share URI or hex key/secret (offline)
    UriParse { input: String },
}

fn main() -> ExitCode {
    let cli = Cli::parse();

    // Only emit tracing logs to stderr when RUST_LOG is explicitly configured, so CLI stdout
    // and TUI alternate screen stay completely clean.
    if std::env::var_os("RUST_LOG").is_some() {
        let _ = tracing_subscriber::fmt()
            .with_env_filter(tracing_subscriber::EnvFilter::from_default_env())
            .with_writer(std::io::stderr)
            .try_init();
    }

    let cfg = if cli.no_save {
        storage::CliConfig::default()
    } else {
        storage::load_config()
    };
    let result = match &cli.command {
        None | Some(Commands::Tui) => {
            let initial_target = match cli.conn.resolve(&cfg) {
                Ok(t) => t,
                Err(e) => {
                    eprintln!("Error: {e}");
                    return ExitCode::FAILURE;
                }
            };
            tui::run(initial_target, cfg, !cli.no_save)
        }
        Some(_) => cli::run(&cli, &cfg),
    };

    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(err) => {
            if cli.json {
                let payload = serde_json::json!({ "ok": false, "error": err });
                println!("{payload}");
            } else {
                eprintln!("Error: {err}");
            }
            ExitCode::FAILURE
        }
    }
}
