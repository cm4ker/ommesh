//! Remote node, mesh routing, and survey CLI commands (`node`, `route`, `survey`).

use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

use meshcore_domain::routing::contact_route;
use meshcore_protocol::lpp::LppReading;
use meshcore_protocol::push::{PushThreshold, PushableType};
use meshcore_session::{ContactRecord, SessionSnapshot};
use serde_json::json;

use crate::cli::{
    contact_kind_label, format_hops, format_lpp, format_ms_ts, format_ts, parse_path_hex,
    print_json, radio_hash_bytes, resolve_contact, short_key, wait_brief_settle,
    wait_routing_until, wait_snapshot_until,
};
use crate::runtime::{RuntimeCmd, RuntimeEvent, RuntimeHandle};
use crate::{NodeCommand, RouteCommand, SurveyCommand};

fn resolve_prefix_name(contacts: &[ContactRecord], prefix_hex: &str) -> Option<String> {
    let p_low = prefix_hex.to_ascii_lowercase();
    let matches: Vec<&ContactRecord> = contacts
        .iter()
        .filter(|c| c.public_key.to_ascii_lowercase().starts_with(&p_low))
        .collect();
    if matches.len() == 1 {
        Some(matches[0].name.clone())
    } else if matches.len() > 1 {
        let names: Vec<&str> = matches.iter().take(2).map(|c| c.name.as_str()).collect();
        Some(format!("{}?", names.join("/")))
    } else {
        None
    }
}

fn default_watch_thresholds(snap: &SessionSnapshot, key: &str) -> Vec<PushThreshold> {
    let mut thresholds = Vec::new();
    if let Some(tel) = snap.telemetry.get(key) {
        let mut used_bytes = 0usize;
        for r in &tel.readings {
            let candidate = match *r {
                LppReading::Temperature { channel, .. } => Some(PushThreshold {
                    channel,
                    kind: PushableType::Temperature,
                    delta: 0.5,
                }),
                LppReading::Humidity { channel, .. } => Some(PushThreshold {
                    channel,
                    kind: PushableType::Humidity,
                    delta: 2.0,
                }),
                LppReading::Barometer { channel, .. } => Some(PushThreshold {
                    channel,
                    kind: PushableType::Barometer,
                    delta: 1.0,
                }),
                LppReading::Voltage { channel, .. } => Some(PushThreshold {
                    channel,
                    kind: PushableType::Voltage,
                    delta: 0.1,
                }),
                _ => None,
            };
            if let Some(t) = candidate {
                let sz = t.kind.threshold_bytes();
                if used_bytes + sz <= meshcore_protocol::push::PUSH_THRESHOLD_BYTES {
                    used_bytes += sz;
                    thresholds.push(t);
                }
            }
        }
    }
    if thresholds.is_empty() {
        thresholds.push(PushThreshold {
            channel: 2,
            kind: PushableType::Temperature,
            delta: 0.5,
        });
        thresholds.push(PushThreshold {
            channel: 1,
            kind: PushableType::Voltage,
            delta: 0.1,
        });
    }
    thresholds
}

pub fn cmd_node(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &NodeCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        NodeCommand::Login {
            node,
            password,
            relearn,
        } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.logins.get(&key).map(|l| l.at_ms).unwrap_or(0);
            if *relearn {
                rt.send(RuntimeCmd::RelearnReturnPath {
                    key_hex: key.clone(),
                    password: password.clone(),
                });
            } else {
                rt.send(RuntimeCmd::SendLogin {
                    key_hex: key.clone(),
                    password: password.clone(),
                });
            }
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.logins.get(&key).is_some_and(|rec| rec.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.logins.get(&key)) else {
                return Err(format!("Timed out waiting for login reply from {}", c.name));
            };
            if as_json {
                print_json(rec);
                if !rec.ok {
                    return Err(format!("Login refused by {}", c.name));
                }
            } else if rec.ok {
                let relearn_note = if *relearn { " (flood relearn)" } else { "" };
                println!(
                    "Logged in to {}{} (role {:?}).",
                    c.name, relearn_note, rec.role
                );
            } else {
                return Err(format!("Login refused by {}", c.name));
            }
            Ok(())
        }
        NodeCommand::Logout { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::Logout {
                key_hex: key.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                !s.logins.contains_key(&key)
            })?;
            if as_json {
                print_json(&json!({ "ok": true, "node": c.name, "publicKey": key }));
            } else {
                println!("Logged out from {}.", c.name);
            }
            Ok(())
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
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.consoles
                    .get(&key)
                    .and_then(|v| v.get(prev_len..))
                    .and_then(|t| t.last())
                    .is_some_and(|e| e.status != "waiting")
            })?;
            let Some(entry) = updated
                .as_ref()
                .and_then(|s| s.consoles.get(&key))
                .and_then(|v| v.get(prev_len..))
                .and_then(|t| t.last())
            else {
                return Err(format!(
                    "Timed out waiting for '{}' CLI reply to '{cmd_str}'",
                    c.name
                ));
            };
            if as_json {
                print_json(entry);
            } else if let Some(reply) = &entry.reply {
                println!("{reply}");
            } else if let Some(err) = &entry.error {
                return Err(err.clone());
            }
            Ok(())
        }
        NodeCommand::ClearConsole { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::ClearConsole {
                key_hex: key.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                s.consoles.get(&key).is_none_or(Vec::is_empty)
            })?;
            if as_json {
                print_json(&json!({ "ok": true, "node": c.name, "publicKey": key }));
            } else {
                println!("Cleared console history for {}.", c.name);
            }
            Ok(())
        }
        NodeCommand::Status { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.node_stats.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::SendStatusReq {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.node_stats.get(&key).is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.node_stats.get(&key)) else {
                return Err(format!("Timed out waiting for status from {}", c.name));
            };
            if as_json {
                print_json(rec);
            } else {
                println!(
                    "{}: battery {} mV · uptime {}s · RX {} / TX {} · noise {} dBm · last SNR {:.1} dB · RSSI {} dBm",
                    c.name,
                    rec.stats.battery_mv,
                    rec.stats.up_time_secs,
                    rec.stats.packets_recv,
                    rec.stats.packets_sent,
                    rec.stats.noise_floor,
                    rec.stats.last_snr,
                    rec.stats.last_rssi,
                );
            }
            Ok(())
        }
        NodeCommand::Telemetry { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.telemetry.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::SendTelemetryReq {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.telemetry.get(&key).is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.telemetry.get(&key)) else {
                return Err(format!("Timed out waiting for telemetry from {}", c.name));
            };
            if as_json {
                print_json(rec);
            } else {
                println!(
                    "Telemetry from {} ({} readings):",
                    c.name,
                    rec.readings.len()
                );
                for r in &rec.readings {
                    println!("  {}", format_lpp(r));
                }
            }
            Ok(())
        }
        NodeCommand::Neighbours { node, all } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap
                .node_neighbours_meta
                .get(&key)
                .map(|m| m.at_ms)
                .unwrap_or(0);
            let latest_snap = if *all {
                rt.send(RuntimeCmd::RoutingFetchAllNeighbours {
                    key_hex: key.clone(),
                    force: true,
                });
                let mut saw_running = false;
                let (rs, s_opt) = wait_routing_until(rt, timeout, |r| {
                    if let Some(st) = r.neighbour_fetches.get(&key) {
                        if st.running {
                            saw_running = true;
                            false
                        } else {
                            saw_running || st.error.is_some() || st.silent
                        }
                    } else {
                        saw_running
                    }
                })?;
                if let Some(err) = rs
                    .as_ref()
                    .and_then(|r| r.neighbour_fetches.get(&key))
                    .and_then(|st| st.error.as_ref())
                {
                    return Err(err.clone());
                }
                s_opt.unwrap_or_else(|| snap.clone())
            } else {
                rt.send(RuntimeCmd::SendNeighboursReq {
                    key_hex: key.clone(),
                });
                let Some(s) = wait_snapshot_until(rt, timeout, |s| {
                    s.node_neighbours_meta
                        .get(&key)
                        .is_some_and(|m| m.at_ms > prev_at)
                })?
                else {
                    return Err(format!("Timed out waiting for neighbours from {}", c.name));
                };
                s
            };

            let list = latest_snap
                .node_neighbours
                .get(&key)
                .cloned()
                .unwrap_or_default();
            let meta = latest_snap.node_neighbours_meta.get(&key);
            if as_json {
                print_json(&json!({
                    "node": c.name,
                    "publicKey": key,
                    "total": meta.map(|m| m.total).unwrap_or(list.len() as u16),
                    "neighbours": list,
                }));
            } else {
                let total_str = meta
                    .map(|m| format!("{}/{}", list.len(), m.total))
                    .unwrap_or_else(|| list.len().to_string());
                println!("Neighbours of {} ({total_str}):", c.name);
                for n in &list {
                    let who = resolve_prefix_name(&latest_snap.contacts, &n.prefix_hex)
                        .unwrap_or_else(|| "-".into());
                    println!(
                        "  {:<12} {:<22} SNR {:+5.1} dB  ({}s ago)",
                        n.prefix_hex, who, n.snr, n.heard_secs_ago
                    );
                }
            }
            Ok(())
        }
        NodeCommand::Access { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.access_lists.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::RequestAccessList {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.access_lists.get(&key).is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.access_lists.get(&key)) else {
                return Err(format!("Timed out waiting for access list from {}", c.name));
            };
            if as_json {
                print_json(rec);
            } else {
                println!(
                    "Access list of {} ({} entries):",
                    c.name,
                    rec.entries.len()
                );
                for e in &rec.entries {
                    let who = resolve_prefix_name(&snap.contacts, &e.prefix)
                        .unwrap_or_else(|| "-".into());
                    println!("  {:<14} {:<22} perms=0x{:02x}", e.prefix, who, e.permissions);
                }
            }
            Ok(())
        }
        NodeCommand::Owner { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.owner_info.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::RequestOwnerInfo {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.owner_info.get(&key).is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.owner_info.get(&key)) else {
                return Err(format!("Timed out waiting for owner info from {}", c.name));
            };
            if as_json {
                print_json(rec);
            } else {
                println!("Owner info for {}:", c.name);
                println!("  Firmware: {}", rec.firmware);
                println!("  Name:     {}", rec.name);
                if !rec.owner.is_empty() {
                    println!("  Owner:    {}", rec.owner);
                }
            }
            Ok(())
        }
        NodeCommand::Mcrs { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.node_mcrs.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::RequestNodeMcrs {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.node_mcrs.get(&key).is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.node_mcrs.get(&key)) else {
                return Err(format!("Timed out waiting for MCRS info from {}", c.name));
            };
            if as_json {
                print_json(rec);
            } else {
                println!(
                    "MCRS for {}: v{} · board {} · role {} · caps 0x{:08x} · product '{}'",
                    c.name, rec.version, rec.board, rec.role, rec.caps, rec.product_version
                );
            }
            Ok(())
        }
        NodeCommand::ResetClock { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_len = snap.consoles.get(&key).map(|v| v.len()).unwrap_or(0);
            rt.send(RuntimeCmd::ResetNodeClock {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout.min(Duration::from_secs(5)), |s| {
                s.consoles
                    .get(&key)
                    .and_then(|v| v.get(prev_len..))
                    .and_then(|t| t.last())
                    .is_some_and(|e| e.status != "waiting")
            })?;
            let reply = updated
                .as_ref()
                .and_then(|s| s.consoles.get(&key))
                .and_then(|v| v.get(prev_len..))
                .and_then(|t| t.last())
                .and_then(|e| e.reply.clone());
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "node": c.name,
                    "publicKey": key,
                    "reply": reply,
                }));
            } else if let Some(r) = reply {
                println!("Reset clock on {}: {r}", c.name);
            } else {
                println!("Clock reset command sent to {}.", c.name);
            }
            Ok(())
        }
        NodeCommand::SensorSeries { node, hours } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let window_secs = hours.saturating_mul(3600).max(60);
            let prev_at = snap.sensor_series.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::RequestSensorSeries {
                key_hex: key.clone(),
                window_secs,
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.sensor_series
                    .get(&key)
                    .is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.sensor_series.get(&key)) else {
                return Err(format!(
                    "Timed out waiting for sensor series from {}",
                    c.name
                ));
            };
            if as_json {
                print_json(rec);
            } else {
                println!(
                    "Sensor series for {} (window {}h, ts {}):",
                    c.name,
                    rec.window_secs / 3600,
                    format_ts(rec.time)
                );
                for s in &rec.series {
                    println!(
                        "  ch{:<2} type=0x{:02x}  min={:.2}  avg={:.2}  max={:.2}",
                        s.channel, s.lpp_type, s.min, s.avg, s.max
                    );
                }
            }
            Ok(())
        }
        NodeCommand::Watch { node, off } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            if *off {
                rt.send(RuntimeCmd::UnwatchSensor {
                    key_hex: key.clone(),
                });
                wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                    !s.sensor_watches.contains_key(&key)
                })?;
                if as_json {
                    print_json(&json!({
                        "ok": true,
                        "node": c.name,
                        "publicKey": key,
                        "watching": false,
                    }));
                } else {
                    println!("Stopped watching sensor {}.", c.name);
                }
                return Ok(());
            }

            let thresholds = default_watch_thresholds(snap, &key);
            rt.send(RuntimeCmd::WatchSensor {
                key_hex: key.clone(),
                thresholds,
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.sensor_watches
                    .get(&key)
                    .is_some_and(|w| w.state != "asking")
            })?;
            let Some(watch) = updated.as_ref().and_then(|s| s.sensor_watches.get(&key)) else {
                return Err(format!(
                    "Timed out waiting for sensor watch reply from {}",
                    c.name
                ));
            };
            if as_json {
                print_json(watch);
            } else {
                let until = watch
                    .until_ms
                    .map(format_ms_ts)
                    .unwrap_or_else(|| "-".into());
                println!(
                    "Sensor watch on {}: state={} · until={} · {} threshold(s)",
                    c.name,
                    watch.state,
                    until,
                    watch.thresholds.len()
                );
            }
            Ok(())
        }
        NodeCommand::Forget { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::ForgetNode {
                key_hex: key.clone(),
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            if as_json {
                print_json(&json!({ "ok": true, "forgotten": key, "name": c.name }));
            } else {
                println!("Forgot cached remote node state for {}.", c.name);
            }
            Ok(())
        }
        NodeCommand::Discover { filter, seconds } => {
            rt.send(RuntimeCmd::SendNodeDiscover { filter: *filter });
            let wait_for = timeout.min(Duration::from_secs((*seconds).max(1)));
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
            rt.send(RuntimeCmd::StopNodeDiscover);
            let _ = wait_snapshot_until(rt, Duration::from_millis(500), |s| !s.who_hears.listening);
            if as_json {
                print_json(&latest.discovered_nodes);
            } else {
                println!("Discovered nodes ({}):", latest.discovered_nodes.len());
                for hit in &latest.discovered_nodes {
                    let name = resolve_prefix_name(&latest.contacts, &hit.key_hex)
                        .unwrap_or_else(|| short_key(&hit.key_hex).to_string());
                    println!(
                        "  {:<20} {:<14} {:<9} SNR in {:+5.1} / out {:+5.1} dB  RSSI {} dBm",
                        name,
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

pub fn cmd_route(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &RouteCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        RouteCommand::Show { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let relays = contact_route(c.out_path_len as i32, &c.out_path);
            let policy = snap.routing.contacts.get(&key);
            let advert_path = snap.advert_paths.get(&key);
            let relay_labels: Vec<String> = relays
                .as_ref()
                .map(|list| {
                    list.iter()
                        .map(|h| {
                            if let Some(n) = resolve_prefix_name(&snap.contacts, h) {
                                format!("{h} ({n})")
                            } else {
                                h.clone()
                            }
                        })
                        .collect()
                })
                .unwrap_or_default();

            if as_json {
                print_json(&json!({
                    "node": c.name,
                    "publicKey": key,
                    "outPathLen": c.out_path_len,
                    "hopsLabel": format_hops(c.out_path_len),
                    "relays": relays,
                    "pathSinceMs": c.path_since,
                    "policy": policy,
                    "defaults": {
                        "resetAfterMin": snap.routing.reset_after_min,
                        "nodesToo": snap.routing.nodes_too,
                    },
                    "advertPath": advert_path,
                }));
                return Ok(());
            }

            println!("Route to {} ({}):", c.name, short_key(&key));
            let path_desc = match relays.as_deref() {
                None => "flood (no learned path)".into(),
                Some([]) => "direct (0 hops)".into(),
                Some(_) => format!("{} -> {}", format_hops(c.out_path_len), relay_labels.join(" -> ")),
            };
            println!("  Path:       {path_desc}");
            if let Some(since) = c.path_since {
                println!("  Learned:    {}", format_ms_ts(since));
            }
            let flood_pinned = policy.is_some_and(|p| p.flood);
            let manual = policy.and_then(|p| p.manual.as_deref()).is_some();
            let reset_str = match policy.and_then(|p| p.reset_after_min) {
                None => format!(
                    "default ({})",
                    snap.routing
                        .reset_after_min
                        .map(|m| format!("{m}m"))
                        .unwrap_or_else(|| "never".into())
                ),
                Some(0) => "never".into(),
                Some(m) => format!("{m}m"),
            };
            println!(
                "  Policy:     flood-pin={}, manual={}, auto-reset={reset_str}",
                if flood_pinned { "on" } else { "off" },
                if manual { "yes" } else { "no" },
            );
            if let Some(ap) = advert_path {
                println!(
                    "  AdvertPath: {} (len={}, received {})",
                    ap.path,
                    ap.path_len,
                    format_ts(ap.received_at)
                );
            }
            Ok(())
        }
        RouteCommand::Set { node, path_hex } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let (out_path_len, out_path_hex, _, _) =
                parse_path_hex(path_hex, radio_hash_bytes(snap))?;
            rt.send(RuntimeCmd::SetContactPath {
                key_hex: key.clone(),
                out_path_len,
                out_path_hex: out_path_hex.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.contacts
                    .iter()
                    .any(|x| x.public_key == key && x.out_path_len == out_path_len)
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "node": c.name,
                    "publicKey": key,
                    "outPathLen": out_path_len,
                    "hopsLabel": format_hops(out_path_len),
                }));
            } else {
                println!(
                    "Set route for {} to {} ({path_hex}).",
                    c.name,
                    format_hops(out_path_len)
                );
            }
            Ok(())
        }
        RouteCommand::Reset { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::ResetContactPath {
                key_hex: key.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.contacts
                    .iter()
                    .any(|x| x.public_key == key && x.out_path_len == 0xFF)
            })?;
            if as_json {
                print_json(&json!({ "ok": true, "node": c.name, "publicKey": key, "reset": true }));
            } else {
                println!("Reset route for {} to flood.", c.name);
            }
            Ok(())
        }
        RouteCommand::Flood { node, enabled } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::SetFloodPinned {
                key_hex: key.clone(),
                flood: *enabled,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "node": c.name,
                    "publicKey": key,
                    "floodPinned": enabled,
                }));
            } else {
                println!(
                    "Flood pin for {} set to {}.",
                    c.name,
                    if *enabled { "on" } else { "off" }
                );
            }
            Ok(())
        }
        RouteCommand::AutoReset { node, value } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let raw = value.trim().to_ascii_lowercase();
            let (minutes, follow_default) = match raw.as_str() {
                "default" => (None, true),
                "never" | "off" | "0" => (None, false),
                other => {
                    let mins = other.parse::<u32>().map_err(|_| {
                        format!(
                            "Invalid auto-reset value '{value}' (expected minutes, 'never', or 'default')"
                        )
                    })?;
                    (Some(mins), false)
                }
            };
            rt.send(RuntimeCmd::SetRouteReset {
                key_hex: key.clone(),
                minutes,
                follow_default,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "node": c.name,
                    "publicKey": key,
                    "followDefault": follow_default,
                    "minutes": minutes,
                }));
            } else {
                let label = if follow_default {
                    "default".to_string()
                } else {
                    minutes
                        .map(|m| format!("{m} min"))
                        .unwrap_or_else(|| "never".into())
                };
                println!("Route auto-reset for {} set to {label}.", c.name);
            }
            Ok(())
        }
        RouteCommand::Defaults {
            reset_after,
            nodes_too,
        } => {
            if reset_after.is_none() && nodes_too.is_none() {
                if as_json {
                    print_json(&json!({
                        "resetAfterMin": snap.routing.reset_after_min,
                        "nodesToo": snap.routing.nodes_too,
                    }));
                } else {
                    println!(
                        "Routing defaults: reset-after={}, nodes-too={}",
                        snap.routing
                            .reset_after_min
                            .map(|m| format!("{m}m"))
                            .unwrap_or_else(|| "never".into()),
                        if snap.routing.nodes_too { "on" } else { "off" }
                    );
                }
                return Ok(());
            }

            let new_reset = match reset_after.as_deref() {
                None => snap.routing.reset_after_min,
                Some(raw) => match raw.trim().to_ascii_lowercase().as_str() {
                    "never" | "off" | "none" | "0" => None,
                    other => Some(other.parse::<u32>().map_err(|_| {
                        format!("Invalid --reset-after value '{raw}' (expected minutes or 'never')")
                    })?),
                },
            };
            let new_nodes_too = nodes_too.unwrap_or(snap.routing.nodes_too);
            rt.send(RuntimeCmd::SetRoutingDefaults {
                reset_after_min: new_reset,
                nodes_too: new_nodes_too,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "resetAfterMin": new_reset,
                    "nodesToo": new_nodes_too,
                }));
            } else {
                println!(
                    "Routing defaults updated: reset-after={}, nodes-too={}.",
                    new_reset
                        .map(|m| format!("{m}m"))
                        .unwrap_or_else(|| "never".into()),
                    if new_nodes_too { "on" } else { "off" }
                );
            }
            Ok(())
        }
        RouteCommand::Sweep => {
            let before_with_path = snap
                .contacts
                .iter()
                .filter(|c| c.out_path_len != 0xFF)
                .count();
            rt.send(RuntimeCmd::SweepStaleRoutes);
            let latest = wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            let after_with_path = latest
                .as_ref()
                .map(|s| {
                    s.contacts
                        .iter()
                        .filter(|c| c.out_path_len != 0xFF)
                        .count()
                })
                .unwrap_or(before_with_path);
            let swept = before_with_path.saturating_sub(after_with_path);
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "swept": swept,
                    "remainingLearned": after_with_path,
                }));
            } else {
                println!(
                    "Swept {swept} stale route(s) ({after_with_path} active route(s) remaining)."
                );
            }
            Ok(())
        }
        RouteCommand::Trace { path_hex } => {
            let (_, _, path_bytes, flags) = parse_path_hex(path_hex, radio_hash_bytes(snap))?;
            let prev_at = snap.last_trace.as_ref().map(|t| t.at_ms).unwrap_or(0);
            if flags == 0 {
                rt.send(RuntimeCmd::SendTracePath { path_bytes });
            } else {
                rt.send(RuntimeCmd::SendTracePathWithFlags { path_bytes, flags });
            }
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.last_trace.as_ref().is_some_and(|t| t.at_ms > prev_at)
            })?;
            let Some(trace) = updated.as_ref().and_then(|s| s.last_trace.as_ref()) else {
                return Err(format!("Timed out waiting for trace response ({path_hex})"));
            };
            if as_json {
                print_json(trace);
            } else {
                let rtt = trace
                    .rtt_ms
                    .map(|ms| format!(" · RTT {ms} ms"))
                    .unwrap_or_default();
                let snrs: Vec<String> = trace.snrs.iter().map(|v| format!("{v:+.1} dB")).collect();
                println!("Trace tag=0x{:08x} path={}{rtt}", trace.tag, trace.path_hex);
                println!("  SNRs: {}", snrs.join(" -> "));
            }
            Ok(())
        }
        RouteCommand::PathDiscover { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap
                .last_path_discovery
                .as_ref()
                .map(|p| p.at_ms)
                .unwrap_or(0);
            rt.send(RuntimeCmd::SendPathDiscovery {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.last_path_discovery
                    .as_ref()
                    .is_some_and(|p| p.at_ms > prev_at && p.key.eq_ignore_ascii_case(&key))
            })?;
            let Some(pd) = updated
                .as_ref()
                .and_then(|s| s.last_path_discovery.as_ref())
            else {
                return Err(format!(
                    "Timed out waiting for path discovery reply from {}",
                    c.name
                ));
            };
            if as_json {
                print_json(pd);
            } else {
                println!("Path discovery for {}:", c.name);
                println!(
                    "  Outbound: {} ({})",
                    format_hops(pd.out_path_len),
                    if pd.out_path.is_empty() {
                        "direct"
                    } else {
                        &pd.out_path
                    }
                );
                println!(
                    "  Return:   {} ({})",
                    format_hops(pd.in_path_len),
                    if pd.in_path.is_empty() {
                        "direct"
                    } else {
                        &pd.in_path
                    }
                );
                println!("  Changed:  {} · Kept: {}", pd.changed, pd.kept);
            }
            Ok(())
        }
        RouteCommand::AdvertPath { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let prev_at = snap.advert_paths.get(&key).map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::GetAdvertPath {
                key_hex: key.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.advert_paths.get(&key).is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(ap) = updated.as_ref().and_then(|s| s.advert_paths.get(&key)) else {
                return Err(format!("Timed out waiting for advert path of {}", c.name));
            };
            if as_json {
                print_json(ap);
            } else {
                println!(
                    "Advert path for {}: {} ({}) · heard at {}",
                    c.name,
                    format_hops(ap.path_len),
                    if ap.path.is_empty() { "direct" } else { &ap.path },
                    format_ts(ap.received_at)
                );
            }
            Ok(())
        }
        RouteCommand::Ping { node, once, rounds } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            let single = *once || *rounds == Some(1);
            let target_rounds = rounds.unwrap_or(usize::MAX);
            if single {
                rt.send(RuntimeCmd::RoutingPingOnce {
                    key_hex: key.clone(),
                    direct: false,
                });
            } else {
                rt.send(RuntimeCmd::RoutingPing {
                    key_hex: key.clone(),
                    via: None,
                });
            }
            let (rs, _) = wait_routing_until(rt, timeout, |r| {
                let Some(p) = r.pings.get(&key) else {
                    return false;
                };
                if !p.running || p.why.is_some() || p.error.is_some() {
                    return true;
                }
                if p.runs.len() >= target_rounds {
                    rt.send(RuntimeCmd::RoutingStopPing {
                        key_hex: key.clone(),
                    });
                    return true;
                }
                false
            })?;
            let Some(ping) = rs.as_ref().and_then(|r| r.pings.get(&key)) else {
                return Err(format!("Timed out waiting for ping state for {}", c.name));
            };
            if as_json {
                print_json(ping);
            } else {
                println!(
                    "Route ping for {} (chain: {}):",
                    c.name,
                    if ping.chain.is_empty() {
                        "direct".into()
                    } else {
                        ping.chain.join(" -> ")
                    }
                );
                if let Some(why) = ping.why {
                    println!("  Skipped: {why:?}");
                }
                if let Some(ref err) = ping.error {
                    println!("  Error:   {err}");
                }
                for (idx, run) in ping.runs.iter().enumerate() {
                    let rtt = run
                        .rtt_ms
                        .map(|ms| format!("{} ms", ms))
                        .unwrap_or_else(|| "-".into());
                    let legs: Vec<String> = run
                        .legs
                        .iter()
                        .map(|l| match l.back_snr {
                            Some(b) => format!("{:+.1}/{:+.1} dB", l.out_snr, b),
                            None => format!("{:+.1} dB", l.out_snr),
                        })
                        .collect();
                    println!(
                        "  Round {}: {} · RTT {rtt} · legs [{}]",
                        idx + 1,
                        if run.ok { "OK" } else { "MISS" },
                        legs.join(", ")
                    );
                }
                if let Some(ref broken) = ping.broken {
                    println!(
                        "  Broken at hop {} in [{}]",
                        broken.at,
                        broken.chain.join(" -> ")
                    );
                }
            }
            Ok(())
        }
        RouteCommand::FindDetour { node } => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::RoutingFindWayRound {
                key_hex: key.clone(),
            });
            let (rs, _) = wait_routing_until(rt, timeout, |r| {
                let Some(p) = r.pings.get(&key) else {
                    return false;
                };
                !p.running
                    || p.error.is_some()
                    || p.why.is_some()
                    || p.search.as_ref().is_some_and(|s| s.done)
            })?;
            let ping = rs.as_ref().and_then(|r| r.pings.get(&key));
            if as_json {
                print_json(&json!({
                    "node": c.name,
                    "publicKey": key,
                    "ping": ping,
                }));
            } else if let Some(p) = ping {
                if let Some(ref search) = p.search {
                    println!(
                        "Detour search for {}: {} (tried {}/{})",
                        c.name,
                        if search.found { "FOUND" } else { "not found" },
                        search.tried.len(),
                        search.total
                    );
                } else if let Some(ref err) = p.error {
                    println!("Detour search for {}: {err}", c.name);
                } else if let Some(why) = p.why {
                    println!("Detour search for {}: {why:?}", c.name);
                } else {
                    println!("Detour search for {} completed.", c.name);
                }
            } else {
                println!("No alternative detour candidates found for {}.", c.name);
            }
            Ok(())
        }
    }
}

pub fn cmd_survey(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &SurveyCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        SurveyCommand::Ask => {
            rt.send(RuntimeCmd::SendSurveyAsk);
            // Session listens for WHO_HEARS_LISTEN_MS (10s) before emitting SurveyAskResult.
            let deadline = Instant::now() + timeout.max(Duration::from_secs(13));
            let mut latest_contacts = snap.contacts.clone();
            while Instant::now() < deadline {
                let wait = deadline
                    .saturating_duration_since(Instant::now())
                    .min(Duration::from_millis(100));
                match rt.evt_rx.recv_timeout(wait) {
                    Ok(RuntimeEvent::SurveyAskResult { ok, replies }) => {
                        if as_json {
                            print_json(&json!({
                                "ok": ok,
                                "replies": replies,
                            }));
                        } else {
                            println!("Who Hears Me ({} respondent(s)):", replies.len());
                            for hit in &replies {
                                let name = resolve_prefix_name(&latest_contacts, &hit.key_hex)
                                    .unwrap_or_else(|| short_key(&hit.key_hex).to_string());
                                println!(
                                    "  {:<20} {:<14} {:<9} SNR in {:+5.1} / out {:+5.1} dB  RSSI {} dBm",
                                    name,
                                    short_key(&hit.key_hex),
                                    contact_kind_label(hit.node_type),
                                    hit.snr_in,
                                    hit.snr_out,
                                    hit.rssi
                                );
                            }
                        }
                        return Ok(());
                    }
                    Ok(RuntimeEvent::Snapshot(s)) => {
                        latest_contacts = s.contacts;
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
            Err("Timed out waiting for Who Hears Me survey result".into())
        }
        SurveyCommand::Regions { seconds } => {
            let listen_ms = seconds.map(|s| s.max(1).saturating_mul(1000));
            rt.send(RuntimeCmd::StartRegionSurvey { listen_ms });
            let wait_limit = timeout.max(Duration::from_secs(seconds.unwrap_or(10) + 8));
            let updated = wait_snapshot_until(rt, wait_limit, |s| {
                s.region_survey
                    .as_ref()
                    .is_some_and(|r| r.phase == "done" || r.phase == "error")
            })?;
            let Some(survey) = updated.as_ref().and_then(|s| s.region_survey.as_ref()) else {
                return Err("Timed out waiting for region survey completion".into());
            };
            if survey.phase == "error" {
                return Err(survey
                    .error
                    .clone()
                    .unwrap_or_else(|| "Region survey failed".into()));
            }
            if as_json {
                print_json(survey);
            } else {
                println!(
                    "Region survey complete: asked {} / answered {} repeater(s), {} region(s) found:",
                    survey.asked,
                    survey.answered,
                    survey.regions.len()
                );
                for entry in &survey.regions {
                    println!(
                        "  #{:<24} ({} repeater{})",
                        entry.name,
                        entry.repeaters,
                        if entry.repeaters == 1 { "" } else { "s" }
                    );
                }
            }
            Ok(())
        }
    }
}
