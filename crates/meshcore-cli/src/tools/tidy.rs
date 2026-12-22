//! Contact sorting/filtering and radio contact-memory clean-up helpers.
//!
//! Wraps `meshcore_domain::node_order` and `meshcore_domain::tidy` so CLI commands
//! and TUI screens share 100% of desktop Ommesh's freshness, silent-node hiding,
//! and `CleanUp.tsx` protection rules with zero duplicated logic.

use std::collections::{HashMap, HashSet};

use meshcore_domain::node_order::{filter_and_sort_nodes, NodeSortItem};
use meshcore_domain::tidy::{compute_tidy_plan, TidyContactInput};
use meshcore_protocol::codes::{ADV_TYPE_CHAT, ADV_TYPE_REPEATER, ADV_TYPE_ROOM, ADV_TYPE_SENSOR};
use meshcore_session::{ContactRecord, SessionSnapshot};
use serde::{Deserialize, Serialize};

#[allow(unused_imports)]
pub use meshcore_domain::node_order::{NodeFilter, NodeSort, FLAG_FAVOURITE};
#[allow(unused_imports)]
pub use meshcore_domain::tidy::{
    contact_heard_at_ms, contact_last_word_ms, is_favourite, is_memory_tight, is_node_type,
    should_run_auto_tidy, KeepReason, DAY_MS, MEMORY_WARN_RATIO, RULE_EVERY_MS,
};

/// Standard inactivity thresholds offered in desktop `CleanUp.tsx` and silent-node hiding.
pub const TIDY_DAYS: [u32; 3] = [7, 30, 90];
pub const SILENT_THRESHOLDS_DAYS: [u32; 3] = [7, 30, 90];

/// Filter & sort parameters for listing contacts in CLI or TUI.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContactQuery {
    pub filter: NodeFilter,
    pub sort: NodeSort,
    pub favourites_first: bool,
    pub search: String,
    /// Hide silent infrastructure nodes unheard for `>= silent_days` (e.g. `Some(7 | 30 | 90)`).
    /// People, favourites, and signed-in/managed nodes are always kept.
    pub silent_days: Option<u32>,
}

/// Result of applying a [`ContactQuery`] to a [`SessionSnapshot`].
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FilteredContacts {
    pub contacts: Vec<ContactRecord>,
    /// Original indices into `snapshot.contacts`.
    pub indices: Vec<usize>,
    pub hidden_silent: usize,
    pub total: usize,
}

/// Radio contact-table capacity usage.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MemoryUsage {
    pub used: usize,
    pub max: usize,
    pub ratio: f64,
    pub tight: bool,
    pub contacts_full: bool,
}

/// Breakdown of candidates by MeshCore advert type (matches `byKind` in `CleanUp.tsx`).
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KindCounts {
    pub people: usize,
    pub repeaters: usize,
    pub rooms: usize,
    pub sensors: usize,
    pub other: usize,
}

impl KindCounts {
    fn record(&mut self, kind: u8) {
        match kind {
            ADV_TYPE_CHAT => self.people += 1,
            ADV_TYPE_REPEATER => self.repeaters += 1,
            ADV_TYPE_ROOM => self.rooms += 1,
            ADV_TYPE_SENSOR => self.sensors += 1,
            _ => self.other += 1,
        }
    }

    pub fn format_summary(&self) -> String {
        let mut parts = Vec::new();
        if self.people > 0 {
            parts.push(format!("{} people", self.people));
        }
        if self.repeaters > 0 {
            parts.push(format!("{} repeaters", self.repeaters));
        }
        if self.rooms > 0 {
            parts.push(format!("{} rooms", self.rooms));
        }
        if self.sensors > 0 {
            parts.push(format!("{} sensors", self.sensors));
        }
        if self.other > 0 {
            parts.push(format!("{} other", self.other));
        }
        parts.join(" · ")
    }
}

/// One quiet contact evaluated for radio contact-memory clean-up.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TidyCandidate {
    pub public_key: String,
    pub name: String,
    pub kind: u8,
    pub kind_label: String,
    pub flags: u8,
    pub last_word_ms: i64,
    pub age_secs: u64,
    pub age_days: f64,
    pub age_label: String,
    pub keep_reason: Option<KeepReason>,
    pub reason: String,
    pub safe_to_remove: bool,
}

/// Complete radio contact-memory clean-up plan matching desktop `CleanUp.tsx`.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TidyReport {
    pub days: u32,
    pub total_saved_contacts: usize,
    pub memory: Option<MemoryUsage>,
    /// Safe-to-remove quiet contacts, longest-unheard first.
    pub removable: Vec<TidyCandidate>,
    /// Quiet contacts protected because they are favourite, signed-in/yours, or have chat history.
    pub protected: Vec<TidyCandidate>,
    /// Combined candidate list (all `removable` first, then `protected`).
    pub candidates: Vec<TidyCandidate>,
    pub removable_by_kind: KindCounts,
}

impl TidyReport {
    /// Public keys of all safe-to-remove contacts in longest-unheard order.
    pub fn removable_keys(&self) -> Vec<String> {
        self.removable.iter().map(|c| c.public_key.clone()).collect()
    }

    /// Formats a clean multi-line CLI/TUI clean-up report.
    pub fn format_report(&self) -> String {
        let mut out = String::new();
        if self.days == 0 {
            out.push_str("Contact clean-up plan (threshold: all saved contacts)\n");
        } else {
            out.push_str(&format!(
                "Contact clean-up plan (not heard for >={}d)\n",
                self.days
            ));
        }
        if let Some(mem) = self.memory {
            let warn = if mem.contacts_full {
                " [FULL]"
            } else if mem.tight {
                " [NEARLY FULL]"
            } else {
                ""
            };
            out.push_str(&format!(
                "Memory: {}/{} ({:.0}%){warn}\n",
                mem.used,
                mem.max,
                mem.ratio * 100.0
            ));
        }
        out.push_str(&format!(
            "Eligible to remove: {}  |  Protected (kept): {}  |  Total saved: {}\n",
            self.removable.len(),
            self.protected.len(),
            self.total_saved_contacts
        ));
        let kind_line = self.removable_by_kind.format_summary();
        if !kind_line.is_empty() {
            out.push_str(&format!("Breakdown: {kind_line}\n"));
        }
        if !self.removable.is_empty() {
            out.push_str("\nRemovable (longest silent first):\n");
            for c in &self.removable {
                let short = c.public_key.get(..12).unwrap_or(&c.public_key);
                let display = if c.name.is_empty() { short } else { &c.name };
                out.push_str(&format!(
                    "  [remove] {:<22} {:<9} {:<8} {} ({})\n",
                    display, c.kind_label, c.age_label, c.reason, short
                ));
            }
        }
        if !self.protected.is_empty() {
            out.push_str("\nProtected (kept automatically):\n");
            for c in &self.protected {
                let short = c.public_key.get(..12).unwrap_or(&c.public_key);
                let display = if c.name.is_empty() { short } else { &c.name };
                out.push_str(&format!(
                    "  [keep]   {:<22} {:<9} {:<8} {} ({})\n",
                    display, c.kind_label, c.age_label, c.reason, short
                ));
            }
        }
        out
    }
}

// ---- Enum parsing & UI label helpers ----

pub fn parse_node_filter(raw: &str) -> Result<NodeFilter, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "" | "all" => Ok(NodeFilter::All),
        "people" | "person" | "chat" | "chats" => Ok(NodeFilter::People),
        "repeater" | "repeaters" | "rpt" => Ok(NodeFilter::Repeaters),
        "room" | "rooms" => Ok(NodeFilter::Rooms),
        "sensor" | "sensors" => Ok(NodeFilter::Sensors),
        "fav" | "favs" | "favourite" | "favourites" | "favorite" | "favorites" => {
            Ok(NodeFilter::Favourites)
        }
        "yours" | "mine" | "managed" | "signed-in" => Ok(NodeFilter::Yours),
        other => Err(format!(
            "Unknown contact filter '{other}' (expected: all, people, repeaters, rooms, sensors, favourites, yours)"
        )),
    }
}

pub fn parse_node_sort(raw: &str) -> Result<NodeSort, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "" | "heard" | "recent" | "last" => Ok(NodeSort::Heard),
        "name" | "alpha" => Ok(NodeSort::Name),
        "nearest" | "near" | "distance" | "dist" => Ok(NodeSort::Nearest),
        "relays" | "hops" | "route" => Ok(NodeSort::Relays),
        other => Err(format!(
            "Unknown contact sort '{other}' (expected: heard, name, nearest, relays)"
        )),
    }
}

pub fn node_filter_label(filter: NodeFilter) -> &'static str {
    match filter {
        NodeFilter::All => "All",
        NodeFilter::People => "People",
        NodeFilter::Repeaters => "Repeaters",
        NodeFilter::Rooms => "Rooms",
        NodeFilter::Sensors => "Sensors",
        NodeFilter::Favourites => "Favourites",
        NodeFilter::Yours => "Yours",
    }
}

pub fn node_sort_label(sort: NodeSort) -> &'static str {
    match sort {
        NodeSort::Heard => "Heard",
        NodeSort::Name => "Name",
        NodeSort::Nearest => "Nearest",
        NodeSort::Relays => "Relays",
    }
}

pub fn keep_reason_label(reason: KeepReason) -> &'static str {
    match reason {
        KeepReason::Favourite => "favourite",
        KeepReason::Yours => "signed-in / managed node",
        KeepReason::Chat => "has chat history",
    }
}

pub fn next_node_filter(filter: NodeFilter) -> NodeFilter {
    match filter {
        NodeFilter::All => NodeFilter::People,
        NodeFilter::People => NodeFilter::Repeaters,
        NodeFilter::Repeaters => NodeFilter::Rooms,
        NodeFilter::Rooms => NodeFilter::Sensors,
        NodeFilter::Sensors => NodeFilter::Favourites,
        NodeFilter::Favourites => NodeFilter::Yours,
        NodeFilter::Yours => NodeFilter::All,
    }
}

pub fn next_node_sort(sort: NodeSort) -> NodeSort {
    match sort {
        NodeSort::Heard => NodeSort::Name,
        NodeSort::Name => NodeSort::Nearest,
        NodeSort::Nearest => NodeSort::Relays,
        NodeSort::Relays => NodeSort::Heard,
    }
}

fn kind_label(kind: u8) -> &'static str {
    match kind {
        ADV_TYPE_CHAT => "chat",
        ADV_TYPE_REPEATER => "repeater",
        ADV_TYPE_ROOM => "room",
        ADV_TYPE_SENSOR => "sensor",
        _ => "node",
    }
}

/// Formats an age duration in seconds as a compact label (`"never"`, `"42s"`, `"15m"`, `"6h"`, `"12d"`).
pub fn format_age(last_word_ms: i64, age_secs: u64) -> String {
    if last_word_ms <= 0 {
        return "never".to_string();
    }
    if age_secs < 60 {
        format!("{age_secs}s")
    } else if age_secs < 3_600 {
        format!("{}m", age_secs / 60)
    } else if age_secs < 86_400 {
        format!("{}h", age_secs / 3_600)
    } else {
        format!("{}d", age_secs / 86_400)
    }
}

// ---- Managed-node, chat-history, and capacity helpers ----

fn managed_key_set(snapshot: &SessionSnapshot, saved_node_keys: &[String]) -> HashSet<String> {
    let mut keys = HashSet::new();
    for k in snapshot.logins.keys() {
        keys.insert(k.to_ascii_lowercase());
    }
    for k in snapshot.status_history.keys() {
        keys.insert(k.to_ascii_lowercase());
    }
    for k in saved_node_keys {
        keys.insert(k.to_ascii_lowercase());
    }
    keys
}

/// Whether `contact` is an infrastructure node you have logged in to, queried status from,
/// or saved a password for (matches `isYours` in `apps/web/src/lib/tidy.ts`).
pub fn is_managed_node(
    snapshot: &SessionSnapshot,
    saved_node_keys: &[String],
    contact: &ContactRecord,
) -> bool {
    if !is_node_type(contact.kind) {
        return false;
    }
    let key = contact.public_key.to_ascii_lowercase();
    snapshot
        .logins
        .keys()
        .any(|k| k.eq_ignore_ascii_case(&key))
        || snapshot
            .status_history
            .keys()
            .any(|k| k.eq_ignore_ascii_case(&key))
        || saved_node_keys.iter().any(|k| k.eq_ignore_ascii_case(&key))
}

/// Lowercase public keys of all contacts that have at least one direct message in `snapshot`.
pub fn chat_contact_keys(snapshot: &SessionSnapshot) -> HashSet<String> {
    let mut keys = HashSet::new();
    for (conv, msgs) in &snapshot.messages {
        if !msgs.is_empty() {
            if let Some(key) = conv.strip_prefix("c:") {
                keys.insert(key.to_ascii_lowercase());
            }
        }
    }
    keys
}

/// Computes contact-table capacity usage and warning state (matches `memoryUse`/`memoryTight`).
pub fn memory_usage(snapshot: &SessionSnapshot, contacts_full: bool) -> Option<MemoryUsage> {
    let max = snapshot
        .device_info
        .as_ref()
        .map(|d| usize::from(d.max_contacts))
        .filter(|&m| m > 0)?;
    let used = snapshot.contacts.len();
    let ratio = (used as f64 / max as f64).min(1.0);
    let tight = is_memory_tight(used, max, contacts_full);
    Some(MemoryUsage {
        used,
        max,
        ratio,
        tight,
        contacts_full,
    })
}

// ---- Filtering, Sorting & Clean-up Planning ----

/// Filters and sorts `snapshot.contacts` using `meshcore_domain::node_order::filter_and_sort_nodes`.
pub fn filter_and_sort_contacts(
    snapshot: &SessionSnapshot,
    query: &ContactQuery,
    saved_node_keys: &[String],
    now_secs: u32,
) -> FilteredContacts {
    let managed = managed_key_set(snapshot, saved_node_keys);
    let items: Vec<NodeSortItem<'_>> = snapshot
        .contacts
        .iter()
        .map(|c| {
            let key_low = c.public_key.to_ascii_lowercase();
            let logged_in = is_node_type(c.kind) && managed.contains(&key_low);
            NodeSortItem {
                public_key: &c.public_key,
                name: &c.name,
                kind: c.kind,
                flags: c.flags,
                last_advert: c.last_advert,
                last_mod: c.last_mod,
                last_heard_at_ms: c.last_heard_at,
                lat: c.lat,
                lon: c.lon,
                out_path_len: c.out_path_len,
                logged_in,
            }
        })
        .collect();

    let self_pos = snapshot
        .self_info
        .as_ref()
        .filter(|s| s.lat.abs() > 1e-5 || s.lon.abs() > 1e-5)
        .map(|s| (s.lat, s.lon));

    let (indices, hidden_silent) = filter_and_sort_nodes(
        &items,
        query.filter,
        query.sort,
        query.favourites_first,
        &query.search,
        query.silent_days,
        now_secs,
        self_pos,
    );

    let contacts = indices
        .iter()
        .map(|&idx| snapshot.contacts[idx].clone())
        .collect();

    FilteredContacts {
        contacts,
        indices,
        hidden_silent,
        total: snapshot.contacts.len(),
    }
}

/// Computes radio contact-memory clean-up candidates matching desktop `CleanUp.tsx`.
///
/// Passing `days == 0` evaluates every saved contact regardless of age (matching "Everyone" in `CleanUp.tsx`).
pub fn plan_cleanup(
    snapshot: &SessionSnapshot,
    saved_node_keys: &[String],
    days: u32,
    now_ms: i64,
    contacts_full: bool,
) -> TidyReport {
    let managed = managed_key_set(snapshot, saved_node_keys);
    let chats = chat_contact_keys(snapshot);

    let mut by_key: HashMap<String, &ContactRecord> =
        HashMap::with_capacity(snapshot.contacts.len());
    let mut inputs = Vec::with_capacity(snapshot.contacts.len());
    for c in &snapshot.contacts {
        let key = c.public_key.to_ascii_lowercase();
        by_key.insert(key.clone(), c);
        inputs.push(TidyContactInput {
            key: key.clone(),
            kind: c.kind,
            flags: c.flags,
            last_advert: c.last_advert,
            last_mod: c.last_mod,
            last_heard_at: c.last_heard_at,
            unsaved: false,
            is_yours: is_node_type(c.kind) && managed.contains(&key),
            has_chat: chats.contains(&key),
        });
    }

    let plan = compute_tidy_plan(&inputs, days, now_ms);

    let build_candidate = |c: &ContactRecord, keep_reason: Option<KeepReason>| -> TidyCandidate {
        let last_word = contact_last_word_ms(c.last_advert, c.last_mod, c.last_heard_at, now_ms);
        let age_ms = if last_word > 0 {
            now_ms.saturating_sub(last_word).max(0)
        } else {
            0
        };
        let age_secs = (age_ms / 1000) as u64;
        let age_days = age_ms as f64 / DAY_MS as f64;
        let age_label = format_age(last_word, age_secs);
        let safe_to_remove = keep_reason.is_none();
        let reason = match keep_reason {
            Some(r) => format!("protected: {}", keep_reason_label(r)),
            None if days == 0 => "all contacts selected".to_string(),
            None if last_word <= 0 => "never heard (eligible)".to_string(),
            None => format!("silent {age_label} (eligible)"),
        };
        TidyCandidate {
            public_key: c.public_key.to_ascii_lowercase(),
            name: c.name.clone(),
            kind: c.kind,
            kind_label: kind_label(c.kind).to_string(),
            flags: c.flags,
            last_word_ms: last_word,
            age_secs,
            age_days,
            age_label,
            keep_reason,
            reason,
            safe_to_remove,
        }
    };

    let mut removable = Vec::with_capacity(plan.remove.len());
    let mut removable_by_kind = KindCounts::default();
    for key in &plan.remove {
        if let Some(c) = by_key.get(key) {
            removable_by_kind.record(c.kind);
            removable.push(build_candidate(c, None));
        }
    }

    let mut protected = Vec::with_capacity(plan.kept.len());
    for item in &plan.kept {
        if let Some(c) = by_key.get(&item.key) {
            protected.push(build_candidate(c, Some(item.reason)));
        }
    }

    let mut candidates = Vec::with_capacity(removable.len() + protected.len());
    candidates.extend(removable.iter().cloned());
    candidates.extend(protected.iter().cloned());

    TidyReport {
        days,
        total_saved_contacts: snapshot.contacts.len(),
        memory: memory_usage(snapshot, contacts_full),
        removable,
        protected,
        candidates,
        removable_by_kind,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_protocol::frames::DeviceInfo;
    use meshcore_session::{
        contact_conversation, LoginRecord, MessageDirection, MessageRecord, MessageStatus,
        SelfInfoRecord,
    };

    const NOW_SECS: u32 = 1_760_000_000;
    const NOW_MS: i64 = (NOW_SECS as i64) * 1000;

    fn make_contact(
        key_byte: u8,
        name: &str,
        kind: u8,
        flags: u8,
        days_ago: u32,
        lat: f64,
        lon: f64,
        hops: u8,
    ) -> ContactRecord {
        let ts = NOW_SECS.saturating_sub(days_ago * 86_400);
        ContactRecord {
            public_key: format!("{key_byte:02x}").repeat(32),
            kind,
            flags,
            out_path_len: hops,
            out_path: "0".repeat(128),
            name: name.to_string(),
            last_advert: ts,
            lat,
            lon,
            last_mod: ts,
            last_heard_at: None,
            path_since: None,
        }
    }

    fn make_snapshot() -> SessionSnapshot {
        let mut snap = SessionSnapshot::default();
        snap.self_info = Some(SelfInfoRecord {
            adv_type: ADV_TYPE_CHAT,
            tx_power: 20,
            max_tx_power: 22,
            public_key: "00".repeat(32),
            lat: 55.0,
            lon: 73.0,
            multi_acks: 0,
            advert_loc_policy: 0,
            telemetry_mode_base: 0,
            telemetry_mode_location: 0,
            telemetry_mode_environment: 0,
            manual_add_contacts: 0,
            frequency_khz: 869_525,
            bandwidth_hz: 250_000,
            spreading_factor: 11,
            coding_rate: 5,
            name: "Self".into(),
        });
        snap.device_info = Some(DeviceInfo {
            firmware_ver_code: 9,
            max_contacts: 10,
            max_channels: 8,
            ble_pin: 0,
            build_date: String::new(),
            manufacturer: String::new(),
            firmware_version: String::new(),
            repeat_enabled: None,
            path_hash_mode: None,
        });

        let fresh_rpt = make_contact(0x11, "FreshRpt", ADV_TYPE_REPEATER, 0, 2, 55.01, 73.01, 0);
        let old_rpt = make_contact(0x22, "OldRpt", ADV_TYPE_REPEATER, 0, 45, 55.5, 73.5, 2);
        let oldest_sensor = make_contact(0x33, "OldestSensor", ADV_TYPE_SENSOR, 0, 95, 56.0, 73.0, 0xff);
        let fav_rpt = make_contact(
            0x44,
            "FavRpt",
            ADV_TYPE_REPEATER,
            FLAG_FAVOURITE,
            60,
            57.0,
            73.0,
            1,
        );
        let managed_rpt = make_contact(0x55, "ManagedRpt", ADV_TYPE_REPEATER, 0, 60, 55.2, 73.2, 1);
        let chat_person = make_contact(0x66, "Alice", ADV_TYPE_CHAT, 0, 60, 0.0, 0.0, 0xff);

        snap.logins.insert(
            managed_rpt.public_key.clone(),
            LoginRecord {
                ok: true,
                role: Some(3),
                firmware_level: None,
                server_time: None,
                clock: None,
                at_ms: NOW_MS - 10_000,
            },
        );
        let alice_conv = contact_conversation(&chat_person.public_key);
        snap.messages.insert(
            alice_conv.clone(),
            vec![MessageRecord {
                room_author_prefix: None,
                id: "m1".into(),
                conversation: alice_conv,
                direction: MessageDirection::In,
                text: "hi".into(),
                sender_name: Some("Alice".into()),
                timestamp: NOW_SECS - 60 * 86_400,
                received_at: NOW_MS - 60 * DAY_MS,
                snr: None,
                hops: None,
                status: MessageStatus::Delivered,
                ack_tag: None,
                round_trip_ms: None,
                error: None,
                reactions: vec![],
                attempt: 0,
                echoes: vec![],
                route_hex: None,
                flood: true,
                original: None,
                sent_at: NOW_MS - 60 * DAY_MS,
                max_attempts: 0,
                next_retry_at: None,
                past_ack_tags: vec![],
                past_stamps: vec![],
                channel_fingerprint: None,
            }],
        );

        snap.contacts = vec![
            fresh_rpt,
            old_rpt,
            oldest_sensor,
            fav_rpt,
            managed_rpt,
            chat_person,
        ];
        snap
    }

    #[test]
    fn filter_and_sort_respects_silent_threshold_favourites_and_signed_in() {
        let snap = make_snapshot();

        // 30-day silent threshold: hides OldRpt & OldestSensor, keeps FreshRpt, FavRpt, ManagedRpt, Alice.
        let res = filter_and_sort_contacts(
            &snap,
            &ContactQuery {
                filter: NodeFilter::All,
                sort: NodeSort::Nearest,
                favourites_first: true,
                search: String::new(),
                silent_days: Some(30),
            },
            &[],
            NOW_SECS,
        );
        assert_eq!(res.hidden_silent, 2);
        let names: Vec<&str> = res.contacts.iter().map(|c| c.name.as_str()).collect();
        assert_eq!(names, vec!["FavRpt", "FreshRpt", "ManagedRpt", "Alice"]);

        // Search bypasses silent hiding and matches name or key prefix.
        let found = filter_and_sort_contacts(
            &snap,
            &ContactQuery {
                search: "oldest".into(),
                silent_days: Some(7),
                ..Default::default()
            },
            &[],
            NOW_SECS,
        );
        assert_eq!(found.hidden_silent, 0);
        assert_eq!(found.contacts.len(), 1);
        assert_eq!(found.contacts[0].name, "OldestSensor");

        // Role filter: Yours matches only ManagedRpt.
        let yours = filter_and_sort_contacts(
            &snap,
            &ContactQuery {
                filter: NodeFilter::Yours,
                ..Default::default()
            },
            &[],
            NOW_SECS,
        );
        assert_eq!(yours.contacts.len(), 1);
        assert_eq!(yours.contacts[0].name, "ManagedRpt");
    }

    #[test]
    fn plan_cleanup_matches_desktop_protection_and_ordering() {
        let snap = make_snapshot();
        let report = plan_cleanup(&snap, &[], 30, NOW_MS, false);

        // Removable: longest silent first -> OldestSensor (95d), then OldRpt (45d).
        let rem_names: Vec<&str> = report.removable.iter().map(|c| c.name.as_str()).collect();
        assert_eq!(rem_names, vec!["OldestSensor", "OldRpt"]);
        assert!(report.removable.iter().all(|c| c.safe_to_remove));
        assert_eq!(report.removable_by_kind.sensors, 1);
        assert_eq!(report.removable_by_kind.repeaters, 1);

        // Protected: FavRpt (Favourite), ManagedRpt (Yours), Alice (Chat).
        assert_eq!(report.protected.len(), 3);
        assert!(report.protected.iter().all(|c| !c.safe_to_remove));
        let reasons: HashMap<&str, KeepReason> = report
            .protected
            .iter()
            .map(|c| (c.name.as_str(), c.keep_reason.unwrap()))
            .collect();
        assert_eq!(reasons["FavRpt"], KeepReason::Favourite);
        assert_eq!(reasons["ManagedRpt"], KeepReason::Yours);
        assert_eq!(reasons["Alice"], KeepReason::Chat);

        // Memory usage: 6/10 -> 60%, not tight.
        let mem = report.memory.unwrap();
        assert_eq!((mem.used, mem.max, mem.tight), (6, 10, false));

        // Report formatting contains key sections.
        let txt = report.format_report();
        assert!(txt.contains("OldestSensor"));
        assert!(txt.contains("FavRpt"));
        assert!(txt.contains("protected: favourite"));
    }

    #[test]
    fn parse_filter_and_sort_enums() {
        assert_eq!(parse_node_filter("repeaters"), Ok(NodeFilter::Repeaters));
        assert_eq!(parse_node_filter("fav"), Ok(NodeFilter::Favourites));
        assert_eq!(parse_node_filter("yours"), Ok(NodeFilter::Yours));
        assert!(parse_node_filter("bogus").is_err());

        assert_eq!(parse_node_sort("nearest"), Ok(NodeSort::Nearest));
        assert_eq!(parse_node_sort("hops"), Ok(NodeSort::Relays));
        assert!(parse_node_sort("bogus").is_err());

        // Full cycle helpers wrap around cleanly.
        let mut f = NodeFilter::All;
        for _ in 0..7 {
            f = next_node_filter(f);
        }
        assert_eq!(f, NodeFilter::All);

        let mut s = NodeSort::Heard;
        for _ in 0..4 {
            s = next_node_sort(s);
        }
        assert_eq!(s, NodeSort::Heard);
    }

    #[test]
    fn cleanup_zero_days_saved_passwords_slow_clock_and_memory_tight() {
        let mut snap = make_snapshot();
        // Slow-clock repeater (advert 500d old, but local radio stored it 10 min ago) must NOT be removed.
        let mut slow_clock = make_contact(0x77, "SlowClockRpt", ADV_TYPE_REPEATER, 0, 500, 0.0, 0.0, 0xff);
        slow_clock.last_mod = NOW_SECS - 600;
        snap.contacts.push(slow_clock);

        // Saved password protects OldRpt as Yours.
        let old_rpt_key = format!("{:02x}", 0x22).repeat(32);
        let report = plan_cleanup(&snap, &[old_rpt_key.clone()], 30, NOW_MS, false);
        assert_eq!(report.removable.len(), 1);
        assert_eq!(report.removable[0].name, "OldestSensor");
        assert!(report
            .protected
            .iter()
            .any(|c| c.public_key == old_rpt_key && c.keep_reason == Some(KeepReason::Yours)));

        // days == 0 ("Everyone") includes FreshRpt and SlowClockRpt as removable while keeping protected items.
        let all_report = plan_cleanup(&snap, &[], 0, NOW_MS, true);
        assert_eq!(all_report.removable.len(), 4);
        assert_eq!(all_report.protected.len(), 3);
        assert_eq!(all_report.candidates.len(), 7);
        let mem = all_report.memory.unwrap();
        assert!(mem.tight);
        assert!(mem.contacts_full);
        assert!(all_report.format_report().contains("[FULL]"));
    }
}
