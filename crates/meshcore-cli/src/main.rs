//! `ommesh` — Cross-platform CLI and interactive TUI client for MeshCore LoRa radios.

mod cli;
mod runtime;
mod storage;
#[allow(dead_code)]
mod tools;
mod tui;

use std::process::ExitCode;

use clap::{Args, Parser, Subcommand};
use meshcore_transport::{parse_tcp_addr, TransportTarget};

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

    /// Do not read or write cached session state on disk
    #[arg(long, global = true)]
    pub no_save: bool,

    #[command(subcommand)]
    pub command: Option<Commands>,
}

#[derive(Args, Debug, Clone, Default)]
pub struct ConnectionArgs {
    /// Connect to the built-in scripted Demo radio (no hardware required)
    #[arg(long, global = true, conflicts_with_all = ["serial", "tcp", "ble", "target"])]
    pub demo: bool,

    /// Connect via USB Serial port (e.g. COM5, /dev/ttyUSB0, /dev/cu.usbmodem101)
    #[arg(long, short = 's', global = true, env = "OMMESH_SERIAL", conflicts_with_all = ["tcp", "ble", "target"])]
    pub serial: Option<String>,

    /// Connect via TCP / Wi-Fi (host or host:port, default port 5000)
    #[arg(long, short = 't', global = true, env = "OMMESH_TCP", conflicts_with_all = ["ble", "target"])]
    pub tcp: Option<String>,

    /// Connect via Bluetooth LE address or device name (e.g. AABBCCDDEEFF)
    #[arg(long, short = 'b', global = true, env = "OMMESH_BLE", conflicts_with = "target")]
    pub ble: Option<String>,

    /// Target URI: demo | serial:<port> | tcp:<host[:port]> | ble:<addr>
    #[arg(long, global = true, env = "OMMESH_TARGET")]
    pub target: Option<String>,
}

impl ConnectionArgs {
    pub fn resolve(&self, cfg: &storage::CliConfig) -> Result<Option<TransportTarget>, String> {
        if self.demo {
            return Ok(Some(TransportTarget::Demo));
        }
        if let Some(port) = &self.serial {
            return Ok(Some(TransportTarget::Serial {
                port_name: port.trim().to_string(),
                options: None,
            }));
        }
        if let Some(raw) = &self.tcp {
            let (host, port) = parse_tcp_addr(raw)?;
            return Ok(Some(TransportTarget::Tcp { host, port }));
        }
        if let Some(addr) = &self.ble {
            return Ok(Some(TransportTarget::Ble {
                address: addr.trim().to_string(),
                name: None,
            }));
        }
        if let Some(uri) = &self.target {
            return Ok(Some(uri.parse()?));
        }
        Ok(cfg.last_target.clone())
    }
}

#[derive(Subcommand, Debug)]
pub enum Commands {
    /// Launch the interactive terminal UI (default when no subcommand is given)
    Tui,

    /// Scan for Bluetooth LE radios and/or USB Serial ports
    Scan {
        /// Scan Bluetooth LE devices only
        #[arg(long)]
        ble: bool,
        /// List USB Serial ports only
        #[arg(long)]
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

    /// Show radio info, LoRa RF parameters, battery, and counts
    Status,

    /// List contacts (chat nodes, repeaters, rooms, sensors)
    Contacts {
        /// Filter by type: chat | repeater | room | sensor
        #[arg(long)]
        kind: Option<String>,
        /// Substring search against name or public key
        #[arg(long)]
        search: Option<String>,
    },

    /// List configured channels
    Channels,

    /// Show message history for a contact (name/key prefix) or channel (index/#name)
    Messages {
        /// Contact name/public-key prefix or channel index/name
        target: String,
        /// Maximum number of recent messages to display
        #[arg(long, short = 'n', default_value_t = 30)]
        limit: usize,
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
        /// Wait for delivery ACK (direct) or send confirmation
        #[arg(long, short = 'w')]
        wait: bool,
    },

    /// Stream live incoming messages and events until Ctrl+C
    Listen,

    /// Broadcast an advertisement packet
    Advert {
        /// Send flood advert instead of zero-hop
        #[arg(long)]
        flood: bool,
    },

    /// Local companion radio settings and own CLI
    Radio {
        #[command(subcommand)]
        action: RadioCommand,
    },

    /// Remote node / repeater administration and telemetry
    Node {
        #[command(subcommand)]
        action: NodeCommand,
    },
}

#[derive(Subcommand, Debug)]
pub enum RadioCommand {
    /// Set this radio's advertised name
    Name { name: String },
    /// Set LoRa transmit power in dBm
    TxPower { dbm: i8 },
    /// Apply a canonical LoRa preset (eu-uk, eu-narrow, us, anz, oms)
    Preset { id: String },
    /// List canonical LoRa presets
    Presets,
    /// Run a CLI command on the connected companion radio itself (firmware v14+)
    Cli {
        #[arg(required = true, num_args = 1..)]
        command: Vec<String>,
    },
    /// Reboot the connected radio
    Reboot,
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
    },
    /// Send a remote CLI command to a repeater/node and wait for its reply
    Cli {
        /// Contact name or public key prefix
        node: String,
        /// Command text to run on the remote node
        #[arg(required = true, num_args = 1..)]
        command: Vec<String>,
    },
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
    },
    /// Broadcast a node-discover control probe and list respondents
    Discover {
        /// Role filter bitmask (0 = all)
        #[arg(long, default_value_t = 0)]
        filter: u8,
    },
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

    let cfg = storage::load_config();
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
