//! Interactive terminal UI event loop and keyboard handling.

mod state;
mod ui;

use std::io;
use std::time::Duration;

use crossterm::event::{self, Event, KeyCode, KeyEvent, KeyEventKind, KeyModifiers};
use crossterm::execute;
use crossterm::terminal::{
    disable_raw_mode, enable_raw_mode, EnterAlternateScreen, LeaveAlternateScreen,
};
use meshcore_transport::{ble, TransportTarget};
use ratatui::backend::CrosstermBackend;
use ratatui::Terminal;

use crate::runtime::{spawn_runtime, RuntimeCmd, RuntimeHandle};
use crate::storage::CliConfig;
use state::{AppState, ConnectRow, ConsoleTarget, ConversationItem, Modal, Tab};

pub fn run(
    initial_target: Option<TransportTarget>,
    cfg: CliConfig,
    persist: bool,
) -> Result<(), String> {
    let rt = spawn_runtime(cfg.app_name.clone(), persist);
    let mut app = AppState::new(cfg, initial_target.is_some());

    if let Some(target) = initial_target {
        rt.send(RuntimeCmd::Connect(target));
    }

    // Install panic hook that restores terminal before printing panic output.
    let prev_hook = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let _ = disable_raw_mode();
        let _ = execute!(io::stdout(), LeaveAlternateScreen);
        prev_hook(info);
    }));

    enable_raw_mode().map_err(|e| format!("enable raw mode: {e}"))?;
    let mut stdout = io::stdout();
    execute!(stdout, EnterAlternateScreen).map_err(|e| format!("enter alt screen: {e}"))?;
    let backend = CrosstermBackend::new(stdout);
    let mut terminal = Terminal::new(backend).map_err(|e| format!("init terminal: {e}"))?;

    let loop_res = run_loop(&mut terminal, &mut app, &rt);

    let _ = disable_raw_mode();
    let _ = execute!(terminal.backend_mut(), LeaveAlternateScreen);
    let _ = terminal.show_cursor();

    rt.shutdown();
    std::thread::sleep(Duration::from_millis(40));

    loop_res
}

fn run_loop(
    terminal: &mut Terminal<CrosstermBackend<io::Stdout>>,
    app: &mut AppState,
    rt: &RuntimeHandle,
) -> Result<(), String> {
    while !app.should_quit {
        while let Ok(ev) = rt.evt_rx.try_recv() {
            app.apply_runtime_event(ev, rt);
        }
        while let Ok(bg) = app.bg_rx.try_recv() {
            app.apply_bg_event(bg, rt);
        }

        terminal
            .draw(|frame| ui::draw(frame, app))
            .map_err(|e| format!("draw error: {e}"))?;

        if event::poll(Duration::from_millis(50)).map_err(|e| format!("poll error: {e}"))? {
            if let Event::Key(key) = event::read().map_err(|e| format!("read event: {e}"))? {
                if key.kind == KeyEventKind::Press {
                    handle_key(app, key, rt);
                }
            }
        }
    }
    Ok(())
}

fn handle_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    // Ctrl+C always exits cleanly.
    if key.modifiers.contains(KeyModifiers::CONTROL) && key.code == KeyCode::Char('c') {
        app.should_quit = true;
        return;
    }

    // Active modal captures all keys first.
    if !matches!(app.modal, Modal::None) {
        handle_modal_key(app, key, rt);
        return;
    }

    // Global navigation when not typing into a text box.
    if !app.is_typing() {
        match key.code {
            KeyCode::Char('q') => {
                app.should_quit = true;
                return;
            }
            KeyCode::Char('?') => {
                app.modal = Modal::Help;
                return;
            }
            KeyCode::Char('1') => {
                app.tab = Tab::Chats;
                return;
            }
            KeyCode::Char('2') => {
                app.tab = Tab::Nodes;
                return;
            }
            KeyCode::Char('3') => {
                app.tab = Tab::Console;
                return;
            }
            KeyCode::Char('4') => {
                app.tab = Tab::Connect;
                return;
            }
            KeyCode::Char('5') => {
                app.tab = Tab::Logs;
                return;
            }
            KeyCode::Tab => {
                app.tab = app.tab.next();
                return;
            }
            KeyCode::BackTab => {
                app.tab = app.tab.prev();
                return;
            }
            KeyCode::Char('a') => {
                rt.send(RuntimeCmd::SendAdvert { flood: false });
                app.set_toast("Sent zero-hop advert");
                return;
            }
            KeyCode::Char('A') => {
                rt.send(RuntimeCmd::SendAdvert { flood: true });
                app.set_toast("Sent flood advert");
                return;
            }
            _ => {}
        }
    }

    match app.tab {
        Tab::Chats => handle_chats_key(app, key, rt),
        Tab::Nodes => handle_nodes_key(app, key, rt),
        Tab::Console => handle_console_key(app, key, rt),
        Tab::Connect => handle_connect_key(app, key, rt),
        Tab::Logs => handle_logs_key(app, key),
    }
}

fn handle_modal_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    match &mut app.modal {
        Modal::None => {}
        Modal::Help => {
            if matches!(key.code, KeyCode::Esc | KeyCode::Char('?') | KeyCode::Enter) {
                app.modal = Modal::None;
            }
        }
        Modal::TcpInput { value } => match key.code {
            KeyCode::Esc => app.modal = Modal::None,
            KeyCode::Enter => {
                let raw = value.trim().to_string();
                app.modal = Modal::None;
                if !raw.is_empty() {
                    app.connect_tcp_str(&raw, rt);
                }
            }
            KeyCode::Backspace => {
                value.pop();
            }
            KeyCode::Char(c) => value.push(c),
            _ => {}
        },
        Modal::NodeLogin {
            key_hex,
            name,
            password,
        } => match key.code {
            KeyCode::Esc => app.modal = Modal::None,
            KeyCode::Enter => {
                let k = key_hex.clone();
                let n = name.clone();
                let pw = password.clone();
                app.modal = Modal::None;
                rt.send(RuntimeCmd::SendLogin {
                    key_hex: k,
                    password: pw,
                });
                app.set_toast(format!("Logging in to {n}..."));
            }
            KeyCode::Backspace => {
                password.pop();
            }
            KeyCode::Char(c) => password.push(c),
            _ => {}
        },
        Modal::BlePin { address, pin, .. } => match key.code {
            KeyCode::Esc => {
                app.modal = Modal::None;
                ble::cancel_pair();
                app.set_toast("BLE pairing cancelled");
            }
            KeyCode::Enter => {
                let addr = address.clone();
                let p = pin.trim().to_string();
                app.modal = Modal::None;
                if !p.is_empty() {
                    app.submit_ble_pin(addr, p);
                } else {
                    ble::cancel_pair();
                }
            }
            KeyCode::Backspace => {
                pin.pop();
            }
            KeyCode::Char(c) if c.is_ascii_digit() => pin.push(c),
            _ => {}
        },
    }
}

fn handle_chats_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    if app.chat_input_active {
        match key.code {
            KeyCode::Esc => app.chat_input_active = false,
            KeyCode::Enter => {
                let text = app.chat_input.trim().to_string();
                if !text.is_empty() {
                    if let Some(conv) = app.selected_conversation() {
                        match conv {
                            ConversationItem::Channel { index, .. } => {
                                rt.send(RuntimeCmd::SendChannel { index, text });
                            }
                            ConversationItem::Direct { key_hex, .. } => {
                                rt.send(RuntimeCmd::SendDirect { key_hex, text });
                            }
                        }
                        app.chat_input.clear();
                        app.chat_scroll_from_bottom = 0;
                    } else {
                        app.set_toast("No conversation selected");
                    }
                }
            }
            KeyCode::Backspace => {
                app.chat_input.pop();
            }
            KeyCode::Char(c) => app.chat_input.push(c),
            _ => {}
        }
        return;
    }

    let convs = app.conversations();
    match key.code {
        KeyCode::Char('j') | KeyCode::Down => {
            if !convs.is_empty() {
                app.chat_selected = (app.chat_selected + 1).min(convs.len() - 1);
                app.chat_scroll_from_bottom = 0;
                if let Some(sel) = convs.get(app.chat_selected) {
                    rt.send(RuntimeCmd::Focus(Some(sel.conv_id().to_string())));
                }
            }
        }
        KeyCode::Char('k') | KeyCode::Up => {
            if !convs.is_empty() {
                app.chat_selected = app.chat_selected.saturating_sub(1);
                app.chat_scroll_from_bottom = 0;
                if let Some(sel) = convs.get(app.chat_selected) {
                    rt.send(RuntimeCmd::Focus(Some(sel.conv_id().to_string())));
                }
            }
        }
        KeyCode::PageUp => {
            app.chat_scroll_from_bottom = app.chat_scroll_from_bottom.saturating_add(8);
        }
        KeyCode::PageDown => {
            app.chat_scroll_from_bottom = app.chat_scroll_from_bottom.saturating_sub(8);
        }
        KeyCode::Char('i') | KeyCode::Enter => {
            app.chat_input_active = true;
            if let Some(sel) = app.selected_conversation() {
                rt.send(RuntimeCmd::MarkRead(sel.conv_id().to_string()));
            }
        }
        _ => {}
    }
}

fn handle_nodes_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    if app.node_search_active {
        match key.code {
            KeyCode::Esc | KeyCode::Enter => app.node_search_active = false,
            KeyCode::Backspace => {
                app.node_search.pop();
                app.node_selected = 0;
            }
            KeyCode::Char(c) => {
                app.node_search.push(c);
                app.node_selected = 0;
            }
            _ => {}
        }
        return;
    }

    let count = app.filtered_nodes().len();
    match key.code {
        KeyCode::Char('/') => app.node_search_active = true,
        KeyCode::Char('j') | KeyCode::Down => {
            if count > 0 {
                app.node_selected = (app.node_selected + 1).min(count - 1);
            }
        }
        KeyCode::Char('k') | KeyCode::Up => {
            app.node_selected = app.node_selected.saturating_sub(1);
        }
        KeyCode::Enter => {
            if let Some(node) = app.selected_node() {
                let target_conv = meshcore_session::contact_conversation(&node.public_key);
                let convs = app.conversations();
                if let Some(idx) = convs.iter().position(|c| c.conv_id() == target_conv) {
                    app.chat_selected = idx;
                }
                rt.send(RuntimeCmd::Focus(Some(target_conv)));
                app.tab = Tab::Chats;
            }
        }
        KeyCode::Char('c') => {
            if let Some(node) = app.selected_node() {
                app.console_target = ConsoleTarget::Node {
                    key_hex: node.public_key,
                    name: node.name,
                };
                app.tab = Tab::Console;
                app.console_input_active = true;
            }
        }
        KeyCode::Char('l') => {
            if let Some(node) = app.selected_node() {
                app.modal = Modal::NodeLogin {
                    key_hex: node.public_key,
                    name: node.name,
                    password: String::new(),
                };
            }
        }
        KeyCode::Char('s') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::SendStatusReq {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Requested status from {}", node.name));
            }
        }
        KeyCode::Char('t') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::SendTelemetryReq {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Requested telemetry from {}", node.name));
            }
        }
        KeyCode::Char('n') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::SendNeighboursReq {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Requested neighbours from {}", node.name));
            }
        }
        KeyCode::Char('r') => {
            rt.send(RuntimeCmd::RefreshContacts);
            app.set_toast("Refreshing contacts...");
        }
        _ => {}
    }
}

fn handle_console_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    if app.console_input_active {
        match key.code {
            KeyCode::Esc => app.console_input_active = false,
            KeyCode::Tab => {
                let sugg = app.console_suggestions();
                if let Some(first) = sugg.chips.first() {
                    app.console_input = first.fill.clone();
                }
            }
            KeyCode::Up => {
                if !app.console_history.is_empty() {
                    let next = match app.console_hist_pos {
                        None => app.console_history.len() - 1,
                        Some(p) => p.saturating_sub(1),
                    };
                    app.console_hist_pos = Some(next);
                    app.console_input = app.console_history[next].clone();
                }
            }
            KeyCode::Down => {
                if let Some(p) = app.console_hist_pos {
                    if p + 1 < app.console_history.len() {
                        app.console_hist_pos = Some(p + 1);
                        app.console_input = app.console_history[p + 1].clone();
                    } else {
                        app.console_hist_pos = None;
                        app.console_input.clear();
                    }
                }
            }
            KeyCode::Enter => {
                let cmd = app.console_input.trim().to_string();
                if !cmd.is_empty() {
                    app.console_history.push(cmd.clone());
                    app.console_hist_pos = None;
                    match &app.console_target {
                        ConsoleTarget::OwnRadio => rt.send(RuntimeCmd::RunOwnCli { command: cmd }),
                        ConsoleTarget::Node { key_hex, .. } => rt.send(RuntimeCmd::SendCli {
                            key_hex: key_hex.clone(),
                            command: cmd,
                        }),
                    }
                    app.console_input.clear();
                    app.console_scroll_from_bottom = 0;
                }
            }
            KeyCode::Backspace => {
                app.console_input.pop();
            }
            KeyCode::Char(c) => app.console_input.push(c),
            _ => {}
        }
        return;
    }

    match key.code {
        KeyCode::Char('i') | KeyCode::Enter => app.console_input_active = true,
        KeyCode::Char('t') => {
            app.console_target = match &app.console_target {
                ConsoleTarget::OwnRadio => {
                    if let Some(node) = app.selected_node() {
                        ConsoleTarget::Node {
                            key_hex: node.public_key,
                            name: node.name,
                        }
                    } else {
                        app.set_toast("Select a node in [2:Nodes] first");
                        ConsoleTarget::OwnRadio
                    }
                }
                ConsoleTarget::Node { .. } => ConsoleTarget::OwnRadio,
            };
        }
        KeyCode::PageUp => {
            app.console_scroll_from_bottom = app.console_scroll_from_bottom.saturating_add(6);
        }
        KeyCode::PageDown => {
            app.console_scroll_from_bottom = app.console_scroll_from_bottom.saturating_sub(6);
        }
        _ => {}
    }
}

fn handle_connect_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    let rows = app.connect_rows();
    match key.code {
        KeyCode::Char('j') | KeyCode::Down => {
            if !rows.is_empty() {
                app.connect_selected = (app.connect_selected + 1).min(rows.len() - 1);
            }
        }
        KeyCode::Char('k') | KeyCode::Up => {
            app.connect_selected = app.connect_selected.saturating_sub(1);
        }
        KeyCode::Char('r') => app.refresh_serial_ports(),
        KeyCode::Char('b') => app.start_ble_scan(),
        KeyCode::Char('t') => {
            app.modal = Modal::TcpInput {
                value: format!("{}:{}", app.cfg.default_tcp_host, app.cfg.default_tcp_port),
            };
        }
        KeyCode::Char('d') => {
            rt.send(RuntimeCmd::Disconnect);
        }
        KeyCode::Char('s') => {
            rt.send(RuntimeCmd::Resync);
            app.set_toast("Resyncing radio...");
        }
        KeyCode::Char('p') => {
            if let Some(ConnectRow::Ble(dev)) = rows.get(app.connect_selected) {
                app.start_ble_pair(dev.address.clone());
            } else {
                app.set_toast("Select a BLE device first (press `b` to scan)");
            }
        }
        KeyCode::Enter => {
            if let Some(row) = rows.get(app.connect_selected).cloned() {
                match row {
                    ConnectRow::Demo => rt.send(RuntimeCmd::Connect(TransportTarget::Demo)),
                    ConnectRow::Tcp => {
                        app.modal = Modal::TcpInput {
                            value: format!(
                                "{}:{}",
                                app.cfg.default_tcp_host, app.cfg.default_tcp_port
                            ),
                        };
                    }
                    ConnectRow::Serial(p) => {
                        rt.send(RuntimeCmd::Connect(TransportTarget::Serial {
                            port_name: p.port_name,
                            options: None,
                        }));
                    }
                    ConnectRow::Ble(d) => {
                        rt.send(RuntimeCmd::Connect(TransportTarget::Ble {
                            address: d.address,
                            name: Some(d.name),
                        }));
                    }
                }
            }
        }
        _ => {}
    }
}

fn handle_logs_key(app: &mut AppState, key: KeyEvent) {
    match key.code {
        KeyCode::Char('k') | KeyCode::Up => {
            app.logs_scroll_from_bottom = app.logs_scroll_from_bottom.saturating_add(1);
        }
        KeyCode::Char('j') | KeyCode::Down => {
            app.logs_scroll_from_bottom = app.logs_scroll_from_bottom.saturating_sub(1);
        }
        KeyCode::PageUp => {
            app.logs_scroll_from_bottom = app.logs_scroll_from_bottom.saturating_add(12);
        }
        KeyCode::PageDown => {
            app.logs_scroll_from_bottom = app.logs_scroll_from_bottom.saturating_sub(12);
        }
        _ => {}
    }
}
