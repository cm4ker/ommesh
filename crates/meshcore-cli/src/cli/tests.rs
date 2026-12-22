//! Comprehensive unit and end-to-end `--demo` tests for the full Ommesh CLI command surface.

use std::collections::BTreeMap;
use std::fs;
use std::time::Duration;

use clap::{CommandFactory, Parser};
use meshcore_domain::battery::BatteryChemistry;
use meshcore_protocol::bytes::to_hex;
use meshcore_protocol::codes::{ADV_TYPE_CHAT, ADV_TYPE_REPEATER, OUT_PATH_UNKNOWN};
use meshcore_session::{
    ChannelRecord, ContactRecord, MessageDirection, MessageRecord, MessageStatus,
    RemovedContactRecord,
};
use meshcore_transport::{SerialLines, SerialOptions, TransportTarget};

use crate::cli::{
    chat, cmd_radios, contacts, data, mesh, parse_battery_chemistry, parse_path_hex, radio,
    resolve_channel, resolve_contact, resolve_message, resolve_removed_contact, run,
    contact_kind_label, format_hops, short_key,
};
use crate::runtime::connect_and_wait_ready;
use crate::storage::{CliConfig, SavedRadio};
use crate::tools::uri::build_contact_uri;
use crate::{
    parse_on_off, AlertsCommand, AutoAddCommand, BackupCommand, ChannelsCommand, Cli, Commands,
    ConnectionArgs, ContactListArgs, ContactsCommand, FloodScopeCommand, HistoryCommand,
    KeyCommand, MsgCommand, NodeCommand, RadioCommand, RadiosCommand, RouteCommand, SurveyCommand,
    ToolsCommand, TuningCommand, VarsCommand, WifiCommand,
};

fn parse(args: &[&str]) -> Cli {
    let mut full = Vec::with_capacity(args.len() + 1);
    full.push("ommesh");
    full.extend_from_slice(args);
    Cli::try_parse_from(full).unwrap_or_else(|e| panic!("failed to parse {args:?}: {e}"))
}

fn valid_clamped_private_key_hex() -> String {
    let mut priv_key = [0x24u8; 64];
    priv_key[0] &= !7;
    priv_key[31] &= 0x7f;
    priv_key[31] |= 0x40;
    to_hex(&priv_key)
}

#[test]
fn clap_definition_passes_debug_assert() {
    Cli::command().debug_assert();
}

#[test]
fn parses_all_global_flags_and_connection_subcommands() {
    let c = parse(&[
        "--serial",
        "COM5",
        "--baud",
        "57600",
        "--lines",
        "off-off",
        "--json",
        "--timeout",
        "30",
        "--no-save",
        "status",
    ]);
    assert_eq!(c.conn.serial.as_deref(), Some("COM5"));
    assert_eq!(c.conn.baud, Some(57_600));
    assert_eq!(c.conn.lines, Some(SerialLines::OffOff));
    assert!(c.json);
    assert_eq!(c.timeout, 30);
    assert!(c.no_save);
    assert!(matches!(c.command, Some(Commands::Status)));

    let scan = parse(&["scan", "--ble", "--serial", "--seconds", "7"]);
    assert!(matches!(
        scan.command,
        Some(Commands::Scan {
            ble: true,
            serial: true,
            seconds: 7
        })
    ));

    let pair = parse(&["pair", "AABBCCDDEEFF", "--pin", "123456"]);
    assert!(matches!(
        pair.command,
        Some(Commands::Pair { ref address, ref pin })
            if address == "AABBCCDDEEFF" && pin.as_deref() == Some("123456")
    ));

    let r_list = parse(&["radios"]);
    assert!(matches!(r_list.command, Some(Commands::Radios { action: None })));
    let r_list2 = parse(&["radios", "list"]);
    assert!(matches!(
        r_list2.command,
        Some(Commands::Radios {
            action: Some(RadiosCommand::List)
        })
    ));
    let r_forget = parse(&["radios", "forget", "serial-COM5"]);
    assert!(matches!(
        r_forget.command,
        Some(Commands::Radios {
            action: Some(RadiosCommand::Forget { ref id })
        }) if id == "serial-COM5"
    ));
    let r_ac = parse(&["radios", "auto-connect", "on"]);
    assert!(matches!(
        r_ac.command,
        Some(Commands::Radios {
            action: Some(RadiosCommand::AutoConnect { enabled: true })
        })
    ));
    let r_ss = parse(&[
        "radios",
        "serial-set",
        "COM5",
        "--baud",
        "230400",
        "--lines",
        "on-off",
    ]);
    assert_eq!(r_ss.conn.baud, Some(230_400));
    assert_eq!(r_ss.conn.lines, Some(SerialLines::OnOff));
    assert!(matches!(
        r_ss.command,
        Some(Commands::Radios {
            action: Some(RadiosCommand::SerialSet { ref port, reset: false })
        }) if port == "COM5"
    ));

    let journal = parse(&[
        "journal",
        "COM5",
        "--baud",
        "115200",
        "--lines",
        "auto",
        "--seconds",
        "5",
    ]);
    assert_eq!(journal.conn.baud, Some(115_200));
    assert_eq!(journal.conn.lines, Some(SerialLines::Auto));
    assert!(matches!(
        journal.command,
        Some(Commands::Journal { ref port, seconds: 5 }) if port == "COM5"
    ));
}

#[test]
fn parses_all_chat_message_reaction_and_channel_subcommands() {
    let msgs = parse(&["messages", "Alice", "-n", "15", "--search", "hello"]);
    assert!(matches!(
        msgs.command,
        Some(Commands::Messages { ref target, limit: 15, ref search })
            if target == "Alice" && search.as_deref() == Some("hello")
    ));

    let send = parse(&["send", "Alice", "hello", "world", "--flood", "-w"]);
    assert!(matches!(
        send.command,
        Some(Commands::Send { ref target, ref text, channel: false, flood: true, wait: true })
            if target == "Alice" && text == &vec!["hello".to_string(), "world".to_string()]
    ));

    let send_ch = parse(&["send", "#test", "hi", "-c"]);
    assert!(matches!(
        send_ch.command,
        Some(Commands::Send { channel: true, .. })
    ));

    let react = parse(&["react", "Alice", "m1", "👍"]);
    assert!(matches!(
        react.command,
        Some(Commands::React { ref target, ref msg_id, ref emoji })
            if target == "Alice" && msg_id == "m1" && emoji == "👍"
    ));

    assert!(matches!(
        parse(&["msg", "retry", "Alice", "m1", "--flood"]).command,
        Some(Commands::Msg {
            action: MsgCommand::Retry { flood: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["msg", "cancel", "Alice", "m1"]).command,
        Some(Commands::Msg {
            action: MsgCommand::Cancel { .. }
        })
    ));
    assert!(matches!(
        parse(&["msg", "delete", "Alice", "m1"]).command,
        Some(Commands::Msg {
            action: MsgCommand::Delete { .. }
        })
    ));
    assert!(matches!(
        parse(&["msg", "clear", "Alice"]).command,
        Some(Commands::Msg {
            action: MsgCommand::Clear { .. }
        })
    ));

    assert!(matches!(
        parse(&["channels"]).command,
        Some(Commands::Channels { action: None })
    ));
    assert!(matches!(
        parse(&["channels", "list"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::List)
        })
    ));
    assert!(matches!(
        parse(&["channels", "create", "#mesh", "--slot", "4"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Create {
                slot: Some(4),
                secret: None,
                random: false,
                ..
            })
        })
    ));
    assert!(matches!(
        parse(&[
            "channels",
            "create",
            "Priv",
            "--secret",
            "0123456789abcdef0123456789abcdef"
        ])
        .command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Create {
                secret: Some(_),
                random: false,
                ..
            })
        })
    ));
    assert!(matches!(
        parse(&["channels", "create", "Priv", "--random"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Create { random: true, .. })
        })
    ));
    assert!(matches!(
        parse(&["channels", "delete", "2"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Delete { slot: 2 })
        })
    ));
    assert!(matches!(
        parse(&["channels", "region", "1", "#omsk"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Region {
                region_name: Some(_),
                clear: false,
                ..
            })
        })
    ));
    assert!(matches!(
        parse(&["channels", "region", "1", "--clear"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Region {
                region_name: None,
                clear: true,
                ..
            })
        })
    ));
    assert!(matches!(
        parse(&["channels", "share", "0"]).command,
        Some(Commands::Channels {
            action: Some(ChannelsCommand::Share { .. })
        })
    ));

    assert!(matches!(
        parse(&["listen", "--air", "--frames"]).command,
        Some(Commands::Listen {
            air: true,
            frames: true
        })
    ));
    assert!(matches!(
        parse(&["advert", "--flood"]).command,
        Some(Commands::Advert { flood: true })
    ));
}

#[test]
fn parses_all_contacts_mesh_route_survey_radio_and_data_subcommands() {
    // Contacts (both `contacts --kind ...` and `contacts list --kind ...`)
    assert!(matches!(
        parse(&[
            "contacts",
            "--kind",
            "repeater",
            "--sort",
            "hops",
            "--silent-days",
            "30",
            "--search",
            "Hill"
        ])
        .command,
        Some(Commands::Contacts {
            list: ContactListArgs {
                kind: Some(_),
                sort: Some(_),
                silent_days: Some(30),
                search: Some(_)
            },
            action: None
        })
    ));
    assert!(matches!(
        parse(&["contacts", "list", "--kind", "favourites", "--sort", "near"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::List(ContactListArgs {
                kind: Some(_),
                sort: Some(_),
                ..
            })),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "add", "aabb", "--name", "Peer"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Add { name: Some(_), .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "rename", "Alice", "Alice2"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Rename { .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "place", "Alice", "-33.8688", "151.2093"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Place { lat, lon, .. }),
            ..
        }) if (lat + 33.8688).abs() < 1e-4 && (lon - 151.2093).abs() < 1e-4
    ));
    assert!(matches!(
        parse(&["contacts", "fav", "Alice", "on"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Fav { enabled: true, .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "trust", "Alice", "off"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Trust { enabled: false, .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "remote", "Alice", "on"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Remote { enabled: true, .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "share", "Alice", "--uri-only"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Share { uri_only: true, .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "remove", "Alice"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Remove { .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "removed"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Removed),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "restore", "1122"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Restore { .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "forget-removed", "1122"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::ForgetRemoved { .. }),
            ..
        })
    ));
    assert!(matches!(
        parse(&["contacts", "tidy", "--days", "14", "--apply"]).command,
        Some(Commands::Contacts {
            action: Some(ContactsCommand::Tidy {
                days: 14,
                apply: true
            }),
            ..
        })
    ));

    // Node subcommands
    assert!(matches!(
        parse(&["node", "login", "Hill", "admin", "--relearn"]).command,
        Some(Commands::Node {
            action: NodeCommand::Login { relearn: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "logout", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::Logout { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "cli", "Hill", "get", "name"]).command,
        Some(Commands::Node {
            action: NodeCommand::Cli { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "clear-console", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::ClearConsole { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "status", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::Status { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "telemetry", "Weather"]).command,
        Some(Commands::Node {
            action: NodeCommand::Telemetry { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "neighbours", "Hill", "--all"]).command,
        Some(Commands::Node {
            action: NodeCommand::Neighbours { all: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "access", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::Access { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "owner", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::Owner { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "mcrs", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::Mcrs { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "reset-clock", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::ResetClock { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "sensor-series", "Weather", "--hours", "12"]).command,
        Some(Commands::Node {
            action: NodeCommand::SensorSeries { hours: 12, .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "watch", "Weather", "--off"]).command,
        Some(Commands::Node {
            action: NodeCommand::Watch { off: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "forget", "Hill"]).command,
        Some(Commands::Node {
            action: NodeCommand::Forget { .. }
        })
    ));
    assert!(matches!(
        parse(&["node", "discover", "--filter", "4", "--seconds", "2"]).command,
        Some(Commands::Node {
            action: NodeCommand::Discover {
                filter: 4,
                seconds: 2
            }
        })
    ));

    // Route & Survey
    assert!(matches!(
        parse(&["route", "show", "Alice"]).command,
        Some(Commands::Route {
            action: RouteCommand::Show { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "set", "Alice", "aa,bb"]).command,
        Some(Commands::Route {
            action: RouteCommand::Set { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "reset", "Alice"]).command,
        Some(Commands::Route {
            action: RouteCommand::Reset { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "flood", "Alice", "on"]).command,
        Some(Commands::Route {
            action: RouteCommand::Flood { enabled: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "auto-reset", "Alice", "60"]).command,
        Some(Commands::Route {
            action: RouteCommand::AutoReset { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "defaults", "--reset-after", "120", "--nodes-too", "on"]).command,
        Some(Commands::Route {
            action: RouteCommand::Defaults {
                reset_after: Some(_),
                nodes_too: Some(true)
            }
        })
    ));
    assert!(matches!(
        parse(&["route", "sweep"]).command,
        Some(Commands::Route {
            action: RouteCommand::Sweep
        })
    ));
    assert!(matches!(
        parse(&["route", "trace", "aa,bb"]).command,
        Some(Commands::Route {
            action: RouteCommand::Trace { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "path-discover", "Hill"]).command,
        Some(Commands::Route {
            action: RouteCommand::PathDiscover { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "advert-path", "Hill"]).command,
        Some(Commands::Route {
            action: RouteCommand::AdvertPath { .. }
        })
    ));
    assert!(matches!(
        parse(&["route", "ping", "Hill", "--once"]).command,
        Some(Commands::Route {
            action: RouteCommand::Ping {
                once: true,
                rounds: None,
                ..
            }
        })
    ));
    assert!(matches!(
        parse(&["route", "ping", "Hill", "--rounds", "3"]).command,
        Some(Commands::Route {
            action: RouteCommand::Ping {
                once: false,
                rounds: Some(3),
                ..
            }
        })
    ));
    assert!(matches!(
        parse(&["route", "find-detour", "Hill"]).command,
        Some(Commands::Route {
            action: RouteCommand::FindDetour { .. }
        })
    ));
    assert!(matches!(
        parse(&["survey", "ask"]).command,
        Some(Commands::Survey {
            action: SurveyCommand::Ask
        })
    ));
    assert!(matches!(
        parse(&["survey", "regions", "--seconds", "2"]).command,
        Some(Commands::Survey {
            action: SurveyCommand::Regions { seconds: Some(2) }
        })
    ));

    // Radio
    assert!(matches!(
        parse(&["radio", "coords", "-33.8", "151.2"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Coords { .. }
        })
    ));
    assert!(matches!(
        parse(&["radio", "tx-power", "-5"]).command,
        Some(Commands::Radio {
            action: RadioCommand::TxPower { dbm: -5 }
        })
    ));
    assert!(matches!(
        parse(&[
            "radio",
            "rf",
            "--freq-khz",
            "869525",
            "--bw-hz",
            "250000",
            "--sf",
            "11",
            "--cr",
            "5",
            "--repeat",
            "on"
        ])
        .command,
        Some(Commands::Radio {
            action: RadioCommand::Rf {
                repeat: Some(true),
                ..
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "path-hash-mode", "1"]).command,
        Some(Commands::Radio {
            action: RadioCommand::PathHashMode { mode: 1 }
        })
    ));
    assert!(matches!(
        parse(&["radio", "send-tries", "4"]).command,
        Some(Commands::Radio {
            action: RadioCommand::SendTries { tries: 4 }
        })
    ));
    assert!(matches!(
        parse(&["radio", "chemistry", "lifepo4"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Chemistry { chemistry: Some(_) }
        })
    ));
    assert!(matches!(
        parse(&["radio", "stats"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Stats
        })
    ));
    assert!(matches!(
        parse(&["radio", "telemetry"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Telemetry
        })
    ));
    assert!(matches!(
        parse(&["radio", "clock-sync"]).command,
        Some(Commands::Radio {
            action: RadioCommand::ClockSync
        })
    ));
    assert!(matches!(
        parse(&["radio", "tz-sync"]).command,
        Some(Commands::Radio {
            action: RadioCommand::TzSync
        })
    ));
    assert!(matches!(
        parse(&["radio", "auto-add", "set", "--config", "6", "--max-hops", "3"]).command,
        Some(Commands::Radio {
            action: RadioCommand::AutoAdd {
                action: Some(AutoAddCommand::Set {
                    config: 6,
                    max_hops: 3
                })
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "tuning", "set", "--rx-delay", "0.5", "--airtime", "1.2"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Tuning {
                action: Some(TuningCommand::Set { .. })
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "vars", "set", "gps", "1"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Vars {
                action: Some(VarsCommand::Set { .. })
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "wifi", "set", "MyNet", "Secret"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Wifi {
                action: Some(WifiCommand::Set { .. })
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "wifi", "password"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Wifi {
                action: Some(WifiCommand::Password)
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "flood-scope", "set", "#omsk"]).command,
        Some(Commands::Radio {
            action: RadioCommand::FloodScope {
                action: Some(FloodScopeCommand::Set { .. })
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "pin", "123456", "--reboot"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Pin {
                pin: 123_456,
                reboot: true
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "key", "export"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Key {
                action: Some(KeyCommand::Export)
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "alerts", "silence"]).command,
        Some(Commands::Radio {
            action: RadioCommand::Alerts {
                action: Some(AlertsCommand::Silence)
            }
        })
    ));
    assert!(matches!(
        parse(&["radio", "power-off", "--yes"]).command,
        Some(Commands::Radio {
            action: RadioCommand::PowerOff { yes: true }
        })
    ));
    assert!(matches!(
        parse(&["radio", "factory-reset", "--yes"]).command,
        Some(Commands::Radio {
            action: RadioCommand::FactoryReset { yes: true }
        })
    ));

    // Backup, History, Air, Frames, Tools
    assert!(matches!(
        parse(&["backup", "export", "out.json"]).command,
        Some(Commands::Backup {
            action: BackupCommand::Export { path: Some(_), .. }
        })
    ));
    assert!(matches!(
        parse(&["backup", "preview", "out.json"]).command,
        Some(Commands::Backup {
            action: BackupCommand::Preview { .. }
        })
    ));
    assert!(matches!(
        parse(&["backup", "restore", "out.json", "--yes"]).command,
        Some(Commands::Backup {
            action: BackupCommand::Restore { yes: true, .. }
        })
    ));
    let hist = parse(&[
        "--target",
        "demo",
        "history",
        "export",
        "chat.md",
        "--format",
        "md",
        "--target",
        "Alice",
    ]);
    assert_eq!(hist.conn.target.as_deref(), Some("demo"));
    assert!(matches!(
        hist.command,
        Some(Commands::History {
            action: HistoryCommand::Export {
                ref format,
                ref target,
                ..
            }
        }) if format == "md" && target.as_deref() == Some("Alice")
    ));
    assert!(matches!(
        parse(&["history", "preview", "h.json"]).command,
        Some(Commands::History {
            action: HistoryCommand::Preview { .. }
        })
    ));
    assert!(matches!(
        parse(&["history", "import", "h.json", "--yes"]).command,
        Some(Commands::History {
            action: HistoryCommand::Import { yes: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["air", "--seconds", "2"]).command,
        Some(Commands::Air { seconds: 2 })
    ));
    assert!(matches!(
        parse(&["frames", "--seconds", "2"]).command,
        Some(Commands::Frames { seconds: 2 })
    ));
    assert!(matches!(
        parse(&[
            "tools",
            "airtime",
            "--bytes",
            "100",
            "--freq-khz",
            "869525",
            "--bw-hz",
            "250000",
            "--sf",
            "11",
            "--cr",
            "5"
        ])
        .command,
        Some(Commands::Tools {
            action: ToolsCommand::Airtime { bytes: 100, .. }
        })
    ));
    assert!(matches!(
        parse(&[
            "tools",
            "los",
            "-33.8,151.2",
            "-33.85,151.25",
            "--h1",
            "10",
            "--h2",
            "20",
            "--freq-mhz",
            "915.0"
        ])
        .command,
        Some(Commands::Tools {
            action: ToolsCommand::Los { .. }
        })
    ));
    assert!(matches!(
        parse(&["tools", "budget", "hello", "mesh", "--channel"]).command,
        Some(Commands::Tools {
            action: ToolsCommand::Budget { channel: true, .. }
        })
    ));
    assert!(matches!(
        parse(&["tools", "uri-parse", "meshcore://contact/add?public_key=aa"]).command,
        Some(Commands::Tools {
            action: ToolsCommand::UriParse { .. }
        })
    ));
}

#[test]
fn connection_args_resolve_serial_prefs_overrides_and_fallback() {
    let mut cfg = CliConfig::default();
    let saved_opts = SerialOptions::new(57_600, SerialLines::OffOff);
    cfg.set_serial_options("COM5", saved_opts);

    // 1. Saved per-port preferences apply when --baud / --lines are omitted.
    let conn = ConnectionArgs {
        serial: Some("COM5".into()),
        ..Default::default()
    };
    assert_eq!(
        conn.resolve(&cfg).unwrap(),
        Some(TransportTarget::Serial {
            port_name: "COM5".into(),
            options: Some(saved_opts),
        })
    );

    // 2. Explicit --baud overrides saved baud while keeping saved lines.
    let conn_override = ConnectionArgs {
        serial: Some("COM5".into()),
        baud: Some(230_400),
        ..Default::default()
    };
    assert_eq!(
        conn_override.resolve(&cfg).unwrap(),
        Some(TransportTarget::Serial {
            port_name: "COM5".into(),
            options: Some(SerialOptions::new(230_400, SerialLines::OffOff)),
        })
    );

    // 3. Bootloader 1200 baud is rejected.
    let bad_baud = ConnectionArgs {
        serial: Some("COM5".into()),
        baud: Some(1200),
        ..Default::default()
    };
    assert!(bad_baud.resolve(&cfg).is_err());

    // 4. Auto-connect fallback uses saved_radios.first() when last_target is None.
    cfg.last_target = None;
    cfg.saved_radios.push(SavedRadio {
        target: TransportTarget::Tcp {
            host: "10.0.0.8".into(),
            port: 5000,
        },
        name: Some("Roof".into()),
        last_connected_ms: 1000,
        serial_opts: None,
    });
    assert_eq!(
        ConnectionArgs::default().resolve(&cfg).unwrap(),
        Some(TransportTarget::Tcp {
            host: "10.0.0.8".into(),
            port: 5000,
        })
    );

    // 5. last_target takes precedence over saved_radios.first().
    cfg.last_target = Some(TransportTarget::Serial {
        port_name: "COM5".into(),
        options: None,
    });
    assert_eq!(
        ConnectionArgs::default().resolve(&cfg).unwrap(),
        Some(TransportTarget::Serial {
            port_name: "COM5".into(),
            options: Some(saved_opts),
        })
    );
}

#[test]
fn resolvers_and_parsers_handle_edge_cases() {
    assert_eq!(parse_on_off("on"), Ok(true));
    assert_eq!(parse_on_off("OFF"), Ok(false));
    assert!(parse_on_off("maybe").is_err());

    assert_eq!(contact_kind_label(ADV_TYPE_CHAT), "chat");
    assert_eq!(contact_kind_label(ADV_TYPE_REPEATER), "repeater");
    assert_eq!(format_hops(OUT_PATH_UNKNOWN), "flood");
    assert_eq!(format_hops(0), "direct");
    assert_eq!(format_hops(2), "2h");
    assert_eq!(short_key("0123456789abcdef"), "0123456789ab");

    assert_eq!(parse_battery_chemistry("lifepo4"), Ok(BatteryChemistry::Lifepo4));
    assert_eq!(parse_battery_chemistry("lto1s"), Ok(BatteryChemistry::Lto1s));
    assert!(parse_battery_chemistry("nuclear").is_err());

    let (len, hex, bytes, flags) = parse_path_hex("direct", 1).unwrap();
    assert_eq!((len, bytes.len(), flags), (0, 0, 0));
    assert_eq!(hex.len(), 128);

    let (len1, _, bytes1, flags1) = parse_path_hex("aa,bb", 1).unwrap();
    assert_eq!((len1, bytes1, flags1), (2, vec![0xaa, 0xbb], 0));

    let (len2, _, bytes2, flags2) = parse_path_hex("aabb,ccdd", 1).unwrap();
    assert_eq!(
        (len2, bytes2, flags2),
        ((1 << 6) | 2, vec![0xaa, 0xbb, 0xcc, 0xdd], 1)
    );
    assert!(parse_path_hex("abc", 1).is_err());

    let contacts = vec![
        ContactRecord {
            public_key: "11".repeat(32),
            kind: ADV_TYPE_CHAT,
            flags: 0,
            out_path_len: 0,
            out_path: "0".repeat(128),
            name: "Alice".into(),
            last_advert: 0,
            lat: 0.0,
            lon: 0.0,
            last_mod: 0,
            last_heard_at: None,
            path_since: None,
        },
        ContactRecord {
            public_key: "22".repeat(32),
            kind: ADV_TYPE_REPEATER,
            flags: 0,
            out_path_len: 1,
            out_path: "0".repeat(128),
            name: "Hill Repeater".into(),
            last_advert: 0,
            lat: 0.0,
            lon: 0.0,
            last_mod: 0,
            last_heard_at: None,
            path_since: None,
        },
    ];
    assert_eq!(resolve_contact(&contacts, "alice").unwrap().name, "Alice");
    assert_eq!(resolve_contact(&contacts, "2222").unwrap().name, "Hill Repeater");
    assert!(resolve_contact(&contacts, "nobody").is_err());

    let channels = vec![
        ChannelRecord {
            index: 0,
            name: "Public".into(),
            secret: "8b3387e9c5cdea6ac9e5edbaa115cd72".into(),
        },
        ChannelRecord {
            index: 1,
            name: "#test".into(),
            secret: "aa".repeat(16),
        },
    ];
    assert_eq!(resolve_channel(&channels, "0").unwrap().name, "Public");
    assert_eq!(resolve_channel(&channels, "test").unwrap().index, 1);
    assert!(resolve_channel(&channels, "missing").is_err());

    let msgs = vec![MessageRecord {
        room_author_prefix: None,
        id: "msg-abc123".into(),
        conversation: "ch:0".into(),
        direction: MessageDirection::In,
        text: "hello".into(),
        sender_name: Some("Alice".into()),
        timestamp: 100,
        received_at: 100_000,
        snr: Some(8.0),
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
        sent_at: 100_000,
        max_attempts: 0,
        next_retry_at: None,
        past_ack_tags: vec![],
        past_stamps: vec![],
        channel_fingerprint: None,
    }];
    assert_eq!(resolve_message(&msgs, "last").unwrap().id, "msg-abc123");
    assert_eq!(resolve_message(&msgs, "msg-abc").unwrap().id, "msg-abc123");
    assert!(resolve_message(&msgs, "nope").is_err());

    let mut removed = BTreeMap::new();
    removed.insert(
        contacts[0].public_key.clone(),
        RemovedContactRecord {
            contact: contacts[0].clone(),
            at_ms: 1000,
            by: "you".into(),
        },
    );
    assert_eq!(
        resolve_removed_contact(&removed, "1111").unwrap().contact.name,
        "Alice"
    );
    assert!(resolve_removed_contact(&removed, "9999").is_err());
}

#[test]
fn offline_commands_execute_without_radio() {
    let cfg = CliConfig::default();

    // Presets & Chemistry (with --no-save)
    run(&parse(&["--no-save", "radio", "presets"]), &cfg).unwrap();
    run(&parse(&["--no-save", "--json", "radio", "presets"]), &cfg).unwrap();
    run(&parse(&["--no-save", "radio", "chemistry"]), &cfg).unwrap();
    run(&parse(&["--no-save", "--json", "radio", "chemistry", "lifepo4"]), &cfg).unwrap();
    assert!(run(&parse(&["--no-save", "radio", "chemistry", "bogus"]), &cfg).is_err());

    // Offline radios management (in-memory, persist=false)
    let mut mut_cfg = CliConfig::default();
    mut_cfg.remember_radio(
        TransportTarget::Tcp {
            host: "192.168.1.9".into(),
            port: 5000,
        },
        Some("Bench".into()),
        1_700_000_000_000,
    );
    let conn = ConnectionArgs {
        baud: Some(57_600),
        lines: Some(SerialLines::OffOff),
        ..Default::default()
    };
    cmd_radios(Some(&RadiosCommand::List), &conn, &mut mut_cfg, false, true).unwrap();
    cmd_radios(
        Some(&RadiosCommand::AutoConnect { enabled: true }),
        &conn,
        &mut mut_cfg,
        false,
        true,
    )
    .unwrap();
    assert!(mut_cfg.auto_connect);
    cmd_radios(
        Some(&RadiosCommand::SerialSet {
            port: "COM5".into(),
            reset: false,
        }),
        &conn,
        &mut mut_cfg,
        false,
        true,
    )
    .unwrap();
    assert_eq!(
        mut_cfg.serial_options_for("COM5"),
        SerialOptions::new(57_600, SerialLines::OffOff)
    );
    cmd_radios(
        Some(&RadiosCommand::Forget {
            id: "tcp-192.168.1.9-5000".into(),
        }),
        &conn,
        &mut mut_cfg,
        false,
        true,
    )
    .unwrap();
    assert!(mut_cfg.saved_radios.is_empty());

    // Offline tools: airtime, los, budget, uri-parse
    run(
        &parse(&[
            "tools",
            "airtime",
            "--bytes",
            "64",
            "--freq-khz",
            "869525",
            "--bw-hz",
            "250000",
            "--sf",
            "11",
            "--cr",
            "5",
        ]),
        &cfg,
    )
    .unwrap();
    run(
        &parse(&[
            "--json",
            "tools",
            "los",
            "55.000,73.000",
            "55.027,73.000",
            "--h1",
            "15",
            "--h2",
            "15",
            "--freq-mhz",
            "869.525",
        ]),
        &cfg,
    )
    .unwrap();
    run(
        &parse(&["tools", "budget", "Hello", "Ommesh", "CLI", "--channel"]),
        &cfg,
    )
    .unwrap();
    let sample_uri = build_contact_uri(
        &"45".repeat(32),
        Some("Ridge"),
        Some(ADV_TYPE_REPEATER),
        Some(55.1),
        Some(73.2),
    )
    .unwrap();
    run(&parse(&["--json", "tools", "uri-parse", &sample_uri]), &cfg).unwrap();
}

#[test]
fn demo_e2e_chats_contacts_mesh_radio_and_data_surface() {
    let cfg = CliConfig::default();
    let timeout = Duration::from_secs(6);

    // 1. Top-level CLI invocations via `cli::run` against `--demo --no-save`
    run(&parse(&["--demo", "--no-save", "status"]), &cfg).unwrap();
    run(&parse(&["--demo", "--no-save", "--json", "status"]), &cfg).unwrap();
    run(&parse(&["--demo", "--no-save", "messages", "Alice", "-n", "5"]), &cfg).unwrap();
    run(
        &parse(&["--demo", "--no-save", "messages", "0", "--search", "Hill"]),
        &cfg,
    )
    .unwrap();
    run(
        &parse(&["--demo", "--no-save", "send", "Alice", "hello", "demo", "-w"]),
        &cfg,
    )
    .unwrap();
    run(
        &parse(&["--demo", "--no-save", "send", "#test", "channel", "ping", "-c", "--json"]),
        &cfg,
    )
    .unwrap();
    run(&parse(&["--demo", "--no-save", "advert", "--flood"]), &cfg).unwrap();
    run(
        &parse(&[
            "--demo",
            "--no-save",
            "contacts",
            "--kind",
            "repeater",
            "--sort",
            "hops",
        ]),
        &cfg,
    )
    .unwrap();
    run(&parse(&["--demo", "--no-save", "air", "--seconds", "1"]), &cfg).unwrap();
    run(&parse(&["--demo", "--no-save", "--json", "frames", "--seconds", "1"]), &cfg).unwrap();

    // 2. Stateful multi-step flows sharing one live Demo runtime
    let (rt, mut snap) = connect_and_wait_ready(
        TransportTarget::Demo,
        "OmmeshCliE2E".into(),
        false,
        timeout,
    )
    .expect("demo handshake succeeds");

    // Channels: list -> create #tag -> create --random -> region set/get/clear -> share -> delete
    chat::cmd_channels(&rt, &snap, None, timeout, false).unwrap();
    chat::cmd_channels(
        &rt,
        &snap,
        Some(&ChannelsCommand::Create {
            name_or_tag: "#meshcli".into(),
            slot: Some(4),
            secret: None,
            random: false,
        }),
        timeout,
        true,
    )
    .unwrap();
    chat::cmd_channels(
        &rt,
        &snap,
        Some(&ChannelsCommand::Create {
            name_or_tag: "PrivateOps".into(),
            slot: Some(5),
            secret: None,
            random: true,
        }),
        timeout,
        false,
    )
    .unwrap();
    chat::cmd_channels(
        &rt,
        &snap,
        Some(&ChannelsCommand::Region {
            slot: "1".into(),
            region_name: Some("#omsk".into()),
            clear: false,
        }),
        timeout,
        false,
    )
    .unwrap();
    chat::cmd_channels(
        &rt,
        &snap,
        Some(&ChannelsCommand::Share { slot: "0".into() }),
        timeout,
        true,
    )
    .unwrap();
    assert!(chat::cmd_channels(
        &rt,
        &snap,
        Some(&ChannelsCommand::Delete { slot: 0 }),
        timeout,
        false,
    )
    .is_err());
    chat::cmd_channels(
        &rt,
        &snap,
        Some(&ChannelsCommand::Delete { slot: 5 }),
        timeout,
        false,
    )
    .unwrap();

    // React + Msg cancel/delete/clear on Alice's existing message
    chat::cmd_react(&rt, &snap, "Alice", "last", "👍", timeout, true).unwrap();
    chat::cmd_msg(
        &rt,
        &snap,
        &MsgCommand::Delete {
            target: "Alice".into(),
            msg_id: "last".into(),
        },
        timeout,
        false,
    )
    .unwrap();

    // Contacts: add by URI, rename, place, fav, trust, remote, share --uri-only, remove -> restore, tidy
    let new_key = "ab".repeat(32);
    let uri = build_contact_uri(&new_key, Some("AddedNode"), Some(ADV_TYPE_CHAT), None, None).unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Add {
            key_or_uri: uri,
            name: None,
        }),
        timeout,
        true,
    )
    .unwrap();
    // Refresh snapshot after add
    rt.send(crate::runtime::RuntimeCmd::RefreshBattery);
    if let Ok(Some(s)) = crate::cli::wait_snapshot_until(&rt, Duration::from_secs(2), |s| {
        s.contacts.iter().any(|c| c.public_key == new_key)
    }) {
        snap = s;
    }
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Rename {
            node: "AddedNode".into(),
            name: "RenamedNode".into(),
        }),
        timeout,
        false,
    )
    .unwrap();
    rt.send(crate::runtime::RuntimeCmd::RefreshBattery);
    if let Ok(Some(s)) = crate::cli::wait_snapshot_until(&rt, Duration::from_secs(2), |s| {
        s.contacts
            .iter()
            .any(|c| c.public_key == new_key && c.name == "RenamedNode")
    }) {
        snap = s;
    }
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Place {
            node: "Alice".into(),
            lat: 55.05,
            lon: 73.35,
        }),
        timeout,
        false,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Fav {
            node: "Bob".into(),
            enabled: true,
        }),
        timeout,
        false,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Trust {
            node: "Hill".into(),
            enabled: true,
        }),
        timeout,
        false,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Remote {
            node: "Hill".into(),
            enabled: true,
        }),
        timeout,
        false,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Share {
            node: "Alice".into(),
            uri_only: true,
        }),
        timeout,
        true,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Tidy {
            days: 30,
            apply: false,
        }),
        timeout,
        false,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Remove {
            node: "RenamedNode".into(),
        }),
        timeout,
        false,
    )
    .unwrap();
    rt.send(crate::runtime::RuntimeCmd::RefreshBattery);
    if let Ok(Some(s)) = crate::cli::wait_snapshot_until(&rt, Duration::from_secs(2), |s| {
        s.removed_contacts.contains_key(&new_key)
    }) {
        snap = s;
    }
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Removed),
        timeout,
        false,
    )
    .unwrap();
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Restore {
            key_prefix: "abab".into(),
        }),
        timeout,
        false,
    )
    .unwrap();
    // Remove again and permanently forget from removed archive
    rt.send(crate::runtime::RuntimeCmd::RefreshBattery);
    if let Ok(Some(s)) = crate::cli::wait_snapshot_until(&rt, Duration::from_secs(2), |s| {
        s.contacts.iter().any(|c| c.public_key == new_key)
    }) {
        snap = s;
    }
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::Remove {
            node: "abab".into(),
        }),
        timeout,
        false,
    )
    .unwrap();
    rt.send(crate::runtime::RuntimeCmd::RefreshBattery);
    if let Ok(Some(s)) = crate::cli::wait_snapshot_until(&rt, Duration::from_secs(2), |s| {
        s.removed_contacts.contains_key(&new_key)
    }) {
        snap = s;
    }
    contacts::cmd_contacts(
        &rt,
        &snap,
        &ContactListArgs::default(),
        Some(&ContactsCommand::ForgetRemoved {
            key_prefix: "abab".into(),
        }),
        timeout,
        false,
    )
    .unwrap();

    // Node commands against Demo
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Login {
            node: "Hill".into(),
            password: "admin".into(),
            relearn: false,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Cli {
            node: "Hill".into(),
            command: vec!["stats".into()],
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::ClearConsole {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Status {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Telemetry {
            node: "Weather".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Neighbours {
            node: "Hill".into(),
            all: false,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Access {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Owner {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Mcrs {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::SensorSeries {
            node: "Weather".into(),
            hours: 1,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Watch {
            node: "Weather".into(),
            off: false,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Watch {
            node: "Weather".into(),
            off: true,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Discover {
            filter: 0,
            seconds: 1,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_node(
        &rt,
        &snap,
        &NodeCommand::Logout {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();

    // Route & Survey commands
    let hill = resolve_contact(&snap.contacts, "Hill").unwrap();
    let hill_hash = hill.public_key[..2].to_string();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::Show {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::Set {
            node: "Alice".into(),
            path_hex: hill_hash.clone(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::AutoReset {
            node: "Alice".into(),
            value: "60".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::Defaults {
            reset_after: Some("120".into()),
            nodes_too: Some(true),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(&rt, &snap, &RouteCommand::Sweep, timeout, false).unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::Trace {
            path_hex: hill_hash,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::PathDiscover {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::AdvertPath {
            node: "Hill".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::Ping {
            node: "Hill".into(),
            once: true,
            rounds: None,
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_route(
        &rt,
        &snap,
        &RouteCommand::Reset {
            node: "Alice".into(),
        },
        timeout,
        false,
    )
    .unwrap();
    mesh::cmd_survey(&rt, &snap, &SurveyCommand::Ask, timeout, false).unwrap();
    mesh::cmd_survey(
        &rt,
        &snap,
        &SurveyCommand::Regions { seconds: Some(1) },
        timeout,
        false,
    )
    .unwrap();

    // Radio commands
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Name {
            name: "DemoCLI".into(),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Coords {
            lat: 55.1,
            lon: 73.2,
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::TxPower { dbm: 18 },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Preset {
            id: "eu-uk".into(),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Rf {
            freq_khz: 869_525,
            bw_hz: 250_000,
            sf: 11,
            cr: 5,
            repeat: Some(false),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::PathHashMode { mode: 1 },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::SendTries { tries: 4 },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(&rt, &snap, &RadioCommand::Stats, &cfg, false, timeout, false).unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Telemetry,
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::ClockSync,
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::TzSync,
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::AutoAdd {
            action: Some(AutoAddCommand::Set {
                config: 6,
                max_hops: 2,
            }),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::AutoAdd {
            action: Some(AutoAddCommand::Get),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Tuning {
            action: Some(TuningCommand::Set {
                rx_delay: 0.4,
                airtime: 1.5,
            }),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Tuning {
            action: Some(TuningCommand::Get),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Vars {
            action: Some(VarsCommand::Set {
                key: "cli_test".into(),
                value: "ok".into(),
            }),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Vars {
            action: Some(VarsCommand::List),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Wifi {
            action: Some(WifiCommand::Status),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Wifi {
            action: Some(WifiCommand::Password),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::FloodScope {
            action: Some(FloodScopeCommand::Set {
                region: "#omsk".into(),
            }),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::FloodScope {
            action: Some(FloodScopeCommand::Clear),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Pin {
            pin: 654_321,
            reboot: false,
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Key {
            action: Some(KeyCommand::Export),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Key {
            action: Some(KeyCommand::Import {
                hex: valid_clamped_private_key_hex(),
                name: None,
                reboot: false,
            }),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Alerts {
            action: Some(AlertsCommand::Status),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Alerts {
            action: Some(AlertsCommand::Test),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Alerts {
            action: Some(AlertsCommand::Silence),
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::Cli {
            command: vec!["ver".into()],
        },
        &cfg,
        false,
        timeout,
        false,
    )
    .unwrap();
    // Safety guards require --yes
    assert!(radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::PowerOff { yes: false },
        &cfg,
        false,
        timeout,
        false,
    )
    .is_err());
    assert!(radio::cmd_radio(
        &rt,
        &snap,
        &RadioCommand::FactoryReset { yes: false },
        &cfg,
        false,
        timeout,
        false,
    )
    .is_err());

    // Backup & History roundtrip to temp directory
    let tmp_dir = std::env::temp_dir().join(format!(
        "ommesh-cli-cmd-test-{}",
        std::process::id()
    ));
    let _ = fs::remove_dir_all(&tmp_dir);
    fs::create_dir_all(&tmp_dir).unwrap();

    let backup_path = tmp_dir.join("demo-backup.json");
    data::cmd_backup(
        &rt,
        &snap,
        &BackupCommand::Export {
            path: Some(backup_path.clone()),
            include_key: false,
        },
        &cfg,
        timeout,
        true,
    )
    .unwrap();
    assert!(backup_path.exists());
    // Offline preview & online preview & restore guard & restore --yes
    data::cmd_backup_preview(&backup_path, None, false).unwrap();
    data::cmd_backup(
        &rt,
        &snap,
        &BackupCommand::Preview {
            path: backup_path.clone(),
        },
        &cfg,
        timeout,
        true,
    )
    .unwrap();
    assert!(data::cmd_backup(
        &rt,
        &snap,
        &BackupCommand::Restore {
            path: backup_path.clone(),
            yes: false,
        },
        &cfg,
        timeout,
        false,
    )
    .is_err());
    data::cmd_backup(
        &rt,
        &snap,
        &BackupCommand::Restore {
            path: backup_path,
            yes: true,
        },
        &cfg,
        timeout,
        true,
    )
    .unwrap();

    let hist_json = tmp_dir.join("history.json");
    let hist_md = tmp_dir.join("history.md");
    let hist_txt = tmp_dir.join("history.txt");
    data::cmd_history(
        &rt,
        &snap,
        &HistoryCommand::Export {
            path: Some(hist_json.clone()),
            format: "json".into(),
            target: None,
        },
        &cfg,
        timeout,
        true,
    )
    .unwrap();
    data::cmd_history(
        &rt,
        &snap,
        &HistoryCommand::Export {
            path: Some(hist_md.clone()),
            format: "md".into(),
            target: Some("0".into()),
        },
        &cfg,
        timeout,
        false,
    )
    .unwrap();
    data::cmd_history(
        &rt,
        &snap,
        &HistoryCommand::Export {
            path: Some(hist_txt.clone()),
            format: "txt".into(),
            target: None,
        },
        &cfg,
        timeout,
        false,
    )
    .unwrap();
    assert!(hist_json.exists() && hist_md.exists() && hist_txt.exists());
    data::cmd_history_preview(&hist_json, None, false).unwrap();
    data::cmd_history(
        &rt,
        &snap,
        &HistoryCommand::Preview {
            path: hist_json.clone(),
        },
        &cfg,
        timeout,
        true,
    )
    .unwrap();
    assert!(data::cmd_history(
        &rt,
        &snap,
        &HistoryCommand::Import {
            path: hist_json.clone(),
            yes: false,
        },
        &cfg,
        timeout,
        false,
    )
    .is_err());
    data::cmd_history(
        &rt,
        &snap,
        &HistoryCommand::Import {
            path: hist_json,
            yes: true,
        },
        &cfg,
        timeout,
        true,
    )
    .unwrap();

    let _ = fs::remove_dir_all(&tmp_dir);
    rt.shutdown();
}
