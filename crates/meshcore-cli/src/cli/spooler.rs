//! Companion catch-up (`ommesh catchup`) and repeater archive (`ommesh spooler`) CLI subcommands.

use std::time::Duration;

use meshcore_protocol::mcrs::{
    parse_catchup_status, parse_spooler_acl, parse_spooler_state, parse_spooler_stats,
};
use meshcore_session::SessionSnapshot;
use serde_json::json;

use crate::cli::{print_json, resolve_contact, wait_snapshot_until};
use crate::runtime::{RuntimeCmd, RuntimeHandle};
use crate::{CatchupCommand, SpoolerAclCommand, SpoolerCommand};

fn run_own_cli_sync(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    command: &str,
    timeout: Duration,
) -> Result<String, String> {
    let prev_len = snap.own_console.len();
    rt.send(RuntimeCmd::RunOwnCli {
        command: command.to_string(),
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
        return Err(format!("Timed out waiting for companion CLI reply to '{command}'"));
    };
    if let Some(err) = &entry.error {
        return Err(err.clone());
    }
    Ok(entry.reply.clone().unwrap_or_default())
}

fn run_node_cli_sync(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    node_query: &str,
    command: &str,
    timeout: Duration,
) -> Result<(String, String, String), String> {
    let c = resolve_contact(&snap.contacts, node_query)?;
    let key = c.public_key.clone();
    let prev_len = snap.consoles.get(&key).map(|v| v.len()).unwrap_or(0);
    rt.send(RuntimeCmd::SendCli {
        key_hex: key.clone(),
        command: command.to_string(),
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
            "Timed out waiting for '{}' CLI reply to '{command}'",
            c.name
        ));
    };
    if let Some(err) = &entry.error {
        return Err(err.clone());
    }
    Ok((c.name.clone(), key, entry.reply.clone().unwrap_or_default()))
}

pub fn cmd_catchup(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: Option<&CatchupCommand>,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action.unwrap_or(&CatchupCommand::Status) {
        CatchupCommand::Status => {
            let reply = run_own_cli_sync(rt, snap, "catchup status", timeout)?;
            let parsed = parse_catchup_status(&reply);
            if as_json {
                print_json(&json!({ "raw": reply, "status": parsed }));
            } else if let Some(st) = parsed {
                println!(
                    "Catch-up: {} · page={} · rx={} · remaining={} · cursor={}/{} · gap={} · deferred={}",
                    if st.active { "ACTIVE" } else { "idle" },
                    st.page,
                    st.rx_items,
                    st.remaining,
                    st.ram,
                    st.flash,
                    if st.gap { "yes" } else { "no" },
                    st.deferred
                );
            } else {
                println!("{reply}");
            }
            Ok(())
        }
        CatchupCommand::Start { peer } => {
            let cmd = if let Some(p) = peer {
                if let Ok(c) = resolve_contact(&snap.contacts, p) {
                    format!("catchup {}", &c.public_key[..c.public_key.len().min(12)])
                } else {
                    format!("catchup {}", p.trim())
                }
            } else {
                "catchup".to_string()
            };
            let reply = run_own_cli_sync(rt, snap, &cmd, timeout)?;
            if as_json {
                print_json(&json!({ "ok": !reply.starts_with("ERR"), "command": cmd, "reply": reply }));
            } else {
                println!("{reply}");
            }
            if reply.starts_with("ERR") {
                return Err(reply);
            }
            Ok(())
        }
        CatchupCommand::Stop => {
            let reply = run_own_cli_sync(rt, snap, "catchup stop", timeout)?;
            if as_json {
                print_json(&json!({ "ok": true, "reply": reply }));
            } else {
                println!("{reply}");
            }
            Ok(())
        }
        CatchupCommand::Retry => {
            let reply = run_own_cli_sync(rt, snap, "catchup retry", timeout)?;
            if as_json {
                print_json(&json!({ "ok": true, "reply": reply }));
            } else {
                println!("{reply}");
            }
            Ok(())
        }
    }
}

pub fn cmd_spooler(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    action: &SpoolerCommand,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        SpoolerCommand::Stats { node } => {
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, "spooler stats", timeout)?;
            let parsed = parse_spooler_stats(&reply);
            let state = if parsed.is_none() {
                parse_spooler_state(&reply)
            } else {
                None
            };
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "raw": reply, "stats": parsed, "state": state }));
            } else if let Some(st) = parsed {
                println!(
                    "{name}: {} ({}) · DM={} GRP={} · fill={}% · TTL={}h · served={} · epoch={} · timesync={}{}",
                    if st.enabled { "ON" } else { "OFF" },
                    st.mode,
                    st.dm,
                    st.grp,
                    st.fill_pct,
                    st.ttl_h,
                    st.served,
                    st.epoch,
                    if st.timesync { "ok" } else { "no" },
                    if st.needs_format { " [NEEDS FORMAT]" } else { "" }
                );
            } else {
                println!("{name}: {reply}");
            }
            Ok(())
        }
        SpoolerCommand::On { node } => {
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, "set spooler on", timeout)?;
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "reply": reply }));
            } else {
                println!("{name}: {reply}");
            }
            if reply.starts_with("ERR") {
                return Err(reply);
            }
            Ok(())
        }
        SpoolerCommand::Off { node } => {
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, "set spooler off", timeout)?;
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "reply": reply }));
            } else {
                println!("{name}: {reply}");
            }
            Ok(())
        }
        SpoolerCommand::Mode { node, mode } => {
            let m = mode.trim().to_ascii_lowercase();
            if m != "public" && m != "acl" {
                return Err(format!("Invalid spooler mode '{mode}' (expected public or acl)"));
            }
            let cmd = format!("set spooler mode {m}");
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, &cmd, timeout)?;
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "mode": m, "reply": reply }));
            } else {
                println!("{name}: {reply}");
            }
            Ok(())
        }
        SpoolerCommand::Ttl { node, hours } => {
            let cmd = format!("spooler ttl {hours}");
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, &cmd, timeout)?;
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "ttlHours": hours, "reply": reply }));
            } else {
                println!("{name}: {reply}");
            }
            Ok(())
        }
        SpoolerCommand::Format { node, yes } => {
            if !*yes {
                return Err("Refusing to format spooler flash partition without `--yes`".into());
            }
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, "spooler format", timeout)?;
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "reply": reply }));
            } else {
                println!("{name}: {reply}");
            }
            if reply.starts_with("ERR") {
                return Err(reply);
            }
            Ok(())
        }
        SpoolerCommand::Clear { node, yes } => {
            if !*yes {
                return Err("Refusing to clear spooler archive without `--yes`".into());
            }
            let (name, key, reply) = run_node_cli_sync(rt, snap, node, "spooler clear", timeout)?;
            if as_json {
                print_json(&json!({ "node": name, "publicKey": key, "reply": reply }));
            } else {
                println!("{name}: {reply}");
            }
            Ok(())
        }
        SpoolerCommand::Acl { node, action } => match action.as_ref().unwrap_or(&SpoolerAclCommand::List) {
            SpoolerAclCommand::List => {
                let (name, key, reply) = run_node_cli_sync(rt, snap, node, "spooler acl list", timeout)?;
                let entries = parse_spooler_acl(&reply);
                if as_json {
                    print_json(&json!({ "node": name, "publicKey": key, "raw": reply, "entries": entries }));
                } else if let Some(list) = entries {
                    println!("{name} read-only Spooler ACL ({}):", list.len());
                    for pfx in list {
                        println!("  {pfx}");
                    }
                } else {
                    println!("{name}: {reply}");
                }
                Ok(())
            }
            SpoolerAclCommand::Add { target } => {
                let pub_hex = resolve_contact(&snap.contacts, target)
                    .map(|c| c.public_key.clone())
                    .unwrap_or_else(|_| target.trim().to_string());
                let cmd = format!("spooler acl add {pub_hex}");
                let (name, key, reply) = run_node_cli_sync(rt, snap, node, &cmd, timeout)?;
                if as_json {
                    print_json(&json!({ "node": name, "publicKey": key, "target": pub_hex, "reply": reply }));
                } else {
                    println!("{name}: {reply}");
                }
                if reply.starts_with("ERR") {
                    return Err(reply);
                }
                Ok(())
            }
            SpoolerAclCommand::Del { target } => {
                let pub_hex = resolve_contact(&snap.contacts, target)
                    .map(|c| c.public_key.clone())
                    .unwrap_or_else(|_| target.trim().to_string());
                let cmd = format!("spooler acl del {pub_hex}");
                let (name, key, reply) = run_node_cli_sync(rt, snap, node, &cmd, timeout)?;
                if as_json {
                    print_json(&json!({ "node": name, "publicKey": key, "target": pub_hex, "reply": reply }));
                } else {
                    println!("{name}: {reply}");
                }
                if reply.starts_with("ERR") {
                    return Err(reply);
                }
                Ok(())
            }
        },
    }
}
