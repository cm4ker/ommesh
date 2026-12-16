use meshcore_domain::routing::{find_way, link_id, LinkGraph, WayOptions};
use std::collections::HashSet;

fn graph() -> LinkGraph {
    let nodes: Vec<String> = (0..18).map(|i| format!("n{i}")).collect();
    let mut adj: Vec<Vec<(usize, f64)>> = (1..18).map(|i| vec![(i, 0.99)]).collect();
    adj.push(Vec::new());
    // The stronger chain reaches n16 with no budget left to reach n17.
    // The weaker first hop to n16 leaves enough budget to finish.
    adj[0].push((16, 0.10));
    LinkGraph {
        node_index: nodes
            .iter()
            .cloned()
            .enumerate()
            .map(|(i, key)| (key, i))
            .collect(),
        nodes,
        adj,
        is_relay: vec![true; 18],
        is_unresolved_node: vec![false; 18],
    }
}

#[test]
fn finds_shorter_valid_way_despite_hop_limit() {
    assert_eq!(
        find_way(&graph(), "n0", "n17", &WayOptions::default()),
        Some(vec!["n0".into(), "n16".into(), "n17".into()])
    );
}

#[test]
fn still_prefers_the_stronger_way_if_it_fits() {
    let opts = WayOptions {
        max_hops: 17,
        ..WayOptions::default()
    };
    assert_eq!(find_way(&graph(), "n0", "n17", &opts).unwrap().len(), 18);
}

#[test]
fn rejects_an_over_budget_or_excluded_shortcut() {
    let g = graph();
    let one_hop = WayOptions {
        max_hops: 1,
        ..WayOptions::default()
    };
    assert_eq!(find_way(&g, "n0", "n17", &one_hop), None);
    let avoid = HashSet::from([link_id("n0", "n16")]);
    let no_shortcut = WayOptions {
        avoid: Some(&avoid),
        ..WayOptions::default()
    };
    assert_eq!(find_way(&g, "n0", "n17", &no_shortcut), None);
}
