//! View renderers for all 7 desktop-parity tabs:
//! 1:Chats, 2:Mesh, 3:Console, 4:Radio, 5:Air, 6:Connect, 7:Logs.

use chrono::{DateTime, Local};
use meshcore_domain::presets::{preset_label, RADIO_PRESETS};
use meshcore_domain::routing::contact_route;
use meshcore_protocol::alerts;
use meshcore_session::{MessageDirection, MessageStatus};
use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph, Wrap};
use ratatui::Frame;

use crate::cli::{contact_kind_label, format_hops, format_lpp, format_ts, short_key};
use crate::runtime::now_ms;
use crate::tools::rf::{
    air_activity_summary, format_distance_and_direction, radio_shape_from_self, RadioShape,
};
use crate::tools::tidy::{memory_usage, node_filter_label, node_sort_label};
use crate::tui::state::{
    AirSubView, AppState, ConnectRow, ConsoleTarget, MeshSubView, RadioMenuItem,
};
use crate::tui::ui::{payload_type_label, ACCENT, ERR_COLOR, MUTED, OK_COLOR, PIN_COLOR, WARN_COLOR};

// =============================================================================
// 1:Chats
// =============================================================================

pub fn draw_chats(frame: &mut Frame, area: Rect, app: &AppState) {
    let sidebar_w = if area.width < 90 { 26 } else { 32 };
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Length(sidebar_w), Constraint::Min(30)])
        .split(area);

    // Left sidebar: optional search bar + conversation list
    let left_rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(3), Constraint::Min(4)])
        .split(cols[0]);

    let search_border = if app.chat_search_active { ACCENT } else { MUTED };
    let search_title = if app.chat_search_active {
        " Search chats (Esc) "
    } else {
        " / Search · n New · p Pin · g Archive "
    };
    let search = Paragraph::new(app.chat_search.as_str()).block(
        Block::default()
            .title(search_title)
            .borders(Borders::ALL)
            .border_style(Style::default().fg(search_border)),
    );
    frame.render_widget(search, left_rows[0]);
    if app.chat_search_active {
        let cx = left_rows[0].x + 1 + app.chat_search.chars().count() as u16;
        frame.set_cursor_position((cx.min(left_rows[0].right().saturating_sub(2)), left_rows[0].y + 1));
    }

    let convs = app.conversations();
    let sidebar_border = if !app.chat_input_active && !app.chat_search_active {
        ACCENT
    } else {
        MUTED
    };

    let list_items: Vec<ListItem> = convs
        .iter()
        .map(|c| {
            let unread = c.unread();
            let rx = c.unread_reactions();
            let mut spans = Vec::new();
            if c.pinned() {
                spans.push(Span::styled("★ ", Style::default().fg(PIN_COLOR)));
            }
            spans.push(Span::raw(c.title()));
            if unread > 0 {
                spans.push(Span::styled(
                    format!(" [{unread}]"),
                    Style::default()
                        .fg(Color::Black)
                        .bg(ACCENT)
                        .add_modifier(Modifier::BOLD),
                ));
            }
            if rx > 0 {
                spans.push(Span::styled(
                    format!(" ♥{rx}"),
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                ));
            }
            ListItem::new(Line::from(spans))
        })
        .collect();

    let mut list_state = ListState::default();
    if !convs.is_empty() {
        list_state.select(Some(app.chat_selected.min(convs.len() - 1)));
    }
    let sidebar = List::new(list_items)
        .block(
            Block::default()
                .title(format!(" Chats ({}) ", convs.len()))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(sidebar_border)),
        )
        .highlight_style(
            Style::default()
                .bg(Color::DarkGray)
                .fg(Color::White)
                .add_modifier(Modifier::BOLD),
        )
        .highlight_symbol("▸ ");
    frame.render_stateful_widget(sidebar, left_rows[1], &mut list_state);

    // Right pane: optional 1-line Catch-Up strip + messages + live-budget composer
    let catchup_banner = app.catchup_status.as_ref().and_then(|st| {
        if st.active {
            let peer = app.catchup_peer_name.as_deref().unwrap_or("Spooler");
            let rem = if st.remaining > 0 {
                format!(" ({} left)", st.remaining)
            } else {
                String::new()
            };
            Some((
                format!(
                    " ↓ Catch-up {peer}: page {} · +{}{rem}{} · [G] Stop ",
                    st.page.max(1),
                    st.rx_items,
                    if st.gap { " · GAP" } else { "" }
                ),
                Color::LightCyan,
            ))
        } else if st.deferred > 0 {
            Some((
                format!(
                    " ↓ Archive: {} deferred message(s) awaiting key · [g] Refresh ",
                    st.deferred
                ),
                WARN_COLOR,
            ))
        } else {
            None
        }
    });

    let (msg_area, comp_area) = if let Some((banner_text, banner_color)) = catchup_banner {
        let right = Layout::default()
            .direction(Direction::Vertical)
            .constraints([Constraint::Length(1), Constraint::Min(5), Constraint::Length(3)])
            .split(cols[1]);
        let strip = Paragraph::new(Line::from(Span::styled(
            banner_text,
            Style::default()
                .fg(Color::Black)
                .bg(banner_color)
                .add_modifier(Modifier::BOLD),
        )));
        frame.render_widget(strip, right[0]);
        (right[1], right[2])
    } else {
        let right = Layout::default()
            .direction(Direction::Vertical)
            .constraints([Constraint::Min(5), Constraint::Length(3)])
            .split(cols[1]);
        (right[0], right[1])
    };
    let right = [msg_area, comp_area];

    let (title, lines) = if let Some(sel) = app.selected_conversation() {
        let msgs = app
            .snapshot
            .messages
            .get(sel.conv_id())
            .map(|v| v.as_slice())
            .unwrap_or(&[]);
        let mut out = Vec::new();
        if msgs.is_empty() {
            out.push(Line::from(Span::styled(
                "No messages yet. Press `i` or `Enter` to compose, `n` for New Chat/Channel.",
                Style::default().fg(MUTED),
            )));
        } else {
            for (idx, m) in msgs.iter().enumerate() {
                let is_sel = app.chat_msg_selected == Some(idx);
                let ts = format_ts(m.timestamp);
                let (who, who_color) = match m.direction {
                    MessageDirection::Out => ("you", ACCENT),
                    MessageDirection::In => (m.sender_name.as_deref().unwrap_or("peer"), OK_COLOR),
                };
                let (badge, badge_color) = match m.status {
                    MessageStatus::Delivered => (" ✓✓", OK_COLOR),
                    MessageStatus::Sent => (" ✓", Color::Gray),
                    MessageStatus::Sending => (" ⏳", WARN_COLOR),
                    MessageStatus::Queued => (" ⋯", WARN_COLOR),
                    MessageStatus::Failed => (" ✗", ERR_COLOR),
                    MessageStatus::Unheard => (" ?", WARN_COLOR),
                    MessageStatus::Unconfirmed => (" ~", WARN_COLOR),
                };
                let rf = match (m.snr, m.hops) {
                    (Some(snr), Some(hops)) => format!(" [{snr:+.1}dB {hops}h]"),
                    (Some(snr), None) => format!(" [{snr:+.1}dB]"),
                    (None, Some(hops)) => format!(" [{hops}h]"),
                    _ => String::new(),
                };
                let mut spans = vec![
                    Span::styled(
                        if is_sel { "▸ " } else { "  " },
                        Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                    ),
                    Span::styled(format!("[{ts}] "), Style::default().fg(MUTED)),
                    Span::styled(
                        who.to_string(),
                        Style::default().fg(who_color).add_modifier(Modifier::BOLD),
                    ),
                ];
                if !rf.is_empty() {
                    spans.push(Span::styled(rf, Style::default().fg(MUTED)));
                }
                if !m.echoes.is_empty() {
                    spans.push(Span::styled(
                        format!(" ↻{}", m.echoes.len()),
                        Style::default().fg(Color::Blue),
                    ));
                }
                if m.direction == MessageDirection::Out {
                    spans.push(Span::styled(badge, Style::default().fg(badge_color)));
                }
                spans.push(Span::raw(": "));
                spans.push(Span::styled(
                    m.text.clone(),
                    if is_sel {
                        Style::default()
                            .fg(Color::White)
                            .bg(Color::DarkGray)
                            .add_modifier(Modifier::BOLD)
                    } else {
                        Style::default()
                    },
                ));
                if !m.reactions.is_empty() {
                    let rx: Vec<String> = m.reactions.iter().map(|r| r.emoji.clone()).collect();
                    spans.push(Span::styled(
                        format!("  ({})", rx.join(" ")),
                        Style::default().fg(WARN_COLOR),
                    ));
                }
                out.push(Line::from(spans));
            }
        }
        let flood_badge = if app.chat_flood_next { " [FLOOD NEXT]" } else { "" };
        let ch_hint = match sel {
            crate::tui::state::ConversationItem::Channel { .. } => " · c=Channel",
            _ => "",
        };
        (
            format!(" {} ({}){flood_badge}{ch_hint} ", sel.title(), msgs.len()),
            out,
        )
    } else {
        (
            " Messages ".into(),
            vec![Line::from(Span::styled(
                "Connect to a radio on [6:Connect] or press Ctrl+K for Command Palette.",
                Style::default().fg(MUTED),
            ))],
        )
    };

    let visible_height = right[0].height.saturating_sub(2) as usize;
    let total_lines = lines.len();
    let max_scroll = total_lines.saturating_sub(visible_height);
    let scroll_y = max_scroll.saturating_sub(app.chat_scroll_from_bottom as usize) as u16;

    let messages_box = Paragraph::new(lines)
        .block(
            Block::default()
                .title(title)
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false })
        .scroll((scroll_y, 0));
    frame.render_widget(messages_box, right[0]);

    // Live UTF-8 byte counter, multipart count, and airtime ms from `tools::rf::check_message_budget`
    let budget = app.composer_budget();
    let (composer_border, composer_title) = match &budget {
        Some(b) => {
            let air = b
                .airtime_ms
                .map(|ms| format!(" · ~{ms:.0}ms"))
                .unwrap_or_default();
            let flood_tag = if app.chat_flood_next { "[FLOOD] " } else { "" };
            let status_part = if b.fits {
                format!("{}/{} B{air}", b.sent_bytes, b.budget_bytes)
            } else if b.suggested_parts.len() > 1 {
                format!(
                    "{}/{} B · {} parts{air}",
                    b.sent_bytes,
                    b.budget_bytes,
                    b.suggested_parts.len()
                )
            } else {
                format!("OVER +{} B ({}/{} B)", b.over_bytes, b.sent_bytes, b.budget_bytes)
            };
            let border = if !b.fits {
                if b.suggested_parts.len() > 1 {
                    WARN_COLOR
                } else {
                    ERR_COLOR
                }
            } else if app.chat_input_active {
                ACCENT
            } else {
                MUTED
            };
            let mode_hint = if app.chat_input_active {
                "Enter=send, Esc=back"
            } else {
                "i/Enter=type, f=flood"
            };
            (border, format!(" {flood_tag}{status_part} ({mode_hint}) "))
        }
        None => (
            if app.chat_input_active { ACCENT } else { MUTED },
            " Message (select a chat) ".into(),
        ),
    };

    let composer = Paragraph::new(app.chat_input.as_str()).block(
        Block::default()
            .title(composer_title)
            .borders(Borders::ALL)
            .border_style(Style::default().fg(composer_border)),
    );
    frame.render_widget(composer, right[1]);

    if app.chat_input_active {
        let cursor_x = right[1].x + 1 + app.chat_input.chars().count() as u16;
        let cursor_y = right[1].y + 1;
        frame.set_cursor_position((cursor_x.min(right[1].right().saturating_sub(2)), cursor_y));
    }
}

// =============================================================================
// 2:Mesh
// =============================================================================

pub fn draw_mesh(frame: &mut Frame, area: Rect, app: &AppState) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(3), Constraint::Min(6)])
        .split(area);

    let filtered = app.filtered_mesh();
    let silent_lbl = match app.mesh_query.silent_days {
        None => "Off".to_string(),
        Some(d) => format!(">={d}d"),
    };
    let mem_lbl = memory_usage(&app.snapshot, false)
        .map(|m| format!(" · Mem {}/{}", m.used, m.max))
        .unwrap_or_default();
    let hidden_lbl = if filtered.hidden_silent > 0 {
        format!(" (+{} silent hidden)", filtered.hidden_silent)
    } else {
        String::new()
    };

    let role_lbl = if app.mesh_spoolers_only {
        "Spoolers"
    } else {
        node_filter_label(app.mesh_query.filter)
    };
    let filter_bar_title = format!(
        " [/] Search  [F] Role: {role_lbl}  [S] Sort: {}  [H] Silent: {silent_lbl}{mem_lbl}{hidden_lbl} ",
        node_sort_label(app.mesh_query.sort),
    );
    let search_border = if app.mesh_search_active { ACCENT } else { MUTED };
    let search = Paragraph::new(app.mesh_query.search.as_str()).block(
        Block::default()
            .title(filter_bar_title)
            .borders(Borders::ALL)
            .border_style(Style::default().fg(search_border)),
    );
    frame.render_widget(search, rows[0]);

    if app.mesh_search_active {
        let cx = rows[0].x + 1 + app.mesh_query.search.chars().count() as u16;
        frame.set_cursor_position((cx.min(rows[0].right().saturating_sub(2)), rows[0].y + 1));
    }

    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(48), Constraint::Percentage(52)])
        .split(rows[1]);

    let items: Vec<ListItem> = filtered
        .contacts
        .iter()
        .map(|c| {
            let is_spooler = app.is_node_spooler(&c.public_key);
            let kind = if is_spooler {
                "repeater↓"
            } else {
                contact_kind_label(c.kind)
            };
            let hops = format_hops(c.out_path_len);
            let kind_color = if is_spooler {
                Color::LightCyan
            } else {
                match kind {
                    "repeater" => WARN_COLOR,
                    "chat" => ACCENT,
                    "room" => Color::Magenta,
                    "sensor" => OK_COLOR,
                    _ => Color::Gray,
                }
            };
            let fav = if AppState::is_contact_favourite(c) {
                "★"
            } else {
                " "
            };
            let login_dot = app
                .snapshot
                .logins
                .get(&c.public_key)
                .map(|l| if l.ok { "●" } else { "×" })
                .unwrap_or(" ");
            ListItem::new(Line::from(vec![
                Span::styled(fav, Style::default().fg(WARN_COLOR)),
                Span::styled(login_dot, Style::default().fg(OK_COLOR)),
                Span::raw(" "),
                Span::styled(format!("{:<8} ", kind), Style::default().fg(kind_color)),
                Span::styled(format!("{:<18} ", c.name), Style::default().fg(Color::White)),
                Span::styled(format!("{:<6} ", hops), Style::default().fg(MUTED)),
                Span::styled(short_key(&c.public_key).to_string(), Style::default().fg(MUTED)),
            ]))
        })
        .collect();

    let mut state = ListState::default();
    if !filtered.contacts.is_empty() {
        state.select(Some(app.mesh_selected.min(filtered.contacts.len() - 1)));
    }
    let list = List::new(items)
        .block(
            Block::default()
                .title(format!(
                    " Mesh Nodes ({}/{}) · w=WhoHears · T=Tidy ",
                    filtered.contacts.len(),
                    filtered.total
                ))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(if !app.mesh_search_active {
                    ACCENT
                } else {
                    MUTED
                })),
        )
        .highlight_style(
            Style::default()
                .bg(Color::DarkGray)
                .add_modifier(Modifier::BOLD),
        )
        .highlight_symbol("▸ ");
    frame.render_stateful_widget(list, cols[0], &mut state);

    // Right detail pane with 5 sub-views cycled via `v`
    let sv_idx = MeshSubView::ALL
        .iter()
        .position(|&sv| sv == app.mesh_subview)
        .unwrap_or(0);
    let subview_strip: Vec<Span> = MeshSubView::ALL
        .iter()
        .enumerate()
        .flat_map(|(i, &sv)| {
            let st = if sv == app.mesh_subview {
                Style::default()
                    .fg(Color::Black)
                    .bg(ACCENT)
                    .add_modifier(Modifier::BOLD)
            } else {
                Style::default().fg(MUTED)
            };
            let mut spans = vec![Span::styled(format!(" {} ", sv.label()), st)];
            if i + 1 < MeshSubView::ALL.len() {
                spans.push(Span::raw(" "));
            }
            spans
        })
        .collect();

    let mut detail_lines = vec![Line::from(subview_strip), Line::raw("")];
    detail_lines.extend(build_mesh_detail_lines(app));
    let details = Paragraph::new(detail_lines)
        .block(
            Block::default()
                .title(format!(
                    " Node · {} ({}/{}, v=next) ",
                    app.mesh_subview.label(),
                    sv_idx + 1,
                    MeshSubView::ALL.len()
                ))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false })
        .scroll((app.mesh_detail_scroll, 0));
    frame.render_widget(details, cols[1]);
}

fn build_mesh_detail_lines(app: &AppState) -> Vec<Line<'static>> {
    let Some(c) = app.selected_node() else {
        return vec![Line::from(Span::styled(
            "No contacts available. Press `r` to refresh contacts or `w` for Who Hears Me.",
            Style::default().fg(MUTED),
        ))];
    };

    let key_low = c.public_key.to_ascii_lowercase();
    let mut l = vec![
        Line::from(vec![
            Span::styled(
                if AppState::is_contact_favourite(&c) {
                    "★ "
                } else {
                    ""
                },
                Style::default().fg(WARN_COLOR),
            ),
            Span::styled(
                c.name.clone(),
                Style::default()
                    .fg(Color::White)
                    .add_modifier(Modifier::BOLD),
            ),
            Span::styled(
                format!(
                    "  [{}]",
                    if app.is_node_spooler(&c.public_key) {
                        "repeater↓"
                    } else {
                        contact_kind_label(c.kind)
                    }
                ),
                Style::default().fg(if app.is_node_spooler(&c.public_key) {
                    Color::LightCyan
                } else {
                    ACCENT
                }),
            ),
        ]),
        Line::from(vec![
            Span::styled("Key:    ", Style::default().fg(MUTED)),
            Span::raw(c.public_key.clone()),
        ]),
        Line::raw(""),
    ];

    match app.mesh_subview {
        MeshSubView::Overview => {
            l.push(Line::from(vec![
                Span::styled("Route:  ", Style::default().fg(MUTED)),
                Span::raw(format_hops(c.out_path_len)),
                Span::styled(
                    if app.is_contact_flood_pinned(&c.public_key) {
                        "  [FLOOD PINNED]"
                    } else {
                        ""
                    },
                    Style::default().fg(WARN_COLOR),
                ),
            ]));
            if c.lat.abs() > 1e-5 || c.lon.abs() > 1e-5 {
                let mut pos_txt = format!("{:.5}, {:.5}", c.lat, c.lon);
                if let Some(si) = &app.snapshot.self_info {
                    if si.lat.abs() > 1e-5 || si.lon.abs() > 1e-5 {
                        pos_txt.push_str(&format!(
                            "  ({})",
                            format_distance_and_direction(si.lat, si.lon, c.lat, c.lon)
                        ));
                    }
                }
                l.push(Line::from(vec![
                    Span::styled("Coords: ", Style::default().fg(MUTED)),
                    Span::raw(pos_txt),
                ]));
            }
            if c.last_advert > 0 {
                l.push(Line::from(vec![
                    Span::styled("Advert: ", Style::default().fg(MUTED)),
                    Span::raw(format_ts(c.last_advert)),
                ]));
            }
            if let Some(login) = app.snapshot.logins.get(&c.public_key) {
                l.push(Line::from(vec![
                    Span::styled("Login:  ", Style::default().fg(MUTED)),
                    Span::styled(
                        if login.ok {
                            format!("OK (role {:?})", login.role)
                        } else {
                            "Failed".into()
                        },
                        Style::default().fg(if login.ok { OK_COLOR } else { ERR_COLOR }),
                    ),
                ]));
            }
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                "Quick Actions:",
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            )));
            l.push(Line::from(
                "  [Enter] Chat  [c] Console  [l] Login  [L] Logout",
            ));
            l.push(Line::from(
                "  [s] Status  [t] Telemetry  [n/N] Neighbours  [o] Owner/MCRS/ACL",
            ));
            l.push(Line::from(
                "  [p] Path Disc  [P] Ping  [D] Detour  [z] Reset Path  [u] Flood Pin",
            ));
            l.push(Line::from(
                "  [k] Fav  [m] Rename  [g] Share URI  [K] Line-of-Sight  [r] Refresh",
            ));
        }

        MeshSubView::RoutePing => {
            let pinned = app.is_contact_flood_pinned(&c.public_key);
            l.push(Line::from(vec![
                Span::styled("Current Path: ", Style::default().fg(MUTED)),
                Span::styled(
                    format_hops(c.out_path_len),
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                ),
                Span::raw(if pinned { "  (Flood Pinned)" } else { "" }),
            ]));
            if let Some(hops) = contact_route(i32::from(c.out_path_len), &c.out_path) {
                if hops.is_empty() {
                    l.push(Line::from("  Direct (0 relays)"));
                } else {
                    let chain: Vec<String> = hops
                        .iter()
                        .map(|h| app.resolve_hash_label(h, Some(&c.public_key)))
                        .collect();
                    l.push(Line::from(format!("  Via: {}", chain.join(" -> "))));
                }
            } else {
                l.push(Line::from("  Flood (no learned source route)"));
            }

            if let Some(ping) = app.routing_snapshot.pings.get(&key_low) {
                l.push(Line::raw(""));
                l.push(Line::from(Span::styled(
                    format!(
                        "Routing Ping ({}):",
                        if ping.running { "RUNNING" } else { "idle" }
                    ),
                    Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
                )));
                for (i, run) in ping.runs.iter().rev().take(5).enumerate() {
                    let rtt = run
                        .rtt_ms
                        .map(|ms| format!("{ms}ms"))
                        .unwrap_or_else(|| "—".into());
                    let legs: Vec<String> = run
                        .legs
                        .iter()
                        .map(|leg| match leg.back_snr {
                            Some(b) => format!("{:+.1}/{:+.1}dB", leg.out_snr, b),
                            None => format!("{:+.1}dB", leg.out_snr),
                        })
                        .collect();
                    l.push(Line::from(format!(
                        "  #{} {} rtt={}  {}",
                        i + 1,
                        if run.ok { "OK" } else { "MISS" },
                        rtt,
                        legs.join(" | ")
                    )));
                }
                if let Some(err) = &ping.error {
                    l.push(Line::from(Span::styled(
                        format!("  Error: {err}"),
                        Style::default().fg(ERR_COLOR),
                    )));
                }
            }

            if let Some(disc) = app.routing_snapshot.discoveries.get(&key_low) {
                l.push(Line::raw(""));
                l.push(Line::from(Span::styled(
                    format!(
                        "Path Discovery ({}):",
                        if disc.running { "running" } else if disc.found { "found" } else { "done" }
                    ),
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                )));
                l.push(Line::from(format!(
                    "  Out: [{}]  Back: [{}]",
                    disc.out_relays.join(" -> "),
                    disc.back_relays.join(" -> ")
                )));
            } else if let Some(pd) = &app.snapshot.last_path_discovery {
                if pd.key.eq_ignore_ascii_case(&c.public_key) {
                    l.push(Line::raw(""));
                    l.push(Line::from(format!(
                        "Last Discovery: out={}  in={}  changed={}",
                        format_hops(pd.out_path_len),
                        format_hops(pd.in_path_len),
                        pd.changed
                    )));
                }
            }

            if let Some(ap) = app.snapshot.advert_paths.get(&c.public_key) {
                l.push(Line::from(format!(
                    "Advert Path: {} ({})",
                    format_hops(ap.path_len),
                    format_ts(ap.received_at)
                )));
            }
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                "Keys: [p] Discover Path  [P] Ping/Stop  [D] Find Detour  [z] Reset Path  [u] Flood Pin",
                Style::default().fg(MUTED),
            )));
        }

        MeshSubView::Neighbours => {
            if let Some(fetch) = app.routing_snapshot.neighbour_fetches.get(&key_low) {
                if fetch.running {
                    l.push(Line::from(Span::styled(
                        "Fetching neighbours...",
                        Style::default().fg(WARN_COLOR),
                    )));
                } else if let Some(err) = &fetch.error {
                    l.push(Line::from(Span::styled(
                        format!("Fetch error: {err}"),
                        Style::default().fg(ERR_COLOR),
                    )));
                }
            }
            let total_meta = app
                .snapshot
                .node_neighbours_meta
                .get(&c.public_key)
                .map(|m| m.total);
            if let Some(nbrs) = app.snapshot.node_neighbours.get(&c.public_key) {
                l.push(Line::from(Span::styled(
                    format!(
                        "Neighbours ({}{}):",
                        nbrs.len(),
                        total_meta
                            .map(|t| format!(" / {t} total"))
                            .unwrap_or_default()
                    ),
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                )));
                for n in nbrs.iter().take(18) {
                    let resolved = app
                        .contact_name_by_key(&n.prefix_hex)
                        .map(|nm| format!("{nm} ({})", n.prefix_hex))
                        .unwrap_or_else(|| n.prefix_hex.clone());
                    l.push(Line::from(format!(
                        "  {:<26} SNR {:+.1} dB  ({}s ago)",
                        resolved, n.snr, n.heard_secs_ago
                    )));
                }
            } else {
                l.push(Line::from(Span::styled(
                    "No neighbour list cached. Press `n` (page) or `N` (fetch all).",
                    Style::default().fg(MUTED),
                )));
            }
        }

        MeshSubView::StatsSensors => {
            if let Some(st) = app.snapshot.node_stats.get(&c.public_key) {
                l.push(Line::from(Span::styled(
                    "Node Stats:",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )));
                l.push(Line::from(format!(
                    "  Battery: {} mV · Uptime: {}s · Air TX: {}s",
                    st.stats.battery_mv, st.stats.up_time_secs, st.stats.air_time_secs
                )));
                l.push(Line::from(format!(
                    "  RX: {} (direct {}, flood {}) · TX: {} (direct {}, flood {})",
                    st.stats.packets_recv,
                    st.stats.recv_direct,
                    st.stats.recv_flood,
                    st.stats.packets_sent,
                    st.stats.sent_direct,
                    st.stats.sent_flood
                )));
                l.push(Line::from(format!(
                    "  Noise: {} dBm · Last RSSI: {} dBm · Last SNR: {:+.1} dB · Errs: {}",
                    st.stats.noise_floor,
                    st.stats.last_rssi,
                    st.stats.last_snr,
                    st.stats.err_events
                )));
            } else {
                l.push(Line::from(Span::styled(
                    "No node stats yet. Press `s` to request status.",
                    Style::default().fg(MUTED),
                )));
            }
            l.push(Line::raw(""));
            if let Some(tel) = app.snapshot.telemetry.get(&c.public_key) {
                l.push(Line::from(Span::styled(
                    format!("Telemetry ({} readings):", tel.readings.len()),
                    Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
                )));
                for r in tel.readings.iter().take(12) {
                    l.push(Line::from(format!("  {}", format_lpp(r))));
                }
            } else {
                l.push(Line::from(Span::styled(
                    "No telemetry readings yet. Press `t` to request telemetry.",
                    Style::default().fg(MUTED),
                )));
            }
            if let Some(watch) = app.snapshot.sensor_watches.get(&c.public_key) {
                l.push(Line::raw(""));
                l.push(Line::from(format!(
                    "Sensor Watch: state={} thresholds={}",
                    watch.state,
                    watch.thresholds.len()
                )));
            }
        }

        MeshSubView::AccessInfo => {
            if let Some(oi) = app.snapshot.owner_info.get(&c.public_key) {
                l.push(Line::from(Span::styled(
                    "Owner Info:",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )));
                l.push(Line::from(format!("  Firmware: {}", oi.firmware)));
                l.push(Line::from(format!("  Name:     {}", oi.name)));
                l.push(Line::from(format!("  Owner:    {}", oi.owner)));
            }
            if let Some(mcrs) = app.snapshot.node_mcrs.get(&c.public_key) {
                l.push(Line::raw(""));
                l.push(Line::from(Span::styled(
                    "MCRS Firmware Info:",
                    Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
                )));
                l.push(Line::from(format!(
                    "  v{} · product={} · board={} · role={} · caps=0x{:08x}",
                    mcrs.version, mcrs.product_version, mcrs.board, mcrs.role, mcrs.caps
                )));
            }
            if let Some(acl) = app.snapshot.access_lists.get(&c.public_key) {
                l.push(Line::raw(""));
                l.push(Line::from(Span::styled(
                    format!("Access Control List ({}):", acl.entries.len()),
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                )));
                for entry in acl.entries.iter().take(12) {
                    let who = app
                        .contact_name_by_key(&entry.prefix)
                        .map(|n| format!("{n} ({})", entry.prefix))
                        .unwrap_or_else(|| entry.prefix.clone());
                    l.push(Line::from(format!(
                        "  {:<26} perm=0x{:02x}",
                        who, entry.permissions
                    )));
                }
            }
            if app.snapshot.owner_info.get(&c.public_key).is_none()
                && app.snapshot.node_mcrs.get(&c.public_key).is_none()
                && app.snapshot.access_lists.get(&c.public_key).is_none()
            {
                l.push(Line::from(Span::styled(
                    "No owner/MCRS/ACL data cached. Press `o` to query node.",
                    Style::default().fg(MUTED),
                )));
            }
        }

        MeshSubView::Archive => {
            let is_spooler = app.is_node_spooler(&c.public_key);
            l.push(Line::from(Span::styled(
                "Offline Message Archive (MCSP v2.1 Spooler):",
                Style::default()
                    .fg(Color::LightCyan)
                    .add_modifier(Modifier::BOLD),
            )));
            if let Some(st) = app.spooler_stats.get(&c.public_key) {
                if st.needs_format {
                    l.push(Line::from(Span::styled(
                        "  ⚠ Partition needs format (`spooler format` required)",
                        Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                    )));
                }
                l.push(Line::from(format!(
                    "  State:    {} ({})  ·  Epoch: {}",
                    if st.enabled { "ENABLED" } else { "OFF" },
                    st.mode,
                    st.epoch
                )));
                l.push(Line::from(format!(
                    "  Stored:   {} total (DM {} · GRP {})  ·  Served: {}",
                    st.dm + st.grp,
                    st.dm,
                    st.grp,
                    st.served
                )));
                l.push(Line::from(format!(
                    "  Storage:  {}% full  ·  TTL: {}h  ·  TimeSync: {}",
                    st.fill_pct,
                    st.ttl_h,
                    if st.timesync { "ok" } else { "unsynced" }
                )));
            } else if is_spooler {
                l.push(Line::from(Span::styled(
                    "  Spooler capability advertised (MCEP 0x18). Press `U` to fetch stats.",
                    Style::default().fg(OK_COLOR),
                )));
            } else {
                l.push(Line::from(Span::styled(
                    "  No Spooler stats cached. Press `o` (MCEP) or `U` (`spooler stats`).",
                    Style::default().fg(MUTED),
                )));
            }

            if let Some(acl) = app.spooler_acl.get(&c.public_key) {
                l.push(Line::raw(""));
                l.push(Line::from(Span::styled(
                    format!("Read-only Spooler ACL ({}):", acl.len()),
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                )));
                if acl.is_empty() {
                    l.push(Line::from(Span::styled("  (empty)", Style::default().fg(MUTED))));
                } else {
                    for pfx in acl.iter().take(12) {
                        let who = app
                            .contact_name_by_key(pfx)
                            .map(|n| format!("{n} ({pfx})"))
                            .unwrap_or_else(|| pfx.clone());
                        l.push(Line::from(format!("  {who}")));
                    }
                }
            }
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                "Keys: [U] Refresh stats & ACL  ·  [G] Start companion catch-up from this node",
                Style::default().fg(MUTED),
            )));
        }
    }

    l
}

// =============================================================================
// 3:Console
// =============================================================================

pub fn draw_console(frame: &mut Frame, area: Rect, app: &AppState) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Min(6),    // transcript
            Constraint::Length(3), // suggestions bar
            Constraint::Length(3), // command input
        ])
        .split(area);

    let (target_title, entries) = match &app.console_target {
        ConsoleTarget::OwnRadio => (
            " Own Radio CLI (t=switch target, C=clear) ".to_string(),
            app.snapshot.own_console.as_slice(),
        ),
        ConsoleTarget::Node { key_hex, name } => (
            format!(
                " Remote CLI: {name} ({}) (t=own radio, C=clear) ",
                short_key(key_hex)
            ),
            app.snapshot
                .consoles
                .get(key_hex)
                .map(|v| v.as_slice())
                .unwrap_or(&[]),
        ),
    };

    let mut lines = Vec::new();
    if entries.is_empty() {
        lines.push(Line::from(Span::styled(
            "No console commands sent yet. Press `i` or `Enter` to type (e.g. `ver`, `clock`, `stats`, `neighbors`).",
            Style::default().fg(MUTED),
        )));
    } else {
        for e in entries {
            let status_color = match e.status.as_str() {
                "ok" | "replied" => OK_COLOR,
                "waiting" => WARN_COLOR,
                _ => ERR_COLOR,
            };
            let display_cmd = meshcore_domain::cli::mask_sensitive_command(&e.command);
            lines.push(Line::from(vec![
                Span::styled(
                    "> ",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                ),
                Span::styled(display_cmd, Style::default().add_modifier(Modifier::BOLD)),
                Span::styled(format!("  [{}]", e.status), Style::default().fg(status_color)),
            ]));
            if let Some(reply) = &e.reply {
                for rline in reply.lines() {
                    lines.push(Line::from(format!("  {rline}")));
                }
            }
            if let Some(err) = &e.error {
                lines.push(Line::from(Span::styled(
                    format!("  ERR: {err}"),
                    Style::default().fg(ERR_COLOR),
                )));
            }
        }
    }

    let visible_h = rows[0].height.saturating_sub(2) as usize;
    let max_scroll = lines.len().saturating_sub(visible_h);
    let scroll_y = max_scroll.saturating_sub(app.console_scroll_from_bottom as usize) as u16;
    let transcript = Paragraph::new(lines)
        .block(
            Block::default()
                .title(target_title)
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false })
        .scroll((scroll_y, 0));
    frame.render_widget(transcript, rows[0]);

    let sugg = app.console_suggestions();
    let sugg_spans: Vec<Span> = if sugg.chips.is_empty() {
        vec![Span::styled("No matching commands", Style::default().fg(MUTED))]
    } else {
        let mut s = vec![Span::styled("Tab: ", Style::default().fg(MUTED))];
        for (i, chip) in sugg.chips.iter().enumerate() {
            if i > 0 {
                s.push(Span::raw("  "));
            }
            s.push(Span::styled(
                chip.label.clone(),
                Style::default().fg(if i == 0 { ACCENT } else { Color::White }),
            ));
        }
        s
    };
    let sugg_bar = Paragraph::new(Line::from(sugg_spans)).block(
        Block::default()
            .title(" Autocomplete (meshcore-domain::cli) ")
            .borders(Borders::ALL)
            .border_style(Style::default().fg(MUTED)),
    );
    frame.render_widget(sugg_bar, rows[1]);

    let is_danger = meshcore_domain::cli::is_dangerous_command(&app.console_input);
    let input_border = if is_danger {
        ERR_COLOR
    } else if app.console_input_active {
        ACCENT
    } else {
        MUTED
    };
    let input_title = if is_danger {
        " Command [DANGEROUS — will ask confirmation] "
    } else if app.console_input_active {
        " Command (Enter=run, Tab=complete, ↑/↓=history, Esc=back) "
    } else {
        " Command (press `i` or `Enter` to type) "
    };
    let shown_input = meshcore_domain::cli::mask_sensitive_command(&app.console_input);
    let input = Paragraph::new(shown_input).block(
        Block::default()
            .title(input_title)
            .borders(Borders::ALL)
            .border_style(Style::default().fg(input_border)),
    );
    frame.render_widget(input, rows[2]);

    if app.console_input_active {
        let cx = rows[2].x + 1 + app.console_input.chars().count() as u16;
        frame.set_cursor_position((cx.min(rows[2].right().saturating_sub(2)), rows[2].y + 1));
    }
}

// =============================================================================
// 4:Radio
// =============================================================================

pub fn draw_radio(frame: &mut Frame, area: Rect, app: &AppState) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(55), Constraint::Percentage(45)])
        .split(area);

    let items: Vec<ListItem> = RadioMenuItem::ALL
        .iter()
        .map(|&item| {
            let val = radio_item_value(app, item);
            let is_power = matches!(
                item,
                RadioMenuItem::RebootRadio
                    | RadioMenuItem::PowerOff
                    | RadioMenuItem::FactoryReset
            );
            ListItem::new(Line::from(vec![
                Span::styled(
                    format!("[{:<16}] ", item.category()),
                    Style::default().fg(MUTED),
                ),
                Span::styled(
                    format!("{:<24} ", item.label()),
                    Style::default().fg(if is_power { ERR_COLOR } else { Color::White }),
                ),
                Span::styled(val, Style::default().fg(ACCENT)),
            ]))
        })
        .collect();

    let mut list_state = ListState::default();
    let sel_idx = app.radio_selected.min(RadioMenuItem::ALL.len() - 1);
    list_state.select(Some(sel_idx));

    let menu = List::new(items)
        .block(
            Block::default()
                .title(" Radio Settings & Admin (j/k, ←/→ adjust, Enter edit/run) ")
                .borders(Borders::ALL)
                .border_style(Style::default().fg(ACCENT)),
        )
        .highlight_style(
            Style::default()
                .bg(Color::DarkGray)
                .add_modifier(Modifier::BOLD),
        )
        .highlight_symbol("▸ ");
    frame.render_stateful_widget(menu, cols[0], &mut list_state);

    let sel_item = RadioMenuItem::ALL[sel_idx];
    let info_lines = build_radio_inspector_lines(app, sel_item);
    let inspector = Paragraph::new(info_lines)
        .block(
            Block::default()
                .title(format!(" {} · Live Status ", sel_item.category()))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false });
    frame.render_widget(inspector, cols[1]);
}

fn radio_item_value(app: &AppState, item: RadioMenuItem) -> String {
    let si = app.snapshot.self_info.as_ref();
    let di = app.snapshot.device_info.as_ref();
    match item {
        RadioMenuItem::RadioName => si.map(|s| s.name.clone()).unwrap_or_else(|| "—".into()),
        RadioMenuItem::LatLon => si
            .map(|s| format!("{:.4}, {:.4}", s.lat, s.lon))
            .unwrap_or_else(|| "—".into()),
        RadioMenuItem::OwnShareUri => "Enter to view".into(),
        RadioMenuItem::SyncClock => "Enter to sync".into(),
        RadioMenuItem::SyncTimeZone => {
            let off = Local::now().offset().local_minus_utc() / 60;
            format!("UTC{:+}", off / 60)
        }
        RadioMenuItem::ApplyPreset => {
            let p = RADIO_PRESETS[app.radio_preset_idx.min(RADIO_PRESETS.len() - 1)];
            format!("◀ {} ▶", p.name_en)
        }
        RadioMenuItem::CustomRf => si
            .map(|s| {
                format!(
                    "{:.3}MHz SF{} BW{}",
                    s.frequency_khz as f64 / 1000.0,
                    s.spreading_factor,
                    s.bandwidth_hz / 1000
                )
            })
            .unwrap_or_else(|| "—".into()),
        RadioMenuItem::TxPower => si
            .map(|s| format!("{} / {} dBm", s.tx_power, s.max_tx_power))
            .unwrap_or_else(|| "—".into()),
        RadioMenuItem::PathHashMode => match di.and_then(|d| d.path_hash_mode) {
            Some(m) => format!("{}-byte", m + 1),
            None => "1-byte (default)".into(),
        },
        RadioMenuItem::SendTries => format!("◀ {} ▶", app.cfg.send_tries),
        RadioMenuItem::BatteryChemistry => format!("◀ {} ▶", app.cfg.battery_chemistry.code()),
        RadioMenuItem::WifiRefresh => app
            .snapshot
            .wifi_state
            .as_ref()
            .and_then(|w| w.ip.clone())
            .unwrap_or_else(|| "Enter/r to read".into()),
        RadioMenuItem::WifiToggle => match &app.snapshot.wifi_state {
            Some(w) if w.enabled => "ON".into(),
            Some(_) => "OFF".into(),
            None => "unknown".into(),
        },
        RadioMenuItem::WifiNetwork => app
            .snapshot
            .wifi_state
            .as_ref()
            .and_then(|w| w.ssid.clone())
            .unwrap_or_else(|| "(not set)".into()),
        RadioMenuItem::FloodScope => app
            .snapshot
            .flood_region
            .clone()
            .unwrap_or_else(|| "(global)".into()),
        RadioMenuItem::RegionSurvey => match &app.snapshot.region_survey {
            Some(rs) => format!("{} ({} regions)", rs.phase, rs.regions.len()),
            None => "Enter to start".into(),
        },
        RadioMenuItem::AutoAddConfig => app
            .snapshot
            .auto_add_config
            .map(|a| format!("cfg={} hops={}", a.config, a.max_hops))
            .unwrap_or_else(|| "r to fetch".into()),
        RadioMenuItem::TuningParams => app
            .snapshot
            .tuning
            .map(|t| format!("rx={:.2} air={:.2}", t.rx_delay_base, t.airtime_factor))
            .unwrap_or_else(|| "r to fetch".into()),
        RadioMenuItem::CustomVars => format!("{} var(s)", app.snapshot.custom_vars.len()),
        RadioMenuItem::OwnStatsTelemetry => app
            .snapshot
            .own_stats
            .noise_floor
            .map(|nf| format!("NF {nf} dBm"))
            .unwrap_or_else(|| "Enter to refresh".into()),
        RadioMenuItem::CompanionAlerts => {
            if app.alerts.discovery.is_empty() {
                "unprobed".into()
            } else {
                app.alerts.discovery.to_string()
            }
        }
        RadioMenuItem::SetBlePin => di
            .map(|d| {
                if d.ble_pin == 0 {
                    "0 (dynamic)".into()
                } else {
                    d.ble_pin.to_string()
                }
            })
            .unwrap_or_else(|| "—".into()),
        RadioMenuItem::ExportPrivateKey => {
            if app.snapshot.exported_private_key.is_some() {
                "cached (Enter)".into()
            } else {
                "Enter to export".into()
            }
        }
        RadioMenuItem::ExportBackup => "Enter -> backups/".into(),
        RadioMenuItem::RestoreBackup => "Enter (preview)".into(),
        RadioMenuItem::ExportHistory => format!("◀ {} ▶", app.history_format),
        RadioMenuItem::RebootRadio
        | RadioMenuItem::PowerOff
        | RadioMenuItem::FactoryReset => "Confirm required".into(),
    }
}

fn build_radio_inspector_lines(app: &AppState, item: RadioMenuItem) -> Vec<Line<'static>> {
    let mut l = Vec::new();
    if let Some(si) = &app.snapshot.self_info {
        let rf = preset_label(
            si.frequency_khz,
            si.bandwidth_hz,
            si.spreading_factor,
            si.coding_rate,
            false,
        );
        l.push(Line::from(vec![
            Span::styled("Radio:  ", Style::default().fg(MUTED)),
            Span::styled(si.name.clone(), Style::default().add_modifier(Modifier::BOLD)),
            Span::styled(format!(" ({})", short_key(&si.public_key)), Style::default().fg(MUTED)),
        ]));
        l.push(Line::from(vec![
            Span::styled("RF:     ", Style::default().fg(MUTED)),
            Span::raw(format!(
                "{rf} · {:.3} MHz · BW {:.1}k · SF{} · CR 4/{} · {} dBm",
                si.frequency_khz as f64 / 1000.0,
                si.bandwidth_hz as f64 / 1000.0,
                si.spreading_factor,
                si.coding_rate,
                si.tx_power
            )),
        ]));
        if let Some(di) = &app.snapshot.device_info {
            l.push(Line::from(vec![
                Span::styled("Device: ", Style::default().fg(MUTED)),
                Span::raw(format!(
                    "{} · {} (contacts max {}, ch max {})",
                    di.manufacturer, di.firmware_version, di.max_contacts, di.max_channels
                )),
            ]));
        }
    } else {
        l.push(Line::from(Span::styled(
            "No radio connected. Connect on [6:Connect] to configure hardware.",
            Style::default().fg(MUTED),
        )));
    }

    l.push(Line::raw(""));

    match item {
        RadioMenuItem::WifiRefresh | RadioMenuItem::WifiToggle | RadioMenuItem::WifiNetwork => {
            l.push(Line::from(Span::styled(
                "Wi-Fi State:",
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            )));
            if let Some(w) = &app.snapshot.wifi_state {
                l.push(Line::from(format!(
                    "  Enabled: {}  Connected: {}  Pending: {}",
                    w.enabled, w.connected, w.pending
                )));
                l.push(Line::from(format!(
                    "  SSID: {}  IP: {}",
                    w.ssid.as_deref().unwrap_or("—"),
                    w.ip.as_deref().unwrap_or("—")
                )));
            } else {
                l.push(Line::from("  Press `r` or Enter to query Wi-Fi status."));
            }
        }

        RadioMenuItem::FloodScope | RadioMenuItem::RegionSurvey => {
            l.push(Line::from(Span::styled(
                "Region & Flood Scope:",
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            )));
            l.push(Line::from(format!(
                "  Default scope: {}",
                app.snapshot.flood_region.as_deref().unwrap_or("(global / unscoped)")
            )));
            if let Some(rs) = &app.snapshot.region_survey {
                l.push(Line::from(format!(
                    "  Survey: phase={} progress={}/{} asked={} answered={}",
                    rs.phase, rs.done, rs.total, rs.asked, rs.answered
                )));
                if let Some(err) = &rs.error {
                    l.push(Line::from(Span::styled(
                        format!("  Error: {err}"),
                        Style::default().fg(ERR_COLOR),
                    )));
                }
                for reg in &rs.regions {
                    l.push(Line::from(format!(
                        "    • {} ({} repeater(s))",
                        reg.name, reg.repeaters
                    )));
                }
            } else {
                l.push(Line::from("  Press Enter on Region Survey to scan repeaters (x=clear)."));
            }
        }

        RadioMenuItem::CustomVars => {
            l.push(Line::from(Span::styled(
                format!("Custom Vars ({}):", app.snapshot.custom_vars.len()),
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            )));
            if app.snapshot.custom_vars.is_empty() {
                l.push(Line::from("  (none cached — press `r` to refresh, Enter to set)"));
            } else {
                for (k, v) in app.snapshot.custom_vars.iter().take(12) {
                    l.push(Line::from(format!("  {k} = {v}")));
                }
            }
        }

        RadioMenuItem::CompanionAlerts => {
            l.push(Line::from(Span::styled(
                "Companion Alerts (MCEP v4):",
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            )));
            l.push(Line::from(format!(
                "  Discovery: {}  Phase: {}  Link: {}",
                if app.alerts.discovery.is_empty() {
                    "not probed"
                } else {
                    app.alerts.discovery
                },
                if app.alerts.phase.is_empty() {
                    "idle"
                } else {
                    app.alerts.phase
                },
                app.alerts.link
            )));
            l.push(Line::from(format!(
                "  Caps: piezo={} ext_led={} focus={} reminder={}",
                app.alerts.piezo_supported,
                app.alerts.ext_led_supported,
                app.alerts.focus_supported,
                app.alerts.reminder_supported
            )));
            if let Some(rep) = &app.alerts.report {
                let mut outs = Vec::new();
                if rep.outputs & alerts::LED_ONBOARD != 0 {
                    outs.push("stock-led");
                }
                if rep.outputs & alerts::LED_EXTERNAL != 0 {
                    outs.push("ext-led");
                }
                if rep.outputs & alerts::PIEZO_SINGLE != 0 {
                    outs.push("piezo");
                }
                if rep.outputs & alerts::PIEZO_BRIDGE != 0 {
                    outs.push("bridge-piezo");
                }
                l.push(Line::from(format!(
                    "  Outputs: {}  Durable: {}",
                    if outs.is_empty() { "none".into() } else { outs.join(", ") },
                    rep.durable
                )));
                l.push(Line::from(format!(
                    "  Profile: led={} tone={} pat={}",
                    rep.profile[0], rep.profile[1], rep.profile[2]
                )));
            }
            if let Some(rem) = &app.alerts.reminder_report {
                l.push(Line::from(format!(
                    "  Reminder: {} min (durable={})",
                    rem.minutes, rem.durable
                )));
            }
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                "Keys: [Enter/r] Refresh  [t] Test Alert  [x] Silence",
                Style::default().fg(MUTED),
            )));
        }

        _ => {
            let st = &app.snapshot.own_stats;
            l.push(Line::from(Span::styled(
                "Own Radio Stats:",
                Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
            )));
            l.push(Line::from(format!(
                "  Uptime: {}  Noise: {}  RSSI: {}  SNR: {}",
                st.uptime_secs
                    .map(|v| format!("{v}s"))
                    .unwrap_or_else(|| "—".into()),
                st.noise_floor
                    .map(|v| format!("{v} dBm"))
                    .unwrap_or_else(|| "—".into()),
                st.last_rssi
                    .map(|v| format!("{v} dBm"))
                    .unwrap_or_else(|| "—".into()),
                st.last_snr
                    .map(|v| format!("{v:+.1} dB"))
                    .unwrap_or_else(|| "—".into()),
            )));
            l.push(Line::from(format!(
                "  Air TX/RX: {}s / {}s  Pkts RX/TX/Err: {}/{}/{}",
                st.tx_air_secs.unwrap_or(0),
                st.rx_air_secs.unwrap_or(0),
                st.packets_recv.unwrap_or(0),
                st.packets_sent.unwrap_or(0),
                st.recv_errors.unwrap_or(0),
            )));
            if let Some(b) = app.snapshot.battery {
                l.push(Line::from(format!(
                    "  Battery: {} mV ({})  Storage: {}/{} KB",
                    b.battery_mv,
                    app.cfg.battery_chemistry.code(),
                    b.storage_used_kb,
                    b.storage_total_kb
                )));
            }
            if let Some(self_key) = app.snapshot.self_info.as_ref().map(|s| &s.public_key) {
                if let Some(tel) = app.snapshot.telemetry.get(self_key) {
                    l.push(Line::raw(""));
                    l.push(Line::from(Span::styled(
                        format!("Own Telemetry ({}):", tel.readings.len()),
                        Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                    )));
                    for r in tel.readings.iter().take(6) {
                        l.push(Line::from(format!("  {}", format_lpp(r))));
                    }
                }
            }
        }
    }

    l
}

// =============================================================================
// 5:Air
// =============================================================================

pub fn draw_air(frame: &mut Frame, area: Rect, app: &AppState) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(5), Constraint::Min(6)])
        .split(area);

    let radio_shape = app
        .snapshot
        .self_info
        .as_ref()
        .map(radio_shape_from_self)
        .unwrap_or(RadioShape {
            spreading_factor: 11,
            bandwidth_hz: 250_000,
            coding_rate: 5,
        });
    let activity = air_activity_summary(&app.snapshot.air_packets, radio_shape, 60_000, now_ms());
    let st = &app.snapshot.own_stats;

    let top_lines = vec![
        Line::from(vec![
            Span::styled("1-min Busy: ", Style::default().fg(MUTED)),
            Span::styled(
                format!("{:.1}%", activity.channel_busy_pct),
                Style::default()
                    .fg(if activity.channel_busy_pct > 25.0 {
                        WARN_COLOR
                    } else {
                        OK_COLOR
                    })
                    .add_modifier(Modifier::BOLD),
            ),
            Span::styled("  Rate: ", Style::default().fg(MUTED)),
            Span::raw(format!("{:.1} pkt/min", activity.packets_per_min)),
            Span::styled("  Noise: ", Style::default().fg(MUTED)),
            Span::raw(
                st.noise_floor
                    .map(|v| format!("{v} dBm"))
                    .unwrap_or_else(|| "—".into()),
            ),
            Span::styled("  Last RSSI/SNR: ", Style::default().fg(MUTED)),
            Span::raw(format!(
                "{} / {}",
                st.last_rssi
                    .map(|v| format!("{v} dBm"))
                    .unwrap_or_else(|| "—".into()),
                st.last_snr
                    .map(|v| format!("{v:+.1} dB"))
                    .unwrap_or_else(|| "—".into())
            )),
        ]),
        Line::from(vec![
            Span::styled("Air TX/RX: ", Style::default().fg(MUTED)),
            Span::raw(format!(
                "{}s / {}s",
                st.tx_air_secs.unwrap_or(0),
                st.rx_air_secs.unwrap_or(0)
            )),
            Span::styled("  Packets RX/TX/Err: ", Style::default().fg(MUTED)),
            Span::raw(format!(
                "{} / {} / {}",
                st.packets_recv.unwrap_or(0),
                st.packets_sent.unwrap_or(0),
                st.recv_errors.unwrap_or(0)
            )),
            Span::styled("  Recording: ", Style::default().fg(MUTED)),
            Span::styled(
                if app.recording_frames { "ON" } else { "OFF" },
                Style::default()
                    .fg(if app.recording_frames { ERR_COLOR } else { MUTED })
                    .add_modifier(Modifier::BOLD),
            ),
        ]),
        Line::from(Span::styled(
            "View: [v] switch Air Packets / Recorded Frames  ·  [f] toggle frame recording  ·  [r] refresh stats/frames",
            Style::default().fg(MUTED),
        )),
    ];

    let summary_box = Paragraph::new(top_lines).block(
        Block::default()
            .title(" Air Activity & RF Telemetry ")
            .borders(Borders::ALL)
            .border_style(Style::default().fg(ACCENT)),
    );
    frame.render_widget(summary_box, rows[0]);

    match app.air_subview {
        AirSubView::Packets => {
            let mut lines = vec![Line::from(Span::styled(
                format!(
                    "{:<9} {:<7} {:<8} {:<5} {:<8} {:<8} {:<5} {}",
                    "Time", "Route", "Type", "Hops", "SNR", "RSSI", "Size", "Origin / Path"
                ),
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            ))];
            if app.snapshot.air_packets.is_empty() {
                lines.push(Line::from(Span::styled(
                    "No over-the-air packets captured yet.",
                    Style::default().fg(MUTED),
                )));
            } else {
                for p in &app.snapshot.air_packets {
                    let ts = format_ms_hms(p.at_ms);
                    let route = if p.flood { "FLOOD" } else { "DIRECT" };
                    let ptype = payload_type_label(p.payload_type);
                    let origin = p
                        .origin_key
                        .as_deref()
                        .map(|k| {
                            app.contact_name_by_key(k)
                                .map(|n| format!("{n} ({})", short_key(k)))
                                .unwrap_or_else(|| short_key(k).to_string())
                        })
                        .unwrap_or_default();
                    let path_str = if p.path_hashes.is_empty() {
                        origin
                    } else if origin.is_empty() {
                        format!("[{}]", p.path_hashes.join("→"))
                    } else {
                        format!("{origin} via [{}]", p.path_hashes.join("→"))
                    };
                    lines.push(Line::from(vec![
                        Span::styled(format!("{ts:<9} "), Style::default().fg(MUTED)),
                        Span::styled(
                            format!("{route:<7} "),
                            Style::default().fg(if p.flood { WARN_COLOR } else { OK_COLOR }),
                        ),
                        Span::styled(format!("{ptype:<8} "), Style::default().fg(Color::White)),
                        Span::raw(format!(
                            "{:<5} {:+5.1}dB {:>4}dBm {:>4}B {}",
                            format!("{}h", p.hops),
                            p.snr,
                            p.rssi,
                            p.size,
                            path_str
                        )),
                    ]));
                }
            }
            let visible_h = rows[1].height.saturating_sub(2) as usize;
            let max_scroll = lines.len().saturating_sub(visible_h);
            let scroll_y = max_scroll.saturating_sub(app.air_scroll_from_bottom as usize) as u16;
            let table = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(format!(
                            " [Air Packets ({})] | Recorded Frames ({}) ",
                            app.snapshot.air_packets.len(),
                            app.recorded_frames.len()
                        ))
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(MUTED)),
                )
                .scroll((scroll_y, 0));
            frame.render_widget(table, rows[1]);
        }

        AirSubView::Frames => {
            let mut lines = vec![Line::from(Span::styled(
                format!("{:<9} {:<4} {:<18} {}", "Time", "Dir", "Kind", "Hex Preview"),
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            ))];
            if app.recorded_frames.is_empty() {
                lines.push(Line::from(Span::styled(
                    "No recorded frames. Press `f` to enable frame recording, then `r` to refresh.",
                    Style::default().fg(MUTED),
                )));
            } else {
                for f in &app.recorded_frames {
                    let ts = format_ms_hms(f.at_ms);
                    let dir = if f.direction == "in" { "IN" } else { "OUT" };
                    let dir_color = if f.direction == "in" { OK_COLOR } else { ACCENT };
                    let hex_preview: String = f.hex.chars().take(64).collect();
                    lines.push(Line::from(vec![
                        Span::styled(format!("{ts:<9} "), Style::default().fg(MUTED)),
                        Span::styled(
                            format!("{dir:<4} "),
                            Style::default().fg(dir_color).add_modifier(Modifier::BOLD),
                        ),
                        Span::styled(format!("{:<18} ", f.kind), Style::default().fg(Color::White)),
                        Span::styled(hex_preview, Style::default().fg(MUTED)),
                    ]));
                }
            }
            let visible_h = rows[1].height.saturating_sub(2) as usize;
            let max_scroll = lines.len().saturating_sub(visible_h);
            let scroll_y = max_scroll.saturating_sub(app.air_scroll_from_bottom as usize) as u16;
            let table = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(format!(
                            " Air Packets ({}) | [Recorded Frames ({})] ",
                            app.snapshot.air_packets.len(),
                            app.recorded_frames.len()
                        ))
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(MUTED)),
                )
                .scroll((scroll_y, 0));
            frame.render_widget(table, rows[1]);
        }
    }
}

fn format_ms_hms(ms: i64) -> String {
    if ms <= 0 {
        return "--:--:--".into();
    }
    DateTime::from_timestamp_millis(ms)
        .map(|dt| dt.with_timezone(&Local).format("%H:%M:%S").to_string())
        .unwrap_or_else(|| "--:--:--".into())
}

// =============================================================================
// 6:Connect
// =============================================================================

pub fn draw_connect(frame: &mut Frame, area: Rect, app: &AppState) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(62), Constraint::Percentage(38)])
        .split(area);

    let rows = app.connect_rows();
    let items: Vec<ListItem> = rows
        .iter()
        .map(|r| match r {
            ConnectRow::Saved(s) => {
                let label = s
                    .name
                    .as_deref()
                    .map(|n| format!("{n} — {}", s.target))
                    .unwrap_or_else(|| s.target.to_string());
                ListItem::new(Line::from(vec![
                    Span::styled(
                        "[SAVED]  ",
                        Style::default().fg(PIN_COLOR).add_modifier(Modifier::BOLD),
                    ),
                    Span::raw(label),
                ]))
            }
            ConnectRow::Demo => ListItem::new(Line::from(vec![
                Span::styled(
                    "[DEMO]   ",
                    Style::default()
                        .fg(Color::Magenta)
                        .add_modifier(Modifier::BOLD),
                ),
                Span::raw("Built-in scripted MeshCore radio (no hardware)"),
            ])),
            ConnectRow::Tcp => ListItem::new(Line::from(vec![
                Span::styled(
                    "[TCP]    ",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                ),
                Span::raw(format!(
                    "Connect via Wi-Fi/TCP ({}:{})",
                    app.cfg.default_tcp_host, app.cfg.default_tcp_port
                )),
            ])),
            ConnectRow::Serial(p) => {
                let opts = app.cfg.serial_options_for(&p.port_name);
                let opt_tag = if opts.is_default() {
                    String::new()
                } else {
                    format!(" [{}]", opts.summary())
                };
                ListItem::new(Line::from(vec![
                    Span::styled(
                        "[SERIAL] ",
                        Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
                    ),
                    Span::raw(format!(
                        "{} — {}{opt_tag}",
                        p.port_name,
                        p.display_subtitle()
                    )),
                ]))
            }
            ConnectRow::Ble(d) => ListItem::new(Line::from(vec![
                Span::styled(
                    "[BLE]    ",
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                ),
                Span::raw(format!("{} ({}) {:+} dBm", d.name, d.address, d.rssi)),
            ])),
        })
        .collect();

    let mut state = ListState::default();
    if !rows.is_empty() {
        state.select(Some(app.connect_selected.min(rows.len() - 1)));
    }
    let title = if app.ble_scanning {
        " Radios & Transports (scanning BLE...) "
    } else {
        " Radios & Transports (Enter=connect, S=Serial Opts, J=Journal) "
    };
    let list = List::new(items)
        .block(
            Block::default()
                .title(title)
                .borders(Borders::ALL)
                .border_style(Style::default().fg(ACCENT)),
        )
        .highlight_style(
            Style::default()
                .bg(Color::DarkGray)
                .add_modifier(Modifier::BOLD),
        )
        .highlight_symbol("▸ ");
    frame.render_stateful_widget(list, cols[0], &mut state);

    let mut info = vec![
        Line::from(Span::styled(
            "Connection Controls",
            Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
        )),
        Line::raw(""),
        Line::from("  [Enter]  Connect selected target"),
        Line::from("  [b]      Scan Bluetooth LE (5s)"),
        Line::from("  [p]      Pair BLE radio (PIN)"),
        Line::from("  [r]      Refresh USB Serial ports"),
        Line::from("  [S]      Serial baud & DTR/RTS"),
        Line::from("  [J]      Serial Port Journal"),
        Line::from("  [t]      Enter TCP host:port"),
        Line::from("  [x]      Forget Saved radio"),
        Line::from(format!(
            "  [A]      Auto-connect: {}",
            if app.cfg.auto_connect { "ON" } else { "OFF" }
        )),
        Line::from("  [d]      Disconnect active radio"),
        Line::from("  [s]      Resync connected session"),
        Line::raw(""),
    ];
    if let Some(label) = &app.connected_label {
        info.push(Line::from(vec![
            Span::styled("Active: ", Style::default().fg(MUTED)),
            Span::styled(label.clone(), Style::default().fg(OK_COLOR)),
        ]));
    }
    if let Some(err) = &app.last_error {
        info.push(Line::raw(""));
        info.push(Line::from(Span::styled(
            format!("Last error: {err}"),
            Style::default().fg(ERR_COLOR),
        )));
    }
    let side = Paragraph::new(info)
        .block(
            Block::default()
                .title(" Quick Actions ")
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false });
    frame.render_widget(side, cols[1]);
}

// =============================================================================
// 7:Logs
// =============================================================================

pub fn draw_logs(frame: &mut Frame, area: Rect, app: &AppState) {
    let lines: Vec<Line> = if app.logs.is_empty() {
        vec![Line::from(Span::styled(
            "No log lines yet.",
            Style::default().fg(MUTED),
        ))]
    } else {
        app.logs.iter().map(|l| Line::from(l.as_str())).collect()
    };
    let visible_h = area.height.saturating_sub(2) as usize;
    let max_scroll = lines.len().saturating_sub(visible_h);
    let scroll_y = max_scroll.saturating_sub(app.logs_scroll_from_bottom as usize) as u16;
    let block = Paragraph::new(lines)
        .block(
            Block::default()
                .title(format!(" Transport & Protocol Logs ({}) · c=Clear ", app.logs.len()))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false })
        .scroll((scroll_y, 0));
    frame.render_widget(block, area);
}
