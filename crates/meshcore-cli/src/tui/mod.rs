//! Interactive terminal UI event loop, desktop-parity views, and headless tests.

mod keys;
mod modals;
mod state;
mod ui;
mod views;

use std::io;
use std::time::Duration;

use crossterm::event::{self, Event, KeyEventKind};
use crossterm::execute;
use crossterm::terminal::{
    disable_raw_mode, enable_raw_mode, EnterAlternateScreen, LeaveAlternateScreen,
};
use meshcore_transport::TransportTarget;
use ratatui::backend::CrosstermBackend;
use ratatui::Terminal;

use crate::runtime::{spawn_runtime, RuntimeCmd, RuntimeHandle};
use crate::storage::CliConfig;
use state::AppState;

pub fn run(
    initial_target: Option<TransportTarget>,
    cfg: CliConfig,
    persist: bool,
) -> Result<(), String> {
    let rt = spawn_runtime(cfg.app_name.clone(), persist);
    let has_target = initial_target.is_some();
    let mut app = AppState::new(cfg, has_target, persist);

    if let Some(target) = initial_target {
        rt.send(RuntimeCmd::Connect(target));
    } else {
        // Desktop ConnectView parity: auto-scan BLE + Serial on startup when disconnected.
        app.maybe_auto_scan_connect();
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

    app.close_active_journal();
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
        app.drain_journal_lines();

        terminal
            .draw(|frame| ui::draw(frame, app))
            .map_err(|e| format!("draw error: {e}"))?;

        if event::poll(Duration::from_millis(50)).map_err(|e| format!("poll error: {e}"))? {
            if let Event::Key(key) = event::read().map_err(|e| format!("read event: {e}"))? {
                if key.kind == KeyEventKind::Press {
                    keys::handle_key(app, key, rt);
                }
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::VecDeque;
    use std::time::{Duration, Instant};

    use crossterm::event::{KeyCode, KeyEvent, KeyModifiers};
    use meshcore_session::SessionStatus;
    use meshcore_transport::serial::{SerialLines, SerialOptions, SerialPortEntry};
    use meshcore_transport::ble::BleDevice;
    use ratatui::backend::TestBackend;
    use ratatui::Terminal;

    use crate::runtime::now_ms;
    use crate::storage::SavedRadio;
    use crate::tools::backup::{build_backup, preview_backup, BackupExportOptions};
    use crate::tui::keys::handle_key;
    use crate::tui::state::{
        AirSubView, ConfirmAction, ConsoleTarget, MeshSubView, Modal, NewChatMode, RadioEditKind,
        Tab,
    };

    fn key(code: KeyCode) -> KeyEvent {
        KeyEvent::new(code, KeyModifiers::NONE)
    }

    fn key_mod(code: KeyCode, modifiers: KeyModifiers) -> KeyEvent {
        KeyEvent::new(code, modifiers)
    }

    fn render_both_sizes(app: &AppState) -> (String, String) {
        let mut out = Vec::new();
        for (w, h) in [(120u16, 36u16), (80u16, 24u16)] {
            let backend = TestBackend::new(w, h);
            let mut terminal = Terminal::new(backend).expect("create test terminal");
            terminal
                .draw(|frame| ui::draw(frame, app))
                .expect("draw frame");
            let buf = terminal.backend().buffer();
            let mut text = String::new();
            for y in 0..h {
                for x in 0..w {
                    text.push_str(buf[(x, y)].symbol());
                }
                text.push('\n');
            }
            out.push(text);
        }
        (out.remove(0), out.remove(0))
    }

    fn demo_connected_app() -> (AppState, RuntimeHandle) {
        let mut cfg = CliConfig::default();
        cfg.saved_radios.push(SavedRadio {
            target: TransportTarget::Serial {
                port_name: "COM5".into(),
                options: Some(SerialOptions::new(57_600, SerialLines::OffOff)),
            },
            name: Some("Bench Companion".into()),
            last_connected_ms: 1_700_000_000_000,
            serial_opts: Some(SerialOptions::new(57_600, SerialLines::OffOff)),
        });

        let rt = spawn_runtime(cfg.app_name.clone(), false);
        let mut app = AppState::new_for_test(cfg, true);
        app.serial_ports.push(SerialPortEntry {
            port_name: "COM5".into(),
            product: Some("CP2102 USB to UART".into()),
            manufacturer: Some("Silicon Labs".into()),
            vid: Some(0x10C4),
            pid: Some(0xEA60),
        });
        app.ble_devices.push(BleDevice {
            address: "AA:BB:CC:DD:EE:FF".into(),
            name: "MeshCore-Demo".into(),
            rssi: -62,
        });

        rt.send(RuntimeCmd::Connect(TransportTarget::Demo));
        let deadline = Instant::now() + Duration::from_secs(5);
        while Instant::now() < deadline {
            while let Ok(ev) = rt.evt_rx.try_recv() {
                app.apply_runtime_event(ev, &rt);
            }
            if app.snapshot.status == SessionStatus::Ready && !app.snapshot.contacts.is_empty() {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(app.snapshot.status, SessionStatus::Ready);

        // Populate rich Demo data: frame recording, own stats, Wi-Fi, node discover, console cmd, message
        rt.send(RuntimeCmd::SetRecordFrames(true));
        rt.send(RuntimeCmd::RequestOwnStats);
        rt.send(RuntimeCmd::ReadWifi);
        rt.send(RuntimeCmd::SendNodeDiscover { filter: 0 });
        rt.send(RuntimeCmd::RunOwnCli {
            command: "ver".into(),
        });
        if let Some(first_contact) = app.snapshot.contacts.first().cloned() {
            rt.send(RuntimeCmd::SendDirectOptions {
                key_hex: first_contact.public_key.clone(),
                text: "Hello from TUI parity test!".into(),
                flood: false,
                original: None,
            });
            rt.send(RuntimeCmd::SendStatusReq {
                key_hex: first_contact.public_key.clone(),
            });
            rt.send(RuntimeCmd::SendNeighboursReq {
                key_hex: first_contact.public_key,
            });
        }
        rt.send(RuntimeCmd::RequestRecordedFrames);

        let drain_until = Instant::now() + Duration::from_millis(600);
        while Instant::now() < drain_until {
            while let Ok(ev) = rt.evt_rx.try_recv() {
                app.apply_runtime_event(ev, &rt);
            }
            std::thread::sleep(Duration::from_millis(15));
        }
        rt.send(RuntimeCmd::RequestRecordedFrames);
        std::thread::sleep(Duration::from_millis(60));
        while let Ok(ev) = rt.evt_rx.try_recv() {
            app.apply_runtime_event(ev, &rt);
        }

        (app, rt)
    }

    #[test]
    fn all_7_tabs_render_cleanly_disconnected_at_120x36_and_80x24() {
        let mut app = AppState::new_for_test(CliConfig::default(), false);
        app.push_log("Booting Ommesh TUI");
        for &tab in Tab::ALL {
            app.tab = tab;
            let (big, small) = render_both_sizes(&app);
            assert!(big.contains("OMMESH"), "tab {tab:?} missing header badge");
            assert!(small.contains("OMMESH"), "tab {tab:?} 80x24 missing header badge");
            assert!(big.contains("1:Chats") && big.contains("7:Logs"));
        }
    }

    #[test]
    fn all_7_tabs_and_subviews_render_with_real_demo_session() {
        let (mut app, rt) = demo_connected_app();

        // 1:Chats with live composer budget text
        app.tab = Tab::Chats;
        app.chat_input = "Testing live UTF-8 budget and airtime!".into();
        let (big, _small) = render_both_sizes(&app);
        assert!(big.contains("Ready"), "header should show Ready status");
        assert!(big.contains(" B"), "composer should show live byte budget");

        // 2:Mesh across all 5 subviews
        app.tab = Tab::Mesh;
        for &sv in MeshSubView::ALL {
            app.mesh_subview = sv;
            let (big, _small) = render_both_sizes(&app);
            assert!(big.contains(sv.label()));
        }

        // 3:Console (own + remote node target)
        app.tab = Tab::Console;
        let _ = render_both_sizes(&app);
        if let Some(n) = app.selected_node() {
            app.console_target = ConsoleTarget::Node {
                key_hex: n.public_key,
                name: n.name,
            };
            let _ = render_both_sizes(&app);
        }

        // 4:Radio across several menu items (Identity, Wi-Fi, Region, CustomVars, Alerts, Power)
        app.tab = Tab::Radio;
        for idx in [0usize, 5, 11, 15, 18, 20, 26] {
            app.radio_selected = idx;
            let _ = render_both_sizes(&app);
        }

        // 5:Air across Packets & Frames subviews
        app.tab = Tab::Air;
        app.air_subview = AirSubView::Packets;
        let _ = render_both_sizes(&app);
        app.air_subview = AirSubView::Frames;
        let _ = render_both_sizes(&app);

        // 6:Connect & 7:Logs
        app.tab = Tab::Connect;
        let (big_conn, _) = render_both_sizes(&app);
        assert!(big_conn.contains("[SAVED]"));
        assert!(big_conn.contains("[SERIAL]"));
        assert!(big_conn.contains("[BLE]"));

        app.tab = Tab::Logs;
        let _ = render_both_sizes(&app);

        rt.shutdown();
    }

    #[test]
    fn all_major_modals_render_cleanly_at_120x36_and_80x24() {
        let (mut app, rt) = demo_connected_app();
        app.tab = Tab::Chats;

        let (sample_conv, sample_msg_id) = app
            .snapshot
            .messages
            .iter()
            .find_map(|(c, list)| list.first().map(|m| (c.clone(), m.id.clone())))
            .unwrap_or_else(|| ("ch:0".into(), "missing".into()));

        let backup = build_backup(
            &app.snapshot,
            &BackupExportOptions::with_app_name("TestCLI"),
            now_ms(),
        )
        .expect("build demo backup");
        let preview = preview_backup(&backup, Some(&app.snapshot), now_ms());

        let modals = vec![
            Modal::Help,
            Modal::CommandPalette {
                query: "ad".into(),
                selected: 0,
            },
            Modal::TcpInput {
                value: "192.168.1.50:5000".into(),
            },
            Modal::BlePin {
                address: "AA:BB:CC:DD:EE:FF".into(),
                name: "MeshCore-Demo".into(),
                pin: "123456".into(),
            },
            Modal::NodeLogin {
                key_hex: "11".repeat(32),
                name: "RidgeRpt".into(),
                password: "secret".into(),
                relearn_flood: true,
            },
            Modal::SerialSettings {
                port_name: "COM5".into(),
                baud_idx: 4,
                custom_baud: String::new(),
                editing_custom: false,
                lines_idx: 1,
                field: 0,
                error: None,
            },
            Modal::PortJournal {
                port_name: "COM5".into(),
                options: SerialOptions::default(),
                input: "ver".into(),
                input_active: false,
                dtr: false,
                rts: false,
                lines: VecDeque::from(vec![
                    "← [frame] DeviceInfo Demo (v14)".into(),
                    "→ ver".into(),
                ]),
                scroll_from_bottom: 0,
                filter: String::new(),
                editing_filter: false,
                status: "Preview mode".into(),
            },
            Modal::MessageDetails {
                conversation: sample_conv.clone(),
                message_id: sample_msg_id.clone(),
            },
            Modal::ReactionPicker {
                conversation: sample_conv,
                message_id: sample_msg_id,
                selected: 2,
            },
            Modal::NewChat {
                mode: NewChatMode::HashtagChannel,
                field: 0,
                input1: "#mesh".into(),
                input2: String::new(),
                error: None,
            },
            Modal::ChannelInfo {
                index: 0,
                name: "Public".into(),
                secret: "8b3387e9c5cdea6ac9e5edbaa115cd72".into(),
                region: "eu".into(),
                editing_region: false,
            },
            Modal::WhoHears {
                selected: 0,
                survey_active: false,
            },
            Modal::Tidy {
                days_idx: 2,
                selected: 0,
                view_removed: false,
            },
            Modal::Los {
                target_name: "RidgeRpt".into(),
                target_key: "22".repeat(32),
                from_lat: 55.00,
                from_lon: 73.00,
                to_lat: 55.03,
                to_lon: 73.02,
                from_h_m: 15.0,
                to_h_m: 20.0,
                freq_mhz: 869.525,
                focus_from_h: true,
            },
            Modal::RenameContact {
                key_hex: "22".repeat(32),
                current_name: "OldName".into(),
                value: "NewName".into(),
                error: None,
            },
            Modal::ShareContact {
                name: "Alice".into(),
                key_hex: "11".repeat(32),
                uri: "meshcore://contact/add?name=Alice&public_key=1111".into(),
            },
            Modal::RadioEdit {
                kind: RadioEditKind::CustomRf,
                title: "Custom LoRa RF".into(),
                hint: "Tab to switch".into(),
                labels: vec!["Frequency (kHz)".into(), "Bandwidth (Hz)".into()],
                inputs: vec!["869525".into(), "250000".into()],
                field: 0,
                error: None,
            },
            Modal::BackupRestorePreview {
                path: "backup.json".into(),
                backup: Box::new(backup),
                preview: Box::new(preview),
            },
            Modal::PrivateKeyView { revealed: false },
            Modal::OwnUriView {
                uri: "meshcore://contact/add?name=Self".into(),
            },
            Modal::Confirm {
                title: "Confirm Dangerous CLI Command".into(),
                message: "Run `reboot` on Own Radio?".into(),
                danger: true,
                action: ConfirmAction::RebootRadio,
            },
        ];

        for modal in modals {
            app.modal = modal;
            let _ = render_both_sizes(&app);
        }

        rt.shutdown();
    }

    #[test]
    fn key_handling_tabs_palette_autoscan_and_safety_confirm() {
        let rt = spawn_runtime("TestCLI".into(), false);
        let mut app = AppState::new_for_test(CliConfig::default(), true);
        assert_eq!(app.tab, Tab::Chats);
        assert!(!app.connect_auto_scanned);

        // Number keys 1..7 and Tab / Shift+Tab cycle cleanly across all 7 tabs.
        handle_key(&mut app, key(KeyCode::Char('2')), &rt);
        assert_eq!(app.tab, Tab::Mesh);
        handle_key(&mut app, key(KeyCode::Char('4')), &rt);
        assert_eq!(app.tab, Tab::Radio);
        handle_key(&mut app, key(KeyCode::Tab), &rt);
        assert_eq!(app.tab, Tab::Air);
        handle_key(&mut app, key(KeyCode::BackTab), &rt);
        assert_eq!(app.tab, Tab::Radio);
        handle_key(&mut app, key(KeyCode::Char('7')), &rt);
        assert_eq!(app.tab, Tab::Logs);

        // Entering 6:Connect while disconnected triggers auto-scan once.
        handle_key(&mut app, key(KeyCode::Char('6')), &rt);
        assert_eq!(app.tab, Tab::Connect);
        assert!(app.connect_auto_scanned);
        assert!(app.ble_scanning);

        // Ctrl+K opens Command Palette, filters, and executes a tab switch.
        handle_key(
            &mut app,
            key_mod(KeyCode::Char('k'), KeyModifiers::CONTROL),
            &rt,
        );
        assert!(matches!(app.modal, Modal::CommandPalette { .. }));
        for ch in "3:console".chars() {
            handle_key(&mut app, key(KeyCode::Char(ch)), &rt);
        }
        handle_key(&mut app, key(KeyCode::Enter), &rt);
        assert!(matches!(app.modal, Modal::None));
        assert_eq!(app.tab, Tab::Console);

        // Dangerous CLI command (`reboot`) opens explicit Confirm modal instead of executing.
        handle_key(&mut app, key(KeyCode::Char('i')), &rt);
        assert!(app.console_input_active);
        for ch in "reboot".chars() {
            handle_key(&mut app, key(KeyCode::Char(ch)), &rt);
        }
        handle_key(&mut app, key(KeyCode::Enter), &rt);
        assert!(matches!(
            app.modal,
            Modal::Confirm {
                danger: true,
                action: ConfirmAction::DangerousCli { .. },
                ..
            }
        ));
        // Esc cancels confirmation cleanly.
        handle_key(&mut app, key(KeyCode::Esc), &rt);
        assert!(matches!(app.modal, Modal::None));

        // SerialSettings modal saves custom baud & DTR/RTS to cfg.serial_prefs.
        app.console_input_active = false;
        app.serial_ports.push(SerialPortEntry {
            port_name: "COM9".into(),
            product: Some("USB Serial".into()),
            manufacturer: None,
            vid: Some(0x10C4),
            pid: Some(0xEA60),
        });
        handle_key(&mut app, key(KeyCode::Char('6')), &rt);
        // Move to COM9 (rows: Demo=0, Tcp=1, Serial(COM9)=2)
        handle_key(&mut app, key(KeyCode::Down), &rt);
        handle_key(&mut app, key(KeyCode::Down), &rt);
        handle_key(&mut app, key(KeyCode::Char('S')), &rt);
        assert!(matches!(app.modal, Modal::SerialSettings { .. }));
        // Change baud preset left (from 115200 -> 57600) and save with Enter
        handle_key(&mut app, key(KeyCode::Left), &rt);
        handle_key(&mut app, key(KeyCode::Enter), &rt);
        assert!(matches!(app.modal, Modal::None));
        assert_eq!(app.cfg.serial_options_for("COM9").baud, 57_600);

        // Toggle auto_connect with `A` in 6:Connect
        assert!(!app.cfg.auto_connect);
        handle_key(&mut app, key(KeyCode::Char('A')), &rt);
        assert!(app.cfg.auto_connect);

        rt.shutdown();
    }

    #[test]
    fn chats_mesh_and_radio_interactive_workflows() {
        let (mut app, rt) = demo_connected_app();

        // 1:Chats: pin toggle, flood toggle, message selection, details, reaction, new chat
        app.tab = Tab::Chats;
        let first_conv = app.selected_conversation().expect("has conversation");
        let cid = first_conv.conv_id().to_string();
        assert!(!app.cfg.is_pinned(&cid));
        handle_key(&mut app, key(KeyCode::Char('p')), &rt);
        assert!(app.cfg.is_pinned(&cid));
        handle_key(&mut app, key(KeyCode::Char('f')), &rt);
        assert!(app.chat_flood_next);
        handle_key(&mut app, key(KeyCode::Char('n')), &rt);
        assert!(matches!(app.modal, Modal::NewChat { .. }));
        handle_key(&mut app, key(KeyCode::Esc), &rt);
        assert!(matches!(app.modal, Modal::None));

        // Select a conversation with messages, pick message, open Details & ReactionPicker
        if let Some((idx, _)) = app.conversations().iter().enumerate().find(|(_, c)| {
            app.snapshot
                .messages
                .get(c.conv_id())
                .is_some_and(|v| !v.is_empty())
        }) {
            app.chat_selected = idx;
            handle_key(&mut app, key(KeyCode::Char('[')), &rt);
            assert!(app.chat_msg_selected.is_some());
            handle_key(&mut app, key(KeyCode::Char('d')), &rt);
            assert!(matches!(app.modal, Modal::MessageDetails { .. }));
            handle_key(&mut app, key(KeyCode::Char('e')), &rt);
            assert!(matches!(app.modal, Modal::ReactionPicker { .. }));
            handle_key(&mut app, key(KeyCode::Esc), &rt);
        }

        // 2:Mesh: cycle filter, sort, silent, subview, open WhoHears/Tidy/LOS modals
        handle_key(&mut app, key(KeyCode::Char('2')), &rt);
        assert_eq!(app.tab, Tab::Mesh);
        let orig_filter = app.mesh_query.filter;
        handle_key(&mut app, key(KeyCode::Char('F')), &rt);
        assert_ne!(app.mesh_query.filter, orig_filter);
        // Reset filter back to All so nodes are present
        app.mesh_query.filter = orig_filter;

        let orig_sort = app.mesh_query.sort;
        handle_key(&mut app, key(KeyCode::Char('S')), &rt);
        assert_ne!(app.mesh_query.sort, orig_sort);

        handle_key(&mut app, key(KeyCode::Char('H')), &rt);
        assert_eq!(app.mesh_query.silent_days, Some(7));
        app.mesh_query.silent_days = None;

        handle_key(&mut app, key(KeyCode::Char('v')), &rt);
        assert_eq!(app.mesh_subview, MeshSubView::RoutePing);

        handle_key(&mut app, key(KeyCode::Char('w')), &rt);
        assert!(matches!(app.modal, Modal::WhoHears { .. }));
        handle_key(&mut app, key(KeyCode::Esc), &rt);
        assert!(matches!(app.modal, Modal::None));

        handle_key(&mut app, key(KeyCode::Char('T')), &rt);
        assert!(matches!(app.modal, Modal::Tidy { .. }));
        handle_key(&mut app, key(KeyCode::Esc), &rt);

        handle_key(&mut app, key(KeyCode::Char('K')), &rt);
        assert!(matches!(app.modal, Modal::Los { .. }));
        handle_key(&mut app, key(KeyCode::Esc), &rt);

        // 4:Radio: adjust BatteryChemistry inline and verify FactoryReset requires Confirm
        handle_key(&mut app, key(KeyCode::Char('4')), &rt);
        assert_eq!(app.tab, Tab::Radio);
        let orig_chem = app.cfg.battery_chemistry;
        // BatteryChemistry is index 10 in RadioMenuItem::ALL
        app.radio_selected = 10;
        handle_key(&mut app, key(KeyCode::Right), &rt);
        assert_ne!(app.cfg.battery_chemistry, orig_chem);

        // FactoryReset is the last item in RadioMenuItem::ALL
        app.radio_selected = state::RadioMenuItem::ALL.len() - 1;
        handle_key(&mut app, key(KeyCode::Enter), &rt);
        assert!(matches!(
            app.modal,
            Modal::Confirm {
                danger: true,
                action: ConfirmAction::FactoryReset,
                ..
            }
        ));
        handle_key(&mut app, key(KeyCode::Esc), &rt);

        rt.shutdown();
    }
}
