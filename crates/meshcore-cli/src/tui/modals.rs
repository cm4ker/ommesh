//! Modal overlay renderers for all desktop-parity dialogs, tools, and Command Palette.

use meshcore_transport::serial::{SerialLines, SERIAL_BAUDS};
use ratatui::layout::{Constraint, Direction, Layout};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, Clear, List, ListItem, ListState, Paragraph, Wrap};
use ratatui::Frame;

use crate::cli::{contact_kind_label, format_ts, short_key};
use crate::runtime::now_ms;
use crate::tools::rf::{compute_los_summary, link_radio_from_self, GeoEndpoint, LosVerdict};
use crate::tools::tidy::plan_cleanup;
use crate::tools::uri::{build_channel_uri, classify_channel_access, format_hex_groups, ChannelAccess};
use crate::tui::state::{AppState, Modal, NewChatMode, QUICK_REACTIONS, TUI_TIDY_DAYS};
use crate::tui::ui::{centered_rect, ACCENT, ERR_COLOR, MUTED, OK_COLOR, PIN_COLOR, WARN_COLOR};

pub fn draw_modal(frame: &mut Frame, app: &AppState) {
    match &app.modal {
        Modal::None => {}

        Modal::Help => {
            let area = centered_rect(76, 22, frame.area());
            frame.render_widget(Clear, area);
            let p = Paragraph::new(vec![
                Line::from(Span::styled(
                    "Global Shortcuts:",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
                Line::from("  1..7 / Tab / Shift+Tab  Switch workspace tabs"),
                Line::from("  Ctrl+K                  Open Command Palette (chats, nodes, actions)"),
                Line::from("  a / A                   Send zero-hop / flood advert"),
                Line::from("  ?                       Toggle this help overlay"),
                Line::from("  q / Ctrl+C              Quit cleanly (saves session)"),
                Line::raw(""),
                Line::from(Span::styled(
                    "Chats (1) & Mesh (2):",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
                Line::from("  Chats: [/] search, [p] pin, [n] new chat/ch, [c] ch info, [[/]] pick msg"),
                Line::from("         [d] details, [e] react, [R] retry, [f] flood, [x/X] delete/clear"),
                Line::from("  Mesh:  [F] role, [S] sort, [H] silent, [v] subview, [w/W] WhoHears, [T] Tidy"),
                Line::from("         [p/P/D/z/u] route tools, [k] fav, [m] rename, [g] share, [K] LOS"),
                Line::raw(""),
                Line::from(Span::styled(
                    "Console (3), Radio (4), Air (5), Connect (6):",
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
                Line::from("  Console: [Tab] complete, [↑/↓] history, [t] own/node, [C] clear"),
                Line::from("  Radio:   [j/k] menu, [←/→] adjust, [Enter] edit/run, [r] refresh"),
                Line::from("  Air:     [v] packets/frames, [f] record frames, [r] refresh"),
                Line::from("  Connect: [b] BLE scan, [p] pair, [S] serial opts, [J] journal, [A] auto"),
                Line::raw(""),
                Line::from(Span::styled(
                    "Press Esc, Enter, or ? to close.",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Ommesh TUI Help ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            )
            .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::CommandPalette { query, selected } => {
            let area = centered_rect(74, 20, frame.area());
            frame.render_widget(Clear, area);
            let outer = Block::default()
                .title(" Command Palette (Ctrl+K) · Enter=run · Esc=close ")
                .borders(Borders::ALL)
                .border_style(Style::default().fg(ACCENT));
            let inner = outer.inner(area);
            frame.render_widget(outer, area);

            let chunks = Layout::default()
                .direction(Direction::Vertical)
                .constraints([Constraint::Length(3), Constraint::Min(3)])
                .split(inner);

            let input = Paragraph::new(query.as_str()).block(
                Block::default()
                    .title(" Search chats, nodes, tabs, actions ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(WARN_COLOR)),
            );
            frame.render_widget(input, chunks[0]);
            let cx = chunks[0].x + 1 + query.chars().count() as u16;
            frame.set_cursor_position((cx.min(chunks[0].right().saturating_sub(2)), chunks[0].y + 1));

            let entries = app.palette_entries(query);
            let items: Vec<ListItem> = if entries.is_empty() {
                vec![ListItem::new(Line::from(Span::styled(
                    "No matching items.",
                    Style::default().fg(MUTED),
                )))]
            } else {
                entries
                    .iter()
                    .map(|e| {
                        let cat_color = match e.category {
                            "Action" => WARN_COLOR,
                            "Tab" => PIN_COLOR,
                            "Chat" => ACCENT,
                            _ => OK_COLOR,
                        };
                        ListItem::new(Line::from(vec![
                            Span::styled(
                                format!("[{:<6}] ", e.category),
                                Style::default().fg(cat_color).add_modifier(Modifier::BOLD),
                            ),
                            Span::styled(e.label.clone(), Style::default().fg(Color::White)),
                            Span::styled(format!("  {}", e.detail), Style::default().fg(MUTED)),
                        ]))
                    })
                    .collect()
            };
            let mut st = ListState::default();
            if !entries.is_empty() {
                st.select(Some((*selected).min(entries.len() - 1)));
            }
            let list = List::new(items)
                .highlight_style(
                    Style::default()
                        .bg(Color::DarkGray)
                        .add_modifier(Modifier::BOLD),
                )
                .highlight_symbol("▸ ");
            frame.render_stateful_widget(list, chunks[1], &mut st);
        }

        Modal::TcpInput { value } => {
            let area = centered_rect(60, 10, frame.area());
            frame.render_widget(Clear, area);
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

        Modal::NodeLogin {
            name,
            password,
            relearn_flood,
            ..
        } => {
            let area = centered_rect(64, 12, frame.area());
            frame.render_widget(Clear, area);
            let masked = "*".repeat(password.chars().count());
            let p = Paragraph::new(vec![
                Line::from(format!("Log in to remote node '{name}':")),
                Line::from("Leave password blank for guest login."),
                Line::raw(""),
                Line::from(format!("Password: {masked}")),
                Line::from(vec![
                    Span::raw("Flood relearn return path: "),
                    Span::styled(
                        if *relearn_flood { "[X] ON (Tab toggle)" } else { "[ ] OFF (Tab toggle)" },
                        Style::default().fg(if *relearn_flood { WARN_COLOR } else { MUTED }),
                    ),
                ]),
                Line::raw(""),
                Line::from(Span::styled(
                    "[Enter] Login   [Tab] Toggle Flood Relearn   [Esc] Cancel",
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
            let area = centered_rect(62, 10, frame.area());
            frame.render_widget(Clear, area);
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

        Modal::SerialSettings {
            port_name,
            baud_idx,
            custom_baud,
            editing_custom,
            lines_idx,
            field,
            error,
        } => {
            let area = centered_rect(68, 15, frame.area());
            frame.render_widget(Clear, area);
            let baud_val = SERIAL_BAUDS[(*baud_idx).min(SERIAL_BAUDS.len() - 1)];
            let lines_val = SerialLines::ALL[(*lines_idx).min(SerialLines::ALL.len() - 1)];

            let mut lines = vec![
                Line::from(format!("Port: {port_name}")),
                Line::raw(""),
                Line::from(vec![
                    Span::styled(
                        if *field == 0 { "▸ " } else { "  " },
                        Style::default().fg(ACCENT),
                    ),
                    Span::raw(format!("Preset Baud:   ◀ {baud_val} ▶")),
                ]),
                Line::from(vec![
                    Span::styled(
                        if *field == 1 { "▸ " } else { "  " },
                        Style::default().fg(ACCENT),
                    ),
                    Span::raw(format!(
                        "Custom Baud:   {}{}",
                        if custom_baud.is_empty() {
                            "(none — press e/Enter to type)"
                        } else {
                            custom_baud.as_str()
                        },
                        if *editing_custom { " [EDITING]" } else { "" }
                    )),
                ]),
                Line::from(vec![
                    Span::styled(
                        if *field == 2 { "▸ " } else { "  " },
                        Style::default().fg(ACCENT),
                    ),
                    Span::raw(format!("DTR / RTS:     ◀ {} ▶", lines_val.label())),
                ]),
                Line::raw(""),
                Line::from(Span::styled(
                    "Note: 1200 baud is rejected (USB bootloader reset).",
                    Style::default().fg(MUTED),
                )),
            ];
            if let Some(err) = error {
                lines.push(Line::from(Span::styled(
                    format!("Error: {err}"),
                    Style::default().fg(ERR_COLOR),
                )));
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[↑/↓/Tab] Field  [←/→] Change  [r] Reset Default  [Enter] Save  [Esc] Cancel",
                Style::default().fg(MUTED),
            )));

            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(" Serial Port Settings ")
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(ACCENT)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::PortJournal {
            port_name,
            options,
            input,
            input_active,
            dtr,
            rts,
            lines,
            scroll_from_bottom,
            filter,
            editing_filter,
            status,
        } => {
            let area = centered_rect(
                frame.area().width.saturating_sub(4).min(104),
                frame.area().height.saturating_sub(4).min(28),
                frame.area(),
            );
            frame.render_widget(Clear, area);
            let outer = Block::default()
                .title(format!(
                    " Port Journal: {port_name} @ {} baud (DTR:{} RTS:{}) ",
                    options.baud,
                    if *dtr { "ON" } else { "off" },
                    if *rts { "ON" } else { "off" },
                ))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(OK_COLOR));
            let inner = outer.inner(area);
            frame.render_widget(outer, area);

            let chunks = Layout::default()
                .direction(Direction::Vertical)
                .constraints([
                    Constraint::Length(1),
                    Constraint::Min(4),
                    Constraint::Length(3),
                    Constraint::Length(1),
                ])
                .split(inner);

            let filter_note = if *editing_filter {
                format!("Filter [EDITING]: {filter}_")
            } else if !filter.is_empty() {
                format!("Filter: {filter}  |  {status}")
            } else {
                status.clone()
            };
            frame.render_widget(
                Paragraph::new(Line::from(Span::styled(
                    filter_note,
                    Style::default().fg(WARN_COLOR),
                ))),
                chunks[0],
            );

            let q = filter.to_lowercase();
            let filtered_lines: Vec<Line> = lines
                .iter()
                .filter(|l| q.is_empty() || l.to_lowercase().contains(&q))
                .map(|l| Line::from(l.as_str()))
                .collect();
            let vis = chunks[1].height as usize;
            let max_s = filtered_lines.len().saturating_sub(vis);
            let scroll = max_s.saturating_sub(*scroll_from_bottom as usize) as u16;
            let log_view = Paragraph::new(if filtered_lines.is_empty() {
                vec![Line::from(Span::styled(
                    "Waiting for serial output... Press `p` to probe radio or `i` to send text.",
                    Style::default().fg(MUTED),
                ))]
            } else {
                filtered_lines
            })
            .wrap(Wrap { trim: false })
            .scroll((scroll, 0));
            frame.render_widget(log_view, chunks[1]);

            let input_title = if *input_active {
                " Send raw text + CRLF (Enter=send, Esc=back) "
            } else {
                " Raw Input (press `i` or Enter to type) "
            };
            let input_box = Paragraph::new(input.as_str()).block(
                Block::default()
                    .title(input_title)
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(if *input_active { ACCENT } else { MUTED })),
            );
            frame.render_widget(input_box, chunks[2]);

            frame.render_widget(
                Paragraph::new(Line::from(Span::styled(
                    " [i] Send  [/] Filter  [d] DTR  [r] RTS  [p] Probe  [R] Restart  [s] Save  [c] Clear  [Esc] Close",
                    Style::default().fg(MUTED),
                ))),
                chunks[3],
            );
        }

        Modal::MessageDetails {
            conversation,
            message_id,
        } => {
            let area = centered_rect(74, 20, frame.area());
            frame.render_widget(Clear, area);
            let mut lines = Vec::new();
            if let Some(m) = app.find_message(conversation, message_id) {
                lines.push(Line::from(vec![
                    Span::styled("ID:        ", Style::default().fg(MUTED)),
                    Span::raw(m.id.clone()),
                ]));
                lines.push(Line::from(vec![
                    Span::styled("Time:      ", Style::default().fg(MUTED)),
                    Span::raw(format_ts(m.timestamp)),
                    Span::styled("  Status: ", Style::default().fg(MUTED)),
                    Span::styled(
                        format!("{:?}", m.status),
                        Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                    ),
                ]));
                lines.push(Line::from(vec![
                    Span::styled("Flood:     ", Style::default().fg(MUTED)),
                    Span::raw(if m.flood { "Yes (flood)" } else { "No (direct route)" }),
                    Span::styled("  Attempts: ", Style::default().fg(MUTED)),
                    Span::raw(format!("{}/{}", m.attempt, m.max_attempts.max(1))),
                    Span::styled("  RTT: ", Style::default().fg(MUTED)),
                    Span::raw(
                        m.round_trip_ms
                            .map(|ms| format!("{ms} ms"))
                            .unwrap_or_else(|| "—".into()),
                    ),
                ]));
                lines.push(Line::from(vec![
                    Span::styled("Signal:    ", Style::default().fg(MUTED)),
                    Span::raw(format!(
                        "SNR {}  Hops {}",
                        m.snr
                            .map(|s| format!("{s:+.1} dB"))
                            .unwrap_or_else(|| "—".into()),
                        m.hops
                            .map(|h| h.to_string())
                            .unwrap_or_else(|| "—".into())
                    )),
                ]));
                if let Some(route_hex) = &m.route_hex {
                    let resolved: Vec<String> = route_hex
                        .split_whitespace()
                        .map(|h| app.resolve_hash_label(h, None))
                        .collect();
                    lines.push(Line::from(vec![
                        Span::styled("Route:     ", Style::default().fg(MUTED)),
                        Span::raw(if resolved.is_empty() {
                            "direct".into()
                        } else {
                            resolved.join(" -> ")
                        }),
                    ]));
                }
                if let Some(err) = &m.error {
                    lines.push(Line::from(Span::styled(
                        format!("Error:     {err}"),
                        Style::default().fg(ERR_COLOR),
                    )));
                }
                lines.push(Line::raw(""));
                lines.push(Line::from(Span::styled(
                    format!("Echoes ({}):", m.echoes.len()),
                    Style::default().fg(OK_COLOR).add_modifier(Modifier::BOLD),
                )));
                if m.echoes.is_empty() {
                    lines.push(Line::from(Span::styled("  (none)", Style::default().fg(MUTED))));
                } else {
                    for (i, e) in m.echoes.iter().take(5).enumerate() {
                        let path_names: Vec<String> = e
                            .path
                            .iter()
                            .map(|h| app.resolve_hash_label(h, None))
                            .collect();
                        lines.push(Line::from(format!(
                            "  #{} SNR {:+.1} dB · {}h · {}",
                            i + 1,
                            e.snr,
                            e.hops,
                            if path_names.is_empty() {
                                e.path_hex.clone()
                            } else {
                                path_names.join(" -> ")
                            }
                        )));
                    }
                }
                if !m.reactions.is_empty() {
                    lines.push(Line::raw(""));
                    let rx: Vec<String> = m
                        .reactions
                        .iter()
                        .map(|r| format!("{} ({})", r.emoji, r.by))
                        .collect();
                    lines.push(Line::from(format!("Reactions: {}", rx.join(", "))));
                }
            } else {
                lines.push(Line::from("Message not found."));
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[r] Retry  [F] Flood Retry  [e] React  [Esc] Close",
                Style::default().fg(MUTED),
            )));
            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(" Message Details ")
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(ACCENT)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::ReactionPicker { selected, .. } => {
            let area = centered_rect(54, 9, frame.area());
            frame.render_widget(Clear, area);
            let mut spans = vec![Span::raw("  ")];
            for (idx, emoji) in QUICK_REACTIONS.iter().enumerate() {
                let style = if idx == *selected {
                    Style::default()
                        .fg(Color::Black)
                        .bg(ACCENT)
                        .add_modifier(Modifier::BOLD)
                } else {
                    Style::default().fg(Color::White)
                };
                spans.push(Span::styled(format!(" {}:{emoji} ", idx + 1), style));
                spans.push(Span::raw(" "));
            }
            let p = Paragraph::new(vec![
                Line::from("Pick a reaction to send:"),
                Line::raw(""),
                Line::from(spans),
                Line::raw(""),
                Line::from(Span::styled(
                    "[←/→] Move  [1-6 / Enter] Send  [Esc] Cancel",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Quick Reaction ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(WARN_COLOR)),
            );
            frame.render_widget(p, area);
        }

        Modal::NewChat {
            mode,
            field,
            input1,
            input2,
            error,
        } => {
            let area = centered_rect(72, 16, frame.area());
            frame.render_widget(Clear, area);

            let modes = [
                NewChatMode::PasteShare,
                NewChatMode::HashtagChannel,
                NewChatMode::PrivateChannel,
            ];
            let mode_spans: Vec<Span> = modes
                .iter()
                .flat_map(|&m| {
                    let st = if m == *mode {
                        Style::default()
                            .fg(Color::Black)
                            .bg(ACCENT)
                            .add_modifier(Modifier::BOLD)
                    } else {
                        Style::default().fg(MUTED)
                    };
                    vec![Span::styled(format!(" {} ", m.label()), st), Span::raw(" ")]
                })
                .collect();

            let (lbl1, lbl2) = match mode {
                NewChatMode::PasteShare => (
                    "Key or meshcore:// URI:",
                    Some("Optional Display Name:"),
                ),
                NewChatMode::HashtagChannel => ("#Hashtag Channel Name:", None),
                NewChatMode::PrivateChannel => (
                    "Private Channel Name:",
                    Some("32-hex Secret (blank=auto, Ctrl+G=gen):"),
                ),
            };

            let mut lines = vec![
                Line::from(mode_spans),
                Line::raw(""),
                Line::from(Span::styled(
                    format!("{} {lbl1}", if *field == 0 { "▸" } else { " " }),
                    Style::default().fg(if *field == 0 { ACCENT } else { Color::White }),
                )),
                Line::from(format!("  {input1}")),
            ];
            if let Some(l2) = lbl2 {
                lines.push(Line::raw(""));
                lines.push(Line::from(Span::styled(
                    format!("{} {l2}", if *field == 1 { "▸" } else { " " }),
                    Style::default().fg(if *field == 1 { ACCENT } else { Color::White }),
                )));
                lines.push(Line::from(format!("  {input2}")));
            }
            if let Some(err) = error {
                lines.push(Line::raw(""));
                lines.push(Line::from(Span::styled(
                    format!("Error: {err}"),
                    Style::default().fg(ERR_COLOR),
                )));
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[←/→] Mode  [Tab] Field  [Enter] Create/Join  [Esc] Cancel",
                Style::default().fg(MUTED),
            )));

            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(" New Chat / Join Channel ")
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(ACCENT)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::ChannelInfo {
            index,
            name,
            secret,
            region,
            editing_region,
        } => {
            let area = centered_rect(74, 15, frame.area());
            frame.render_widget(Clear, area);
            let access = match classify_channel_access(name, secret) {
                ChannelAccess::Public => "Public (#hashtag / default)",
                ChannelAccess::Private => "Private (secret key)",
            };
            let uri = build_channel_uri(name, secret).unwrap_or_else(|_| "—".into());
            let lines = vec![
                Line::from(format!("Slot:   [{index}] {name}")),
                Line::from(format!("Access: {access}")),
                Line::from(format!("Secret: {}", format_hex_groups(secret, 4))),
                Line::from(format!("URI:    {uri}")),
                Line::raw(""),
                Line::from(vec![
                    Span::styled("Region: ", Style::default().fg(MUTED)),
                    Span::styled(
                        if region.is_empty() {
                            "(none / global)".to_string()
                        } else {
                            region.clone()
                        },
                        Style::default().fg(if *editing_region { WARN_COLOR } else { ACCENT }),
                    ),
                    Span::raw(if *editing_region { "  [EDITING — Enter=save]" } else { "" }),
                ]),
                Line::raw(""),
                Line::from(Span::styled(
                    "[r/Enter] Edit Region  [x] Clear Region  [d] Delete Channel  [Esc] Close",
                    Style::default().fg(MUTED),
                )),
            ];
            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(format!(" Channel Info: [{index}] {name} "))
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(ACCENT)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::WhoHears {
            selected,
            survey_active,
        } => {
            let area = centered_rect(78, 20, frame.area());
            frame.render_widget(Clear, area);
            let outer = Block::default()
                .title(format!(
                    " Who Hears Me? ({}) · {} ",
                    app.snapshot.discovered_nodes.len(),
                    if app.snapshot.who_hears.listening {
                        "LISTENING..."
                    } else if *survey_active {
                        "SURVEY"
                    } else {
                        "IDLE"
                    }
                ))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(OK_COLOR));
            let inner = outer.inner(area);
            frame.render_widget(outer, area);

            let chunks = Layout::default()
                .direction(Direction::Vertical)
                .constraints([Constraint::Min(4), Constraint::Length(2)])
                .split(inner);

            let items: Vec<ListItem> = if app.snapshot.discovered_nodes.is_empty() {
                vec![ListItem::new(Line::from(Span::styled(
                    "Listening for responding nodes... Press `r` to re-probe or `W` for Survey Ask.",
                    Style::default().fg(MUTED),
                )))]
            } else {
                app.snapshot
                    .discovered_nodes
                    .iter()
                    .map(|hit| {
                        let name = app
                            .contact_name_by_key(&hit.key_hex)
                            .unwrap_or_else(|| short_key(&hit.key_hex));
                        let kind = contact_kind_label(hit.node_type);
                        ListItem::new(Line::from(vec![
                            Span::styled(format!("{:<20} ", name), Style::default().fg(Color::White)),
                            Span::styled(format!("{:<9} ", kind), Style::default().fg(ACCENT)),
                            Span::raw(format!(
                                "SNR in:{:+5.1} out:{:+5.1} dB  RSSI:{:>4} dBm",
                                hit.snr_in, hit.snr_out, hit.rssi
                            )),
                        ]))
                    })
                    .collect()
            };

            let mut st = ListState::default();
            if !app.snapshot.discovered_nodes.is_empty() {
                st.select(Some((*selected).min(app.snapshot.discovered_nodes.len() - 1)));
            }
            let list = List::new(items)
                .highlight_style(Style::default().bg(Color::DarkGray).add_modifier(Modifier::BOLD))
                .highlight_symbol("▸ ");
            frame.render_stateful_widget(list, chunks[0], &mut st);

            let err_note = app
                .snapshot
                .who_hears
                .error
                .as_deref()
                .unwrap_or("[r] Re-probe Discover  [W] Survey Ask  [j/k] Navigate  [Esc] Stop & Close");
            frame.render_widget(
                Paragraph::new(Line::from(Span::styled(err_note, Style::default().fg(MUTED)))),
                chunks[1],
            );
        }

        Modal::Tidy {
            days_idx,
            selected,
            view_removed,
        } => {
            let area = centered_rect(78, 22, frame.area());
            frame.render_widget(Clear, area);
            let days = TUI_TIDY_DAYS[(*days_idx).min(TUI_TIDY_DAYS.len() - 1)];
            let report = plan_cleanup(&app.snapshot, &[], days, now_ms(), false);
            let mem_str = report
                .memory
                .map(|m| format!("{}/{} ({:.0}%)", m.used, m.max, m.ratio * 100.0))
                .unwrap_or_else(|| format!("{} contacts", report.total_saved_contacts));

            let outer = Block::default()
                .title(format!(
                    " Memory Tidy ({mem_str}) · Threshold: ◀ {days}d ▶ · {} ",
                    if *view_removed {
                        format!("Removed ({})", app.snapshot.removed_contacts.len())
                    } else {
                        format!(
                            "Stale ({} removable / {} kept)",
                            report.removable.len(),
                            report.protected.len()
                        )
                    }
                ))
                .borders(Borders::ALL)
                .border_style(Style::default().fg(WARN_COLOR));
            let inner = outer.inner(area);
            frame.render_widget(outer, area);

            let chunks = Layout::default()
                .direction(Direction::Vertical)
                .constraints([Constraint::Min(4), Constraint::Length(2)])
                .split(inner);

            let items: Vec<ListItem> = if *view_removed {
                if app.snapshot.removed_contacts.is_empty() {
                    vec![ListItem::new(Line::from(Span::styled(
                        "No removed contacts available to restore.",
                        Style::default().fg(MUTED),
                    )))]
                } else {
                    app.snapshot
                        .removed_contacts
                        .values()
                        .map(|r| {
                            ListItem::new(Line::from(format!(
                                "{:<22} {:<9} removed by {} ({})",
                                r.contact.name,
                                contact_kind_label(r.contact.kind),
                                r.by,
                                short_key(&r.contact.public_key)
                            )))
                        })
                        .collect()
                }
            } else if report.removable.is_empty() {
                vec![ListItem::new(Line::from(Span::styled(
                    format!(
                        "No removable contacts silent >= {days}d ({} protected).",
                        report.protected.len()
                    ),
                    Style::default().fg(OK_COLOR),
                )))]
            } else {
                report
                    .removable
                    .iter()
                    .map(|c| {
                        ListItem::new(Line::from(vec![
                            Span::styled(format!("{:<22} ", c.name), Style::default().fg(Color::White)),
                            Span::styled(format!("{:<9} ", c.kind_label), Style::default().fg(ACCENT)),
                            Span::styled(format!("{:<7} ", c.age_label), Style::default().fg(WARN_COLOR)),
                            Span::styled(c.reason.clone(), Style::default().fg(MUTED)),
                        ]))
                    })
                    .collect()
            };

            let list_len = if *view_removed {
                app.snapshot.removed_contacts.len()
            } else {
                report.removable.len()
            };
            let mut st = ListState::default();
            if list_len > 0 {
                st.select(Some((*selected).min(list_len - 1)));
            }
            let list = List::new(items)
                .highlight_style(Style::default().bg(Color::DarkGray).add_modifier(Modifier::BOLD))
                .highlight_symbol("▸ ");
            frame.render_stateful_widget(list, chunks[0], &mut st);

            let hint = if *view_removed {
                "[Enter] Restore  [d] Forget  [Tab/r] Back to Stale  [Esc] Close"
            } else {
                "[←/→] Days (7/14/30/60/90)  [Enter/x] Remove  [A] Remove All  [Tab/r] Removed  [Esc] Close"
            };
            frame.render_widget(
                Paragraph::new(Line::from(Span::styled(hint, Style::default().fg(MUTED)))),
                chunks[1],
            );
        }

        Modal::Los {
            target_name,
            from_lat,
            from_lon,
            to_lat,
            to_lon,
            from_h_m,
            to_h_m,
            freq_mhz,
            focus_from_h,
            ..
        } => {
            let area = centered_rect(76, 18, frame.area());
            frame.render_widget(Clear, area);
            let mut lines = vec![
                Line::from(vec![
                    Span::styled("Antenna Heights:  ", Style::default().fg(MUTED)),
                    Span::styled(
                        format!("Own: {:.0}m", from_h_m),
                        if *focus_from_h {
                            Style::default().fg(ACCENT).add_modifier(Modifier::BOLD)
                        } else {
                            Style::default()
                        },
                    ),
                    Span::raw("   "),
                    Span::styled(
                        format!("{target_name}: {:.0}m", to_h_m),
                        if !*focus_from_h {
                            Style::default().fg(ACCENT).add_modifier(Modifier::BOLD)
                        } else {
                            Style::default()
                        },
                    ),
                ]),
                Line::raw(""),
            ];

            let missing_from = from_lat.abs() <= 1e-5 && from_lon.abs() <= 1e-5;
            let missing_to = to_lat.abs() <= 1e-5 && to_lon.abs() <= 1e-5;
            if missing_from || missing_to {
                lines.push(Line::from(Span::styled(
                    "Coordinates missing for LOS calculation:",
                    Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
                )));
                if missing_from {
                    lines.push(Line::from("  • Own radio lat/lon is 0, 0 (set in [4:Radio] -> Location)"));
                }
                if missing_to {
                    lines.push(Line::from(format!(
                        "  • Node '{target_name}' has no advertised coordinates"
                    )));
                }
            } else {
                let radio = app.snapshot.self_info.as_ref().map(link_radio_from_self);
                match compute_los_summary(
                    GeoEndpoint::new(*from_lat, *from_lon, *from_h_m),
                    GeoEndpoint::new(*to_lat, *to_lon, *to_h_m),
                    *freq_mhz,
                    radio,
                    None,
                ) {
                    Ok(sum) => {
                        let v_color = match sum.verdict {
                            LosVerdict::Clear => OK_COLOR,
                            LosVerdict::Grazed => WARN_COLOR,
                            LosVerdict::Blocked => ERR_COLOR,
                        };
                        for rep_line in sum.format_report().lines() {
                            let st = if rep_line.starts_with("Clearance:") {
                                Style::default().fg(v_color).add_modifier(Modifier::BOLD)
                            } else {
                                Style::default()
                            };
                            lines.push(Line::from(Span::styled(rep_line.to_string(), st)));
                        }
                    }
                    Err(err) => {
                        lines.push(Line::from(Span::styled(
                            format!("LOS error: {err}"),
                            Style::default().fg(ERR_COLOR),
                        )));
                    }
                }
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[Tab] Switch Own/Target Height  [←/→ or -/+] Adjust Height (±2m)  [Esc] Close",
                Style::default().fg(MUTED),
            )));
            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(format!(" Line-of-Sight: Self → {target_name} "))
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(ACCENT)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::RenameContact {
            current_name,
            value,
            error,
            ..
        } => {
            let area = centered_rect(60, 11, frame.area());
            frame.render_widget(Clear, area);
            let mut lines = vec![
                Line::from(format!("Rename contact '{current_name}':")),
                Line::raw(""),
                Line::from(Span::styled(
                    value.as_str(),
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
            ];
            if let Some(err) = error {
                lines.push(Line::raw(""));
                lines.push(Line::from(Span::styled(
                    format!("Error: {err}"),
                    Style::default().fg(ERR_COLOR),
                )));
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[Enter] Save   [Esc] Cancel",
                Style::default().fg(MUTED),
            )));
            let p = Paragraph::new(lines).block(
                Block::default()
                    .title(" Rename Contact ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            );
            frame.render_widget(p, area);
        }

        Modal::ShareContact { name, uri, .. } => {
            let area = centered_rect(76, 12, frame.area());
            frame.render_widget(Clear, area);
            let p = Paragraph::new(vec![
                Line::from(format!("Share contact '{name}':")),
                Line::raw(""),
                Line::from(Span::styled(
                    uri.as_str(),
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    "[b / Enter] Broadcast contact card on air   [Esc] Close",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Share Contact URI ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            )
            .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::RadioEdit {
            title,
            hint,
            labels,
            inputs,
            field,
            error,
            ..
        } => {
            let h = (labels.len() as u16 * 2 + 8).min(20);
            let area = centered_rect(72, h, frame.area());
            frame.render_widget(Clear, area);
            let mut lines = vec![Line::from(Span::styled(
                hint.as_str(),
                Style::default().fg(MUTED),
            ))];
            lines.push(Line::raw(""));
            for (idx, lbl) in labels.iter().enumerate() {
                let val = inputs.get(idx).map(String::as_str).unwrap_or("");
                let active = idx == *field;
                let shown = if lbl.to_lowercase().contains("password") {
                    "*".repeat(val.chars().count())
                } else {
                    val.to_string()
                };
                lines.push(Line::from(vec![
                    Span::styled(
                        if active { "▸ " } else { "  " },
                        Style::default().fg(ACCENT),
                    ),
                    Span::styled(
                        format!("{lbl}: "),
                        Style::default().fg(if active { ACCENT } else { Color::White }),
                    ),
                    Span::styled(
                        shown,
                        Style::default().add_modifier(if active {
                            Modifier::BOLD
                        } else {
                            Modifier::empty()
                        }),
                    ),
                ]));
            }
            if let Some(err) = error {
                lines.push(Line::raw(""));
                lines.push(Line::from(Span::styled(
                    format!("Error: {err}"),
                    Style::default().fg(ERR_COLOR),
                )));
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[Tab/↑/↓] Next field  [Enter] Apply  [Esc] Cancel",
                Style::default().fg(MUTED),
            )));
            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(format!(" {title} "))
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(ACCENT)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::BackupRestorePreview { path, preview, .. } => {
            let area = centered_rect(78, 20, frame.area());
            frame.render_widget(Clear, area);
            let mut lines = vec![
                Line::from(Span::styled(
                    format!("File: {path}"),
                    Style::default().fg(MUTED),
                )),
                Line::raw(""),
            ];
            for rline in preview.format_report().lines() {
                lines.push(Line::from(rline.to_string()));
            }
            lines.push(Line::raw(""));
            lines.push(Line::from(Span::styled(
                "[y / Enter] Apply Backup Restore   [n / Esc] Cancel",
                Style::default().fg(WARN_COLOR).add_modifier(Modifier::BOLD),
            )));
            let p = Paragraph::new(lines)
                .block(
                    Block::default()
                        .title(" Backup Restore Preview ")
                        .borders(Borders::ALL)
                        .border_style(Style::default().fg(WARN_COLOR)),
                )
                .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::PrivateKeyView { revealed } => {
            let area = centered_rect(76, 12, frame.area());
            frame.render_widget(Clear, area);
            let key_line = match &app.snapshot.exported_private_key {
                Some(k) if *revealed => format_hex_groups(k, 8),
                Some(k) => format!("{}...  (masked — press `v` to reveal)", &k[..k.len().min(8)]),
                None => "Requesting private key from radio...".into(),
            };
            let p = Paragraph::new(vec![
                Line::from(Span::styled(
                    "WARNING: Never share your radio's 64-byte private key!",
                    Style::default().fg(ERR_COLOR).add_modifier(Modifier::BOLD),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    key_line,
                    Style::default().fg(if *revealed { WARN_COLOR } else { MUTED }),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    "[v] Toggle Reveal/Mask   [Esc / Enter] Close",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Exported Private Key ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ERR_COLOR)),
            )
            .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::OwnUriView { uri } => {
            let area = centered_rect(76, 11, frame.area());
            frame.render_widget(Clear, area);
            let p = Paragraph::new(vec![
                Line::from("Share this URI so others can add your radio:"),
                Line::raw(""),
                Line::from(Span::styled(
                    uri.as_str(),
                    Style::default().fg(ACCENT).add_modifier(Modifier::BOLD),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    "[Esc / Enter] Close",
                    Style::default().fg(MUTED),
                )),
            ])
            .block(
                Block::default()
                    .title(" Own meshcore:// Share URI ")
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(ACCENT)),
            )
            .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }

        Modal::Confirm {
            title,
            message,
            danger,
            ..
        } => {
            let area = centered_rect(66, 10, frame.area());
            frame.render_widget(Clear, area);
            let border = if *danger { ERR_COLOR } else { WARN_COLOR };
            let p = Paragraph::new(vec![
                Line::raw(""),
                Line::from(Span::styled(
                    message.as_str(),
                    Style::default()
                        .fg(Color::White)
                        .add_modifier(Modifier::BOLD),
                )),
                Line::raw(""),
                Line::from(Span::styled(
                    "[y / Enter] Confirm   [n / Esc] Cancel",
                    Style::default().fg(border).add_modifier(Modifier::BOLD),
                )),
            ])
            .block(
                Block::default()
                    .title(format!(" {title} "))
                    .borders(Borders::ALL)
                    .border_style(Style::default().fg(border)),
            )
            .wrap(Wrap { trim: false });
            frame.render_widget(p, area);
        }
    }
}
