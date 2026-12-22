//! Local companion radio settings, diagnostics, Wi-Fi, alerts, keys, and admin CLI commands.

use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

use meshcore_domain::battery::BatteryChemistry;
use meshcore_domain::presets::RADIO_PRESETS;
use meshcore_protocol::alerts;
use meshcore_protocol::bytes::to_hex;
use meshcore_protocol::codes::{
    AUTO_ADD_CHAT, AUTO_ADD_OVERWRITE_OLDEST, AUTO_ADD_REPEATER, AUTO_ADD_ROOM, AUTO_ADD_SENSOR,
};
use meshcore_session::session::AlertStatus;
use meshcore_session::SessionSnapshot;
use serde_json::json;

use crate::cli::{
    format_lpp, local_tz_offset_min, parse_battery_chemistry, print_json, validate_coords,
    wait_brief_settle, wait_snapshot_until,
};
use crate::runtime::{RuntimeCmd, RuntimeEvent, RuntimeHandle};
use crate::storage::{self, CliConfig};
use crate::tools::uri::{validate_contact_name, validate_private_key_hex};
use crate::{
    AlertsCommand, AutoAddCommand, FloodScopeCommand, KeyCommand, RadioCommand, TuningCommand,
    VarsCommand, WifiCommand,
};

pub fn cmd_presets(as_json: bool) -> Result<(), String> {
    if as_json {
        print_json(&RADIO_PRESETS);
        return Ok(());
    }
    println!(
        "{:<12} {:<12} {:>10} {:>10} {:>4} {:>4}",
        "ID", "NAME", "FREQ (MHz)", "BW (kHz)", "SF", "CR"
    );
    for p in RADIO_PRESETS {
        println!(
            "{:<12} {:<12} {:>10.3} {:>10.2} {:>4} {:>4}",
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

pub fn cmd_chemistry(
    choice: Option<&str>,
    cfg: &mut CliConfig,
    persist: bool,
    as_json: bool,
) -> Result<(), String> {
    let all_codes: Vec<&str> = BatteryChemistry::ALL.iter().map(|c| c.code()).collect();
    if let Some(raw) = choice {
        let parsed = parse_battery_chemistry(raw)?;
        cfg.battery_chemistry = parsed;
        if persist {
            storage::save_config(cfg)?;
        }
        if as_json {
            print_json(&json!({
                "ok": true,
                "chemistry": parsed.code(),
                "saved": persist,
                "available": all_codes,
            }));
        } else {
            println!("Battery chemistry set to '{}'.", parsed.code());
        }
    } else if as_json {
        print_json(&json!({
            "chemistry": cfg.battery_chemistry.code(),
            "available": all_codes,
        }));
    } else {
        println!(
            "Battery chemistry: {} (available: {})",
            cfg.battery_chemistry.code(),
            all_codes.join(", ")
        );
    }
    Ok(())
}

fn decode_auto_add_flags(config: u8) -> Vec<&'static str> {
    let mut flags = Vec::new();
    if config & AUTO_ADD_OVERWRITE_OLDEST != 0 {
        flags.push("overwrite-oldest");
    }
    if config & AUTO_ADD_CHAT != 0 {
        flags.push("chat");
    }
    if config & AUTO_ADD_REPEATER != 0 {
        flags.push("repeater");
    }
    if config & AUTO_ADD_ROOM != 0 {
        flags.push("room");
    }
    if config & AUTO_ADD_SENSOR != 0 {
        flags.push("sensor");
    }
    flags
}

fn wait_for_alerts<F>(
    rt: &RuntimeHandle,
    timeout: Duration,
    mut pred: F,
) -> Result<Option<AlertStatus>, String>
where
    F: FnMut(&AlertStatus) -> bool,
{
    let deadline = Instant::now() + timeout;
    let mut latest: Option<AlertStatus> = None;
    while Instant::now() < deadline {
        let wait = deadline
            .saturating_duration_since(Instant::now())
            .min(Duration::from_millis(80));
        match rt.evt_rx.recv_timeout(wait) {
            Ok(RuntimeEvent::Alerts(a)) => {
                let done = pred(&a);
                latest = Some(a);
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

fn format_alert_profile(p: &[u8; 7]) -> String {
    let led = match p[0] {
        0 => "off",
        1 => "stock",
        2 => "ext",
        _ => "?",
    };
    let tone = match p[1] {
        0 => "off",
        1 => "single",
        2 => "bridge",
        _ => "?",
    };
    let pat = match p[2] {
        0 => "tiny",
        1 => "two",
        2 => "three",
        _ => "?",
    };
    let from = u16::from_le_bytes([p[3], p[4]]);
    let to = u16::from_le_bytes([p[5], p[6]]);
    let quiet = if from == 0xFFFF && to == 0xFFFF {
        "off".to_string()
    } else {
        format!(
            "{:02}:{:02}-{:02}:{:02}",
            from / 60,
            from % 60,
            to / 60,
            to % 60
        )
    };
    format!("led={led} tone={tone} pattern={pat} quiet={quiet}")
}

#[allow(clippy::too_many_arguments)]
pub fn cmd_radio(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &RadioCommand,
    cfg: &CliConfig,
    persist: bool,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        RadioCommand::Presets => cmd_presets(as_json),
        RadioCommand::Chemistry { chemistry } => {
            let mut cfg_mut = cfg.clone();
            cmd_chemistry(chemistry.as_deref(), &mut cfg_mut, persist, as_json)
        }
        RadioCommand::Name { name } => {
            let clean = validate_contact_name(name)?;
            if clean.is_empty() {
                return Err("Radio name cannot be empty".into());
            }
            rt.send(RuntimeCmd::SetAdvertName(clean.clone()));
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({ "ok": true, "name": clean }));
            } else {
                println!("Radio name updated to '{clean}'.");
            }
            Ok(())
        }
        RadioCommand::Coords { lat, lon } => {
            validate_coords(*lat, *lon)?;
            rt.send(RuntimeCmd::SetAdvertLatLon {
                lat: *lat,
                lon: *lon,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({ "ok": true, "lat": lat, "lon": lon }));
            } else {
                println!("Radio coordinates updated to {:.5}, {:.5}.", lat, lon);
            }
            Ok(())
        }
        RadioCommand::TxPower { dbm } => {
            rt.send(RuntimeCmd::SetTxPower(*dbm));
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({ "ok": true, "txPower": dbm }));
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
                print_json(preset);
            } else {
                println!(
                    "Applied preset '{}' ({:.3} MHz, BW {:.2} kHz, SF{}, CR 4/{}).",
                    preset.name_en,
                    preset.frequency_khz as f64 / 1000.0,
                    preset.bandwidth_hz as f64 / 1000.0,
                    preset.spreading_factor,
                    preset.coding_rate
                );
            }
            Ok(())
        }
        RadioCommand::Rf {
            freq_khz,
            bw_hz,
            sf,
            cr,
            repeat,
        } => {
            if *freq_khz == 0 {
                return Err("Frequency must be > 0 kHz".into());
            }
            if *bw_hz == 0 {
                return Err("Bandwidth must be > 0 Hz".into());
            }
            if !(5..=12).contains(sf) {
                return Err(format!("Spreading factor must be in 5..=12 (got {sf})"));
            }
            if !(5..=8).contains(cr) {
                return Err(format!("Coding rate denominator must be in 5..=8 (got {cr})"));
            }
            if repeat.is_some() {
                rt.send(RuntimeCmd::SetRadioParamsExt {
                    frequency_khz: *freq_khz,
                    bandwidth_hz: *bw_hz,
                    spreading_factor: *sf,
                    coding_rate: *cr,
                    repeat: *repeat,
                });
            } else {
                rt.send(RuntimeCmd::SetRadioParams {
                    frequency_khz: *freq_khz,
                    bandwidth_hz: *bw_hz,
                    spreading_factor: *sf,
                    coding_rate: *cr,
                });
            }
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "frequencyKhz": freq_khz,
                    "bandwidthHz": bw_hz,
                    "spreadingFactor": sf,
                    "codingRate": cr,
                    "repeat": repeat,
                }));
            } else {
                let rep = repeat
                    .map(|r| format!(" · repeat {}", if r { "on" } else { "off" }))
                    .unwrap_or_default();
                println!(
                    "RF updated: {:.3} MHz · BW {:.2} kHz · SF{} · CR 4/{}{rep}.",
                    *freq_khz as f64 / 1000.0,
                    *bw_hz as f64 / 1000.0,
                    sf,
                    cr
                );
            }
            Ok(())
        }
        RadioCommand::PathHashMode { mode } => {
            if *mode > 2 {
                return Err(format!(
                    "Invalid path hash mode {mode} (expected 0=1-byte, 1=2-byte, or 2=3-byte)"
                ));
            }
            rt.send(RuntimeCmd::SetPathHashMode(*mode));
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "pathHashMode": mode,
                    "hashBytes": mode + 1,
                }));
            } else {
                println!(
                    "Path hash mode set to {mode} ({}-byte relay hashes).",
                    mode + 1
                );
            }
            Ok(())
        }
        RadioCommand::SendTries { tries } => {
            if !(1..=20).contains(tries) {
                return Err(format!("Send tries must be in 1..=20 (got {tries})"));
            }
            rt.send(RuntimeCmd::SetSendTries(*tries));
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                s.send_tries == *tries
            })?;
            if persist {
                let mut updated_cfg = cfg.clone();
                updated_cfg.send_tries = *tries;
                storage::save_config(&updated_cfg)?;
            }
            if as_json {
                print_json(&json!({ "ok": true, "sendTries": tries, "saved": persist }));
            } else {
                println!("Send tries set to {tries}.");
            }
            Ok(())
        }
        RadioCommand::Stats => {
            let prev_at = snap.own_stats.at_ms;
            rt.send(RuntimeCmd::RequestOwnStats);
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.own_stats.at_ms > prev_at
                    && s.own_stats.noise_floor.is_some()
                    && s.own_stats.packets_recv.is_some()
            })?;
            let stats = updated
                .as_ref()
                .map(|s| &s.own_stats)
                .filter(|st| st.at_ms > 0)
                .ok_or_else(|| "Timed out waiting for companion radio statistics".to_string())?;
            if as_json {
                print_json(stats);
            } else {
                println!("Companion Radio Stats:");
                if let Some(up) = stats.uptime_secs {
                    println!("  Uptime:      {up} s");
                }
                if let Some(nf) = stats.noise_floor {
                    println!("  Noise floor: {nf} dBm");
                }
                if let (Some(rssi), Some(snr)) = (stats.last_rssi, stats.last_snr) {
                    println!("  Last RX:     RSSI {rssi} dBm · SNR {snr:+.1} dB");
                }
                if let (Some(tx_air), Some(rx_air)) = (stats.tx_air_secs, stats.rx_air_secs) {
                    println!("  Airtime:     TX {tx_air} s · RX {rx_air} s");
                }
                if let (Some(rx), Some(tx)) = (stats.packets_recv, stats.packets_sent) {
                    let errs = stats.recv_errors.unwrap_or(0);
                    println!("  Packets:     RX {rx} · TX {tx} · errors {errs}");
                }
            }
            Ok(())
        }
        RadioCommand::Telemetry => {
            let prev_at = snap.telemetry.get("self").map(|r| r.at_ms).unwrap_or(0);
            rt.send(RuntimeCmd::SendOwnTelemetryReq);
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.telemetry.get("self").is_some_and(|r| r.at_ms > prev_at)
            })?;
            let Some(rec) = updated.as_ref().and_then(|s| s.telemetry.get("self")) else {
                return Err("Timed out waiting for companion radio telemetry".into());
            };
            if as_json {
                print_json(rec);
            } else {
                println!("Own telemetry ({} readings):", rec.readings.len());
                for r in &rec.readings {
                    println!("  {}", format_lpp(r));
                }
            }
            Ok(())
        }
        RadioCommand::ClockSync => {
            rt.send(RuntimeCmd::SyncOwnClock { slack_secs: 0 });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({ "ok": true, "clockSynced": true }));
            } else {
                println!("Companion radio clock synchronized.");
            }
            Ok(())
        }
        RadioCommand::TzSync => {
            let tz_offset_min = local_tz_offset_min();
            rt.send(RuntimeCmd::SyncTimeZone { tz_offset_min });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "tzOffsetMin": tz_offset_min,
                }));
            } else {
                let sign = if tz_offset_min < 0 { "-" } else { "+" };
                let abs = tz_offset_min.abs();
                println!(
                    "Radio timezone synchronized to UTC{}{:02}:{:02}.",
                    sign,
                    abs / 60,
                    abs % 60
                );
            }
            Ok(())
        }
        RadioCommand::AutoAdd { action } => match action.as_ref().unwrap_or(&AutoAddCommand::Get) {
            AutoAddCommand::Get => {
                rt.send(RuntimeCmd::GetAutoAddConfig);
                let updated = wait_snapshot_until(rt, timeout, |s| s.auto_add_config.is_some())?;
                let Some(aa) = updated
                    .as_ref()
                    .and_then(|s| s.auto_add_config)
                    .or(snap.auto_add_config)
                else {
                    return Err("Timed out waiting for auto-add config".into());
                };
                let flags = decode_auto_add_flags(aa.config);
                if as_json {
                    print_json(&json!({
                        "config": aa.config,
                        "maxHops": aa.max_hops,
                        "flags": flags,
                    }));
                } else {
                    println!(
                        "Auto-add config: 0x{:02x} [{}] · max hops {}",
                        aa.config,
                        if flags.is_empty() {
                            "none".into()
                        } else {
                            flags.join(", ")
                        },
                        aa.max_hops
                    );
                }
                Ok(())
            }
            AutoAddCommand::Set { config, max_hops } => {
                rt.send(RuntimeCmd::SetAutoAddConfig {
                    config: *config,
                    max_hops: *max_hops,
                });
                wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                    s.auto_add_config
                        .is_some_and(|a| a.config == *config && a.max_hops == *max_hops)
                })?;
                let flags = decode_auto_add_flags(*config);
                if as_json {
                    print_json(&json!({
                        "ok": true,
                        "config": config,
                        "maxHops": max_hops,
                        "flags": flags,
                    }));
                } else {
                    println!(
                        "Auto-add config updated: 0x{:02x} [{}] · max hops {}.",
                        config,
                        if flags.is_empty() {
                            "none".into()
                        } else {
                            flags.join(", ")
                        },
                        max_hops
                    );
                }
                Ok(())
            }
        },
        RadioCommand::Tuning { action } => match action.as_ref().unwrap_or(&TuningCommand::Get) {
            TuningCommand::Get => {
                rt.send(RuntimeCmd::RefreshTuning);
                let updated = wait_snapshot_until(rt, timeout, |s| s.tuning.is_some())?;
                let Some(t) = updated.as_ref().and_then(|s| s.tuning).or(snap.tuning) else {
                    return Err("Timed out waiting for tuning parameters".into());
                };
                if as_json {
                    print_json(&t);
                } else {
                    println!(
                        "Tuning params: rx_delay_base={:.3} · airtime_factor={:.3}",
                        t.rx_delay_base, t.airtime_factor
                    );
                }
                Ok(())
            }
            TuningCommand::Set { rx_delay, airtime } => {
                if !rx_delay.is_finite() || *rx_delay < 0.0 {
                    return Err(format!("Invalid --rx-delay: {rx_delay}"));
                }
                if !airtime.is_finite() || *airtime < 0.0 {
                    return Err(format!("Invalid --airtime: {airtime}"));
                }
                rt.send(RuntimeCmd::SetTuning {
                    rx_delay_base: *rx_delay,
                    airtime_factor: *airtime,
                });
                rt.send(RuntimeCmd::RefreshTuning);
                wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
                if as_json {
                    print_json(&json!({
                        "ok": true,
                        "rxDelayBase": rx_delay,
                        "airtimeFactor": airtime,
                    }));
                } else {
                    println!(
                        "Tuning params set: rx_delay_base={:.3} · airtime_factor={:.3}.",
                        rx_delay, airtime
                    );
                }
                Ok(())
            }
        },
        RadioCommand::Vars { action } => match action.as_ref().unwrap_or(&VarsCommand::List) {
            VarsCommand::List => {
                rt.send(RuntimeCmd::RefreshCustomVars);
                let updated = wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
                let vars = updated
                    .as_ref()
                    .map(|s| &s.custom_vars)
                    .unwrap_or(&snap.custom_vars);
                if as_json {
                    print_json(vars);
                } else if vars.is_empty() {
                    println!("No custom variables set.");
                } else {
                    println!("Custom variables ({}):", vars.len());
                    for (k, v) in vars {
                        println!("  {k} = {v}");
                    }
                }
                Ok(())
            }
            VarsCommand::Set { key, value } => {
                let k = key.trim();
                if k.is_empty() {
                    return Err("Custom variable name cannot be empty".into());
                }
                rt.send(RuntimeCmd::SetCustomVar {
                    name: k.to_string(),
                    value: value.clone(),
                });
                rt.send(RuntimeCmd::RefreshCustomVars);
                wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                    if value.is_empty() {
                        !s.custom_vars.contains_key(k)
                    } else {
                        s.custom_vars.get(k).map(String::as_str) == Some(value.as_str())
                    }
                })?;
                if as_json {
                    print_json(&json!({ "ok": true, "key": k, "value": value }));
                } else {
                    println!("Custom variable '{k}' set to '{value}'.");
                }
                Ok(())
            }
        },
        RadioCommand::Wifi { action } => match action.as_ref().unwrap_or(&WifiCommand::Status) {
            WifiCommand::Status => {
                rt.send(RuntimeCmd::ReadWifi);
                let mut latest: Option<SessionSnapshot> = None;
                let deadline = Instant::now() + timeout.min(Duration::from_secs(5));
                let mut saw_state_at: Option<Instant> = None;
                while Instant::now() < deadline {
                    let step = deadline
                        .saturating_duration_since(Instant::now())
                        .min(Duration::from_millis(80));
                    match rt.evt_rx.recv_timeout(step) {
                        Ok(RuntimeEvent::Snapshot(s)) => {
                            let done_fast = s
                                .wifi_state
                                .as_ref()
                                .is_some_and(|w| w.ip.is_some());
                            if s.wifi_state.is_some() {
                                saw_state_at.get_or_insert_with(Instant::now);
                            }
                            latest = Some(*s);
                            if done_fast {
                                break;
                            }
                        }
                        Ok(RuntimeEvent::Error(e)) => return Err(e),
                        Ok(RuntimeEvent::Disconnected { reason }) => {
                            return Err(reason.unwrap_or_else(|| "Disconnected".into()));
                        }
                        Ok(_) => {}
                        Err(RecvTimeoutError::Timeout) => {
                            if saw_state_at.is_some_and(|t| t.elapsed() >= Duration::from_millis(350))
                            {
                                break;
                            }
                        }
                        Err(RecvTimeoutError::Disconnected) => break,
                    }
                }
                let Some(wifi) = latest
                    .as_ref()
                    .and_then(|s| s.wifi_state.as_ref())
                    .or(snap.wifi_state.as_ref())
                else {
                    return Err("Radio did not report Wi-Fi state (firmware may lack Wi-Fi CLI)".into());
                };
                if as_json {
                    print_json(wifi);
                } else {
                    println!(
                        "Wi-Fi: {} · SSID {} · IP {}{}",
                        if !wifi.enabled {
                            "disabled"
                        } else if wifi.connected {
                            "connected"
                        } else {
                            "disconnected"
                        },
                        wifi.ssid.as_deref().unwrap_or("(not set)"),
                        wifi.ip.as_deref().unwrap_or("-"),
                        if wifi.pending { " (reboot to apply)" } else { "" },
                    );
                }
                Ok(())
            }
            WifiCommand::On => {
                rt.send(RuntimeCmd::SetWifiEnabled(true));
                wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
                if as_json {
                    print_json(&json!({ "ok": true, "enabled": true }));
                } else {
                    println!("Wi-Fi enabled (reboot radio if required by firmware).");
                }
                Ok(())
            }
            WifiCommand::Off => {
                rt.send(RuntimeCmd::SetWifiEnabled(false));
                wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
                if as_json {
                    print_json(&json!({ "ok": true, "enabled": false }));
                } else {
                    println!("Wi-Fi disabled (reboot radio if required by firmware).");
                }
                Ok(())
            }
            WifiCommand::Set { ssid, password } => {
                rt.send(RuntimeCmd::SetWifiNetwork {
                    ssid: ssid.clone(),
                    password: password.clone(),
                });
                wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
                if as_json {
                    print_json(&json!({ "ok": true, "ssid": ssid }));
                } else {
                    println!("Wi-Fi network updated to SSID '{ssid}' (reboot to apply).");
                }
                Ok(())
            }
            WifiCommand::Password => {
                rt.send(RuntimeCmd::ReadWifiPassword);
                let updated = wait_snapshot_until(rt, timeout, |s| {
                    s.wifi_state
                        .as_ref()
                        .and_then(|w| w.password.as_ref())
                        .is_some()
                })?;
                let Some(pwd) = updated
                    .as_ref()
                    .and_then(|s| s.wifi_state.as_ref())
                    .and_then(|w| w.password.as_ref())
                else {
                    return Err("Timed out waiting for Wi-Fi password from radio".into());
                };
                if as_json {
                    print_json(&json!({ "password": pwd }));
                } else {
                    println!("{pwd}");
                }
                Ok(())
            }
        },
        RadioCommand::FloodScope { action } => {
            match action.as_ref().unwrap_or(&FloodScopeCommand::Get) {
                FloodScopeCommand::Get => {
                    if as_json {
                        print_json(&json!({
                            "region": snap.flood_region,
                            "loaded": snap.flood_region_loaded,
                        }));
                    } else {
                        println!(
                            "Default flood scope: {}",
                            snap.flood_region
                                .as_deref()
                                .map(|r| format!("#{r}"))
                                .unwrap_or_else(|| "(unscoped / global)".into())
                        );
                    }
                    Ok(())
                }
                FloodScopeCommand::Set { region } => {
                    let clean = region.trim().trim_start_matches('#').to_string();
                    if clean.is_empty() {
                        return Err("Region name cannot be empty".into());
                    }
                    rt.send(RuntimeCmd::SetDefaultFloodScope {
                        region: Some(region.clone()),
                    });
                    wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                        s.flood_region.as_deref() == Some(clean.as_str())
                    })?;
                    if as_json {
                        print_json(&json!({ "ok": true, "region": clean }));
                    } else {
                        println!("Default flood scope set to #{clean}.");
                    }
                    Ok(())
                }
                FloodScopeCommand::Clear => {
                    rt.send(RuntimeCmd::SetDefaultFloodScope { region: None });
                    wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                        s.flood_region.is_none()
                    })?;
                    if as_json {
                        print_json(&json!({ "ok": true, "region": serde_json::Value::Null }));
                    } else {
                        println!("Default flood scope cleared (unscoped / global).");
                    }
                    Ok(())
                }
            }
        }
        RadioCommand::Pin { pin, reboot } => {
            if *pin != 0 && !(100_000..=999_999).contains(pin) {
                return Err(format!(
                    "Invalid BLE PIN {pin} (use 0 to disable or a 6-digit PIN 100000..=999999)"
                ));
            }
            if *reboot {
                rt.send(RuntimeCmd::SetDevicePinAndReboot(*pin));
            } else {
                rt.send(RuntimeCmd::SetDevicePin(*pin));
            }
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({ "ok": true, "pin": pin, "reboot": reboot }));
            } else if *pin == 0 {
                println!(
                    "BLE PIN disabled{}.",
                    if *reboot { " and rebooting radio" } else { "" }
                );
            } else {
                println!(
                    "BLE PIN set to {:06}{}.",
                    pin,
                    if *reboot { " and rebooting radio" } else { "" }
                );
            }
            Ok(())
        }
        RadioCommand::Key { action } => match action.as_ref().unwrap_or(&KeyCommand::Export) {
            KeyCommand::Export => {
                rt.send(RuntimeCmd::ExportPrivateKey);
                let updated =
                    wait_snapshot_until(rt, timeout, |s| s.exported_private_key.is_some())?;
                let Some(hex) = updated
                    .as_ref()
                    .and_then(|s| s.exported_private_key.as_ref())
                    .or(snap.exported_private_key.as_ref())
                else {
                    return Err(
                        "Failed to export private key (disabled in firmware or timed out)".into(),
                    );
                };
                let derived_pub = validate_private_key_hex(hex)
                    .ok()
                    .map(|(_, pk)| to_hex(&pk));
                if as_json {
                    print_json(&json!({
                        "privateKey": hex,
                        "derivedPublicKey": derived_pub,
                    }));
                } else {
                    println!("Private key: {hex}");
                    if let Some(pk) = derived_pub {
                        println!("Public key:  {pk}");
                    }
                }
                Ok(())
            }
            KeyCommand::Import { hex, name, reboot } => {
                let (priv_bytes, pub_bytes) = validate_private_key_hex(hex)?;
                let clean_hex = to_hex(&priv_bytes);
                let derived_pub = to_hex(&pub_bytes);
                if name.is_some() || *reboot {
                    if let Some(n) = name {
                        validate_contact_name(n)?;
                    }
                    rt.send(RuntimeCmd::ImportPrivateKeyExt {
                        key_hex: clean_hex,
                        name: name.clone(),
                        reboot: *reboot,
                    });
                } else {
                    rt.send(RuntimeCmd::ImportPrivateKey { key_hex: clean_hex });
                }
                wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
                if as_json {
                    print_json(&json!({
                        "ok": true,
                        "publicKey": derived_pub,
                        "name": name,
                        "reboot": reboot,
                    }));
                } else {
                    println!("Imported private key (derived public key: {derived_pub}).");
                }
                Ok(())
            }
        },
        RadioCommand::Alerts { action } => {
            let sub = action.as_ref().unwrap_or(&AlertsCommand::Status);
            rt.send(RuntimeCmd::RequestAlerts);
            let alert_state = wait_for_alerts(rt, timeout.min(Duration::from_secs(3)), |a| {
                a.discovery == "supported" || a.discovery == "unsupported" || a.discovery == "unverified"
            })?
            .ok_or_else(|| "Timed out querying companion alerts capability".to_string())?;

            if alert_state.discovery != "supported" {
                if matches!(sub, AlertsCommand::Status) && as_json {
                    print_json(&alert_state);
                    return Ok(());
                }
                return Err(format!(
                    "Companion alerts MCEP v4 not supported by this radio (discovery={})",
                    alert_state.discovery
                ));
            }

            // Always read live profile first if missing (required before TEST / SILENCE).
            let current = if alert_state.report.is_some() && !matches!(sub, AlertsCommand::Status) {
                alert_state
            } else {
                rt.send(RuntimeCmd::CompanionAlerts {
                    link: alert_state.link,
                    op: alerts::GET,
                    draft: Vec::new(),
                });
                wait_for_alerts(rt, timeout, |a| a.phase != "busy" && (a.report.is_some() || a.phase == "unverified"))?
                    .ok_or_else(|| "Timed out reading companion alerts status".to_string())?
            };

            match sub {
                AlertsCommand::Status => {
                    if as_json {
                        print_json(&current);
                    } else {
                        println!(
                            "Companion Alerts (MCEP v4): piezo={} ext_led={} focus={} reminder={}",
                            current.piezo_supported,
                            current.ext_led_supported,
                            current.focus_supported,
                            current.reminder_supported
                        );
                        if let Some(ref rep) = current.report {
                            println!(
                                "  Profile:  {} (outputs=0x{:02x}, saved={})",
                                format_alert_profile(&rep.profile),
                                rep.outputs,
                                rep.durable
                            );
                        }
                        if let Some(ref rem) = current.reminder_report {
                            println!(
                                "  Reminder: {} (saved={})",
                                if rem.minutes == 0 {
                                    "off".to_string()
                                } else {
                                    format!("{}m", rem.minutes)
                                },
                                rem.durable
                            );
                        }
                    }
                    Ok(())
                }
                AlertsCommand::Test => {
                    let rep = current
                        .report
                        .as_ref()
                        .ok_or_else(|| "Unable to read alert profile before test".to_string())?;
                    rt.send(RuntimeCmd::CompanionAlerts {
                        link: current.link,
                        op: alerts::TEST,
                        draft: rep.profile.to_vec(),
                    });
                    let after = wait_for_alerts(rt, timeout, |a| a.phase != "busy")?;
                    if as_json {
                        print_json(&json!({ "ok": true, "action": "test", "alerts": after }));
                    } else {
                        println!("Triggered companion alert test.");
                    }
                    Ok(())
                }
                AlertsCommand::Silence => {
                    if current.report.is_none() {
                        return Err("Unable to read alert profile before silence".into());
                    }
                    rt.send(RuntimeCmd::CompanionAlerts {
                        link: current.link,
                        op: alerts::SILENCE,
                        draft: Vec::new(),
                    });
                    let after = wait_for_alerts(rt, timeout, |a| a.phase != "busy")?;
                    if as_json {
                        print_json(&json!({ "ok": true, "action": "silence", "alerts": after }));
                    } else {
                        println!("Silenced companion alert.");
                    }
                    Ok(())
                }
            }
        }
        RadioCommand::Cli { command } => {
            let cmd_str = command.join(" ");
            let prev_len = snap.own_console.len();
            rt.send(RuntimeCmd::RunOwnCli {
                command: cmd_str.clone(),
            });
            let updated = wait_snapshot_until(rt, timeout, |s| {
                s.own_console
                    .get(prev_len..)
                    .and_then(|tail| tail.last())
                    .is_some_and(|e| e.status != "waiting")
            })?;
            let Some(entry) = updated
                .as_ref()
                .and_then(|s| s.own_console.get(prev_len..))
                .and_then(|tail| tail.last())
            else {
                return Err(format!("Timed out waiting for radio CLI reply to '{cmd_str}'"));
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
        RadioCommand::PowerOff { yes } => {
            if !*yes {
                return Err("Refusing to power off radio without `--yes`".into());
            }
            rt.send(RuntimeCmd::PowerOff);
            std::thread::sleep(Duration::from_millis(250));
            if as_json {
                print_json(&json!({ "ok": true, "powerOff": true }));
            } else {
                println!("Power-off command sent to radio.");
            }
            Ok(())
        }
        RadioCommand::Reboot => {
            rt.send(RuntimeCmd::RebootRadio);
            std::thread::sleep(Duration::from_millis(300));
            if as_json {
                print_json(&json!({ "ok": true, "reboot": true }));
            } else {
                println!("Reboot command sent to radio.");
            }
            Ok(())
        }
        RadioCommand::FactoryReset { yes } => {
            if !*yes {
                return Err("Refusing to factory-reset radio without `--yes`".into());
            }
            rt.send(RuntimeCmd::FactoryReset);
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({ "ok": true, "factoryReset": true }));
            } else {
                println!("Factory reset command sent to radio.");
            }
            Ok(())
        }
    }
}
