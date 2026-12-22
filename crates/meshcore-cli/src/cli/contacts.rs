//! Contact listing, adding, editing, sharing, removal/restore, and memory tidy CLI commands.

use std::time::{Duration, SystemTime, UNIX_EPOCH};

use meshcore_protocol::codes::CONTACT_FLAG_FAVOURITE;
use meshcore_session::SessionSnapshot;
use serde_json::json;

use crate::cli::{
    contact_kind_label, format_hops, format_ms_ts, print_json, resolve_contact,
    resolve_removed_contact, short_key, validate_coords, wait_brief_settle, wait_snapshot_until,
};
use crate::runtime::{now_ms, RuntimeCmd, RuntimeHandle};
use crate::tools::tidy::{
    contact_last_word_ms, filter_and_sort_contacts, format_age, parse_node_filter, parse_node_sort,
    plan_cleanup, ContactQuery, NodeFilter, NodeSort,
};
use crate::tools::uri::{contact_share_uri, parse_share_input, validate_contact_name, ParsedShare};
use crate::{ContactListArgs, ContactsCommand};

fn now_secs() -> u32 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as u32)
        .unwrap_or(0)
}

pub fn cmd_contacts(
    rt: &RuntimeHandle,
    snap: &SessionSnapshot,
    top_list: &ContactListArgs,
    action: Option<&ContactsCommand>,
    timeout: Duration,
    as_json: bool,
) -> Result<(), String> {
    match action {
        None => cmd_contacts_list(snap, top_list, as_json),
        Some(ContactsCommand::List(args)) => cmd_contacts_list(snap, args, as_json),
        Some(ContactsCommand::Add { key_or_uri, name }) => {
            let parsed = match parse_share_input(key_or_uri)? {
                ParsedShare::Contact(c) => c,
                ParsedShare::Channel(_) => {
                    return Err(
                        "That looks like a channel URI/secret — use `ommesh channels create` instead."
                            .into(),
                    );
                }
                ParsedShare::PrivateKey { warning } => return Err(warning),
            };
            let final_name = match name.as_deref().or(parsed.name.as_deref()) {
                Some(n) if !n.trim().is_empty() => validate_contact_name(n)?,
                _ => short_key(&parsed.public_key).to_string(),
            };
            rt.send(RuntimeCmd::AddContactByKey {
                key_hex: parsed.public_key.clone(),
                name: final_name.clone(),
                kind: parsed.node_type,
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.contacts
                    .iter()
                    .any(|c| c.public_key.eq_ignore_ascii_case(&parsed.public_key))
            })?;
            if let (Some(lat), Some(lon)) = (parsed.lat, parsed.lon) {
                if validate_coords(lat, lon).is_ok() {
                    rt.send(RuntimeCmd::PlaceContact {
                        key_hex: parsed.public_key.clone(),
                        lat,
                        lon,
                    });
                    wait_brief_settle(rt, timeout.min(Duration::from_secs(1)))?;
                }
            }
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": parsed.public_key,
                    "name": final_name,
                    "kind": contact_kind_label(parsed.node_type),
                    "lat": parsed.lat,
                    "lon": parsed.lon,
                }));
            } else {
                println!(
                    "Added contact '{}' ({}, {}).",
                    final_name,
                    contact_kind_label(parsed.node_type),
                    short_key(&parsed.public_key)
                );
            }
            Ok(())
        }
        Some(ContactsCommand::Rename { node, name }) => {
            let c = resolve_contact(&snap.contacts, node)?;
            let clean = validate_contact_name(name)?;
            if clean.is_empty() {
                return Err("Contact name cannot be empty".into());
            }
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::RenameContact {
                key_hex: key.clone(),
                name: clean.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.contacts
                    .iter()
                    .any(|x| x.public_key == key && x.name == clean)
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": key,
                    "oldName": c.name,
                    "name": clean,
                }));
            } else {
                println!("Renamed '{}' -> '{}'.", c.name, clean);
            }
            Ok(())
        }
        Some(ContactsCommand::Place { node, lat, lon }) => {
            validate_coords(*lat, *lon)?;
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::PlaceContact {
                key_hex: key.clone(),
                lat: *lat,
                lon: *lon,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": key,
                    "name": c.name,
                    "lat": lat,
                    "lon": lon,
                }));
            } else {
                println!("Placed '{}' at {:.5}, {:.5}.", c.name, lat, lon);
            }
            Ok(())
        }
        Some(ContactsCommand::Fav { node, enabled }) => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::SetContactFavourite {
                key_hex: key.clone(),
                favourite: *enabled,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": key,
                    "name": c.name,
                    "favourite": enabled,
                }));
            } else {
                println!(
                    "Favourite for '{}' set to {}.",
                    c.name,
                    if *enabled { "on" } else { "off" }
                );
            }
            Ok(())
        }
        Some(ContactsCommand::Trust { node, enabled }) => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::SetTrusted {
                key_hex: key.clone(),
                trusted: *enabled,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": key,
                    "name": c.name,
                    "trusted": enabled,
                }));
            } else {
                println!(
                    "Telemetry trust for '{}' set to {}.",
                    c.name,
                    if *enabled { "on" } else { "off" }
                );
            }
            Ok(())
        }
        Some(ContactsCommand::Remote { node, enabled }) => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::SetRemoteControl {
                key_hex: key.clone(),
                allowed: *enabled,
            });
            wait_brief_settle(rt, timeout.min(Duration::from_secs(3)))?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": key,
                    "name": c.name,
                    "remoteControl": enabled,
                }));
            } else {
                println!(
                    "Remote CLI access for '{}' set to {}.",
                    c.name,
                    if *enabled { "on" } else { "off" }
                );
            }
            Ok(())
        }
        Some(ContactsCommand::Share { node, uri_only }) => {
            let c = resolve_contact(&snap.contacts, node)?;
            let uri = contact_share_uri(c)?;
            let broadcasted = !*uri_only;
            if broadcasted {
                rt.send(RuntimeCmd::ShareContact {
                    key_hex: c.public_key.clone(),
                });
                wait_brief_settle(rt, timeout.min(Duration::from_secs(2)))?;
            }
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "publicKey": c.public_key,
                    "name": c.name,
                    "uri": uri,
                    "broadcasted": broadcasted,
                }));
            } else {
                println!("Contact: {} ({})", c.name, short_key(&c.public_key));
                println!("URI:     {uri}");
                if broadcasted {
                    println!("Broadcasted contact advert over LoRa.");
                }
            }
            Ok(())
        }
        Some(ContactsCommand::Remove { node }) => {
            let c = resolve_contact(&snap.contacts, node)?;
            let key = c.public_key.clone();
            rt.send(RuntimeCmd::RemoveContact {
                key_hex: key.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.contacts.iter().all(|x| x.public_key != key)
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "removed": key,
                    "name": c.name,
                }));
            } else {
                println!("Removed contact '{}' ({}).", c.name, short_key(&key));
            }
            Ok(())
        }
        Some(ContactsCommand::Removed) => {
            let list: Vec<_> = snap.removed_contacts.values().collect();
            if as_json {
                print_json(&list);
                return Ok(());
            }
            println!("Removed contacts ({}):", list.len());
            if list.is_empty() {
                println!("  (none)");
            } else {
                println!(
                    "  {:<24} {:<9} {:<14} {:<7} {}",
                    "NAME", "TYPE", "KEY", "BY", "REMOVED AT"
                );
                for r in list {
                    println!(
                        "  {:<24} {:<9} {:<14} {:<7} {}",
                        r.contact.name,
                        contact_kind_label(r.contact.kind),
                        short_key(&r.contact.public_key),
                        r.by,
                        format_ms_ts(r.at_ms),
                    );
                }
            }
            Ok(())
        }
        Some(ContactsCommand::Restore { key_prefix }) => {
            let r = resolve_removed_contact(&snap.removed_contacts, key_prefix)?;
            let key = r.contact.public_key.clone();
            let name = r.contact.name.clone();
            rt.send(RuntimeCmd::RestoreContact {
                key_hex: key.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(3)), |s| {
                s.contacts.iter().any(|c| c.public_key == key)
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "restored": key,
                    "name": name,
                }));
            } else {
                println!("Restored contact '{}' ({}).", name, short_key(&key));
            }
            Ok(())
        }
        Some(ContactsCommand::ForgetRemoved { key_prefix }) => {
            let r = resolve_removed_contact(&snap.removed_contacts, key_prefix)?;
            let key = r.contact.public_key.clone();
            let name = r.contact.name.clone();
            rt.send(RuntimeCmd::ForgetRemoved {
                key_hex: key.clone(),
            });
            wait_snapshot_until(rt, timeout.min(Duration::from_secs(2)), |s| {
                !s.removed_contacts.contains_key(&key)
            })?;
            if as_json {
                print_json(&json!({
                    "ok": true,
                    "forgotten": key,
                    "name": name,
                }));
            } else {
                println!("Permanently forgot removed contact '{}' ({}).", name, short_key(&key));
            }
            Ok(())
        }
        Some(ContactsCommand::Tidy { days, apply }) => {
            let report = plan_cleanup(snap, &[], *days, now_ms(), false);
            if !*apply {
                if as_json {
                    print_json(&json!({
                        "applied": false,
                        "report": report,
                    }));
                } else {
                    print!("{}", report.format_report());
                    if !report.removable.is_empty() {
                        println!("\nDry run — pass `--apply` to remove {} contact(s).", report.removable.len());
                    }
                }
                return Ok(());
            }

            let keys = report.removable_keys();
            for key_hex in &keys {
                rt.send(RuntimeCmd::RemoveContact {
                    key_hex: key_hex.clone(),
                });
            }
            if !keys.is_empty() {
                wait_snapshot_until(rt, timeout.min(Duration::from_secs(5)), |s| {
                    keys.iter()
                        .all(|k| s.contacts.iter().all(|c| c.public_key != *k))
                })?;
            }
            if as_json {
                print_json(&json!({
                    "applied": true,
                    "removedCount": keys.len(),
                    "removedKeys": keys,
                    "report": report,
                }));
            } else {
                print!("{}", report.format_report());
                println!("\nApplied tidy: removed {} contact(s).", keys.len());
            }
            Ok(())
        }
    }
}

fn cmd_contacts_list(
    snap: &SessionSnapshot,
    args: &ContactListArgs,
    as_json: bool,
) -> Result<(), String> {
    let filter = match args.kind.as_deref() {
        Some(raw) => parse_node_filter(raw)?,
        None => NodeFilter::All,
    };
    let sort = match args.sort.as_deref() {
        Some(raw) => parse_node_sort(raw)?,
        None => NodeSort::Heard,
    };
    let query = ContactQuery {
        filter,
        sort,
        favourites_first: true,
        search: args.search.clone().unwrap_or_default(),
        silent_days: args.silent_days,
    };
    let res = filter_and_sort_contacts(snap, &query, &[], now_secs());

    if as_json {
        print_json(&res);
        return Ok(());
    }

    let now = now_ms();
    println!(
        "{:<2} {:<24} {:<9} {:<14} {:<7} {:<7} {}",
        "", "NAME", "TYPE", "KEY", "PATH", "HEARD", "LOCATION"
    );
    for c in &res.contacts {
        let fav = if (c.flags & CONTACT_FLAG_FAVOURITE) != 0 {
            "★"
        } else {
            " "
        };
        let last_ms = contact_last_word_ms(c.last_advert, c.last_mod, c.last_heard_at, now);
        let age_secs = if last_ms > 0 {
            (now.saturating_sub(last_ms).max(0) / 1000) as u64
        } else {
            0
        };
        let age = format_age(last_ms, age_secs);
        let loc = if c.lat.abs() > 1e-6 || c.lon.abs() > 1e-6 {
            format!("{:.4}, {:.4}", c.lat, c.lon)
        } else {
            "-".into()
        };
        println!(
            "{:<2} {:<24} {:<9} {:<14} {:<7} {:<7} {}",
            fav,
            c.name,
            contact_kind_label(c.kind),
            short_key(&c.public_key),
            format_hops(c.out_path_len),
            age,
            loc
        );
    }
    if res.hidden_silent > 0 {
        println!(
            "({} silent infrastructure node(s) hidden; omit --silent-days to show all)",
            res.hidden_silent
        );
    }
    Ok(())
}
