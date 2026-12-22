//! Chat, status, messages, reactions, channels, live listen, and advert CLI commands.

use std::collections::BTreeMap;
use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

use meshcore_protocol::codes::ADV_TYPE_ROOM;
use meshcore_session::{
    channel_conversation, contact_conversation, MessageDirection, MessageRecord, MessageStatus,
    SessionSnapshot,
};
use meshcore_transport::TransportTarget;
use serde_json::json;

use crate::cli::{
    format_ts, print_json, resolve_channel, resolve_contact, resolve_conversation, resolve_message,
    short_key, wait_brief_settle, wait_snapshot_until,
};
use crate::runtime::{RuntimeCmd, RuntimeEvent, RuntimeHandle};
use crate::storage::CliConfig;
use crate::tools::rf::{
    check_message_budget, match_preset, radio_shape_from_self, ComposerTarget, LookalikeLevel,
};
use crate::tools::uri::{
    build_channel_uri, channel_share_uri, classify_channel_access, derive_hashtag_channel,
    format_hex_groups, free_channel_slot, generate_private_channel_secret_hex, parse_channel_uri,
    validate_channel_secret_hex, validate_contact_name, ChannelAccess,
};
use crate::{ChannelsCommand, MsgCommand};

pub fn cmd_status(
    rt: &RuntimeHandle,
    initial: &SessionSnapshot,
    target: &TransportTarget,
    cfg: &CliConfig,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    // Best-effort refresh of own stats so noise floor / packet counters appear when supported.
    let mut snap = initial.clone();
    if snap.own_stats.at_ms == 0 {
        rt.send(RuntimeCmd::RequestOwnStats);
        if let Ok(Some(updated)) =
            wait_snapshot_until(rt, timeout.min(Duration::from_millis(350)), |s| {
                s.own_stats.noise_floor.is_some() && s.own_stats.packets_recv.is_some()
            })
        {
            snap = updated;
        }
    }

    let pct = snap
        .battery
        .and_then(|b| cfg.battery_chemistry.percent(b.battery_mv));
    let preset = snap.self_info.as_ref().and_then(|si| {
        match_preset(
            si.frequency_khz,
            si.bandwidth_hz,
            si.spreading_factor,
            si.coding_rate,
        )
    });
    let unread_total: u32 = snap.unread.values().sum();
    let unread_reactions_total: u32 = snap.unread_reaction_counts.values().sum();

    if as_json {
        print_json(&json!({
            "target": target,
            "status": snap.status,
            "selfInfo": snap.self_info,
            "preset": preset.map(|p| p.id),
            "deviceInfo": snap.device_info,
            "battery": snap.battery,
            "batteryPercent": pct,
            "batteryChemistry": cfg.battery_chemistry.code(),
            "contactsCount": snap.contacts.len(),
            "removedContactsCount": snap.removed_contacts.len(),
            "channelsCount": snap.channels.len(),
            "unreadTotal": unread_total,
            "unreadReactionsTotal": unread_reactions_total,
            "floodRegion": snap.flood_region,
            "wifiState": snap.wifi_state,
            "blePinSet": snap.device_info.as_ref().is_some_and(|d| d.ble_pin != 0),
            "blePin": snap.device_info.as_ref().map(|d| d.ble_pin).filter(|&p| p != 0),
            "ownStats": if snap.own_stats.at_ms > 0 { Some(&snap.own_stats) } else { None },
            "sendTries": snap.send_tries,
        }));
        return Ok(());
    }

    println!("Target:   {target}");
    if let Some(si) = &snap.self_info {
        println!("Radio:    {} ({})", si.name, short_key(&si.public_key));
        println!("PubKey:   {}", si.public_key);
        let preset_str = preset
            .map(|p| format!(" [{}]", p.name_en))
            .unwrap_or_default();
        let hash_mode = snap
            .device_info
            .as_ref()
            .and_then(|d| d.path_hash_mode)
            .map(|m| format!(" · {}-byte hashes", (m & 0x03).min(2) + 1))
            .unwrap_or_default();
        let repeat_str = snap
            .device_info
            .as_ref()
            .and_then(|d| d.repeat_enabled)
            .map(|r| if r { " · repeat ON" } else { "" })
            .unwrap_or_default();
        println!(
            "LoRa RF:  {:.3} MHz · BW {:.2} kHz · SF{} · CR 4/{}{} · TX {} dBm (max {}){}{}",
            si.frequency_khz as f64 / 1000.0,
            si.bandwidth_hz as f64 / 1000.0,
            si.spreading_factor,
            si.coding_rate,
            preset_str,
            si.tx_power,
            si.max_tx_power,
            hash_mode,
            repeat_str,
        );
        if si.lat.abs() > 1e-6 || si.lon.abs() > 1e-6 {
            println!("Location: {:.5}, {:.5}", si.lat, si.lon);
        }
    }
    if let Some(di) = &snap.device_info {
        let build = if di.build_date.is_empty() {
            String::new()
        } else {
            format!(", built {}", di.build_date)
        };
        println!(
            "Firmware: {} ({}, proto v{}{build}) · max {} contacts / {} channels",
            di.firmware_version,
            di.manufacturer,
            di.firmware_ver_code,
            di.max_contacts,
            di.max_channels
        );
        if di.ble_pin != 0 {
            println!("BLE PIN:  {:06}", di.ble_pin);
        }
    }
    if let Some(b) = snap.battery {
        let pct_str = pct
            .map(|p| format!(" ({p}%, {})", cfg.battery_chemistry.code()))
            .unwrap_or_else(|| format!(" ({})", cfg.battery_chemistry.code()));
        println!(
            "Battery:  {} mV{} · Storage: {}/{} KB",
            b.battery_mv, pct_str, b.storage_used_kb, b.storage_total_kb
        );
    }
    if snap.flood_region_loaded || snap.flood_region.is_some() {
        println!(
            "Region:   {}",
            snap.flood_region
                .as_deref()
                .map(|r| format!("#{r}"))
                .unwrap_or_else(|| "(unscoped / global)".into())
        );
    }
    if let Some(ref wifi) = snap.wifi_state {
        println!(
            "Wi-Fi:    {} · SSID {} · IP {}",
            if !wifi.enabled {
                "disabled"
            } else if wifi.connected {
                "connected"
            } else {
                "disconnected"
            },
            wifi.ssid.as_deref().unwrap_or("-"),
            wifi.ip.as_deref().unwrap_or("-"),
        );
    }
    if snap.own_stats.at_ms > 0 {
        let s = &snap.own_stats;
        let mut parts = Vec::new();
        if let Some(nf) = s.noise_floor {
            parts.push(format!("noise {nf} dBm"));
        }
        if let Some(snr) = s.last_snr {
            parts.push(format!("last SNR {snr:+.1} dB"));
        }
        if let Some(up) = s.uptime_secs {
            parts.push(format!("uptime {}s", up));
        }
        if let (Some(rx), Some(tx)) = (s.packets_recv, s.packets_sent) {
            parts.push(format!("RX {rx} / TX {tx}"));
        }
        if !parts.is_empty() {
            println!("Stats:    {}", parts.join(" · "));
        }
    }
    let react_note = if unread_reactions_total > 0 {
        format!(" · {unread_reactions_total} unread reactions")
    } else {
        String::new()
    };
    println!(
        "State:    {} contacts · {} channels · {} unread{} · send tries {}",
        snap.contacts.len(),
        snap.channels.len(),
        unread_total,
        react_note,
        snap.send_tries
    );
    Ok(())
}

pub fn cmd_messages(
    snap: &SessionSnapshot,
    target: &str,
    limit: usize,
    search: Option<&str>,
    as_json: bool,
) -> Result<(), String> {
    let (conv_id, title) = resolve_conversation(snap, target)?;
    let all = snap
        .messages
        .get(&conv_id)
        .map(|v| v.as_slice())
        .unwrap_or(&[]);

    let q = search
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_lowercase());
    let filtered: Vec<&MessageRecord> = all
        .iter()
        .filter(|m| {
            let Some(ref q) = q else {
                return true;
            };
            m.text.to_lowercase().contains(q)
                || m.sender_name
                    .as_deref()
                    .is_some_and(|s| s.to_lowercase().contains(q))
                || m.id.to_lowercase().contains(q)
        })
        .collect();

    let start = filtered.len().saturating_sub(limit);
    let slice = &filtered[start..];

    if as_json {
        print_json(&slice);
        return Ok(());
    }

    let search_note = q
        .as_deref()
        .map(|s| format!(", matching '{s}'"))
        .unwrap_or_default();
    println!(
        "=== {title} ({} shown / {} total{search_note}) ===",
        slice.len(),
        all.len()
    );
    for m in slice {
        print_message_line(m);
    }
    Ok(())
}

pub fn print_message_line(m: &MessageRecord) {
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
    let mut meta = Vec::new();
    if let Some(snr) = m.snr {
        meta.push(format!("SNR {snr:+.1} dB"));
    }
    if let Some(hops) = m.hops {
        if hops == 0 {
            meta.push("direct".into());
        } else {
            meta.push(format!("{hops}h"));
        }
    }
    if let Some(rtt) = m.round_trip_ms {
        meta.push(format!("{rtt}ms"));
    }
    if !m.echoes.is_empty() {
        meta.push(format!(
            "{} echo{}",
            m.echoes.len(),
            if m.echoes.len() == 1 { "" } else { "es" }
        ));
    }
    if m.flood && m.direction == MessageDirection::Out {
        meta.push("flood".into());
    }
    let meta_str = if meta.is_empty() {
        String::new()
    } else {
        format!(" ({})", meta.join(", "))
    };
    let id_short = m.id.get(..8).unwrap_or(&m.id);
    println!(
        "[{}] ({}) {} {}{}{}: {}",
        format_ts(m.timestamp),
        id_short,
        dir,
        who,
        status,
        meta_str,
        m.text
    );
    if !m.reactions.is_empty() {
        let mut counts: BTreeMap<&str, usize> = BTreeMap::new();
        for r in &m.reactions {
            *counts.entry(r.emoji.as_str()).or_insert(0) += 1;
        }
        let summary: Vec<String> = counts
            .into_iter()
            .map(|(emoji, n)| {
                if n > 1 {
                    format!("{emoji}x{n}")
                } else {
                    emoji.to_string()
                }
            })
            .collect();
        println!("    reactions: {}", summary.join(" "));
    }
}

#[allow(clippy::too_many_arguments)]
pub fn cmd_send(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    dest: &str,
    text: &str,
    force_channel: bool,
    flood: bool,
    wait_ack: bool,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    let is_channel = force_channel
        || dest.starts_with('#')
        || dest.parse::<u8>().is_ok()
        || resolve_channel(&snap.channels, dest).is_ok();

    let radio_shape = snap.self_info.as_ref().map(radio_shape_from_self);
    let self_name = snap.self_info.as_ref().map(|s| s.name.as_str());

    let (conv_id, label, budget) = if is_channel {
        let ch = resolve_channel(&snap.channels, dest)?;
        let budget = check_message_budget(
            text,
            ComposerTarget::Channel,
            self_name,
            None,
            LookalikeLevel::Off,
            radio_shape,
        );
        if !budget.fits {
            eprintln!(
                "Warning: message exceeds single-packet channel budget ({})",
                budget.format_summary()
            );
        }
        rt.send(RuntimeCmd::SendChannelOptions {
            index: ch.index,
            text: text.to_string(),
            original: None,
        });
        (
            channel_conversation(ch.index),
            format!("channel {} ({})", ch.index, ch.name),
            budget,
        )
    } else {
        let contact = resolve_contact(&snap.contacts, dest)?;
        let target_kind = if contact.kind == ADV_TYPE_ROOM {
            ComposerTarget::Room
        } else {
            ComposerTarget::Direct
        };
        let budget = check_message_budget(
            text,
            target_kind,
            self_name,
            Some(contact.out_path_len),
            LookalikeLevel::Off,
            radio_shape,
        );
        if !budget.fits {
            eprintln!(
                "Warning: message exceeds single-packet byte budget ({})",
                budget.format_summary()
            );
        }
        rt.send(RuntimeCmd::SendDirectOptions {
            key_hex: contact.public_key.clone(),
            text: text.to_string(),
            flood,
            original: None,
        });
        (
            contact_conversation(&contact.public_key),
            contact.name.clone(),
            budget,
        )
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
                    MessageStatus::Delivered
                    | MessageStatus::Failed
                    | MessageStatus::Unheard
                    | MessageStatus::Unconfirmed => true,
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
        print_json(&json!({
            "message": msg,
            "budget": budget,
        }));
    } else {
        let rtt = msg
            .round_trip_ms
            .map(|ms| format!(" ({ms} ms)"))
            .unwrap_or_default();
        println!("Sent to {label}: {:?}{rtt} [id {}]", msg.status, msg.id);
    }
    Ok(())
}

pub fn cmd_react(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    dest: &str,
    msg_id: &str,
    emoji: &str,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    let (conv_id, title) = resolve_conversation(snap, dest)?;
    let msgs = snap
        .messages
        .get(&conv_id)
        .map(|v| v.as_slice())
        .unwrap_or(&[]);
    let msg = resolve_message(msgs, msg_id)?;
    let full_id = msg.id.clone();
    let prev_reactions = msg.reactions.clone();

    rt.send(RuntimeCmd::SendReaction {
        conversation: conv_id.clone(),
        message_id: full_id.clone(),
        emoji: emoji.to_string(),
    });

    let updated_snap = wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
        s.messages
            .get(&conv_id)
            .and_then(|list| list.iter().find(|m| m.id == full_id))
            .is_some_and(|m| m.reactions != prev_reactions)
    })?;
    let current_reactions = updated_snap
        .as_ref()
        .and_then(|s| s.messages.get(&conv_id))
        .and_then(|list| list.iter().find(|m| m.id == full_id))
        .map(|m| m.reactions.clone())
        .unwrap_or(prev_reactions);

    if as_json {
        print_json(&json!({
            "ok": true,
            "conversation": conv_id,
            "messageId": full_id,
            "emoji": emoji,
            "reactions": current_reactions,
        }));
    } else {
        println!(
            "Reaction {emoji} applied to message {} in {title} ({} total reactions).",
            full_id.get(..8).unwrap_or(&full_id),
            current_reactions.len()
        );
    }
    Ok(())
}

pub fn cmd_msg(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &MsgCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        MsgCommand::Retry {
            target,
            msg_id,
            flood,
        } => {
            let (conv_id, title) = resolve_conversation(snap, target)?;
            let msgs = snap
                .messages
                .get(&conv_id)
                .map(|v| v.as_slice())
                .unwrap_or(&[]);
            let msg = resolve_message(msgs, msg_id)?;
            let full_id = msg.id.clone();
            rt.send(RuntimeCmd::RetryMessage {
                conversation: conv_id.clone(),
                message_id: full_id.clone(),
                flood: *flood,
            });
            let latest = wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            let updated = latest
                .as_ref()
                .and_then(|s| s.messages.get(&conv_id))
                .and_then(|list| list.iter().find(|m| m.id == full_id));
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "action": "retry",
                    "conversation": conv_id,
                    "messageId": full_id,
                    "flood": flood,
                    "message": updated,
                }));
            } else {
                println!(
                    "Retried message {} in {title}{}.",
                    full_id.get(..8).unwrap_or(&full_id),
                    if *flood { " (flood)" } else { "" }
                );
            }
            Ok(())
        }
        MsgCommand::Cancel { target, msg_id } => {
            let (conv_id, title) = resolve_conversation(snap, target)?;
            let msgs = snap
                .messages
                .get(&conv_id)
                .map(|v| v.as_slice())
                .unwrap_or(&[]);
            let msg = resolve_message(msgs, msg_id)?;
            let full_id = msg.id.clone();
            if msg.status == MessageStatus::Queued {
                rt.send(RuntimeCmd::DiscardQueuedMessage {
                    conversation: conv_id.clone(),
                    message_id: full_id.clone(),
                });
            } else {
                rt.send(RuntimeCmd::CancelMessageRetry {
                    conversation: conv_id.clone(),
                    message_id: full_id.clone(),
                });
            }
            wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "action": "cancel",
                    "conversation": conv_id,
                    "messageId": full_id,
                }));
            } else {
                println!(
                    "Cancelled message {} in {title}.",
                    full_id.get(..8).unwrap_or(&full_id)
                );
            }
            Ok(())
        }
        MsgCommand::Delete { target, msg_id } => {
            let (conv_id, title) = resolve_conversation(snap, target)?;
            let msgs = snap
                .messages
                .get(&conv_id)
                .map(|v| v.as_slice())
                .unwrap_or(&[]);
            let msg = resolve_message(msgs, msg_id)?;
            let full_id = msg.id.clone();
            rt.send(RuntimeCmd::DeleteMessage {
                conversation: conv_id.clone(),
                message_id: full_id.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                s.messages
                    .get(&conv_id)
                    .is_none_or(|list| list.iter().all(|m| m.id != full_id))
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "action": "delete",
                    "conversation": conv_id,
                    "messageId": full_id,
                }));
            } else {
                println!(
                    "Deleted message {} from {title}.",
                    full_id.get(..8).unwrap_or(&full_id)
                );
            }
            Ok(())
        }
        MsgCommand::Clear { target } => {
            let (conv_id, title) = resolve_conversation(snap, target)?;
            rt.send(RuntimeCmd::DeleteConversation {
                conversation: conv_id.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                s.messages.get(&conv_id).is_none_or(Vec::is_empty)
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "action": "clear",
                    "conversation": conv_id,
                }));
            } else {
                println!("Cleared conversation {title}.");
            }
            Ok(())
        }
    }
}

pub fn cmd_channels(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: Option<&ChannelsCommand>,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action.unwrap_or(&ChannelsCommand::List) {
        ChannelsCommand::List => {
            if as_json {
                let rows: Vec<_> = snap
                    .channels
                    .iter()
                    .map(|ch| {
                        let conv = channel_conversation(ch.index);
                        let access = classify_channel_access(&ch.name, &ch.secret);
                        let region = snap.channel_regions.get(&ch.secret.to_ascii_lowercase());
                        let uri = channel_share_uri(ch).ok();
                        json!({
                            "index": ch.index,
                            "name": ch.name,
                            "secret": ch.secret,
                            "access": access,
                            "region": region,
                            "unread": snap.unread.get(&conv).copied().unwrap_or(0),
                            "uri": uri,
                        })
                    })
                    .collect();
                print_json(&rows);
                return Ok(());
            }
            println!(
                "{:<4} {:<22} {:<8} {:<14} {:<7} {}",
                "IDX", "NAME", "ACCESS", "REGION", "UNREAD", "SECRET"
            );
            for ch in &snap.channels {
                let conv = channel_conversation(ch.index);
                let unread = snap.unread.get(&conv).copied().unwrap_or(0);
                let access = match classify_channel_access(&ch.name, &ch.secret) {
                    ChannelAccess::Public => "public",
                    ChannelAccess::Private => "private",
                };
                let region = snap
                    .channel_regions
                    .get(&ch.secret.to_ascii_lowercase())
                    .map(|r| {
                        if r == "*" {
                            "* (unscoped)".to_string()
                        } else {
                            format!("#{r}")
                        }
                    })
                    .unwrap_or_else(|| "-".into());
                println!(
                    "{:<4} {:<22} {:<8} {:<14} {:<7} {}...",
                    ch.index,
                    ch.name,
                    access,
                    region,
                    unread,
                    ch.secret.get(..8).unwrap_or(&ch.secret)
                );
            }
            Ok(())
        }
        ChannelsCommand::Create {
            name_or_tag,
            slot,
            secret,
            random,
        } => {
            let (name, secret_hex) = if let Some(raw_secret) = secret {
                let clean_name = validate_contact_name(name_or_tag)?;
                if clean_name.is_empty() {
                    return Err("Channel name cannot be empty".into());
                }
                let valid_sec = validate_channel_secret_hex(raw_secret)?;
                (clean_name, valid_sec)
            } else if *random {
                let clean_name = validate_contact_name(name_or_tag)?;
                if clean_name.is_empty() {
                    return Err("Channel name cannot be empty".into());
                }
                (clean_name, generate_private_channel_secret_hex())
            } else if name_or_tag
                .trim()
                .to_ascii_lowercase()
                .starts_with("meshcore://")
            {
                let parsed = parse_channel_uri(name_or_tag)?;
                let clean_name = validate_contact_name(&parsed.name)?;
                (
                    if clean_name.is_empty() {
                        "Channel".into()
                    } else {
                        clean_name
                    },
                    parsed.secret_hex,
                )
            } else if name_or_tag.trim().starts_with('#') {
                let hash = derive_hashtag_channel(name_or_tag)?;
                (hash.name, hash.secret_hex)
            } else {
                let clean_name = validate_contact_name(name_or_tag)?;
                if clean_name.is_empty() {
                    return Err("Channel name cannot be empty".into());
                }
                (clean_name, generate_private_channel_secret_hex())
            };

            let target_slot = match slot {
                Some(idx) => *idx,
                None => free_channel_slot(snap, Some(&secret_hex))
                    .ok_or_else(|| "All channel slots on the radio are full".to_string())?,
            };
            let uri = build_channel_uri(&name, &secret_hex)?;
            let access = classify_channel_access(&name, &secret_hex);

            rt.send(RuntimeCmd::SetChannel {
                index: target_slot,
                name: name.clone(),
                secret_hex: Some(secret_hex.clone()),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.channels.iter().any(|c| {
                    c.index == target_slot
                        && c.name == name
                        && c.secret.eq_ignore_ascii_case(&secret_hex)
                })
            })?;

            if as_json {
                print_json(&json!({
                    "ok": true,
                    "slot": target_slot,
                    "name": name,
                    "secret": secret_hex,
                    "access": access,
                    "uri": uri,
                }));
            } else {
                println!(
                    "Channel slot {} set to '{}' ({:?}).",
                    target_slot, name, access
                );
                println!("Secret: {}", format_hex_groups(&secret_hex, 4));
                println!("URI:    {uri}");
            }
            Ok(())
        }
        ChannelsCommand::Delete { slot } => {
            if *slot == 0 {
                return Err("Channel slot 0 (Public) is protected and cannot be deleted".into());
            }
            rt.send(RuntimeCmd::SetChannel {
                index: *slot,
                name: String::new(),
                secret_hex: None,
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.channels.iter().all(|c| c.index != *slot)
            })?;
            if as_json {
                print_json(&json!({ "ok": true, "deletedSlot": slot }));
            } else {
                println!("Deleted channel in slot {slot}.");
            }
            Ok(())
        }
        ChannelsCommand::Region {
            slot,
            region_name,
            clear,
        } => {
            let ch = resolve_channel(&snap.channels, slot)?;
            let secret_low = ch.secret.to_ascii_lowercase();
            if *clear {
                rt.send(RuntimeCmd::SetChannelRegion {
                    index: ch.index,
                    region: None,
                });
                wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                    !s.channel_regions.contains_key(&secret_low)
                })?;
                if as_json {
                    print_json(&json!({
                        "ok": true,
                        "slot": ch.index,
                        "name": ch.name,
                        "region": serde_json::Value::Null,
                    }));
                } else {
                    println!(
                        "Cleared region override for channel {} ({}); now follows radio default.",
                        ch.index, ch.name
                    );
                }
            } else if let Some(region) = region_name {
                let expected = if region.trim() == "*" {
                    "*".to_string()
                } else {
                    region.trim().trim_start_matches('#').to_string()
                };
                rt.send(RuntimeCmd::SetChannelRegion {
                    index: ch.index,
                    region: Some(region.clone()),
                });
                wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                    s.channel_regions.get(&secret_low).map(String::as_str)
                        == Some(expected.as_str())
                })?;
                if as_json {
                    print_json(&json!({
                        "ok": true,
                        "slot": ch.index,
                        "name": ch.name,
                        "region": expected,
                    }));
                } else {
                    println!(
                        "Channel {} ({}) region set to {}.",
                        ch.index,
                        ch.name,
                        if expected == "*" {
                            "* (unscoped)".to_string()
                        } else {
                            format!("#{expected}")
                        }
                    );
                }
            } else {
                let current = snap.channel_regions.get(&secret_low).cloned();
                if as_json {
                    print_json(&json!({
                        "slot": ch.index,
                        "name": ch.name,
                        "region": current,
                        "radioDefaultRegion": snap.flood_region,
                    }));
                } else {
                    let display = match current.as_deref() {
                        Some("*") => "* (unscoped)".to_string(),
                        Some(r) => format!("#{r}"),
                        None => format!(
                            "(follows radio default: {})",
                            snap.flood_region
                                .as_deref()
                                .map(|r| format!("#{r}"))
                                .unwrap_or_else(|| "unscoped".into())
                        ),
                    };
                    println!("Channel {} ({}) region: {display}", ch.index, ch.name);
                }
            }
            Ok(())
        }
        ChannelsCommand::Share { slot } => {
            let ch = resolve_channel(&snap.channels, slot)?;
            let uri = channel_share_uri(ch)?;
            let access = classify_channel_access(&ch.name, &ch.secret);
            let grouped = format_hex_groups(&ch.secret, 4);
            if as_json {
                print_json(&json!({
                    "slot": ch.index,
                    "name": ch.name,
                    "access": access,
                    "secret": ch.secret,
                    "formattedSecret": grouped,
                    "uri": uri,
                }));
            } else {
                println!("Channel: [{}] {} ({:?})", ch.index, ch.name, access);
                println!("Secret:  {grouped}");
                println!("URI:     {uri}");
            }
            Ok(())
        }
    }
}

pub fn cmd_listen(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    include_air: bool,
    include_frames: bool,
    as_json: bool,
) -> Result<(), String> {
    if include_frames {
        rt.send(RuntimeCmd::SetRecordFrames(true));
    }
    if !as_json {
        let name = snap
            .self_info
            .as_ref()
            .map(|s| s.name.as_str())
            .unwrap_or("radio");
        eprintln!("Listening on {name} — press Ctrl+C to stop...");
    }

    let mut seen_air = snap.air_packets.len();
    let mut seen_frames = 0usize;
    let mut last_frame_poll = Instant::now();

    loop {
        if include_frames && last_frame_poll.elapsed() >= Duration::from_millis(500) {
            rt.send(RuntimeCmd::RequestRecordedFrames);
            last_frame_poll = Instant::now();
        }
        let step = if include_frames {
            Duration::from_millis(200)
        } else {
            Duration::from_secs(1)
        };
        match rt.evt_rx.recv_timeout(step) {
            Ok(RuntimeEvent::MessageAdded(m)) => {
                if as_json {
                    println!("{}", json!({ "event": "message", "message": m }));
                } else {
                    print_message_line(&m);
                }
            }
            Ok(RuntimeEvent::MessageUpdated(m)) => {
                if as_json {
                    println!("{}", json!({ "event": "messageUpdated", "message": m }));
                }
            }
            Ok(RuntimeEvent::Snapshot(s)) if include_air => {
                if s.air_packets.len() < seen_air {
                    seen_air = 0;
                }
                for pkt in &s.air_packets[seen_air..] {
                    if as_json {
                        println!("{}", json!({ "event": "airPacket", "packet": pkt }));
                    } else {
                        println!(
                            "[AIR] type=0x{:02x} {} hops={} SNR {:+.1} dB RSSI {} dBm ({} B)",
                            pkt.payload_type,
                            if pkt.flood { "flood" } else { "direct" },
                            pkt.hops,
                            pkt.snr,
                            pkt.rssi,
                            pkt.size
                        );
                    }
                }
                seen_air = s.air_packets.len();
            }
            Ok(RuntimeEvent::RecordedFrames(frames)) if include_frames => {
                if frames.len() < seen_frames {
                    seen_frames = 0;
                }
                for f in &frames[seen_frames..] {
                    if as_json {
                        println!("{}", json!({ "event": "frame", "frame": f }));
                    } else {
                        let preview = f.hex.get(..48).unwrap_or(&f.hex);
                        println!(
                            "[FRAME] {:<3} {:<20} {}",
                            f.direction.to_ascii_uppercase(),
                            f.kind,
                            preview
                        );
                    }
                }
                seen_frames = frames.len();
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
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }
    Ok(())
}

pub fn cmd_advert(
    rt: &RuntimeHandle,
    flood: bool,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    rt.send(RuntimeCmd::SendAdvert { flood });
    wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
    if as_json {
        print_json(&json!({ "ok": true, "flood": flood }));
    } else {
        println!(
            "Advertisement sent ({}).",
            if flood { "flood" } else { "zero-hop" }
        );
    }
    Ok(())
}
