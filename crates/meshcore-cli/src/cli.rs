//! One-shot and streaming CLI subcommand implementations.

use std::io::{self, Write};
use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

use chrono::{DateTime, Local};
use meshcore_domain::presets::RADIO_PRESETS;
use meshcore_protocol::codes::{
    ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM, ADV_TYPE_SENSOR, OUT_PATH_UNKNOWN,
};
use meshcore_protocol::lpp::LppReading;
use meshcore_session::{
    channel_conversation, contact_conversation, ChannelRecord, ContactRecord, MessageDirection,
    MessageRecord, MessageStatus, SessionSnapshot,
};
use meshcore_transport::{ble, serial, TransportTarget};
use serde_json::json;

use crate::runtime::{connect_and_wait_ready, RuntimeCmd, RuntimeEvent};
use crate::storage::CliConfig;
use crate::{Cli, Commands, NodeCommand, RadioCommand};

pub fn run(cli: &Cli, cfg: &CliConfig) -> Result<(), String> {
    let Some(cmd) = &cli.command else {
        return Ok(());
    };

    match cmd {
        Commands::Tui => Ok(()),
        Commands::Scan {
            ble: only_ble,
            serial: only_serial,
            seconds,
        } => cmd_scan(*only_ble, *only_serial, *seconds, cli.json),
        Commands::Pair { address, pin } => cmd_pair(address, pin.as_deref(), cli.json),
        Commands::Radio {
            action: RadioCommand::Presets,
        } => cmd_presets(cli.json),
        _ => {
            let target = require_target(cli, cfg)?;
            let timeout = Duration::from_secs(cli.timeout.max(3));
            let persist = !cli.no_save;
            let (rt, snap) =
                connect_and_wait_ready(target.clone(), cfg.app_name.clone(), persist, timeout)?;

            let res = match cmd {
                Commands::Status => cmd_status(&snap, &target, cfg, cli.json),
                Commands::Contacts { kind, search } => {
                    cmd_contacts(&snap, kind.as_deref(), search.as_deref(), cli.json)
                }
                Commands::Channels => cmd_channels(&snap, cli.json),
                Commands::Messages { target: conv_arg, limit } => {
                    cmd_messages(&snap, conv_arg, *limit, cli.json)
                }
                Commands::Send {
                    target: dest,
                    text,
                    channel,
                    wait,
                } => cmd_send(&rt, &snap, dest, &text.join(" "), *channel, *wait, timeout, cli.json),
                Commands::Listen => cmd_listen(&rt, &snap, cli.json),
                Commands::Advert { flood } => cmd_advert(&rt, *flood, timeout, cli.json),
                Commands::Radio { action } => cmd_radio(&rt, &snap, action, timeout, cli.json),
                Commands::Node { action } => cmd_node(&rt, &snap, action, timeout, cli.json),
                Commands::Tui | Commands::Scan { .. } | Commands::Pair { .. } => Ok(()),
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
        LppReading::Gps { channel, lat, lon, alt } => {
            format!("ch{channel} GPS {lat:.5}, {lon:.5} ({alt:.0}m)")
        }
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
        println!(
            "{}",
            serde_json::to_string_pretty(&json!({
                "serial": serial_ports,
                "ble": ble_devices,
                "bleError": ble_err,
            }))
            .unwrap()
        );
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
                println!("{}", json!({ "ok": true, "address": address, "name": name, "paired": true }));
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
                println!(
                    "{}",
                    json!({ "ok": true, "address": address, "name": paired_name, "paired": true })
                );
            } else {
                println!("Paired with {paired_name} ({address}).");
            }
            Ok(())
        }
    }
}

fn cmd_presets(as_json: bool) -> Result<(), String> {
    if as_json {
        println!("{}", serde_json::to_string_pretty(RADIO_PRESETS).unwrap());
        return Ok(());
    }
    println!(
        "{:<12} {:<12} {:>10} {:>10} {:>4} {:>4}",
        "ID", "NAME", "FREQ (MHz)", "BW (kHz)", "SF", "CR"
    );
    for p in RADIO_PRESETS {
        println!(
            "{:<12} {:<12} {:>10.3} {:>10.1} {:>4} {:>4}",
            p.id,
            p.name_en,
            p.frequency_khz as f64 / 1000.0,
            p.bandwidth_hz as f64 / 1000.0,
            p.spreading_factor,
            p.coding_rate
        );
    }
    Ok(())
}

fn cmd_status(
    snap: &SessionSnapshot,
    target: &TransportTarget,
    cfg: &CliConfig,
    as_json: bool,
) -> Result<(), String> {
    let pct = snap
        .battery
        .and_then(|b| cfg.battery_chemistry.percent(b.battery_mv));

    if as_json {
        println!(
            "{}",
            serde_json::to_string_pretty(&json!({
                "target": target,
                "status": snap.status,
                "selfInfo": snap.self_info,
                "deviceInfo": snap.device_info,
                "battery": snap.battery,
                "batteryPercent": pct,
                "contactsCount": snap.contacts.len(),
                "channelsCount": snap.channels.len(),
                "unreadTotal": snap.unread.values().sum::<u32>(),
            }))
            .unwrap()
        );
        return Ok(());
    }

    println!("Target:   {target}");
    if let Some(si) = &snap.self_info {
        println!("Radio:    {} ({})", si.name, short_key(&si.public_key));
        println!("PubKey:   {}", si.public_key);
        println!(
            "LoRa RF:  {:.3} MHz · BW {:.1} kHz · SF{} · CR{} · TX {} dBm (max {})",
            si.frequency_khz as f64 / 1000.0,
            si.bandwidth_hz as f64 / 1000.0,
            si.spreading_factor,
            si.coding_rate,
            si.tx_power,
            si.max_tx_power
        );
        if si.lat != 0.0 || si.lon != 0.0 {
            println!("Location: {:.5}, {:.5}", si.lat, si.lon);
        }
    }
    if let Some(di) = &snap.device_info {
        println!(
            "Firmware: {} ({}, proto v{})",
            di.firmware_version, di.manufacturer, di.firmware_ver_code
        );
    }
    if let Some(b) = snap.battery {
        let pct_str = pct.map(|p| format!(" ({p}%)")).unwrap_or_default();
        println!(
            "Battery:  {} mV{} · Storage: {}/{} KB",
            b.battery_mv, pct_str, b.storage_used_kb, b.storage_total_kb
        );
    }
    println!(
        "State:    {} contacts · {} channels · {} unread",
        snap.contacts.len(),
        snap.channels.len(),
        snap.unread.values().sum::<u32>()
    );
    Ok(())
}

fn cmd_contacts(
    snap: &SessionSnapshot,
    kind_filter: Option<&str>,
    search: Option<&str>,
    as_json: bool,
) -> Result<(), String> {
    let q = search.map(|s| s.to_lowercase());
    let list: Vec<&ContactRecord> = snap
        .contacts
        .iter()
        .filter(|c| {
            if let Some(kf) = kind_filter {
                if !contact_kind_label(c.kind).eq_ignore_ascii_case(kf) {
                    return false;
                }
            }
            if let Some(q) = &q {
                if !c.name.to_lowercase().contains(q)
                    && !c.public_key.to_ascii_lowercase().contains(q)
                {
                    return false;
                }
            }
            true
        })
        .collect();

    if as_json {
        println!("{}", serde_json::to_string_pretty(&list).unwrap());
        return Ok(());
    }

    println!(
        "{:<24} {:<9} {:<14} {:<7} {}",
        "NAME", "TYPE", "KEY", "PATH", "LOCATION"
    );
    for c in list {
        let loc = if c.lat != 0.0 || c.lon != 0.0 {
            format!("{:.4}, {:.4}", c.lat, c.lon)
        } else {
            "-".into()
        };
        println!(
            "{:<24} {:<9} {:<14} {:<7} {}",
            c.name,
            contact_kind_label(c.kind),
            short_key(&c.public_key),
            format_hops(c.out_path_len),
            loc
        );
    }
    Ok(())
}

fn cmd_channels(snap: &SessionSnapshot, as_json: bool) -> Result<(), String> {
    if as_json {
        println!("{}", serde_json::to_string_pretty(&snap.channels).unwrap());
        return Ok(());
    }
    println!("{:<4} {:<24} {:<10} {}", "IDX", "NAME", "UNREAD", "SECRET");
    for ch in &snap.channels {
        let conv = channel_conversation(ch.index);
        let unread = snap.unread.get(&conv).copied().unwrap_or(0);
        println!(
            "{:<4} {:<24} {:<10} {}...",
            ch.index,
            ch.name,
            unread,
            ch.secret.get(..8).unwrap_or(&ch.secret)
        );
    }
    Ok(())
}

fn cmd_messages(
    snap: &SessionSnapshot,
    target: &str,
    limit: usize,
    as_json: bool,
) -> Result<(), String> {
    let (conv_id, title) = if let Ok(ch) = resolve_channel(&snap.channels, target) {
        (channel_conversation(ch.index), format!("[#{}] {}", ch.index, ch.name))
    } else {
        let c = resolve_contact(&snap.contacts, target)?;
        (contact_conversation(&c.public_key), c.name.clone())
    };

    let msgs = snap
        .messages
        .get(&conv_id)
        .map(|v| v.as_slice())
        .unwrap_or(&[]);
    let start = msgs.len().saturating_sub(limit);
    let slice = &msgs[start..];

    if as_json {
        println!("{}", serde_json::to_string_pretty(slice).unwrap());
        return Ok(());
    }

    println!("=== {title} ({} shown / {} total) ===", slice.len(), msgs.len());
    for m in slice {
        print_message_line(m);
    }
    Ok(())
}

fn print_message_line(m: &MessageRecord) {
    let dir = match m.direction {
        MessageDirection::In => "<-",
        MessageDirection::Out => "->",
    };
    let who = match m.direction {
        MessageDirection::Out => "you",
        MessageDirection::In => m.sender_name.as_deref().unwrap_or("peer"),
    };
    let status = match m.status {
        MessageStatus::Delivered => " [ACK]",
        MessageStatus::Sent => " [sent]",
        MessageStatus::Sending => " [...]",
        MessageStatus::Failed => " [FAILED]",
        MessageStatus::Queued => " [queued]",
        MessageStatus::Unheard => " [unheard]",
        MessageStatus::Unconfirmed => " [unconfirmed]",
    };
    let rf = match (m.snr, m.hops) {
        (Some(snr), Some(hops)) => format!(" (SNR {snr:+.1} dB, {hops}h)"),
        (Some(snr), None) => format!(" (SNR {snr:+.1} dB)"),
        _ => String::new(),
    };
    println!(
        "[{}] {} {}{}{}: {}",
        format_ts(m.timestamp),
        dir,
        who,
        status,
        rf,
        m.text
    );
}

#[allow(clippy::too_many_arguments)]
fn cmd_send(
    rt: &crate::runtime::RuntimeHandle,
    snap: &SessionSnapshot,
    dest: &str,
    text: &str,
    force_channel: bool,
    wait_ack: bool,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    let is_channel = force_channel
        || dest.starts_with('#')
        || dest.parse::<u8>().is_ok()
        || resolve_channel(&snap.channels, dest).is_ok();

    let (conv_id, label) = if is_channel {
        let ch = resolve_channel(&snap.channels, dest)?;
        rt.send(RuntimeCmd::SendChannel {
            index: ch.index,
            text: text.to_string(),
        });
        (channel_conversation(ch.index), format!("channel {} ({})", ch.index, ch.name))
    } else {
        let contact = resolve_contact(&snap.contacts, dest)?;
        rt.send(RuntimeCmd::SendDirect {
            key_hex: contact.public_key.clone(),
            text: text.to_string(),
        });
        (contact_conversation(&contact.public_key), contact.name.clone())
    };

    let deadline = Instant::now() + timeout;
    let mut tracked_id: Option<String> = None;
    let mut latest_msg: Option<MessageRecord> = None;

    while Instant::now() < deadline {
        let wait = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(100));
        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::MessageAdded(m))
                if m.conversation == conv_id && m.direction == MessageDirection::Out =>
            {
                tracked_id = Some(m.id.clone());
                latest_msg = Some(m.clone());
                if !wait_ack && matches!(m.status, MessageStatus::Sent | MessageStatus::Delivered) {
                    break;
                }
            }
            Ok(RuntimeEvent::MessageUpdated(m))
                if tracked_id.as_deref() == Some(m.id.as_str()) =>
            {
                latest_msg = Some(m.clone());
                let done = match m.status {
                    MessageStatus::Delivered | MessageStatus::Failed | MessageStatus::Unheard => true,
                    MessageStatus::Sent if is_channel || !wait_ack => true,
                    _ => false,
                };
                if done {
                    break;
                }
            }
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected while sending".into()));
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }

    let Some(msg) = latest_msg else {
        return Err(format!("Timed out sending to {label}"));
    };
    if msg.status == MessageStatus::Failed {
        return Err(msg
            .error
            .unwrap_or_else(|| format!("Failed to send message to {label}")));
    }

    if as_json {
        println!("{}", serde_json::to_string_pretty(&msg).unwrap());
    } else {
        let rtt = msg
            .round_trip_ms
            .map(|ms| format!(" ({ms} ms)"))
            .unwrap_or_default();
        println!("Sent to {label}: {:?}{rtt}", msg.status);
    }
    Ok(())
}

fn cmd_listen(
    rt: &crate::runtime::RuntimeHandle,
    snap: &SessionSnapshot,
    as_json: bool,
) -> Result<(), String> {
    if !as_json {
        let name = snap
            .self_info
            .as_ref()
            .map(|s| s.name.as_str())
            .unwrap_or("radio");
        eprintln!("Listening on {name} — press Ctrl+C to stop...");
    }

    loop {
        match rt.evt_rx.recv() {
            Ok(RuntimeEvent::MessageAdded(m)) => {
                if as_json {
                    println!(
                        "{}",
                        json!({ "event": "message", "message": m })
                    );
                } else {
                    print_message_line(&m);
                }
            }
            Ok(RuntimeEvent::MessageUpdated(m)) => {
                if as_json {
                    println!(
                        "{}",
                        json!({ "event": "messageUpdated", "message": m })
                    );
                }
            }
            Ok(RuntimeEvent::Log(line)) => {
                if as_json {
                    println!("{}", json!({ "event": "log", "line": line }));
                }
            }
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Link closed".into()));
            }
            Ok(RuntimeEvent::Error(e)) => {
                return Err(e);
            }
            Ok(_) => {}
            Err(_) => break,
        }
    }
    Ok(())
}

fn cmd_advert(
    rt: &crate::runtime::RuntimeHandle,
    flood: bool,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    rt.send(RuntimeCmd::SendAdvert { flood });
    wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
    if as_json {
        println!("{}", json!({ "ok": true, "flood": flood }));
    } else {
        println!(
            "Advertisement sent ({}).",
            if flood { "flood" } else { "zero-hop" }
        );
    }
    Ok(())
}

fn cmd_radio(
    rt: &crate::runtime::RuntimeHandle,
    snap: &SessionSnapshot,
    action: &RadioCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        RadioCommand::Presets => cmd_presets(as_json),
        RadioCommand::Name { name } => {
            rt.send(RuntimeCmd::SetAdvertName(name.clone()));
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                println!("{}", json!({ "ok": true, "name": name }));
            } else {
                println!("Radio name updated to '{name}'.");
            }
            Ok(())
        }
        RadioCommand::TxPower { dbm } => {
            rt.send(RuntimeCmd::SetTxPower(*dbm));
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                println!("{}", json!({ "ok": true, "txPower": dbm }));
            } else {
                println!("TX power set to {dbm} dBm.");
            }
            Ok(())
        }
        RadioCommand::Preset { id } => {
            let preset = RADIO_PRESETS
                .iter()
                .find(|p| p.id.eq_ignore_ascii_case(id) || p.name_en.eq_ignore_ascii_case(id))
                .ok_or_else(|| {
                    let ids: Vec<&str> = RADIO_PRESETS.iter().map(|p| p.id).collect();
                    format!("Unknown preset '{id}'. Available: {}", ids.join(", "))
                })?;
            rt.send(RuntimeCmd::SetRadioParams {
                frequency_khz: preset.frequency_khz,
                bandwidth_hz: preset.bandwidth_hz,
                spreading_factor: preset.spreading_factor,
                coding_rate: preset.coding_rate,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                println!("{}", serde_json::to_string_pretty(preset).unwrap());
            } else {
                println!(
                    "Applied preset '{}' ({:.3} MHz, BW {:.1} kHz, SF{}, CR{}).",
                    preset.name_en,
                    preset.frequency_khz as f64 / 1000.0,
                    preset.bandwidth_hz as f64 / 1000.0,
                    preset.spreading_factor,
                    preset.coding_rate
                );
            }
            Ok(())
        }
        RadioCommand::Cli { command } => {
            let cmd_str = command.join(" ");
            let prev_len = snap.own_console.len();
            rt.send(RuntimeCmd::RunOwnCli {
                command: cmd_str.clone(),
            });
            let deadline = Instant::now() + timeout;
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                match rt.evt_rx.recv_timeout(wait) {
                    Ok(RuntimeEvent::Snapshot(s)) => {
                        if let Some(entry) = s.own_console.get(prev_len..)
                            .and_then(|tail| tail.last())
                        {
                            if entry.status != "waiting" {
                                if as_json {
                                    println!("{}", serde_json::to_string_pretty(entry).unwrap());
                                } else if let Some(reply) = &entry.reply {
                                    println!("{reply}");
                                } else if let Some(err) = &entry.error {
                                    return Err(err.clone());
                                }
                                return Ok(());
                            }
                        }
                    }
                    Ok(RuntimeEvent::Error(e)) => return Err(e),
                    Ok(RuntimeEvent::Disconnected { reason }) => {
                        return Err(reason.unwrap_or_else(|| "Disconnected".into()));
                    }
                    _ => {}
                }
            }
            Err(format!("Timed out waiting for radio CLI reply to '{cmd_str}'"))
        }
        RadioCommand::Reboot => {
            rt.send(RuntimeCmd::RebootRadio);
            std::thread::sleep(Duration::from_millis(300));
            if as_json {
                println!("{}", json!({ "ok": true, "reboot": true }));
            } else {
                println!("Reboot command sent to radio.");
            }
            Ok(())
        }
    }
}

fn cmd_node(
    rt: &crate::runtime::RuntimeHandle,
    snap: &SessionSnapshot,
    action: &NodeCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        NodeCommand::Login { node, password } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.logins.get(&key).map(|l| l.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::SendLogin {
                key_hex: key.clone(),
                password: password.clone(),
            });
            let deadline = Instant::now() + timeout;
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(wait) {
                    if let Some(rec) = s.logins.get(&key) {
                        if rec.at_ms > prev_at {
                            if as_json {
                                println!("{}", serde_json::to_string_pretty(rec).unwrap());
                            } else if rec.ok {
                                println!("Logged in to {} (role {:?}).", c.name, rec.role);
                            } else {
                                return Err(format!("Login refused by {}", c.name));
                            }
                            return Ok(());
                        }
                    }
                }
            }
            Err(format!("Timed out waiting for login reply from {}", c.name))
        }
        NodeCommand::Cli { node, command } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let cmd_str = command.join(" ");
            let prev_len = snap.consoles.get(&key).map(|v| v.len()).unwrap_or(0);
            rt.send(RuntimeCmd::SendCli {
                key_hex: key.clone(),
                command: cmd_str.clone(),
            });
            let deadline = Instant::now() + timeout;
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(wait) {
                    if let Some(entry) = s
                        .consoles
                        .get(&key)
                        .and_then(|v| v.get(prev_len..))
                        .and_then(|t| t.last())
                    {
                        if entry.status != "waiting" {
                            if as_json {
                                println!("{}", serde_json::to_string_pretty(entry).unwrap());
                            } else if let Some(reply) = &entry.reply {
                                println!("{reply}");
                            } else if let Some(err) = &entry.error {
                                return Err(err.clone());
                            }
                            return Ok(());
                        }
                    }
                }
            }
            Err(format!(
                "Timed out waiting for '{}' CLI reply to '{cmd_str}'",
                c.name
            ))
        }
        NodeCommand::Status { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.node_stats.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::SendStatusReq {
                key_hex: key.clone(),
            });
            let deadline = Instant::now() + timeout;
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(wait) {
                    if let Some(rec) = s.node_stats.get(&key) {
                        if rec.at_ms > prev_at {
                            if as_json {
                                println!("{}", serde_json::to_string_pretty(rec).unwrap());
                            } else {
                                println!(
                                    "{}: battery {} mV · uptime {}s · RX {} / TX {} · noise {} dBm · last SNR {:.1} dB",
                                    c.name,
                                    rec.stats.battery_mv,
                                    rec.stats.up_time_secs,
                                    rec.stats.packets_recv,
                                    rec.stats.packets_sent,
                                    rec.stats.noise_floor,
                                    rec.stats.last_snr
                                );
                            }
                            return Ok(());
                        }
                    }
                }
            }
            Err(format!("Timed out waiting for status from {}", c.name))
        }
        NodeCommand::Telemetry { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.telemetry.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::SendTelemetryReq {
                key_hex: key.clone(),
            });
            let deadline = Instant::now() + timeout;
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(wait) {
                    if let Some(rec) = s.telemetry.get(&key) {
                        if rec.at_ms > prev_at {
                            if as_json {
                                println!("{}", serde_json::to_string_pretty(rec).unwrap());
                            } else {
                                println!("Telemetry from {} ({} readings):", c.name, rec.readings.len());
                                for r in &rec.readings {
                                    println!("  {}", format_lpp(r));
                                }
                            }
                            return Ok(());
                        }
                    }
                }
            }
            Err(format!("Timed out waiting for telemetry from {}", c.name))
        }
        NodeCommand::Neighbours { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap
                .node_neighbours_meta
                .get(&key)
                .map(|m| m.at_ms)
                .unwrap_or(0);
            rt.send(RuntimeCmd::SendNeighboursReq {
                key_hex: key.clone(),
            });
            let deadline = Instant::now() + timeout;
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(wait) {
                    let updated = s
                        .node_neighbours_meta
                        .get(&key)
                        .is_some_and(|m| m.at_ms > prev_at);
                    if updated {
                        let list = s.node_neighbours.get(&key).cloned().unwrap_or_default();
                        if as_json {
                            println!("{}", serde_json::to_string_pretty(&list).unwrap());
                        } else {
                            println!("Neighbours of {} ({}):", c.name, list.len());
                            for n in &list {
                                println!(
                                    "  {:<12} SNR {:+5.1} dB  ({}s ago)",
                                    n.prefix_hex, n.snr, n.heard_secs_ago
                                );
                            }
                        }
                        return Ok(());
                    }
                }
            }
            Err(format!("Timed out waiting for neighbours from {}", c.name))
        }
        NodeCommand::Discover { filter } => {
            rt.send(RuntimeCmd::SendNodeDiscover { filter: *filter });
            let wait_for = timeout.min(Duration::from_secs(5));
            let deadline = Instant::now() + wait_for;
            let mut latest = snap.clone();
            while Instant::now() < deadline {
                let step = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                if let Ok(RuntimeEvent::Snapshot(s)) = rt.evt_rx.recv_timeout(step) {
                    latest = *s;
                }
            }
            if as_json {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&latest.discovered_nodes).unwrap()
                );
            } else {
                println!("Discovered nodes ({}):", latest.discovered_nodes.len());
                for hit in &latest.discovered_nodes {
                    println!(
                        "  {:<16} {:<9} SNR in {:+5.1} / out {:+5.1} dB  RSSI {} dBm",
                        short_key(&hit.key_hex),
                        contact_kind_label(hit.node_type),
                        hit.snr_in,
                        hit.snr_out,
                        hit.rssi
                    );
                }
            }
            Ok(())
        }
    }
}

fn wait_brief_settle(
    rt: &crate::runtime::RuntimeHandle,
    duration: Duration,
) -> Result<(), String> {
    let deadline = Instant::now() + duration;
    let mut saw_change = false;
    while Instant::now() < deadline {
        let wait = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(80));
        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected".into()));
            }
            Ok(RuntimeEvent::Snapshot(_)) => {
                if saw_change {
                    return Ok(());
                }
                saw_change = true;
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {
                if saw_change {
                    return Ok(());
                }
            }
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }
    Ok(())
}
