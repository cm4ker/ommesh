//! Passive radio link graph, hop-bounded detour planner, and repeater ranking.
//!
//! 1-to-1 logic with `apps/web/src/lib/linkGraph.ts`, `links.ts`, and `relayPick.ts`,
//! implemented on compact integer-indexed adjacency lists.

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

use super::codec::{contact_route, has_valid_position, NeighbourInfo, RoutingContact};

pub const SELF_NODE: &str = "self";
const HOUR_MS: i64 = 3_600_000;
const DAY_MS: i64 = 24 * HOUR_MS;
pub const KEEP_MS: i64 = 7 * DAY_MS;
pub const MAX_LINKS: usize = 6_000;
const HOP_COST: f64 = 0.12;
const UNSURE_COST: f64 = 0.45;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LinkEntry {
    pub from: String,
    pub to: String,
    #[serde(default)]
    pub seen: u32,
    #[serde(default)]
    pub seen_at: i64,
    #[serde(default)]
    pub snr: Option<f64>,
    #[serde(default)]
    pub snr_at: i64,
    #[serde(default)]
    pub lost_at: i64,
}

impl LinkEntry {
    pub fn latest_at(&self) -> i64 {
        self.seen_at.max(self.snr_at).max(self.lost_at)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct TracedLeg {
    pub from: String,
    pub to: String,
    pub snr: f64,
}

#[derive(Clone, Debug, Default)]
pub struct LinkBook {
    pub entries: HashMap<String, LinkEntry>,
    pub dirty: bool,
    pub last_save_ms: i64,
}

impl LinkBook {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    fn entry_mut(&mut self, from: &str, to: &str) -> &mut LinkEntry {
        let id = link_id(from, to);
        self.entries.entry(id).or_insert_with(|| LinkEntry {
            from: from.to_string(),
            to: to.to_string(),
            seen: 0,
            seen_at: 0,
            snr: None,
            snr_at: 0,
            lost_at: 0,
        })
    }

    pub fn note_flood(
        &mut self,
        path: &[String],
        snr: f64,
        origin: Option<&str>,
        at_ms: i64,
    ) {
        let mut chain: Vec<&str> = Vec::with_capacity(path.len() + 1);
        if let Some(orig) = origin {
            if !orig.is_empty() {
                chain.push(orig);
            }
        }
        for p in path {
            if !p.is_empty() {
                chain.push(p.as_str());
            }
        }
        if chain.is_empty() {
            return;
        }
        for w in chain.windows(2) {
            if w[0] == w[1] {
                continue;
            }
            let e = self.entry_mut(w[0], w[1]);
            e.seen = e.seen.saturating_add(1);
            e.seen_at = e.seen_at.max(at_ms);
        }
        if let Some(&last_node) = chain.last() {
            if last_node != SELF_NODE {
                let e = self.entry_mut(last_node, SELF_NODE);
                e.seen = e.seen.saturating_add(1);
                e.seen_at = e.seen_at.max(at_ms);
                e.snr = Some(snr);
                e.snr_at = at_ms;
            }
        }
        self.dirty = true;
    }

    pub fn note_leg(&mut self, from: &str, to: &str, snr: f64, at_ms: i64) {
        if from == to || from.is_empty() || to.is_empty() {
            return;
        }
        let e = self.entry_mut(from, to);
        e.snr = Some(snr);
        e.snr_at = at_ms;
        self.dirty = true;
    }

    pub fn note_lost(&mut self, a: &str, b: &str, at_ms: i64) {
        if a == b || a.is_empty() || b.is_empty() {
            return;
        }
        self.entry_mut(a, b).lost_at = at_ms;
        self.entry_mut(b, a).lost_at = at_ms;
        self.dirty = true;
    }

    pub fn note_trace(&mut self, hops: &[String], snrs: &[f64], at_ms: i64) {
        for leg in traced_legs(hops, snrs) {
            self.note_leg(&leg.from, &leg.to, leg.snr, at_ms);
        }
    }

    pub fn note_heard_us(&mut self, key_or_hash: &str, heard_us: f64, heard_them: f64, at_ms: i64) {
        let id = key_or_hash.to_ascii_lowercase();
        self.note_leg(SELF_NODE, &id, heard_us, at_ms);
        self.note_leg(&id, SELF_NODE, heard_them, at_ms);
    }

    pub fn prune(&mut self, now_ms: i64) {
        let cutoff = now_ms - KEEP_MS;
        self.entries.retain(|_, l| l.latest_at() >= cutoff);
        if self.entries.len() <= MAX_LINKS {
            return;
        }
        let mut by_age: Vec<(String, i64)> = self
            .entries
            .iter()
            .map(|(k, l)| (k.clone(), l.latest_at()))
            .collect();
        by_age.sort_unstable_by_key(|(_, ts)| *ts);
        let remove_n = self.entries.len() - MAX_LINKS;
        for (k, _) in by_age.into_iter().take(remove_n) {
            self.entries.remove(&k);
        }
    }

    pub fn to_json(&self) -> String {
        let list: Vec<&LinkEntry> = self.entries.values().collect();
        serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
    }

    pub fn from_json(raw: &str) -> Self {
        let mut book = Self::new();
        if raw.trim().is_empty() {
            return book;
        }
        if let Ok(list) = serde_json::from_str::<Vec<LinkEntry>>(raw) {
            book.entries.reserve(list.len());
            for l in list {
                if !l.from.is_empty() && !l.to.is_empty() {
                    let id = link_id(&l.from, &l.to);
                    book.entries.insert(id, l);
                }
            }
        }
        book
    }

    /// Approximate heap memory usage in bytes (for diagnostics & profiling).
    pub fn approx_heap_bytes(&self) -> usize {
        let map_table = self.entries.capacity()
            * (std::mem::size_of::<String>() + std::mem::size_of::<LinkEntry>() + 8);
        let strings: usize = self
            .entries
            .iter()
            .map(|(k, v)| k.capacity() + v.from.capacity() + v.to.capacity())
            .sum();
        map_table + strings
    }
}

pub fn link_id(from: &str, to: &str) -> String {
    let mut s = String::with_capacity(from.len() + 1 + to.len());
    s.push_str(from);
    s.push('>');
    s.push_str(to);
    s
}

pub fn unresolved(hash: &str) -> String {
    let mut s = String::with_capacity(hash.len() + 1);
    s.push('#');
    s.push_str(hash);
    s
}

pub fn is_unresolved(node: &str) -> bool {
    node.starts_with('#')
}

pub fn traced_legs(hops: &[String], snrs: &[f64]) -> Vec<TracedLeg> {
    let n_legs = (hops.len() + 1).min(snrs.len());
    let mut legs = Vec::with_capacity(n_legs);
    for (i, &snr) in snrs.iter().take(n_legs).enumerate() {
        let from = if i == 0 {
            SELF_NODE.to_string()
        } else {
            hops[i - 1].to_ascii_lowercase()
        };
        let to = if i == hops.len() {
            SELF_NODE.to_string()
        } else {
            hops[i].to_ascii_lowercase()
        };
        legs.push(TracedLeg { from, to, snr });
    }
    legs
}

pub fn snr_chance(snr: f64) -> f64 {
    (1.0 / (1.0 + (-(snr + 7.0) / 1.6).exp())).clamp(0.05, 0.97)
}

fn fade(age_ms: i64) -> f64 {
    if age_ms < 6 * HOUR_MS {
        1.0
    } else if age_ms < DAY_MS {
        0.85
    } else if age_ms < 3 * DAY_MS {
        0.7
    } else {
        0.55
    }
}

pub fn link_chance(link: &LinkEntry, now_ms: i64) -> f64 {
    let by_snr = link
        .snr
        .map(|s| snr_chance(s) * fade((now_ms - link.snr_at).max(0)));
    let by_seen = if link.seen > 0 {
        let base = if link.seen >= 3 { 0.8 } else { 0.7 };
        Some(base * fade((now_ms - link.seen_at).max(0)))
    } else {
        None
    };
    let mut p = match (by_snr, by_seen) {
        (None, Some(s)) => s,
        (None, None) => 0.0,
        (Some(s), None) => s,
        (Some(s), Some(_)) if link.snr_at >= link.seen_at => s,
        (Some(s), Some(b)) => s.max(b),
    };
    if link.lost_at > 0 {
        let since = now_ms - link.lost_at;
        let newer = link.lost_at >= link.snr_at.max(link.seen_at);
        if newer && since < HOUR_MS {
            p *= 0.08;
        } else if newer && since < 6 * HOUR_MS {
            p *= 0.4;
        }
    }
    p
}

/// Cached prefix-to-full-pubkey resolver.
pub struct Resolver {
    contacts: Vec<(String, u8)>,
    cache: HashMap<String, String>,
}

impl Resolver {
    pub fn new(contacts: &[RoutingContact]) -> Self {
        let lower: Vec<(String, u8)> = contacts
            .iter()
            .map(|c| (c.public_key.to_ascii_lowercase(), c.node_type))
            .collect();
        Self {
            contacts: lower,
            cache: HashMap::with_capacity(64),
        }
    }

    pub fn resolve(&mut self, end: &str) -> String {
        if end == SELF_NODE {
            return SELF_NODE.to_string();
        }
        if let Some(hit) = self.cache.get(end) {
            return hit.clone();
        }
        let lower = end.to_ascii_lowercase();
        let mut first_match: Option<&str> = None;
        let mut match_count = 0usize;
        let mut first_rep: Option<&str> = None;
        let mut rep_count = 0usize;

        for (k, ty) in &self.contacts {
            if k.starts_with(&lower) {
                if first_match.is_none() {
                    first_match = Some(k.as_str());
                }
                match_count += 1;
                if *ty == 2 {
                    if first_rep.is_none() {
                        first_rep = Some(k.as_str());
                    }
                    rep_count += 1;
                }
            }
        }

        let resolved = if lower.len() >= 64 {
            first_match.unwrap_or(&lower).to_string()
        } else if rep_count == 1 {
            first_rep.unwrap().to_string()
        } else if rep_count == 0 && match_count == 1 {
            first_match.unwrap().to_string()
        } else {
            unresolved(&lower)
        };
        self.cache.insert(end.to_string(), resolved.clone());
        resolved
    }
}

/// Compact integer-indexed directed radio graph.
#[derive(Clone, Debug, Default)]
pub struct LinkGraph {
    pub nodes: Vec<String>,
    pub node_index: HashMap<String, usize>,
    pub adj: Vec<Vec<(usize, f64)>>,
    pub is_relay: Vec<bool>,
    pub is_unresolved_node: Vec<bool>,
}

impl LinkGraph {
    pub fn node_count(&self) -> usize {
        self.nodes.len()
    }

    pub fn edge_count(&self) -> usize {
        self.adj.iter().map(|v| v.len()).sum()
    }

    pub fn approx_heap_bytes(&self) -> usize {
        let nodes_bytes: usize = self.nodes.capacity() * std::mem::size_of::<String>()
            + self.nodes.iter().map(|s| s.capacity()).sum::<usize>();
        let index_bytes = self.node_index.capacity()
            * (std::mem::size_of::<String>() + std::mem::size_of::<usize>() + 8)
            + self.node_index.keys().map(|s| s.capacity()).sum::<usize>();
        let adj_bytes = self.adj.capacity() * std::mem::size_of::<Vec<(usize, f64)>>()
            + self
                .adj
                .iter()
                .map(|v| v.capacity() * std::mem::size_of::<(usize, f64)>())
                .sum::<usize>();
        let flags_bytes = self.is_relay.capacity() + self.is_unresolved_node.capacity();
        nodes_bytes + index_bytes + adj_bytes + flags_bytes
    }

    fn intern(&mut self, node: &str) -> usize {
        if let Some(&idx) = self.node_index.get(node) {
            return idx;
        }
        let idx = self.nodes.len();
        let owned = node.to_string();
        let unres = is_unresolved(node);
        self.nodes.push(owned.clone());
        self.node_index.insert(owned, idx);
        self.adj.push(Vec::new());
        self.is_relay.push(unres);
        self.is_unresolved_node.push(unres);
        idx
    }

    fn put_edge(&mut self, from: usize, to: usize, p: f64) {
        if from == to || p <= 0.0 {
            return;
        }
        let list = &mut self.adj[from];
        for (dst, prob) in list.iter_mut() {
            if *dst == to {
                if p > *prob {
                    *prob = p;
                }
                return;
            }
        }
        list.push((to, p));
    }

    fn get_edge(&self, from: usize, to: usize) -> Option<f64> {
        self.adj
            .get(from)?
            .iter()
            .find(|(dst, _)| *dst == to)
            .map(|(_, p)| *p)
    }

    pub fn edge_prob(&self, from: &str, to: &str) -> f64 {
        let (Some(&a), Some(&b)) = (self.node_index.get(from), self.node_index.get(to)) else {
            return 0.0;
        };
        self.get_edge(a, b).unwrap_or(0.0)
    }

    pub fn linked(&self, a: &str, b: &str) -> f64 {
        self.edge_prob(a, b).max(self.edge_prob(b, a))
    }

    pub fn build(
        book: &LinkBook,
        contacts: &[RoutingContact],
        neighbours: &BTreeMap<String, Vec<NeighbourInfo>>,
        neighbours_meta_at: &BTreeMap<String, i64>,
        now_ms: i64,
    ) -> Self {
        let mut g = Self::default();
        let mut resolver = Resolver::new(contacts);
        let mut by_key_type: HashMap<String, u8> = HashMap::with_capacity(contacts.len());
        for c in contacts {
            by_key_type.insert(c.public_key.to_ascii_lowercase(), c.node_type);
        }

        let mut lost: HashMap<(usize, usize), i64> = HashMap::new();
        for link in book.entries.values() {
            let from_s = resolver.resolve(&link.from);
            let to_s = resolver.resolve(&link.to);
            let fi = g.intern(&from_s);
            let ti = g.intern(&to_s);
            let p = link_chance(link, now_ms);
            if p > 0.0 {
                g.put_edge(fi, ti, p);
            }
            if link.lost_at > 0 {
                let entry = lost.entry((fi, ti)).or_insert(0);
                if link.lost_at > *entry {
                    *entry = link.lost_at;
                }
            }
        }

        for (raw_key, list) in neighbours {
            let key = raw_key.to_ascii_lowercase();
            let at = neighbours_meta_at
                .get(raw_key)
                .or_else(|| neighbours_meta_at.get(&key))
                .copied()
                .unwrap_or(now_ms);
            let ti = g.intern(&key);
            for n in list {
                let age = ((now_ms - at) + (n.heard_secs_ago as i64) * 1000).max(0);
                let from_s = resolver.resolve(&n.prefix_hex);
                let fi = g.intern(&from_s);
                g.put_edge(fi, ti, snr_chance(n.snr) * fade(age));
            }
        }

        // Held contact routes worked once in both directions.
        for c in contacts {
            let Some(route) = contact_route(c.out_path_len, &c.out_path) else {
                continue;
            };
            if route.is_empty() {
                continue;
            }
            let mut chain_idx = Vec::with_capacity(route.len() + 2);
            chain_idx.push(g.intern(SELF_NODE));
            for h in &route {
                let r = resolver.resolve(h);
                chain_idx.push(g.intern(&r));
            }
            let ck = c.public_key.to_ascii_lowercase();
            chain_idx.push(g.intern(&ck));
            for w in chain_idx.windows(2) {
                g.put_edge(w[0], w[1], 0.5);
                g.put_edge(w[1], w[0], 0.5);
            }
        }

        // Infer reverse link at reduced probability when heard only one way.
        let snapshot_edges: Vec<(usize, usize, f64)> = g
            .adj
            .iter()
            .enumerate()
            .flat_map(|(from, list)| list.iter().map(move |&(to, p)| (from, to, p)))
            .collect();
        for (from, to, p) in snapshot_edges {
            if g.get_edge(to, from).is_none() {
                g.put_edge(to, from, (p * 0.7).min(0.6));
            }
        }

        // Apply recent losses (< 1h).
        for ((from, to), at) in lost {
            if now_ms - at < HOUR_MS {
                if let Some(list) = g.adj.get_mut(from) {
                    for (dst, prob) in list.iter_mut() {
                        if *dst == to {
                            *prob = prob.min(0.08);
                            break;
                        }
                    }
                }
            }
        }

        // Mark relay-capable nodes (unresolved hash or repeater type == 2).
        for (idx, name) in g.nodes.iter().enumerate() {
            if g.is_unresolved_node[idx] || by_key_type.get(name).copied() == Some(2) {
                g.is_relay[idx] = true;
            }
        }

        g
    }
}

#[derive(Clone, Debug)]
pub struct WayOptions<'a> {
    pub avoid: Option<&'a HashSet<String>>,
    pub prefer: Option<&'a HashSet<String>>,
    pub doubt: Option<&'a HashMap<String, f64>>,
    pub max_hops: usize,
}

impl<'a> Default for WayOptions<'a> {
    fn default() -> Self {
        Self {
            avoid: None,
            prefer: None,
            doubt: None,
            max_hops: 16,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlannedWay {
    pub out: Vec<String>,
    pub back: Option<Vec<String>>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RelayChoice {
    pub key: String,
    pub contact_key: Option<String>,
    pub chance: f64,
    pub near_end: bool,
    pub placed: bool,
    pub last_advert: u32,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RelayChoices {
    pub near: Vec<RelayChoice>,
    pub rest: Vec<RelayChoice>,
}

fn index_edge_set(g: &LinkGraph, set: Option<&HashSet<String>>) -> HashSet<(usize, usize)> {
    let mut out = HashSet::new();
    let Some(s) = set else {
        return out;
    };
    for id in s {
        if let Some((a, b)) = id.split_once('>') {
            if let (Some(&ai), Some(&bi)) = (g.node_index.get(a), g.node_index.get(b)) {
                out.insert((ai, bi));
            }
        }
    }
    out
}

fn index_edge_map(g: &LinkGraph, map: Option<&HashMap<String, f64>>) -> HashMap<(usize, usize), f64> {
    let mut out = HashMap::new();
    let Some(m) = map else {
        return out;
    };
    for (id, &v) in m {
        if let Some((a, b)) = id.split_once('>') {
            if let (Some(&ai), Some(&bi)) = (g.node_index.get(a), g.node_index.get(b)) {
                out.insert((ai, bi), v);
            }
        }
    }
    out
}

pub fn find_way(g: &LinkGraph, from: &str, to: &str, opts: &WayOptions<'_>) -> Option<Vec<String>> {
    let &start = g.node_index.get(from)?;
    let &goal = g.node_index.get(to)?;
    let self_idx = g.node_index.get(SELF_NODE).copied();
    let n = g.nodes.len();

    let avoid = index_edge_set(g, opts.avoid);
    let prefer = index_edge_set(g, opts.prefer);
    let doubt = index_edge_map(g, opts.doubt);

    if start == goal {
        return Some(vec![g.nodes[start].clone()]);
    }

    // A cheaper arrival can use more hops. Keep the best arrival for each
    // exact hop count, not just the cheapest arrival at the node overall.
    let mut dist = vec![f64::INFINITY; n];
    dist[start] = 0.0;
    let mut parents = Vec::new();
    let mut best_goal = f64::INFINITY;
    let mut best_hops = None;

    for h in 1..=opts.max_hops.min(n.saturating_sub(1)) {
        let mut next_dist = vec![f64::INFINITY; n];
        let mut parent = vec![None; n];
        for (at, &cost) in dist.iter().enumerate() {
            if !cost.is_finite() || at == goal || (at != start && !g.is_relay[at]) {
                continue;
            }
            for &(next, p) in &g.adj[at] {
                if next == start || (Some(next) == self_idx && goal != next) {
                    continue;
                }
                if avoid.contains(&(at, next)) {
                    continue;
                }
                let d_mul = doubt.get(&(at, next)).copied().unwrap_or(1.0);
                let mut step = -(p * d_mul).max(1e-6).ln() + HOP_COST;
                if g.is_unresolved_node[next] {
                    step += UNSURE_COST;
                }
                if prefer.contains(&(at, next)) {
                    step *= 0.8;
                }
                let candidate = cost + step;
                if candidate < next_dist[next] {
                    next_dist[next] = candidate;
                    parent[next] = Some(at);
                }
            }
        }
        if parent.iter().all(Option::is_none) {
            break;
        }
        if next_dist[goal] < best_goal {
            best_goal = next_dist[goal];
            best_hops = Some(h);
        }
        parents.push(parent);
        dist = next_dist;
    }

    let mut at = goal;
    let hops = best_hops?;
    let mut way = Vec::with_capacity(hops + 1);
    way.push(g.nodes[at].clone());
    for parent in parents[..hops].iter().rev() {
        at = parent[at]?;
        way.push(g.nodes[at].clone());
    }
    way.reverse();
    Some(way)
}

pub fn way_links(way: &[String]) -> Vec<String> {
    let mut out = Vec::with_capacity(way.len().saturating_sub(1));
    for w in way.windows(2) {
        if w[0] != w[1] {
            out.push(link_id(&w[0], &w[1]));
        }
    }
    out
}

pub fn plan_way(
    g: &LinkGraph,
    target: &str,
    target_relays: bool,
    avoid: &HashSet<String>,
    doubt: &HashMap<String, f64>,
) -> Option<PlannedWay> {
    let tgt = target.to_ascii_lowercase();
    let there = find_way(
        g,
        SELF_NODE,
        &tgt,
        &WayOptions {
            avoid: Some(avoid),
            prefer: None,
            doubt: Some(doubt),
            max_hops: 16,
        },
    )?;
    let out: Vec<String> = if target_relays {
        there.get(1..)?.to_vec()
    } else if there.len() >= 2 {
        there[1..there.len() - 1].to_vec()
    } else {
        return None;
    };
    if out.is_empty() {
        return None;
    }
    let turn = out.last()?.clone();
    let mut mirror = Vec::with_capacity(out.len() + 1);
    mirror.push(turn.clone());
    for i in (0..out.len().saturating_sub(1)).rev() {
        mirror.push(out[i].clone());
    }
    mirror.push(SELF_NODE.to_string());
    let mut prefer = HashSet::with_capacity(mirror.len());
    for w in mirror.windows(2) {
        prefer.insert(link_id(&w[0], &w[1]));
    }
    let Some(home) = find_way(
        g,
        &turn,
        SELF_NODE,
        &WayOptions {
            avoid: Some(avoid),
            prefer: Some(&prefer),
            doubt: Some(doubt),
            max_hops: 16,
        },
    ) else {
        return Some(PlannedWay { out, back: None });
    };
    let same = home == mirror;
    let back = if same || home.len() < 2 {
        None
    } else {
        Some(home[1..home.len() - 1].to_vec())
    };
    Some(PlannedWay { out, back })
}

pub fn hash_of_node(node: &str, size_bytes: usize) -> Option<String> {
    if node == SELF_NODE {
        return None;
    }
    let hex = node.strip_prefix('#').unwrap_or(node);
    let need = size_bytes * 2;
    if hex.len() >= need {
        Some(hex[..need].to_string())
    } else {
        None
    }
}

pub fn hashes_of_nodes(nodes: &[String], size_bytes: usize) -> Option<Vec<String>> {
    let mut out = Vec::with_capacity(nodes.len());
    for n in nodes {
        out.push(hash_of_node(n, size_bytes)?);
    }
    Some(out)
}

pub fn span_path(
    from: &str,
    to: &str,
    contacts: &[RoutingContact],
    g: &LinkGraph,
    default_path_hash_mode: Option<u8>,
    avoid: &HashSet<String>,
    doubt: &HashMap<String, f64>,
) -> Option<(Vec<String>, usize)> {
    let size = ((default_path_hash_mode.unwrap_or(0) as usize) + 1).clamp(1, 3);
    let from_lower = from.to_ascii_lowercase();
    let to_lower = to.to_ascii_lowercase();
    let from_contact = contacts
        .iter()
        .find(|c| c.public_key.eq_ignore_ascii_case(&from_lower));
    let held = from_contact.and_then(|c| contact_route(c.out_path_len, &c.out_path));
    let mut resolver = Resolver::new(contacts);
    let mut prefer = HashSet::new();
    if let Some(ref held_relays) = held {
        let mut held_nodes = Vec::with_capacity(held_relays.len() + 2);
        held_nodes.push(SELF_NODE.to_string());
        for h in held_relays {
            held_nodes.push(resolver.resolve(h));
        }
        held_nodes.push(from_lower.clone());
        for w in held_nodes.windows(2) {
            prefer.insert(link_id(&w[0], &w[1]));
        }
    }
    let way = find_way(
        g,
        SELF_NODE,
        &from_lower,
        &WayOptions {
            avoid: Some(avoid),
            prefer: Some(&prefer),
            doubt: Some(doubt),
            max_hops: 16,
        },
    );
    let approach = if let Some(w) = way {
        if w.len() >= 2 {
            hashes_of_nodes(&w[1..w.len() - 1], size)?
        } else {
            Vec::new()
        }
    } else if let Some(held_relays) = held {
        if avoid.is_empty() {
            let need = size * 2;
            held_relays
                .into_iter()
                .map(|h| h.chars().take(need).collect())
                .collect()
        } else {
            return None;
        }
    } else {
        return None;
    };
    let seg = find_way(
        g,
        &from_lower,
        &to_lower,
        &WayOptions {
            avoid: Some(avoid),
            prefer: None,
            doubt: Some(doubt),
            max_hops: 16,
        },
    )?;
    if seg.len() < 2 {
        return None;
    }
    let seg_hashes = hashes_of_nodes(&seg[1..], size)?;
    let from_idx = approach.len();
    let mut chain = Vec::with_capacity(approach.len() + 1 + seg_hashes.len());
    chain.extend(approach);
    chain.push(from_lower.chars().take(size * 2).collect());
    chain.extend(seg_hashes);
    Some((chain, from_idx))
}

fn names_of_key(key: &str) -> [String; 4] {
    let take = |n: usize| -> String {
        let mut s = String::with_capacity(n + 1);
        s.push('#');
        s.push_str(&key[..n.min(key.len())]);
        s
    };
    [key.to_string(), take(2), take(4), take(6)]
}

fn best_chance(g: &LinkGraph, from: &str, names: &[String; 4]) -> f64 {
    names
        .iter()
        .map(|n| g.linked(from, n))
        .fold(0.0_f64, f64::max)
}

/// Ranks candidate repeaters for manual route editing (`apps/web/src/lib/relayPick.ts`).
pub fn relay_choices(
    contacts: &[RoutingContact],
    g: &LinkGraph,
    prev: &str,
    target: &str,
    taken: &[String],
    query: &str,
    size_bytes: usize,
) -> RelayChoices {
    let mut resolver = Resolver::new(contacts);
    let prev_node = if prev == SELF_NODE {
        SELF_NODE.to_string()
    } else {
        resolver.resolve(prev)
    };
    let target_lower = target.to_ascii_lowercase();
    let taken_lower: Vec<String> = taken.iter().map(|t| t.to_ascii_lowercase()).collect();
    let is_taken = |key: &str| -> bool {
        key == target_lower
            || taken_lower
                .iter()
                .any(|t| t == key || key.starts_with(t.as_str()) || t.starts_with(key))
    };

    let q = query.trim().to_ascii_lowercase();
    let hex_q = if !q.is_empty() && q.bytes().all(|b| b.is_ascii_hexdigit()) {
        Some(q.as_str())
    } else {
        None
    };
    let matches = |key: &str, name: &str| -> bool {
        q.is_empty()
            || name.to_ascii_lowercase().contains(&q)
            || hex_q.map(|h| key.starts_with(h)).unwrap_or(false)
    };

    let mut choices = Vec::new();
    for c in contacts {
        let k = c.public_key.to_ascii_lowercase();
        if c.node_type != 2 || is_taken(&k) || !matches(&k, &c.name) {
            continue;
        }
        let names = names_of_key(&k);
        choices.push(RelayChoice {
            key: k.clone(),
            contact_key: Some(k),
            chance: best_chance(g, &prev_node, &names),
            near_end: best_chance(g, &target_lower, &names) > 0.0,
            placed: has_valid_position(c.lat, c.lon),
            last_advert: c.last_advert,
        });
    }

    for (idx, node) in g.nodes.iter().enumerate() {
        if !g.is_relay[idx] || !g.is_unresolved_node[idx] {
            continue;
        }
        let hash = &node[1..];
        if hash.len() < size_bytes * 2 || is_taken(hash) || !matches(hash, "") {
            continue;
        }
        if contacts
            .iter()
            .any(|c| c.public_key.to_ascii_lowercase().starts_with(hash))
        {
            continue;
        }
        let chance = g.linked(&prev_node, node);
        if chance > 0.0 {
            choices.push(RelayChoice {
                key: hash.to_string(),
                contact_key: None,
                chance,
                near_end: g.linked(&target_lower, node) > 0.0,
                placed: false,
                last_advert: 0,
            });
        }
    }

    let mut near: Vec<RelayChoice> = choices.iter().filter(|c| c.chance > 0.0).cloned().collect();
    near.sort_by(|a, b| {
        b.chance
            .total_cmp(&a.chance)
            .then_with(|| b.last_advert.cmp(&a.last_advert))
    });

    let mut rest: Vec<RelayChoice> = choices.into_iter().filter(|c| c.chance == 0.0).collect();
    rest.sort_by(|a, b| {
        b.last_advert
            .cmp(&a.last_advert)
            .then_with(|| a.key.cmp(&b.key))
    });

    RelayChoices { near, rest }
}
