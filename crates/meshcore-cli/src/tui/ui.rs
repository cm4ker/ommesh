//! Ratatui rendering for all 5 tabs and modal dialogs.

use meshcore_domain::presets::preset_label;
use meshcore_session::{MessageDirection, MessageStatus, SessionStatus};
use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{
    Block, Borders, Clear, List, ListItem, ListState, Paragraph, Tabs, Wrap,
};
use ratatui::Frame;

use crate::cli::{contact_kind_label, format_hops, format_lpp, format_ts, short_key};
use crate::tui::state::{AppState, ConnectRow, ConsoleTarget, Modal, Tab};

const ACCENT: Color = Color::Cyan;
const OK_COLOR: Color = Color::Green;
const WARN_COLOR: Color = Color::Yellow;
const ERR_COLOR: Color = Color::Red;
const MUTED: Color = Color::DarkGray;

pub fn draw(frame: &mut Frame, app: &AppState) {
    let chunks = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Length(3), // header + tabs
            Constraint::Min(8),    // main body
            Constraint::Length(2), // status + key hints
        ])
        .split(frame.area());

    draw_header(frame, chunks[0], app);

    match app.tab {
        Tab::Chats => draw_chats(frame, chunks[1], app),
        Tab::Nodes => draw_nodes(frame, chunks[1], app),
        Tab::Console => draw_console(frame, chunks[1], app),
        Tab::Connect => draw_connect(frame, chunks[1], app),
        Tab::Logs => draw_logs(frame, chunks[1], app),
    }

    draw_footer(frame, chunks[2], app);

    if !matches!(app.modal, Modal::None) {
        draw_modal(frame, app);
    }
}

fn draw_header(frame: &mut Frame, area: Rect, app: &AppState) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Min(38), Constraint::Length(52)])
        .split(area);

    let (dot, dot_color, status_text) = if app.connecting_target.is_some() {
        ("◌", WARN_COLOR, "Connecting")
    } else {
        match app.snapshot.status {
            SessionStatus::Ready => ("●", OK_COLOR, "Ready"),
            SessionStatus::Syncing | SessionStatus::Connecting => ("◌", WARN_COLOR, "Syncing"),
            SessionStatus::Disconnected => ("○", MUTED, "Disconnected"),
        }
    };

    let radio_summary = if let Some(si) = &app.snapshot.self_info {
        let rf = preset_label(
            si.frequency_khz,
            si.bandwidth_hz,
            si.spreading_factor,
            si.coding_rate,
            false,
        );
        let batt = app
            .snapshot
            .battery
            .map(|b| {
                let pct = app
                    .cfg
                    .battery_chemistry
                    .percent(b.battery_mv)
                    .map(|p| format!(" {p}%"))
                    .unwrap_or_default();
                format!(" · {}mV{pct}", b.battery_mv)
            })
            .unwrap_or_default();
        format!("{} · {rf}{batt}", si.name)
    } else if let Some(label) = &app.connected_label {
        label.clone()
    } else {
        "No radio connected".into()
    };

    let info = Paragraph::new(Line::from(vec![
        Span::styled(
            " OMMESH ",
            Style::default()
                .fg(Color::Black)
                .bg(ACCENT)
                .add_modifier(Modifier::BOLD),
        ),
        Span::raw(" "),
        Span::styled(format!("{dot} {status_text}"), Style::default().fg(dot_color).add_modifier(Modifier::BOLD)),
        Span::raw("  "),
        Span::styled(radio_summary, Style::default().fg(Color::White)),
    ]))
    .block(Block::default().borders(Borders::ALL).border_style(Style::default().fg(MUTED)));
    frame.render_widget(info, cols[0]);

    let titles: Vec<Line> = Tab::ALL
        .iter()
        .map(|t| {
            let mut label = t.title().to_string();
            if *t == Tab::Chats {
                let total_unread: u32 = app.snapshot.unread.values().sum();
                if total_unread > 0 {
                    label = format!("{label}({total_unread})");
                }
            }
            Line::from(label)
        })
        .collect();

    let selected = Tab::ALL.iter().position(|&t| t == app.tab).unwrap_or(0);
    let tabs = Tabs::new(titles)
        .select(selected)
        .block(Block::default().borders(Borders::ALL).border_style(Style::default().fg(MUTED)))
        .highlight_style(
            Style::default()
                .fg(ACCENT)
                .add_modifier(Modifier::BOLD | Modifier::UNDERLINED),
        )
        .divider("│");
    frame.render_widget(tabs, cols[1]);
}

fn draw_chats(frame: &mut Frame, area: Rect, app: &AppState) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Length(30), Constraint::Min(30)])
        .split(area);

    let convs = app.conversations();
    let sidebar_border = if !app.chat_input_active { ACCENT } else { MUTED };

    let list_items: Vec<ListItem> = convs
        .iter()
        .map(|c| {
            let unread = c.unread();
            let mut spans = vec![Span::raw(c.title())];
            if unread > 0 {
                spans.push(Span::styled(
                    format!(" [{unread}]"),
                    Style::default().fg(Color::Black).bg(ACCENT).add_modifier(Modifier::BOLD),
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
                .title(format!(" Conversations ({}) ", convs.len()))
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
    frame.render_stateful_widget(sidebar, cols[0], &mut list_state);

    let right = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Min(5), Constraint::Length(3)])
        .split(cols[1]);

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
                "No messages yet. Press `i` or `Enter` to compose.",
                Style::default().fg(MUTED),
            )));
        } else {
            for m in msgs {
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
                    _ => String::new(),
                };
                let mut spans = vec![
                    Span::styled(format!("[{ts}] "), Style::default().fg(MUTED)),
                    Span::styled(
                        who.to_string(),
                        Style::default().fg(who_color).add_modifier(Modifier::BOLD),
                    ),
                ];
                if !rf.is_empty() {
                    spans.push(Span::styled(rf, Style::default().fg(MUTED)));
                }
                if m.direction == MessageDirection::Out {
                    spans.push(Span::styled(badge, Style::default().fg(badge_color)));
                }
                spans.push(Span::raw(": "));
                spans.push(Span::raw(m.text.clone()));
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
        (format!(" {} ({}) ", sel.title(), msgs.len()), out)
    } else {
        (
            " Messages ".into(),
            vec![Line::from(Span::styled(
                "Connect to a radio on tab [4:Connect] or pass --demo / --serial / --tcp / --ble.",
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

    let composer_border = if app.chat_input_active { ACCENT } else { MUTED };
    let composer_title = if app.chat_input_active {
        " Message (Enter=send, Esc=back) "
    } else {
        " Message (press i or Enter to type) "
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

fn draw_nodes(frame: &mut Frame, area: Rect, app: &AppState) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(3), Constraint::Min(6)])
        .split(area);

    let search_border = if app.node_search_active { ACCENT } else { MUTED };
    let search_title = if app.node_search_active {
        " Filter nodes (Esc=done) "
    } else {
        " Filter nodes (press `/` to search) "
    };
    let search = Paragraph::new(app.node_search.as_str()).block(
        Block::default()
            .title(search_title)
            .borders(Borders::ALL)
            .border_style(Style::default().fg(search_border)),
    );
    frame.render_widget(search, rows[0]);

    if app.node_search_active {
        let cx = rows[0].x + 1 + app.node_search.chars().count() as u16;
        frame.set_cursor_position((cx.min(rows[0].right().saturating_sub(2)), rows[0].y + 1));
    }

    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(55), Constraint::Percentage(45)])
        .split(rows[1]);

    let nodes = app.filtered_nodes();
    let items: Vec<ListItem> = nodes
        .iter()
        .map(|c| {
            let kind = contact_kind_label(c.kind);
            let hops = format_hops(c.out_path_len);
            let kind_color = match kind {
                "repeater" => WARN_COLOR,
                "chat" => ACCENT,
                "room" => Color::Magenta,
                "sensor" => OK_COLOR,
                _ => Color::Gray,
            };
            ListItem::new(Line::from(vec![
                Span::styled(format!("{:<9} ", kind), Style::default().fg(kind_color)),
                Span::styled(format!("{:<22} ", c.name), Style::default().fg(Color::White)),
                Span::styled(format!("{:<7} ", hops), Style::default().fg(MUTED)),
                Span::styled(short_key(&c.public_key).to_string(), Style::default().fg(MUTED)),
            ]))
        })
        .collect();

    let mut state = ListState::default();
    if !nodes.is_empty() {
        state.select(Some(app.node_selected.min(nodes.len() - 1)));
    }
    let list = List::new(items)
        .block(
            Block::default()
                .title(format!(" Nodes & Contacts ({}) ", nodes.len()))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(if !app.node_search_active { ACCENT } else { MUTED })),
        )
        .highlight_style(
            Style::default()
                .bg(Color::DarkGray)
                .add_modifier(Modifier::BOLD),
        )
        .highlight_symbol("▸ ");
    frame.render_stateful_widget(list, cols[0], &mut state);

    let details_lines = if let Some(c) = app.selected_node() {
        let mut l = vec![
            Line::from(vec![
                Span::styled("Name:   ", Style::default().fg(MUTED)),
                Span::styled(c.name.clone(), Style::default().add_modifier(Modifier::BOLD)),
            ]),
            Line::from(vec![
                Span::styled("Type:   ", Style::default().fg(MUTED)),
                Span::raw(contact_kind_label(c.kind)),
            ]),
            Line::from(vec![
                Span::styled("Key:    ", Style::default().fg(MUTED)),
                Span::raw(c.public_key.clone()),
            ]),
            Line::from(vec![
                Span::styled("Route:  ", Style::default().fg(MUTED)),
                Span::raw(format_hops(c.out_path_len)),
            ]),
        ];
        if c.lat != 0.0 || c.lon != 0.0 {
            l.push(Line::from(vec![
                Span::styled("Coords: ", Style::default().fg(MUTED)),
                Span::raw(format!("{:.5}, {:.5}", c.lat, c.lon)),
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
        if let Some(st) = app.snapshot.node_stats.get(&c.public_key) {
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                "Node Stats:",
                Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
            )));
            l.push(Line::from(format!(
                "  Battery: {} mV · Uptime: {}s",
                st.stats.battery_mv, st.stats.up_time_secs
            )));
            l.push(Line::from(format!(
                "  RX: {} · TX: {} · Noise: {} dBm · SNR: {:+.1} dB",
                st.stats.packets_recv, st.stats.packets_sent, st.stats.noise_floor, st.stats.last_snr
            )));
        }
        if let Some(tel) = app.snapshot.telemetry.get(&c.public_key) {
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                format!("Telemetry ({} readings):", tel.readings.len()),
                Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
            )));
            for r in tel.readings.iter().take(6) {
                l.push(Line::from(format!("  {}", format_lpp(r))));
            }
        }
        if let Some(nbrs) = app.snapshot.node_neighbours.get(&c.public_key) {
            l.push(Line::raw(""));
            l.push(Line::from(Span::styled(
                format!("Neighbours ({}):", nbrs.len()),
                Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
            )));
            for n in nbrs.iter().take(6) {
                l.push(Line::from(format!(
                    "  {}  SNR {:+.1} dB ({}s ago)",
                    n.prefix_hex, n.snr, n.heard_secs_ago
                )));
            }
        }
        l.push(Line::raw(""));
        l.push(Line::from(Span::styled(
            "Actions: [Enter] Chat  [c] Console  [l] Login  [s] Status  [t] Telemetry  [n] Neighbours  [a] Advert  [r] Refresh",
            Style::default().fg(MUTED),
        )));
        l
    } else {
        vec![Line::from(Span::styled(
            "No contacts available.",
            Style::default().fg(MUTED),
        ))]
    };

    let details = Paragraph::new(details_lines)
        .block(
            Block::default()
                .title(" Node Details ")
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false });
    frame.render_widget(details, cols[1]);
}

fn draw_console(frame: &mut Frame, area: Rect, app: &AppState) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Min(6),    // transcript
            Constraint::Length(3), // suggestions bar
            Constraint::Length(3), // command input
        ])
        .split(area);

    let (target_title, entries) = match &app.console_target {
        ConsoleTarget::OwnRadio => (" Own Radio CLI (press `t` to switch target) ".to_string(), app.snapshot.own_console.as_slice()),
        ConsoleTarget::Node { key_hex, name } => (
            format!(" Remote CLI: {name} ({}) (press `t` for own radio) ", short_key(key_hex)),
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
            "No console commands sent yet. Press `i` or `Enter` to type a command (e.g. `ver`, `clock`, `stats`, `neighbors`).",
            Style::default().fg(MUTED),
        )));
    } else {
        for e in entries {
            let status_color = match e.status.as_str() {
                "ok" | "replied" => OK_COLOR,
                "waiting" => WARN_COLOR,
                _ => ERR_COLOR,
            };
            lines.push(Line::from(vec![
                Span::styled("> ", Style::default().fg(ACCENT).add_modifier(Modifier::BOLD)),
                Span::styled(e.command.clone(), Style::default().add_modifier(Modifier::BOLD)),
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
            .title(" Command Suggestions (meshcore-domain::cli) ")
            .borders(Borders::ALL)
            .border_style(Style::default().fg(MUTED)),
    );
    frame.render_widget(sugg_bar, rows[1]);

    let input_border = if app.console_input_active { ACCENT } else { MUTED };
    let input_title = if app.console_input_active {
        " Command (Enter=run, Tab=complete, Up/Down=history, Esc=back) "
    } else {
        " Command (press `i` or `Enter` to type) "
    };
    let input = Paragraph::new(app.console_input.as_str()).block(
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

fn draw_connect(frame: &mut Frame, area: Rect, app: &AppState) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(60), Constraint::Percentage(40)])
        .split(area);

    let rows = app.connect_rows();
    let items: Vec<ListItem> = rows
        .iter()
        .map(|r| match r {
            ConnectRow::Demo => ListItem::new(Line::from(vec![
                Span::styled("[DEMO]   ", Style::default().fg(Color::Magenta).add_modifier(Modifier::BOLD)),
                Span::raw("Built-in scripted MeshCore radio (no hardware)"),
            ])),
            ConnectRow::Tcp => ListItem::new(Line::from(vec![
                Span::styled("[TCP]    ", Style::default().fg(ACCENT).add_modifier(Modifier::BOLD)),
                Span::raw(format!(
                    "Connect via Wi-Fi/TCP ({}:{})",
                    app.cfg.default_tcp_host, app.cfg.default_tcp_port
                )),
            ])),
            ConnectRow::Serial(p) => ListItem::new(Line::from(vec![
                Span::styled("[SERIAL] ", Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD)),
                Span::raw(format!("{} — {}", p.port_name, p.display_subtitle())),
            ])),
            ConnectRow::Ble(d) => ListItem::new(Line::from(vec![
                Span::styled("[BLE]    ", Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD)),
                Span::raw(format!("{} ({}) {:+} dBm", d.name, d.address, d.rssi)),
            ])),
        })
        .collect();

    let mut state = ListState::default();
    if !rows.is_empty() {
        state.select(Some(app.connect_selected.min(rows.len() - 1)));
    }
    let title = if app.ble_scanning {
        " Transports & Devices (scanning BLE...) "
    } else {
        " Transports & Devices (Enter=connect, p=BLE pair) "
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
        Line::from("  [Enter]  Connect to selected target"),
        Line::from("  [b]      Scan Bluetooth LE radios (5s)"),
        Line::from("  [p]      Pair selected BLE radio (PIN)"),
        Line::from("  [r]      Refresh USB Serial ports"),
        Line::from("  [t]      Enter TCP host:port"),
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

fn draw_logs(frame: &mut Frame, area: Rect, app: &AppState) {
    let lines: Vec<Line> = if app.logs.is_empty() {
        vec![Line::from(Span::styled(
            "No log lines yet.",
            Style::default().fg(MUTED),
        ))]
    } else {
        app.logs
            .iter()
            .map(|l| Line::from(l.as_str()))
            .collect()
    };
    let visible_h = area.height.saturating_sub(2) as usize;
    let max_scroll = lines.len().saturating_sub(visible_h);
    let scroll_y = max_scroll.saturating_sub(app.logs_scroll_from_bottom as usize) as u16;
    let block = Paragraph::new(lines)
        .block(
            Block::default()
                .title(format!(" Transport & Protocol Logs ({}) ", app.logs.len()))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .wrap(Wrap { trim: false })
        .scroll((scroll_y, 0));
    frame.render_widget(block, area);
}

fn draw_footer(frame: &mut Frame, area: Rect, app: &AppState) {
    let hints = match app.tab {
        Tab::Chats => " [1-5] Tabs  [j/k] Select chat  [i/Enter] Compose  [PgUp/PgDn] Scroll  [a] Advert  [?] Help  [q] Quit",
        Tab::Nodes => " [1-5] Tabs  [j/k] Select  [/] Search  [Enter] Chat  [c] Console  [l] Login  [s] Status  [t] Telemetry  [q] Quit",
        Tab::Console => " [1-5] Tabs  [i/Enter] Type cmd  [Tab] Complete  [t] Switch target  [PgUp/PgDn] Scroll  [q] Quit",
        Tab::Connect => " [1-5] Tabs  [j/k] Select  [Enter] Connect  [b] Scan BLE  [p] Pair BLE  [r] Serial  [t] TCP  [d] Disconnect  [q] Quit",
        Tab::Logs => " [1-5] Tabs  [j/k / PgUp/PgDn] Scroll logs  [?] Help  [q] Quit",
    };

    let mut lines = vec![Line::from(Span::styled(hints, Style::default().fg(MUTED)))];
    if let Some(toast) = app.active_toast() {
        lines.push(Line::from(Span::styled(
            format!(" {toast}"),
            Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
        )));
    }
    frame.render_widget(Paragraph::new(lines), area);
}

fn draw_modal(frame: &mut Frame, app: &AppState) {
    let area = centered_rect(62, 11, frame.area());
    frame.render_widget(Clear, area);

    match &app.modal {
        Modal::None => {}
        Modal::TcpInput { value } => {
            let p = Paragraph::new(vec![
                Line::from("Enter host or host:port (default port 5000):"),
                Line::raw(""),
                Line::from(Span::styled(
                    value.as_str(),
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    "[Enter] Connect   [Esc] Cancel",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Connect TCP / Wi-Fi ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            );
            frame.render_widget(p, area);
        }
        Modal::NodeLogin { name, password, .. } => {
            let masked = "*".repeat(password.chars().count());
            let p = Paragraph::new(vec![
                Line::from(format!("Log in to remote node '{name}':")),
                Line::from("Leave blank for guest login."),
                Line::raw(""),
                Line::from(format!("Password: {masked}")),
                Line::raw(""),
                Line::from(Span::styled(
                    "[Enter] Login   [Esc] Cancel",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Remote Node Login ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            );
            frame.render_widget(p, area);
        }
        Modal::BlePin { name, address, pin } => {
            let p = Paragraph::new(vec![
                Line::from(format!("Enter 6-digit PIN shown on {name} ({address}):")),
                Line::raw(""),
                Line::from(Span::styled(
                    pin.as_str(),
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    "[Enter] Submit PIN   [Esc] Cancel pairing",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Bluetooth LE PIN Pairing ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(WARN_COLOR)),
            );
            frame.render_widget(p, area);
        }
        Modal::Help => {
            let help_area = centered_rect(72, 18, frame.area());
            frame.render_widget(Clear, help_area);
            let p = Paragraph::new(vec![
                Line::from(Span::styled("Global shortcuts:", Style::default().fg(ACCENT).add_modifier(Modifier::BOLD))),
                Line::from("  1..5 / Shift+Tab / Tab  Switch tabs (when not typing)"),
                Line::from("  Ctrl+C / q              Quit cleanly (persists session)"),
                Line::from("  ?                       Toggle this help"),
                Line::raw(""),
                Line::from(Span::styled("Chats / Nodes / Console:", Style::default().fg(ACCENT).add_modifier(Modifier::BOLD))),
                Line::from("  j / k or Up / Down      Navigate lists"),
                Line::from("  i / Enter               Start typing message or CLI command"),
                Line::from("  Tab (in Console input)  Accept top command suggestion"),
                Line::from("  a / A                   Send zero-hop / flood advert"),
                Line::raw(""),
                Line::from(Span::styled("Connect tab:", Style::default().fg(ACCENT).add_modifier(Modifier::BOLD))),
                Line::from("  b / r / t               Scan BLE / Refresh Serial / TCP address"),
                Line::from("  p / Enter / d           Pair BLE / Connect / Disconnect"),
                Line::raw(""),
                Line::from(Span::styled("[Esc / ?] Close", Style::default().fg(MUTED))),
            ])
            .block(
                Block::default()
                    .title(" Ommesh TUI Help ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            );
            frame.render_widget(p, help_area);
        }
    }
}

fn centered_rect(percent_x: u16, height: u16, area: Rect) -> Rect {
    let vertical = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Min(0),
            Constraint::Length(height.min(area.height)),
            Constraint::Min(0),
        ])
        .split(area);
    let horizontal = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([
            Constraint::Percentage((100 - percent_x) / 2),
            Constraint::Percentage(percent_x),
            Constraint::Percentage((100 - percent_x) / 2),
        ])
        .split(vertical[1]);
    horizontal[1]
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::CliConfig;
    use ratatui::backend::TestBackend;
    use ratatui::Terminal;

    #[test]
    fn all_tabs_and_modals_render_cleanly() {
        let backend = TestBackend::new(120, 32);
        let mut terminal = Terminal::new(backend).unwrap();
        let mut app = AppState::new(CliConfig::default(), false);
        app.push_log("Connected: MeshCore-demo");

        for &tab in Tab::ALL {
            app.tab = tab;
            terminal.draw(|f| draw(f, &app)).unwrap();
        }

        for modal in [
            Modal::Help,
            Modal::TcpInput { value: "192.168.1.5:5000".into() },
            Modal::NodeLogin {
                key_hex: "aabbccddeeff".into(),
                name: "Hill Repeater".into(),
                password: "secret".into(),
            },
            Modal::BlePin {
                address: "AABBCCDDEEFF".into(),
                name: "MeshCore-42".into(),
                pin: "123456".into(),
            },
        ] {
            app.modal = modal;
            terminal.draw(|f| draw(f, &app)).unwrap();
        }
    }
}

