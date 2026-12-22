//! Backup, chat history, live air monitor, frame recorder, and offline RF/URI CLI commands.

use std::path::Path;
use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

use meshcore_protocol::bytes::to_hex;
use meshcore_session::SessionSnapshot;
use serde_json::json;

use crate::cli::{
    format_ms_ts, local_tz_offset_min, print_json, wait_brief_settle, wait_snapshot_until,
};
use crate::runtime::{now_ms, RuntimeCmd, RuntimeEvent, RuntimeHandle};
use crate::storage::{self, CliConfig};
use crate::tools::backup::{
    backup_to_session_snapshot, default_backup_filename, default_history_filename,
    import_plan_to_snapshot, imported_contact_to_record, plan_history_import, preview_backup,
    read_backup_file, read_history_file, write_backup_file, write_history_file,
    BackupExportOptions, HistoryExportFormat,
};
use crate::tools::rf::{
    air_activity_summary, calculate_airtime, check_message_budget, compute_los_summary,
    parse_geo_or_coords, radio_shape_from_self, ComposerTarget, GeoEndpoint, LookalikeLevel,
    RadioShape,
};
use crate::tools::uri::{
    classify_channel_access, format_hex_groups, parse_share_input, validate_private_key_hex,
    ParsedShare,
};
use crate::{BackupCommand, HistoryCommand, ToolsCommand};

pub fn cmd_backup_preview(
    path: &Path,
    target: Option<&SessionSnapshot>,
    as_json: bool,
) -> Result<(), String> {
    let backup = read_backup_file(path)?;
    let preview = preview_backup(&backup, target, now_ms());
    if as_json {
        print_json(&preview);
    } else {
        print!("{}", preview.format_report());
    }
    Ok(())
}

pub fn cmd_backup(
    rt: &RuntimeHandle,
    initial: &SessionSnapshot,
    action: &BackupCommand,
    cfg: &CliConfig,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        BackupCommand::Export { path, include_key } => {
            let mut snap = initial.clone();
            let mut valid_priv_key: Option<String> = None;

            if *include_key {
                rt.send(RuntimeCmd::ExportPrivateKey);
                if let Ok(Some(updated)) =
                    wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                        s.exported_private_key.is_some()
                    })
                {
                    snap = updated;
                }
            }

            if let (Some(ref priv_hex), Some(ref self_info)) =
                (&snap.exported_private_key, &snap.self_info)
            {
                if let Ok((_, pub_bytes)) = validate_private_key_hex(priv_hex) {
                    if to_hex(&pub_bytes).eq_ignore_ascii_case(&self_info.public_key) {
                        valid_priv_key = Some(priv_hex.clone());
                    }
                }
            }
            // Never pass an unverified/mismatched private key (e.g. demo mock key) into write_backup.
            snap.exported_private_key = valid_priv_key.clone();

            let now = now_ms();
            let radio_name = snap
                .self_info
                .as_ref()
                .map(|s| s.name.as_str())
                .unwrap_or("radio");
            let out_path = path.clone().unwrap_or_else(|| {
                storage::backup_file_path(&default_backup_filename(
                    radio_name,
                    now,
                    local_tz_offset_min(),
                ))
            });
            let mut opts = BackupExportOptions::with_app_name(cfg.app_name.clone());
            opts.private_key_hex = valid_priv_key;
            let file = write_backup_file(&out_path, &snap, &opts, now)?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "path": out_path,
                    "radioName": file.radio.name,
                    "radioKey": file.radio.public_key,
                    "hasPrivateKey": file.key.is_some(),
                    "contactsCount": file.history.contacts.len(),
                    "channelsCount": file.radio.channels.len(),
                    "messagesCount": file.history.messages.len(),
                }));
            } else {
                println!("Backup exported to {}", out_path.display());
                println!(
                    "  Radio: {} · {} contacts · {} channels · {} messages · private key: {}",
                    file.radio.name,
                    file.history.contacts.len(),
                    file.radio.channels.len(),
                    file.history.messages.len(),
                    if file.key.is_some() { "yes" } else { "no" }
                );
            }
            Ok(())
        }
        BackupCommand::Preview { path } => cmd_backup_preview(path, Some(initial), as_json),
        BackupCommand::Restore { path, yes } => {
            let backup = read_backup_file(path)?;
            let now = now_ms();
            let preview = preview_backup(&backup, Some(initial), now);
            if !*yes {
                if !as_json {
                    print!("{}", preview.format_report());
                }
                return Err("Refusing to restore backup without `--yes`".into());
            }

            let restored_snap = backup_to_session_snapshot(&backup, Some(initial), now);
            let routing_policy = restored_snap.routing.clone();
            rt.send(RuntimeCmd::RestoreBackup(restored_snap));
            rt.send(RuntimeCmd::AdoptBackupRouting(routing_policy));

            let max_add = preview
                .contacts_room
                .unwrap_or(preview.restore_contacts.len());
            let mut restored_contacts = 0usize;
            for c in preview.restore_contacts.iter().take(max_add) {
                rt.send(RuntimeCmd::RestoreMissingContact(
                    imported_contact_to_record(c),
                ));
                restored_contacts += 1;
            }
            let mut restored_channels = 0usize;
            for ch in &preview.channels_to_add {
                rt.send(RuntimeCmd::SetChannel {
                    index: ch.slot,
                    name: ch.name.clone(),
                    secret_hex: Some(ch.secret.clone()),
                });
                restored_channels += 1;
            }
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;

            if as_json {
                print_json(&json!({
                    "ok": true,
                    "path": path,
                    "restoredContacts": restored_contacts,
                    "restoredChannels": restored_channels,
                    "messagesCount": preview.messages_count,
                    "preview": preview,
                }));
            } else {
                println!("Restored backup from {}:", path.display());
                println!(
                    "  Contacts queued: {restored_contacts} · Channels queued: {restored_channels} · Messages merged: {}",
                    preview.messages_count
                );
            }
            Ok(())
        }
    }
}

pub fn cmd_history_preview(
    path: &Path,
    target: Option<&SessionSnapshot>,
    as_json: bool,
) -> Result<(), String> {
    let file = read_history_file(path)?;
    if let Some(snap) = target {
        let preview = plan_history_import(&file, snap, now_ms())?;
        if as_json {
            print_json(&preview);
        } else {
            print!("{}", preview.format_report());
        }
    } else if as_json {
        print_json(&json!({
            "radioKey": file.radio.key,
            "radioName": file.radio.name,
            "exportedAt": file.exported_at,
            "messagesCount": file.messages.len(),
            "contactsCount": file.contacts.len(),
            "channelsCount": file.channels.len(),
        }));
    } else {
        println!(
            "History file: {} ({})",
            file.radio.name.as_deref().unwrap_or("Unknown radio"),
            file.radio.key.get(..12).unwrap_or(&file.radio.key)
        );
        if let Some(ref ts) = file.exported_at {
            println!("Exported at:  {ts}");
        }
        println!(
            "Contents:     {} messages · {} contacts · {} channels",
            file.messages.len(),
            file.contacts.len(),
            file.channels.len()
        );
        println!("(Connect a radio target e.g. `--demo` to compute duplicate counts.)");
    }
    Ok(())
}

pub fn cmd_history(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &HistoryCommand,
    cfg: &CliConfig,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        HistoryCommand::Export {
            path,
            format,
            target,
        } => {
            let fmt: HistoryExportFormat = format.parse()?;
            let now = now_ms();
            let radio_name = snap
                .self_info
                .as_ref()
                .map(|s| s.name.as_str())
                .unwrap_or("radio");
            let out_path = path.clone().unwrap_or_else(|| {
                storage::backup_file_path(&default_history_filename(
                    radio_name,
                    fmt,
                    now,
                    local_tz_offset_min(),
                ))
            });
            let count = write_history_file(
                &out_path,
                snap,
                fmt,
                target.as_deref(),
                &cfg.app_name,
                now,
            )?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "path": out_path,
                    "format": fmt.to_string(),
                    "target": target,
                    "messagesExported": count,
                }));
            } else {
                println!(
                    "Exported {count} message(s) ({fmt}) to {}.",
                    out_path.display()
                );
            }
            Ok(())
        }
        HistoryCommand::Preview { path } => cmd_history_preview(path, Some(snap), as_json),
        HistoryCommand::Import { path, yes } => {
            let file = read_history_file(path)?;
            let preview = plan_history_import(&file, snap, now_ms())?;
            if !*yes {
                if !as_json {
                    print!("{}", preview.format_report());
                }
                return Err("Refusing to import history without `--yes`".into());
            }
            let import_snap = import_plan_to_snapshot(&preview.plan);
            rt.send(RuntimeCmd::RestoreBackup(import_snap));
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "path": path,
                    "newMessages": preview.new_messages,
                    "duplicateMessages": preview.duplicate_messages,
                    "preview": preview,
                }));
            } else {
                println!(
                    "Imported history from {}: {} new message(s), {} duplicate(s) skipped.",
                    path.display(),
                    preview.new_messages,
                    preview.duplicate_messages
                );
            }
            Ok(())
        }
    }
}

pub fn cmd_air(
    rt: &RuntimeHandle,
    initial: &SessionSnapshot,
    seconds: u64,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    rt.send(RuntimeCmd::RequestOwnStats);
    let capture = timeout.min(Duration::from_secs(seconds.max(1)));
    let deadline = Instant::now() + capture;
    let mut latest = initial.clone();
    while Instant::now() < deadline {
        let step = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(100));
        match rt.evt_rx.recv_timeout(step) {
            Ok(RuntimeEvent::Snapshot(s)) => latest = *s,
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected".into()));
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }

    let radio_shape = latest
        .self_info
        .as_ref()
        .map(radio_shape_from_self)
        .unwrap_or(RadioShape {
            spreading_factor: 11,
            bandwidth_hz: 250_000,
            coding_rate: 5,
        });
    let summary = air_activity_summary(&latest.air_packets, radio_shape, 60_000, now_ms());

    if as_json {
        print_json(&json!({
            "summary": summary,
            "ownStats": latest.own_stats,
            "packets": latest.air_packets,
        }));
        return Ok(());
    }

    println!(
        "Air activity (1m window): {} pkt ({:.1}/min) · busy {:.2}% · airtime {:.0} ms",
        summary.packet_count,
        summary.packets_per_min,
        summary.channel_busy_pct,
        summary.total_airtime_ms
    );
    if let Some(nf) = latest.own_stats.noise_floor {
        println!(
            "Radio RF stats: noise {} dBm · TX air {}s · RX air {}s",
            nf,
            latest.own_stats.tx_air_secs.unwrap_or(0),
            latest.own_stats.rx_air_secs.unwrap_or(0)
        );
    }
    if latest.air_packets.is_empty() {
        println!("No air packets captured during {}s window.", seconds.max(1));
    } else {
        println!(
            "{:<19} {:<6} {:<6} {:<5} {:<8} {:<8} {}",
            "TIME", "ROUTE", "TYPE", "HOPS", "SNR", "RSSI", "BYTES"
        );
        for p in &latest.air_packets {
            println!(
                "{:<19} {:<6} 0x{:02x}   {:<5} {:+5.1} dB {:>4} dBm {} B",
                format_ms_ts(p.at_ms),
                if p.flood { "flood" } else { "dir" },
                p.payload_type,
                p.hops,
                p.snr,
                p.rssi,
                p.size
            );
        }
    }
    Ok(())
}

pub fn cmd_frames(
    rt: &RuntimeHandle,
    seconds: u64,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    rt.send(RuntimeCmd::SetRecordFrames(true));
    rt.send(RuntimeCmd::RefreshBattery);
    rt.send(RuntimeCmd::RequestOwnStats);

    let capture = timeout.min(Duration::from_secs(seconds.max(1)));
    let deadline = Instant::now() + capture;
    while Instant::now() < deadline {
        let step = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(100));
        match rt.evt_rx.recv_timeout(step) {
            Ok(RuntimeEvent::Error(e)) => return Err(e),
            Ok(RuntimeEvent::Disconnected { reason }) => {
                return Err(reason.unwrap_or_else(|| "Disconnected".into()));
            }
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }

    rt.send(RuntimeCmd::RequestRecordedFrames);
    let fetch_deadline = Instant::now() + timeout.min(Duration::from_secs(3));
    let mut frames = Vec::new();
    while Instant::now() < fetch_deadline {
        let step = fetch_deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(80));
        match rt.evt_rx.recv_timeout(step) {
            Ok(RuntimeEvent::RecordedFrames(list)) => {
                frames = list;
                break;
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
    rt.send(RuntimeCmd::SetRecordFrames(false));

    if as_json {
        print_json(&frames);
        return Ok(());
    }

    println!("Recorded protocol frames ({}):", frames.len());
    for f in &frames {
        let preview = f.hex.get(..56).unwrap_or(&f.hex);
        let ellipsis = if f.hex.len() > 56 { "..." } else { "" };
        println!(
            "  {} {:<3} {:<22} {}{ellipsis}",
            format_ms_ts(f.at_ms),
            f.direction.to_ascii_uppercase(),
            f.kind,
            preview
        );
    }
    Ok(())
}

pub fn cmd_tools(action: &ToolsCommand, as_json: bool) -> Result<(), String> {
    match action {
        ToolsCommand::Airtime {
            bytes,
            freq_khz,
            bw_hz,
            sf,
            cr,
        } => {
            let summary = calculate_airtime(*bytes, *bw_hz, *sf, *cr, *freq_khz)?;
            if as_json {
                print_json(&summary);
            } else {
                print!("{}", summary.format_report());
            }
            Ok(())
        }
        ToolsCommand::Los {
            from,
            to,
            h1,
            h2,
            freq_mhz,
        } => {
            let p1 = parse_geo_or_coords(from)?;
            let p2 = parse_geo_or_coords(to)?;
            let summary = compute_los_summary(
                GeoEndpoint::new(p1.lat, p1.lon, *h1),
                GeoEndpoint::new(p2.lat, p2.lon, *h2),
                *freq_mhz,
                None,
                None,
            )?;
            if as_json {
                print_json(&summary);
            } else {
                print!("{}", summary.format_report());
            }
            Ok(())
        }
        ToolsCommand::Budget {
            text,
            channel,
            sender,
        } => {
            let body = text.join(" ");
            let target = if *channel {
                ComposerTarget::Channel
            } else {
                ComposerTarget::Direct
            };
            let default_radio = RadioShape {
                spreading_factor: 11,
                bandwidth_hz: 250_000,
                coding_rate: 5,
            };
            let check = check_message_budget(
                &body,
                target,
                sender.as_deref(),
                None,
                LookalikeLevel::Off,
                Some(default_radio),
            );
            if as_json {
                print_json(&check);
            } else {
                println!("Budget: {}", check.format_summary());
                println!(
                    "  Target: {:?} · Typed {} B · Sent {} B · Budget {} B · Remaining {} B",
                    check.target,
                    check.typed_bytes,
                    check.sent_bytes,
                    check.budget_bytes,
                    check.remaining_bytes
                );
                if !check.suggested_parts.is_empty() {
                    println!("  Suggested split ({} parts):", check.suggested_parts.len());
                    for (i, part) in check.suggested_parts.iter().enumerate() {
                        println!("    [{}] ({} B) {part}", i + 1, part.len());
                    }
                }
            }
            Ok(())
        }
        ToolsCommand::UriParse { input } => {
            let parsed = parse_share_input(input)?;
            if as_json {
                print_json(&parsed);
            } else {
                match parsed {
                    ParsedShare::Contact(c) => {
                        println!("Kind:       contact");
                        println!("Public key: {}", c.public_key);
                        if let Some(n) = c.name {
                            println!("Name:       {n}");
                        }
                        println!("Node type:  {}", crate::cli::contact_kind_label(c.node_type));
                        if let (Some(lat), Some(lon)) = (c.lat, c.lon) {
                            println!("Location:   {lat:.6}, {lon:.6}");
                        }
                    }
                    ParsedShare::Channel(ch) => {
                        let access = classify_channel_access(&ch.name, &ch.secret_hex);
                        println!("Kind:       channel ({access:?})");
                        println!("Name:       {}", ch.name);
                        println!("Secret:     {}", format_hex_groups(&ch.secret_hex, 4));
                    }
                    ParsedShare::PrivateKey { warning } => {
                        println!("Kind:       private-key");
                        println!("Warning:    {warning}");
                    }
                }
            }
            Ok(())
        }
    }
}
