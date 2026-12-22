//! Top-level Ratatui layout: header, 7-tab bar, footer, and dispatch to views & modals.

use meshcore_domain::presets::preset_label;
use meshcore_protocol::packet::{
    PAYLOAD_TYPE_ACK, PAYLOAD_TYPE_ADVERT, PAYLOAD_TYPE_ANON_REQ, PAYLOAD_TYPE_CONTROL,
    PAYLOAD_TYPE_GROUP_DATA, PAYLOAD_TYPE_GROUP_TEXT, PAYLOAD_TYPE_MULTIPART, PAYLOAD_TYPE_PATH,
    PAYLOAD_TYPE_RAW_CUSTOM, PAYLOAD_TYPE_REQ, PAYLOAD_TYPE_RESPONSE, PAYLOAD_TYPE_TRACE,
    PAYLOAD_TYPE_TXT_MSG,
};
use meshcore_session::SessionStatus;
use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, Paragraph, Tabs};
use ratatui::Frame;

use crate::tui::modals;
use crate::tui::state::{AppState, Modal, Tab};
use crate::tui::views;

pub const ACCENT: Color = Color::Cyan;
pub const OK_COLOR: Color = Color::Green;
pub const WARN_COLOR: Color = Color::Yellow;
pub const ERR_COLOR: Color = Color::Red;
pub const MUTED: Color = Color::DarkGray;
pub const PIN_COLOR: Color = Color::Magenta;

pub fn draw(frame: &mut Frame, app: &AppState) {
    let chunks = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Length(4), // 1-line status bar + 3-line 7-tab bar
            Constraint::Min(8),    // active tab body
            Constraint::Length(2), // footer hints + toast
        ])
        .split(frame.area());

    draw_header(frame, chunks[0], app);

    match app.tab {
        Tab::Chats => views::draw_chats(frame, chunks[1], app),
        Tab::Mesh => views::draw_mesh(frame, chunks[1], app),
        Tab::Console => views::draw_console(frame, chunks[1], app),
        Tab::Radio => views::draw_radio(frame, chunks[1], app),
        Tab::Air => views::draw_air(frame, chunks[1], app),
        Tab::Connect => views::draw_connect(frame, chunks[1], app),
        Tab::Logs => views::draw_logs(frame, chunks[1], app),
    }

    draw_footer(frame, chunks[2], app);

    if !matches!(app.modal, Modal::None) {
        modals::draw_modal(frame, app);
    }
}

fn draw_header(frame: &mut Frame, area: Rect, app: &AppState) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(1), Constraint::Length(3)])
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

    let mut status_spans = vec![
        Span::styled(
            " OMMESH ",
            Style::default()
                .fg(Color::Black)
                .bg(ACCENT)
                .add_modifier(Modifier::BOLD),
        ),
        Span::raw(" "),
        Span::styled(
            format!("{dot} {status_text}"),
            Style::default().fg(dot_color).add_modifier(Modifier::BOLD),
        ),
        Span::raw("  "),
    ];

    if let Some(si) = &app.snapshot.self_info {
        let rf = preset_label(
            si.frequency_khz,
            si.bandwidth_hz,
            si.spreading_factor,
            si.coding_rate,
            false,
        );
        status_spans.push(Span::styled(
            si.name.clone(),
            Style::default()
                .fg(Color::White)
                .add_modifier(Modifier::BOLD),
        ));
        status_spans.push(Span::styled(format!(" · {rf}"), Style::default().fg(ACCENT)));
        if let Some(b) = app.snapshot.battery {
            let pct = app
                .cfg
                .battery_chemistry
                .percent(b.battery_mv)
                .map(|p| format!(" {p}%"))
                .unwrap_or_default();
            status_spans.push(Span::styled(
                format!(" · {}mV{pct}", b.battery_mv),
                Style::default().fg(OK_COLOR),
            ));
        }
        if let Some(nf) = app.snapshot.own_stats.noise_floor {
            status_spans.push(Span::styled(
                format!(" · NF {nf} dBm"),
                Style::default().fg(MUTED),
            ));
        }
    } else if let Some(label) = &app.connected_label {
        status_spans.push(Span::styled(label.clone(), Style::default().fg(Color::White)));
    } else {
        status_spans.push(Span::styled(
            "No radio connected",
            Style::default().fg(MUTED),
        ));
    }

    let total_unread = app.total_unread();
    if total_unread > 0 {
        status_spans.push(Span::raw("  "));
        status_spans.push(Span::styled(
            format!(" {total_unread} unread "),
            Style::default()
                .fg(Color::Black)
                .bg(WARN_COLOR)
                .add_modifier(Modifier::BOLD),
        ));
    }

    if app.recording_frames {
        status_spans.push(Span::raw(" "));
        status_spans.push(Span::styled(
            " REC ",
            Style::default()
                .fg(Color::White)
                .bg(ERR_COLOR)
                .add_modifier(Modifier::BOLD),
        ));
    }

    status_spans.push(Span::styled(
        "  [Ctrl+K] Palette",
        Style::default().fg(MUTED),
    ));

    frame.render_widget(Paragraph::new(Line::from(status_spans)), rows[0]);

    let titles: Vec<Line> = Tab::ALL
        .iter()
        .map(|t| {
            let mut label = t.title().to_string();
            if *t == Tab::Chats && total_unread > 0 {
                label = format!("{label}({total_unread})");
            }
            Line::from(label)
        })
        .collect();

    let selected = Tab::ALL.iter().position(|&t| t == app.tab).unwrap_or(0);
    let tabs = Tabs::new(titles)
        .select(selected)
        .block(
            Block::default()
                .borders(Borders::ALL)
                .border_style(Style::default().fg(MUTED)),
        )
        .highlight_style(
            Style::default()
                .fg(ACCENT)
                .add_modifier(Modifier::BOLD | Modifier::UNDERLINED),
        )
        .divider("│");
    frame.render_widget(tabs, rows[1]);
}

fn draw_footer(frame: &mut Frame, area: Rect, app: &AppState) {
    let hints = match app.tab {
        Tab::Chats => " [1-7/Tab] Tabs  [Ctrl+K] Palette  [j/k] Chat  [i/Enter] Type  [[/]] Msg  [d] Details  [e] React  [f] Flood  [n] New  [p] Pin  [?] Help",
        Tab::Mesh => " [↑/↓] Node  [/] Search  [F] Role  [S] Sort  [H] Silent  [v] Subview  [w] WhoHears  [T] Tidy  [K] LOS  [p/P/D] Route  [k] Fav  [?] Help",
        Tab::Console => " [1-7/Tab] Tabs  [i/Enter] Command  [Tab] Complete  [↑/↓] History  [t] Target  [C] Clear  [PgUp/PgDn] Scroll  [Ctrl+K] Palette  [?] Help",
        Tab::Radio => " [1-7/Tab] Tabs  [j/k] Item  [←/→] Adjust  [Enter] Edit/Run  [r] Refresh  [t] Test Alert  [x] Silence/Clear  [Ctrl+K] Palette  [?] Help",
        Tab::Air => " [1-7/Tab] Tabs  [v] Packets/Frames  [f] Toggle Recording  [r] Refresh Stats/Frames  [j/k / PgUp/PgDn] Scroll  [Ctrl+K] Palette",
        Tab::Connect => " [j/k] Select  [Enter] Connect  [b] BLE Scan  [p] BLE Pair  [r] Serial  [S] Port Settings  [J] Port Journal  [A] AutoConn  [x] Forget",
        Tab::Logs => " [1-7/Tab] Tabs  [j/k / PgUp/PgDn] Scroll  [c] Clear  [Ctrl+K] Palette  [?] Help  [q] Quit",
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

pub fn centered_rect(width: u16, height: u16, area: Rect) -> Rect {
    let w = width.min(area.width.saturating_sub(2)).max(10.min(area.width));
    let h = height
        .min(area.height.saturating_sub(2))
        .max(5.min(area.height));
    let x = area.x + area.width.saturating_sub(w) / 2;
    let y = area.y + area.height.saturating_sub(h) / 2;
    Rect::new(x, y, w, h)
}

pub fn payload_type_label(payload_type: u8) -> &'static str {
    match payload_type {
        PAYLOAD_TYPE_REQ => "Req",
        PAYLOAD_TYPE_RESPONSE => "Resp",
        PAYLOAD_TYPE_TXT_MSG => "DM",
        PAYLOAD_TYPE_ACK => "Ack",
        PAYLOAD_TYPE_ADVERT => "Advert",
        PAYLOAD_TYPE_GROUP_TEXT => "Chan",
        PAYLOAD_TYPE_GROUP_DATA => "GrpData",
        PAYLOAD_TYPE_ANON_REQ => "AnonReq",
        PAYLOAD_TYPE_PATH => "Path",
        PAYLOAD_TYPE_TRACE => "Trace",
        PAYLOAD_TYPE_MULTIPART => "Multi",
        PAYLOAD_TYPE_CONTROL => "Control",
        PAYLOAD_TYPE_RAW_CUSTOM => "Custom",
        _ => "Other",
    }
}
