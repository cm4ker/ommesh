//! One-shot and streaming CLI subcommand implementations.

mod chat;
mod contacts;
mod data;
mod mesh;
mod radio;
mod spooler;
#[cfg(test)]
mod tests;

use std::collections::BTreeMap;
use std::io::{self, Write};
use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

use chrono::{DateTime, Local};
use meshcore_domain::battery::BatteryChemistry;
use meshcore_domain::routing::{encode_route, RoutingUiSnapshot};
use meshcore_protocol::bytes::from_hex;
use meshcore_protocol::codes::{
    ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM, ADV_TYPE_SENSOR, OUT_PATH_UNKNOWN,
};
use meshcore_protocol::lpp::LppReading;
use meshcore_session::{
    channel_conversation, contact_conversation, ChannelRecord, ContactRecord, MessageRecord,
    RemovedContactRecord, SessionSnapshot,
};
use meshcore_transport::{ble, open_serial_journal, serial, SerialJournalCmd, TransportTarget};
use serde::Serialize;
use serde_json::json;

use crate::runtime::{connect_and_wait_ready, RuntimeEvent, RuntimeHandle};
use crate::storage::{self, CliConfig};
use crate::{BackupCommand, Cli, Commands, HistoryCommand, RadioCommand, RadiosCommand};

pub fn run(cli: &Cli, cfg: &CliConfig) -> Result<(), String> {
    let Some(cmd) = &cli.command else {
        return Ok(());
    };

    let persist = !cli.no_save;

    match cmd {
        Commands::Tui => Ok(()),
        Commands::Scan {
            ble: only_ble,
            serial: only_serial,
            seconds,
        } => cmd_scan(*only_ble, *only_serial, *seconds, cli.json),
        Commands::Pair { address, pin } => cmd_pair(address, pin.as_deref(), cli.json),
        Commands::Radios { action } => {
            let mut cfg_mut = cfg.clone();
            cmd_radios(action.as_ref(), &cli.conn, &mut cfg_mut, persist, cli.json)
        }
        Commands::Journal { port, seconds } => {
            cmd_journal(port, *seconds, &cli.conn, cfg, cli.json)
        }
        Commands::Radio {
            action: RadioCommand::Presets,
        } => radio::cmd_presets(cli.json),
        Commands::Radio {
            action: RadioCommand::Chemistry { chemistry },
        } => {
            let mut cfg_mut = cfg.clone();
            radio::cmd_chemistry(chemistry.as_deref(), &mut cfg_mut, persist, cli.json)
        }
        Commands::Tools { action } => data::cmd_tools(action, cli.json),
        Commands::Backup {
            action: BackupCommand::Preview { path },
        } if !cli.conn.has_explicit_target() => data::cmd_backup_preview(path, None, cli.json),
        Commands::History {
            action: HistoryCommand::Preview { path },
        } if !cli.conn.has_explicit_target() => data::cmd_history_preview(path, None, cli.json),
        _ => {
            let target = require_target(cli, cfg)?;
            let timeout = Duration::from_secs(cli.timeout.max(3));
            let (rt, snap) =
                connect_and_wait_ready(target.clone(), cfg.app_name.clone(), persist, timeout)?;

            let res = match cmd {
                Commands::Status => chat::cmd_status(&rt, &snap, &target, cfg, timeout, cli.json),
                Commands::Contacts { list, action } => {
                    contacts::cmd_contacts(&rt, &snap, list, action.as_ref(), timeout, cli.json)
                }
                Commands::Channels { action } => {
                    chat::cmd_channels(&rt, &snap, action.as_ref(), timeout, cli.json)
                }
                Commands::Messages {
                    target: conv_arg,
                    limit,
                    search,
                } => chat::cmd_messages(&snap, conv_arg, *limit, search.as_deref(), cli.json),
                Commands::Send {
                    target: dest,
                    text,
                    channel,
                    flood,
                    wait,
                } => chat::cmd_send(
                    &rt,
                    &snap,
                    dest,
                    &text.join(" "),
                    *channel,
                    *flood,
                    *wait,
                    timeout,
                    cli.json,
                ),
                Commands::React {
                    target: dest,
                    msg_id,
                    emoji,
                } => chat::cmd_react(&rt, &snap, dest, msg_id, emoji, timeout, cli.json),
                Commands::Msg { action } => chat::cmd_msg(&rt, &snap, action, timeout, cli.json),
                Commands::Listen { air, frames } => {
                    chat::cmd_listen(&rt, &snap, *air, *frames, cli.json)
                }
                Commands::Advert { flood } => chat::cmd_advert(&rt, *flood, timeout, cli.json),
                Commands::Radio { action } => {
                    radio::cmd_radio(&rt, &snap, action, cfg, persist, timeout, cli.json)
                }
                Commands::Node { action } => mesh::cmd_node(&rt, &snap, action, timeout, cli.json),
                Commands::Route { action } => {
                    mesh::cmd_route(&rt, &snap, action, timeout, cli.json)
                }
                Commands::Survey { action } => {
                    mesh::cmd_survey(&rt, &snap, action, timeout, cli.json)
                }
                Commands::Backup { action } => {
                    data::cmd_backup(&rt, &snap, action, cfg, timeout, cli.json)
                }
                Commands::History { action } => {
                    data::cmd_history(&rt, &snap, action, cfg, timeout, cli.json)
                }
                Commands::Air { seconds } => {
                    data::cmd_air(&rt, &snap, *seconds, timeout, cli.json)
                }
                Commands::Frames { seconds } => {
                    data::cmd_frames(&rt, *seconds, timeout, cli.json)
                }
                Commands::Catchup { action } => {
                    spooler::cmd_catchup(&rt, &snap, action.as_ref(), timeout, cli.json)
                }
                Commands::Spooler { action } => {
                    spooler::cmd_spooler(&rt, &snap, action, timeout, cli.json)
                }
                Commands::Tui
                | Commands::Scan { .. }
                | Commands::Pair { .. }
                | Commands::Radios { .. }
                | Commands::Journal { .. }
                | Commands::Tools { .. } => Ok(()),
            };

            rt.shutdown();
            // Give runtime a brief moment to flush final snapshot to disk.
            std::thread::sleep(Duration::from_millis(40));
            res
        }
    }
}

fn require_target(cli: &Cli, cfg: &CliConfig) -> Result<TransportTarget, String> {
    cli.conn.resolve(cfg)?.ok_or_else(|| {
        "No radio target specified and no previous connection saved.\n\
         Pass one of: --demo, --serial <PORT>, --tcp <HOST[:PORT]>, --ble <ADDR>, or run `ommesh scan`."
            .to_string()
    })
}

// ---- Public helpers preserved at `crate::cli::*` for TUI & cross-module use ----

pub fn contact_kind_label(kind: u8) -> &'static str {
    match kind {
        ADV_TYPE_CHAT => "chat",
        ADV_TYPE_REPEATER => "repeater",
        ADV_TYPE_ROOM => "room",
        ADV_TYPE_SENSOR => "sensor",
        _ => "node",
    }
}

pub fn format_hops(out_path_len: u8) -> String {
    if out_path_len == OUT_PATH_UNKNOWN {
        "flood".into()
    } else {
        let hops = out_path_len & 0x3F;
        if hops == 0 {
            "direct".into()
        } else {
            format!("{hops}h")
        }
    }
}

pub fn format_ts(secs: u32) -> String {
    if secs == 0 {
        return "--:--".into();
    }
    DateTime::from_timestamp(secs as i64, 0)
        .map(|dt| dt.with_timezone(&Local).format("%H:%M:%S").to_string())
        .unwrap_or_else(|| "--:--".into())
}

pub fn short_key(hex: &str) -> &str {
    hex.get(..12).unwrap_or(hex)
}

pub fn format_lpp(r: &LppReading) -> String {
    match r {
        LppReading::Temperature { channel, celsius } => format!("ch{channel} temp {celsius:.1}°C"),
        LppReading::Humidity { channel, percent } => format!("ch{channel} humidity {percent:.1}%"),
        LppReading::Barometer { channel, hpa } => format!("ch{channel} pressure {hpa:.1} hPa"),
        LppReading::Voltage { channel, volts } => format!("ch{channel} voltage {volts:.2} V"),
        LppReading::Current { channel, amps } => format!("ch{channel} current {amps:.3} A"),
        LppReading::Power { channel, watts } => format!("ch{channel} power {watts} W"),
        LppReading::Percentage { channel, percent } => format!("ch{channel} {percent}%"),
        LppReading::Gps {
            channel,
            lat,
            lon,
            alt,
        } => format!("ch{channel} GPS {lat:.5}, {lon:.5} ({alt:.0}m)"),
        other => format!("{other:?}"),
    }
}

pub fn resolve_contact<'a>(
    contacts: &'a [ContactRecord],
    query: &str,
) -> Result<&'a ContactRecord, String> {
    let q = query.trim();
    if q.is_empty() {
        return Err("Contact name or key prefix cannot be empty".into());
    }
    let q_low = q.to_ascii_lowercase();
    // Exact public key match
    if let Some(c) = contacts
        .iter()
        .find(|c| c.public_key.eq_ignore_ascii_case(&q_low))
    {
        return Ok(c);
    }
    // Exact name match (case-insensitive)
    if let Some(c) = contacts.iter().find(|c| c.name.eq_ignore_ascii_case(q)) {
        return Ok(c);
    }
    // Unique public key prefix match
    let key_matches: Vec<&ContactRecord> = contacts
        .iter()
        .filter(|c| c.public_key.to_ascii_lowercase().starts_with(&q_low))
        .collect();
    if key_matches.len() == 1 {
        return Ok(key_matches[0]);
    }
    // Substring name match
    let name_matches: Vec<&ContactRecord> = contacts
        .iter()
        .filter(|c| c.name.to_lowercase().contains(&q_low))
        .collect();
    match name_matches.len() {
        1 => Ok(name_matches[0]),
        0 => Err(format!("No contact matching '{q}'")),
        _ => {
            let names: Vec<String> = name_matches
                .iter()
                .take(5)
                .map(|c| format!("{} ({})", c.name, short_key(&c.public_key)))
                .collect();
            Err(format!("Ambiguous contact '{q}': {}", names.join(", ")))
        }
    }
}

pub fn resolve_channel<'a>(
    channels: &'a [ChannelRecord],
    query: &str,
) -> Result<&'a ChannelRecord, String> {
    let q = query.trim();
    if let Ok(idx) = q.parse::<u8>() {
        if let Some(ch) = channels.iter().find(|c| c.index == idx) {
            return Ok(ch);
        }
    }
    let q_low = q.to_lowercase();
    if let Some(ch) = channels.iter().find(|c| c.name.to_lowercase() == q_low) {
        return Ok(ch);
    }
    let q_hash = if q_low.starts_with('#') {
        q_low.clone()
    } else {
        format!("#{q_low}")
    };
    if let Some(ch) = channels.iter().find(|c| c.name.to_lowercase() == q_hash) {
        return Ok(ch);
    }
    Err(format!("No channel matching '{q}'"))
}

// ---- Shared internal resolvers & runtime wait helpers ----

pub(crate) fn print_json<T: Serialize>(value: &T) {
    println!("{}", serde_json::to_string_pretty(value).unwrap());
}

pub(crate) fn resolve_conversation(
    snap: &SessionSnapshot,
    query: &str,
) -> Result<(String, String), String> {
    let q = query.trim();
    let q_low = q.to_ascii_lowercase();
    if q_low.starts_with("ch:") || q_low.starts_with("c:") || q_low.starts_with("p:") {
        return Ok((q_low.clone(), q_low));
    }
    if let Ok(ch) = resolve_channel(&snap.channels, q) {
        return Ok((
            channel_conversation(ch.index),
            format!("[#{}] {}", ch.index, ch.name),
        ));
    }
    let c = resolve_contact(&snap.contacts, q)?;
    Ok((contact_conversation(&c.public_key), c.name.clone()))
}

pub(crate) fn resolve_message<'a>(
    msgs: &'a [MessageRecord],
    id_query: &str,
) -> Result<&'a MessageRecord, String> {
    let q = id_query.trim();
    if q.is_empty() {
        return Err("Message ID cannot be empty".into());
    }
    if q.eq_ignore_ascii_case("last") || q.eq_ignore_ascii_case("latest") {
        return msgs
            .last()
            .ok_or_else(|| "Conversation has no messages".to_string());
    }
    if let Some(m) = msgs.iter().find(|m| m.id == q) {
        return Ok(m);
    }
    let q_low = q.to_ascii_lowercase();
    let matches: Vec<&MessageRecord> = msgs
        .iter()
        .filter(|m| m.id.to_ascii_lowercase().starts_with(&q_low))
        .collect();
    match matches.len() {
        1 => Ok(matches[0]),
        0 => Err(format!("No message matching ID '{q}'")),
        _ => Err(format!(
            "Ambiguous message ID prefix '{q}' ({} matches)",
            matches.len()
        )),
    }
}

pub(crate) fn resolve_removed_contact<'a>(
    removed: &'a BTreeMap<String, RemovedContactRecord>,
    query: &str,
) -> Result<&'a RemovedContactRecord, String> {
    let q = query.trim();
    if q.is_empty() {
        return Err("Key prefix or name cannot be empty".into());
    }
    let q_low = q.to_ascii_lowercase();
    if let Some(r) = removed.get(&q_low) {
        return Ok(r);
    }
    let key_matches: Vec<&RemovedContactRecord> = removed
        .values()
        .filter(|r| r.contact.public_key.to_ascii_lowercase().starts_with(&q_low))
        .collect();
    if key_matches.len() == 1 {
        return Ok(key_matches[0]);
    }
    let name_matches: Vec<&RemovedContactRecord> = removed
        .values()
        .filter(|r| r.contact.name.to_lowercase().contains(&q_low))
        .collect();
    match name_matches.len() {
        1 => Ok(name_matches[0]),
        0 => Err(format!("No removed contact matching '{q}'")),
        _ => Err(format!(
            "Ambiguous removed contact '{q}' ({} matches)",
            name_matches.len()
        )),
    }
}

pub(crate) fn parse_battery_chemistry(raw: &str) -> Result<BatteryChemistry, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "liion" | "li-ion" => Ok(BatteryChemistry::Liion),
        "linear" => Ok(BatteryChemistry::Linear),
        "lifepo4" | "lfp" => Ok(BatteryChemistry::Lifepo4),
        "naion" | "na-ion" => Ok(BatteryChemistry::Naion),
        "lto1s" => Ok(BatteryChemistry::Lto1s),
        "lto2s" | "lto" => Ok(BatteryChemistry::Lto2s),
        "none" | "off" => Ok(BatteryChemistry::None),
        other => Err(format!(
            "Unknown battery chemistry '{other}' (expected: liion, linear, lifepo4, naion, lto1s, lto2s, none)"
        )),
    }
}

pub(crate) fn validate_coords(lat: f64, lon: f64) -> Result<(), String> {
    if !lat.is_finite() || !(-90.0..=90.0).contains(&lat) {
        return Err(format!("Latitude out of range [-90, 90]: {lat}"));
    }
    if !lon.is_finite() || !(-180.0..=180.0).contains(&lon) {
        return Err(format!("Longitude out of range [-180, 180]: {lon}"));
    }
    Ok(())
}

/// Parses a user-supplied relay path (`direct`, `""`, `aa,bb`, `aa bb`, `aabbccdd`, etc.)
/// into `(out_path_len, padded_out_path_hex, raw_path_bytes, trace_flags)`.
pub(crate) fn parse_path_hex(
    raw: &str,
    default_hash_bytes: usize,
) -> Result<(u8, String, Vec<u8>, u8), String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("direct") || trimmed == "0" {
        let enc = encode_route(&[], default_hash_bytes.clamp(1, 3))
            .ok_or_else(|| "Failed to encode direct route".to_string())?;
        return Ok((enc.out_path_len, enc.out_path_hex, Vec::new(), 0));
    }

    let tokens: Vec<String> = if trimmed.contains([',', ' ', ':', ';', '-', '/']) {
        trimmed
            .split(|c: char| matches!(c, ',' | ' ' | ':' | ';' | '-' | '/'))
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|s| s.to_ascii_lowercase())
            .collect()
    } else {
        let clean = trimmed.to_ascii_lowercase();
        if clean.len() % 2 != 0 || !clean.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(format!("Invalid hex path '{raw}'"));
        }
        let chunk_chars = {
            let preferred = default_hash_bytes.clamp(1, 3) * 2;
            if clean.len() % preferred == 0 {
                preferred
            } else {
                2
            }
        };
        clean
            .as_bytes()
            .chunks(chunk_chars)
            .map(|c| String::from_utf8_lossy(c).into_owned())
            .collect()
    };

    if tokens.is_empty() {
        return Err(format!("Empty relay path '{raw}'"));
    }
    let width = tokens[0].len();
    if !matches!(width, 2 | 4 | 6)
        || tokens
            .iter()
            .any(|t| t.len() != width || !t.bytes().all(|b| b.is_ascii_hexdigit()))
    {
        return Err(format!(
            "Invalid relay path '{raw}': every relay hash must be equal-width 1, 2, or 3 bytes hex (2, 4, or 6 hex chars)"
        ));
    }
    let hash_bytes = width / 2;
    let enc = encode_route(&tokens, hash_bytes)
        .ok_or_else(|| format!("Relay path '{raw}' exceeds maximum hop/byte capacity"))?;
    let joined = tokens.join("");
    let raw_bytes = from_hex(&joined).map_err(|e| e.to_string())?;
    let flags = (hash_bytes - 1) as u8;
    Ok((enc.out_path_len, enc.out_path_hex, raw_bytes, flags))
}

pub(crate) fn radio_hash_bytes(snap: &SessionSnapshot) -> usize {
    snap.device_info
        .as_ref()
        .and_then(|d| d.path_hash_mode)
        .map(|m| usize::from((m & 0x03).min(2)) + 1)
        .unwrap_or(1)
}

pub(crate) fn local_tz_offset_min() -> i32 {
    Local::now().offset().local_minus_utc() / 60
}

pub(crate) fn format_ms_ts(ms: i64) -> String {
    if ms <= 0 {
        return "-".into();
    }
    DateTime::from_timestamp_millis(ms)
        .map(|dt| dt.with_timezone(&Local).format("%Y-%m-%d %H:%M:%S").to_string())
        .unwrap_or_else(|| "-".into())
}

pub(crate) fn wait_brief_settle(
    rt: &RuntimeHandle,
    duration: Duration,
) -> Result<Option<SessionSnapshot>, String> {
    let deadline = Instant::now() + duration;
    let mut saw_change = false;
    let mut latest: Option<SessionSnapshot> = None;
    while Instant::now() < deadline {
        let wait = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(80));
        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected".into()));
            }
            Ok(RuntimeEvent::Snapshot(s)) => {
                latest = Some(*s);
                if saw_change {
                    return Ok(latest);
                }
                saw_change = true;
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {
                if saw_change {
                    return Ok(latest);
                }
            }
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }
    Ok(latest)
}

pub(crate) fn wait_snapshot_until<F>(
    rt: &RuntimeHandle,
    timeout: Duration,
    mut pred: F,
) -> Result<Option<SessionSnapshot>, String>
where
    F: FnMut(&SessionSnapshot) -> bool,
{
    let deadline = Instant::now() + timeout;
    let mut latest: Option<SessionSnapshot> = None;
    while Instant::now() < deadline {
        let wait = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(80));
        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::Snapshot(s)) => {
                let done = pred(&s);
                latest = Some(*s);
                if done {
                    return Ok(latest);
                }
            }
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected".into()));
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }
    Ok(latest)
}

pub(crate) fn wait_routing_until<F>(
    rt: &RuntimeHandle,
    timeout: Duration,
    mut pred: F,
) -> Result<(Option<RoutingUiSnapshot>, Option<SessionSnapshot>), String>
where
    F: FnMut(&RoutingUiSnapshot) -> bool,
{
    let deadline = Instant::now() + timeout;
    let mut latest_routing: Option<RoutingUiSnapshot> = None;
    let mut latest_snap: Option<SessionSnapshot> = None;
    while Instant::now() < deadline {
        let wait = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(80));
        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::RoutingSnapshot(rs)) => {
                let done = pred(&rs);
                latest_routing = Some(*rs);
                if done {
                    return Ok((latest_routing, latest_snap));
                }
            }
            Ok(RuntimeEvent::Snapshot(s)) => {
                latest_snap = Some(*s);
            }
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected".into()));
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }
    Ok((latest_routing, latest_snap))
}

// ---- Connect, Scan, Pair, Radios & Serial Port Journal ----

fn cmd_scan(only_ble: bool, only_serial: bool, seconds: u64, as_json: bool) -> Result<(), String> {
    let do_ble = only_ble || !only_serial;
    let do_serial = only_serial || !only_ble;

    let serial_ports = if do_serial {
        serial::list_serial_ports()
    } else {
        Vec::new()
    };
    let (ble_devices, ble_err) = if do_ble {
        if !as_json {
            eprintln!("Scanning BLE for MeshCore radios ({seconds}s)...");
        }
        match ble::scan(seconds.saturating_mul(1000)) {
            Ok(list) => (list, None),
            Err(err) => (Vec::new(), Some(err)),
        }
    } else {
        (Vec::new(), None)
    };

    if as_json {
        print_json(&json!({
            "serial": serial_ports,
            "ble": ble_devices,
            "bleError": ble_err,
        }));
        return Ok(());
    }

    if do_serial {
        println!("USB Serial ports ({}):", serial_ports.len());
        if serial_ports.is_empty() {
            println!("  (none found)");
        } else {
            for p in &serial_ports {
                println!("  {:<18} {}", p.port_name, p.display_subtitle());
            }
        }
    }
    if do_ble {
        if do_serial {
            println!();
        }
        println!("Bluetooth LE radios ({}):", ble_devices.len());
        if let Some(err) = ble_err {
            println!("  (BLE scan error: {err})");
        } else if ble_devices.is_empty() {
            println!("  (none found)");
        } else {
            for d in &ble_devices {
                println!("  {:<20} {:<24} {:>4} dBm", d.address, d.name, d.rssi);
            }
        }
    }
    Ok(())
}

fn cmd_pair(address: &str, pin: Option<&str>, as_json: bool) -> Result<(), String> {
    match ble::begin_pair(address.to_string())? {
        ble::BlePairStart::Paired { name } => {
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "address": address,
                    "name": name,
                    "paired": true,
                }));
            } else {
                println!("Paired with {name} ({address}).");
            }
            Ok(())
        }
        ble::BlePairStart::Pin { name } => {
            let pin_val = if let Some(p) = pin {
                p.trim().to_string()
            } else {
                print!("Enter PIN shown on {name} ({address}): ");
                io::stdout().flush().ok();
                let mut buf = String::new();
                io::stdin()
                    .read_line(&mut buf)
                    .map_err(|e| format!("read PIN: {e}"))?;
                buf.trim().to_string()
            };
            if pin_val.is_empty() {
                ble::cancel_pair();
                return Err("Pairing cancelled (empty PIN)".into());
            }
            let paired_name = ble::submit_pin(address.to_string(), pin_val)?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "address": address,
                    "name": paired_name,
                    "paired": true,
                }));
            } else {
                println!("Paired with {paired_name} ({address}).");
            }
            Ok(())
        }
    }
}

pub(crate) fn cmd_radios(
    action: Option<&RadiosCommand>,
    conn: &crate::ConnectionArgs,
    cfg: &mut CliConfig,
    persist: bool,
    as_json: bool,
) -> Result<(), String> {
    match action.unwrap_or(&RadiosCommand::List) {
        RadiosCommand::List => {
            if as_json {
                print_json(&json!({
                    "autoConnect": cfg.auto_connect,
                    "lastTarget": cfg.last_target,
                    "savedRadios": cfg.saved_radios,
                    "serialPrefs": cfg.serial_prefs,
                }));
                return Ok(());
            }
            println!(
                "Auto-connect: {}",
                if cfg.auto_connect { "on" } else { "off" }
            );
            if let Some(ref last) = cfg.last_target {
                println!("Last target:  {last} ({})", last.radio_id());
            }
            println!("Saved radios ({}):", cfg.saved_radios.len());
            if cfg.saved_radios.is_empty() {
                println!("  (none)");
            } else {
                println!(
                    "  {:<24} {:<22} {:<24} {}",
                    "ID", "NAME", "TARGET", "LAST CONNECTED"
                );
                for r in &cfg.saved_radios {
                    println!(
                        "  {:<24} {:<22} {:<24} {}",
                        r.target.radio_id(),
                        r.name.as_deref().unwrap_or("-"),
                        r.target.to_string(),
                        format_ms_ts(r.last_connected_ms),
                    );
                }
            }
            if !cfg.serial_prefs.is_empty() {
                println!("\nSerial port overrides ({}):", cfg.serial_prefs.len());
                let mut ports: Vec<_> = cfg.serial_prefs.iter().collect();
                ports.sort_by(|a, b| a.0.cmp(b.0));
                for (port, opts) in ports {
                    println!(
                        "  {:<18} {} baud · {}",
                        port,
                        opts.baud,
                        opts.lines.label()
                    );
                }
            }
            Ok(())
        }
        RadiosCommand::Forget { id } => {
            let mut removed = cfg.forget_radio(id);
            if !removed {
                // Also allow matching by saved radio display name (case-insensitive).
                let id_low = id.trim().to_ascii_lowercase();
                if let Some(found_id) = cfg
                    .saved_radios
                    .iter()
                    .find(|r| {
                        r.name
                            .as_deref()
                            .is_some_and(|n| n.to_ascii_lowercase() == id_low)
                    })
                    .map(|r| r.target.radio_id())
                {
                    removed = cfg.forget_radio(&found_id);
                }
            }
            if !removed {
                return Err(format!("No saved radio matching '{id}'"));
            }
            if persist {
                storage::save_config(cfg)?;
            }
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "forgotten": id,
                    "saved": persist,
                    "remaining": cfg.saved_radios.len(),
                }));
            } else {
                println!("Forgot saved radio '{id}'.");
            }
            Ok(())
        }
        RadiosCommand::AutoConnect { enabled } => {
            cfg.auto_connect = *enabled;
            if persist {
                storage::save_config(cfg)?;
            }
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "autoConnect": cfg.auto_connect,
                    "saved": persist,
                }));
            } else {
                println!(
                    "Auto-connect set to {}.",
                    if *enabled { "on" } else { "off" }
                );
            }
            Ok(())
        }
        RadiosCommand::SerialSet { port, reset } => {
            let port_name = port.trim();
            if port_name.is_empty() {
                return Err("Serial port name cannot be empty".into());
            }
            let opts = if *reset {
                meshcore_transport::SerialOptions::default()
            } else {
                conn.effective_serial_options(port_name, None, cfg)?
            };
            cfg.set_serial_options(port_name, opts);
            if persist {
                storage::save_config(cfg)?;
            }
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "port": port_name,
                    "options": opts,
                    "isDefault": opts.is_default(),
                    "saved": persist,
                }));
            } else if opts.is_default() {
                println!(
                    "Serial options for {port_name} reset to defaults ({} baud, {}).",
                    opts.baud,
                    opts.lines.label()
                );
            } else {
                println!(
                    "Serial options for {port_name} saved: {} baud · {}.",
                    opts.baud,
                    opts.lines.label()
                );
            }
            Ok(())
        }
    }
}

fn cmd_journal(
    port: &str,
    seconds: u64,
    conn: &crate::ConnectionArgs,
    cfg: &CliConfig,
    as_json: bool,
) -> Result<(), String> {
    let port_name = port.trim();
    if port_name.is_empty() {
        return Err("Serial port name cannot be empty".into());
    }
    let opts = conn.effective_serial_options(port_name, None, cfg)?;
    let journal = open_serial_journal(port_name.to_string(), opts)?;

    if seconds > 0 {
        let cmd_tx = journal.cmd_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-journal-timer".into())
            .spawn(move || {
                std::thread::sleep(Duration::from_secs(seconds));
                let _ = cmd_tx.try_send(SerialJournalCmd::Close);
            })
            .ok();
    } else if !as_json {
        eprintln!(
            "Streaming Port Journal on {port_name} @ {} baud ({}) — press Ctrl+C to stop...",
            opts.baud,
            opts.lines.label()
        );
    }

    let mut stdout = io::stdout();
    while let Ok(line) = journal.lines.recv_blocking() {
        if as_json {
            let _ = writeln!(
                stdout,
                "{}",
                json!({ "event": "journal", "port": port_name, "line": line })
            );
        } else {
            let _ = writeln!(stdout, "{line}");
        }
        let _ = stdout.flush();
    }
    journal.close();
    Ok(())
}
