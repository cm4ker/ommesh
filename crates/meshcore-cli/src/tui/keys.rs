//! Keyboard event handling, modal logic, command palette execution, and radio settings actions.

use std::collections::VecDeque;
use std::fs;
use std::path::PathBuf;

use chrono::Local;
use crossterm::event::{KeyCode, KeyEvent, KeyModifiers};
use meshcore_domain::battery::BatteryChemistry;
use meshcore_domain::cli::{is_dangerous_command, mask_sensitive_command, prepare_console_command};
use meshcore_domain::presets::RADIO_PRESETS;
use meshcore_protocol::alerts;
use meshcore_protocol::codes::ADV_TYPE_CHAT;
use meshcore_session::MessageStatus;
use meshcore_transport::serial::{open_serial_journal, SerialLines, SerialOptions, SERIAL_BAUDS};
use meshcore_transport::{ble, TransportTarget};

use crate::runtime::{now_ms, RuntimeCmd, RuntimeHandle};
use crate::storage;
use crate::tools::backup::{
    backup_to_session_snapshot, default_backup_filename, default_history_filename, preview_backup,
    read_backup_file, write_backup_file, write_history_file, BackupExportOptions,
    HistoryExportFormat,
};
use crate::tools::tidy::{
    next_node_filter, next_node_sort, node_filter_label, node_sort_label, plan_cleanup,
};
use crate::tools::uri::{
    contact_share_uri, derive_hashtag_channel, free_channel_slot,
    generate_private_channel_secret_hex, parse_share_input, self_share_uri,
    validate_channel_secret_hex, validate_contact_name, ParsedShare,
};
use crate::tui::state::{
    AirSubView, AppState, ConfirmAction, ConnectRow, ConsoleTarget, ConversationItem, Modal,
    NewChatMode, PaletteAction, RadioEditKind, RadioMenuItem, Tab, MESH_SILENT_OPTIONS,
    QUICK_REACTIONS, TUI_TIDY_DAYS,
};

pub fn handle_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    // Ctrl+C always exits cleanly.
    if key.modifiers.contains(KeyModifiers::CONTROL) && key.code == KeyCode::Char('c') {
        app.close_active_journal();
        app.should_quit = true;
        return;
    }

    // Global Ctrl+K Command Palette toggle.
    if key.modifiers.contains(KeyModifiers::CONTROL)
        && matches!(key.code, KeyCode::Char('k') | KeyCode::Char('K'))
    {
        match app.modal {
            Modal::CommandPalette { .. } => app.modal = Modal::None,
            Modal::None | Modal::Help => {
                app.modal = Modal::CommandPalette {
                    query: String::new(),
                    selected: 0,
                };
            }
            _ => {}
        }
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
                app.close_active_journal();
                app.should_quit = true;
                return;
            }
            KeyCode::Char('?') => {
                app.modal = Modal::Help;
                return;
            }
            KeyCode::Char('1') => {
                switch_tab(app, Tab::Chats, rt);
                return;
            }
            KeyCode::Char('2') => {
                switch_tab(app, Tab::Mesh, rt);
                return;
            }
            KeyCode::Char('3') => {
                switch_tab(app, Tab::Console, rt);
                return;
            }
            KeyCode::Char('4') => {
                switch_tab(app, Tab::Radio, rt);
                return;
            }
            KeyCode::Char('5') => {
                switch_tab(app, Tab::Air, rt);
                return;
            }
            KeyCode::Char('6') => {
                switch_tab(app, Tab::Connect, rt);
                return;
            }
            KeyCode::Char('7') => {
                switch_tab(app, Tab::Logs, rt);
                return;
            }
            KeyCode::Tab => {
                switch_tab(app, app.tab.next(), rt);
                return;
            }
            KeyCode::BackTab => {
                switch_tab(app, app.tab.prev(), rt);
                return;
            }
            KeyCode::Char('a') => {
                rt.send(RuntimeCmd::SendAdvert { flood: false });
                app.set_toast("Sent zero-hop advert");
                return;
            }
            KeyCode::Char('A') if app.tab != Tab::Connect => {
                rt.send(RuntimeCmd::SendAdvert { flood: true });
                app.set_toast("Sent flood advert");
                return;
            }
            _ => {}
        }
    }

    match app.tab {
        Tab::Chats => handle_chats_key(app, key, rt),
        Tab::Mesh => handle_mesh_key(app, key, rt),
        Tab::Console => handle_console_key(app, key, rt),
        Tab::Radio => handle_radio_key(app, key, rt),
        Tab::Air => handle_air_key(app, key, rt),
        Tab::Connect => handle_connect_key(app, key, rt),
        Tab::Logs => handle_logs_key(app, key),
    }
}

pub fn switch_tab(app: &mut AppState, target: Tab, rt: &RuntimeHandle) {
    app.tab = target;
    match target {
        Tab::Connect => app.maybe_auto_scan_connect(),
        Tab::Air => {
            if !app.is_disconnected() {
                rt.send(RuntimeCmd::RequestOwnStats);
                if app.air_subview == AirSubView::Frames {
                    rt.send(RuntimeCmd::RequestRecordedFrames);
                }
            }
        }
        Tab::Radio => {
            if !app.is_disconnected() {
                rt.send(RuntimeCmd::RequestAlerts);
            }
        }
        Tab::Mesh => {
            if !app.is_disconnected() {
                rt.send(RuntimeCmd::RequestRoutingSnapshot);
            }
        }
        _ => {}
    }
}

// =============================================================================
// Modals
// =============================================================================

fn handle_modal_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    // Handle modals that need full `app` access separately via take/match.
    if matches!(
        app.modal,
        Modal::CommandPalette { .. }
            | Modal::SerialSettings { .. }
            | Modal::PortJournal { .. }
            | Modal::NewChat { .. }
            | Modal::ChannelInfo { .. }
            | Modal::WhoHears { .. }
            | Modal::Tidy { .. }
            | Modal::Los { .. }
            | Modal::RenameContact { .. }
            | Modal::ShareContact { .. }
            | Modal::RadioEdit { .. }
            | Modal::BackupRestorePreview { .. }
            | Modal::Confirm { .. }
            | Modal::MessageDetails { .. }
            | Modal::ReactionPicker { .. }
    ) {
        handle_rich_modal_key(app, key, rt);
        return;
    }

    match &mut app.modal {
        Modal::None => {}
        Modal::Help => {
            if matches!(key.code, KeyCode::Esc | KeyCode::Char('?') | KeyCode::Enter) {
                app.modal = Modal::None;
            }
        }
        Modal::PrivateKeyView { revealed } => match key.code {
            KeyCode::Esc | KeyCode::Enter => app.modal = Modal::None,
            KeyCode::Char('v') | KeyCode::Char('V') => *revealed = !*revealed,
            _ => {}
        },
        Modal::OwnUriView { .. } => {
            if matches!(key.code, KeyCode::Esc | KeyCode::Enter) {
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
            relearn_flood,
        } => match key.code {
            KeyCode::Esc => app.modal = Modal::None,
            KeyCode::Tab => *relearn_flood = !*relearn_flood,
            KeyCode::Enter => {
                let k = key_hex.clone();
                let n = name.clone();
                let pw = password.clone();
                let relearn = *relearn_flood;
                app.modal = Modal::None;
                if relearn {
                    rt.send(RuntimeCmd::RelearnReturnPath {
                        key_hex: k,
                        password: pw,
                    });
                    app.set_toast(format!("Flood relearn login to {n}..."));
                } else {
                    rt.send(RuntimeCmd::SendLogin {
                        key_hex: k,
                        password: pw,
                    });
                    app.set_toast(format!("Logging in to {n}..."));
                }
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
        _ => {}
    }
}

fn handle_rich_modal_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    let modal = std::mem::replace(&mut app.modal, Modal::None);
    match modal {
        Modal::CommandPalette {
            mut query,
            mut selected,
        } => {
            let entries = app.palette_entries(&query);
            match key.code {
                KeyCode::Esc => {}
                KeyCode::Up => {
                    selected = selected.saturating_sub(1);
                    app.modal = Modal::CommandPalette { query, selected };
                }
                KeyCode::Down => {
                    if !entries.is_empty() {
                        selected = (selected + 1).min(entries.len() - 1);
                    }
                    app.modal = Modal::CommandPalette { query, selected };
                }
                KeyCode::Enter => {
                    if let Some(entry) = entries.get(selected).or_else(|| entries.first()) {
                        execute_palette_action(app, entry.action.clone(), rt);
                    }
                }
                KeyCode::Backspace => {
                    query.pop();
                    app.modal = Modal::CommandPalette { query, selected: 0 };
                }
                KeyCode::Char(c) => {
                    query.push(c);
                    app.modal = Modal::CommandPalette { query, selected: 0 };
                }
                _ => {
                    app.modal = Modal::CommandPalette { query, selected };
                }
            }
        }

        Modal::MessageDetails {
            conversation,
            message_id,
        } => match key.code {
            KeyCode::Esc | KeyCode::Enter | KeyCode::Char('d') => {}
            KeyCode::Char('r') => {
                rt.send(RuntimeCmd::RetryMessage {
                    conversation,
                    message_id,
                    flood: false,
                });
                app.set_toast("Retrying message...");
            }
            KeyCode::Char('F') | KeyCode::Char('R') => {
                rt.send(RuntimeCmd::RetryMessage {
                    conversation,
                    message_id,
                    flood: true,
                });
                app.set_toast("Flood-retrying message...");
            }
            KeyCode::Char('e') => {
                app.modal = Modal::ReactionPicker {
                    conversation,
                    message_id,
                    selected: 0,
                };
            }
            _ => {
                app.modal = Modal::MessageDetails {
                    conversation,
                    message_id,
                };
            }
        },

        Modal::ReactionPicker {
            conversation,
            message_id,
            mut selected,
        } => match key.code {
            KeyCode::Esc => {}
            KeyCode::Left | KeyCode::Char('h') => {
                selected = if selected == 0 {
                    QUICK_REACTIONS.len() - 1
                } else {
                    selected - 1
                };
                app.modal = Modal::ReactionPicker {
                    conversation,
                    message_id,
                    selected,
                };
            }
            KeyCode::Right | KeyCode::Char('l') | KeyCode::Tab => {
                selected = (selected + 1) % QUICK_REACTIONS.len();
                app.modal = Modal::ReactionPicker {
                    conversation,
                    message_id,
                    selected,
                };
            }
            KeyCode::Char(c @ '1'..='6') => {
                let idx = (c as usize) - ('1' as usize);
                if let Some(&emoji) = QUICK_REACTIONS.get(idx) {
                    rt.send(RuntimeCmd::SendReaction {
                        conversation,
                        message_id,
                        emoji: emoji.to_string(),
                    });
                    app.set_toast(format!("Sent reaction {emoji}"));
                }
            }
            KeyCode::Enter => {
                if let Some(&emoji) = QUICK_REACTIONS.get(selected) {
                    rt.send(RuntimeCmd::SendReaction {
                        conversation,
                        message_id,
                        emoji: emoji.to_string(),
                    });
                    app.set_toast(format!("Sent reaction {emoji}"));
                }
            }
            _ => {
                app.modal = Modal::ReactionPicker {
                    conversation,
                    message_id,
                    selected,
                };
            }
        },

        Modal::NewChat {
            mut mode,
            mut field,
            mut input1,
            mut input2,
            mut error,
        } => match key.code {
            KeyCode::Esc => {}
            KeyCode::Left => {
                mode = mode.prev();
                field = 0;
                error = None;
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
            KeyCode::Right => {
                mode = mode.next();
                field = 0;
                error = None;
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
            KeyCode::Tab => {
                let max_fields = match mode {
                    NewChatMode::PasteShare | NewChatMode::PrivateChannel => 2,
                    NewChatMode::HashtagChannel => 1,
                };
                if max_fields > 1 {
                    field = (field + 1) % max_fields;
                } else {
                    mode = mode.next();
                    field = 0;
                }
                error = None;
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
            KeyCode::Char('g')
                if key.modifiers.contains(KeyModifiers::CONTROL)
                    && mode == NewChatMode::PrivateChannel =>
            {
                input2 = generate_private_channel_secret_hex();
                error = None;
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
            KeyCode::Enter => match submit_new_chat(app, mode, &input1, &input2, rt) {
                Ok(msg) => app.set_toast(msg),
                Err(err) => {
                    app.modal = Modal::NewChat {
                        mode,
                        field,
                        input1,
                        input2,
                        error: Some(err),
                    };
                }
            },
            KeyCode::Backspace => {
                if field == 0 {
                    input1.pop();
                } else {
                    input2.pop();
                }
                error = None;
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
            KeyCode::Char(c) => {
                if field == 0 {
                    input1.push(c);
                } else {
                    input2.push(c);
                }
                error = None;
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
            _ => {
                app.modal = Modal::NewChat {
                    mode,
                    field,
                    input1,
                    input2,
                    error,
                };
            }
        },

        Modal::ChannelInfo {
            index,
            name,
            secret,
            mut region,
            mut editing_region,
        } => {
            if editing_region {
                match key.code {
                    KeyCode::Esc => {
                        editing_region = false;
                        app.modal = Modal::ChannelInfo {
                            index,
                            name,
                            secret,
                            region,
                            editing_region,
                        };
                    }
                    KeyCode::Enter => {
                        let reg = region.trim().to_string();
                        let val = if reg.is_empty() { None } else { Some(reg.clone()) };
                        rt.send(RuntimeCmd::SetChannelRegion {
                            index,
                            region: val.clone(),
                        });
                        app.set_toast(match val {
                            Some(r) => format!("Channel [{index}] region set to {r}"),
                            None => format!("Cleared channel [{index}] region"),
                        });
                    }
                    KeyCode::Backspace => {
                        region.pop();
                        app.modal = Modal::ChannelInfo {
                            index,
                            name,
                            secret,
                            region,
                            editing_region,
                        };
                    }
                    KeyCode::Char(c) => {
                        region.push(c);
                        app.modal = Modal::ChannelInfo {
                            index,
                            name,
                            secret,
                            region,
                            editing_region,
                        };
                    }
                    _ => {
                        app.modal = Modal::ChannelInfo {
                            index,
                            name,
                            secret,
                            region,
                            editing_region,
                        };
                    }
                }
            } else {
                match key.code {
                    KeyCode::Esc | KeyCode::Char('c') => {}
                    KeyCode::Char('r') | KeyCode::Enter => {
                        app.modal = Modal::ChannelInfo {
                            index,
                            name,
                            secret,
                            region,
                            editing_region: true,
                        };
                    }
                    KeyCode::Char('x') => {
                        rt.send(RuntimeCmd::SetChannelRegion {
                            index,
                            region: None,
                        });
                        app.set_toast(format!("Cleared channel [{index}] region"));
                    }
                    KeyCode::Char('d') => {
                        if index == 0 {
                            app.set_toast("Channel slot 0 (Public) cannot be deleted");
                            app.modal = Modal::ChannelInfo {
                                index,
                                name,
                                secret,
                                region,
                                editing_region,
                            };
                        } else {
                            app.modal = Modal::Confirm {
                                title: "Delete Channel".into(),
                                message: format!("Clear channel slot [{index}] '{name}'?"),
                                danger: true,
                                action: ConfirmAction::DeleteChannel { index },
                            };
                        }
                    }
                    _ => {
                        app.modal = Modal::ChannelInfo {
                            index,
                            name,
                            secret,
                            region,
                            editing_region,
                        };
                    }
                }
            }
        }

        Modal::WhoHears {
            mut selected,
            mut survey_active,
        } => match key.code {
            KeyCode::Esc | KeyCode::Char('q') => {
                rt.send(RuntimeCmd::StopNodeDiscover);
                app.set_toast("Stopped Who Hears discovery");
            }
            KeyCode::Char('j') | KeyCode::Down => {
                let len = app.snapshot.discovered_nodes.len();
                if len > 0 {
                    selected = (selected + 1).min(len - 1);
                }
                app.modal = Modal::WhoHears {
                    selected,
                    survey_active,
                };
            }
            KeyCode::Char('k') | KeyCode::Up => {
                selected = selected.saturating_sub(1);
                app.modal = Modal::WhoHears {
                    selected,
                    survey_active,
                };
            }
            KeyCode::Char('r') => {
                survey_active = false;
                rt.send(RuntimeCmd::SendNodeDiscover { filter: 0 });
                app.set_toast("Sent Who Hears discovery probe...");
                app.modal = Modal::WhoHears {
                    selected,
                    survey_active,
                };
            }
            KeyCode::Char('W') => {
                survey_active = true;
                rt.send(RuntimeCmd::SendSurveyAsk);
                app.set_toast("Sent survey ask probe...");
                app.modal = Modal::WhoHears {
                    selected,
                    survey_active,
                };
            }
            _ => {
                app.modal = Modal::WhoHears {
                    selected,
                    survey_active,
                };
            }
        },

        Modal::Tidy {
            mut days_idx,
            mut selected,
            mut view_removed,
        } => {
            let days = TUI_TIDY_DAYS[days_idx.min(TUI_TIDY_DAYS.len() - 1)];
            let report = plan_cleanup(&app.snapshot, &[], days, now_ms(), false);
            let removed_list: Vec<String> = app.snapshot.removed_contacts.keys().cloned().collect();
            let list_len = if view_removed {
                removed_list.len()
            } else {
                report.removable.len()
            };
            match key.code {
                KeyCode::Esc => {}
                KeyCode::Tab | KeyCode::Char('r') => {
                    view_removed = !view_removed;
                    selected = 0;
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected,
                        view_removed,
                    };
                }
                KeyCode::Left | KeyCode::Char('[') => {
                    days_idx = if days_idx == 0 {
                        TUI_TIDY_DAYS.len() - 1
                    } else {
                        days_idx - 1
                    };
                    selected = 0;
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected,
                        view_removed,
                    };
                }
                KeyCode::Right | KeyCode::Char(']') => {
                    days_idx = (days_idx + 1) % TUI_TIDY_DAYS.len();
                    selected = 0;
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected,
                        view_removed,
                    };
                }
                KeyCode::Char('j') | KeyCode::Down => {
                    if list_len > 0 {
                        selected = (selected + 1).min(list_len - 1);
                    }
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected,
                        view_removed,
                    };
                }
                KeyCode::Char('k') | KeyCode::Up => {
                    selected = selected.saturating_sub(1);
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected,
                        view_removed,
                    };
                }
                KeyCode::Enter | KeyCode::Char('x') => {
                    if view_removed {
                        if let Some(key_hex) = removed_list.get(selected).cloned() {
                            rt.send(RuntimeCmd::RestoreContact { key_hex });
                            app.set_toast("Restoring removed contact...");
                        }
                    } else if let Some(cand) = report.removable.get(selected) {
                        rt.send(RuntimeCmd::RemoveContact {
                            key_hex: cand.public_key.clone(),
                        });
                        app.set_toast(format!("Removed stale contact {}", cand.name));
                    }
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected: selected.saturating_sub(1),
                        view_removed,
                    };
                }
                KeyCode::Char('d') if view_removed => {
                    if let Some(key_hex) = removed_list.get(selected).cloned() {
                        rt.send(RuntimeCmd::ForgetRemoved { key_hex });
                        app.set_toast("Forgot removed contact entry");
                    }
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected: selected.saturating_sub(1),
                        view_removed,
                    };
                }
                KeyCode::Char('A') if !view_removed => {
                    let keys = report.removable_keys();
                    if keys.is_empty() {
                        app.set_toast("No removable contacts for this threshold");
                        app.modal = Modal::Tidy {
                            days_idx,
                            selected,
                            view_removed,
                        };
                    } else {
                        app.modal = Modal::Confirm {
                            title: "Remove Stale Contacts".into(),
                            message: format!(
                                "Remove {} stale contact(s) silent >= {days}d from radio memory?",
                                keys.len()
                            ),
                            danger: true,
                            action: ConfirmAction::TidyRemoveAll { keys },
                        };
                    }
                }
                _ => {
                    app.modal = Modal::Tidy {
                        days_idx,
                        selected,
                        view_removed,
                    };
                }
            }
        }

        Modal::Los {
            target_name,
            target_key,
            from_lat,
            from_lon,
            to_lat,
            to_lon,
            mut from_h_m,
            mut to_h_m,
            freq_mhz,
            mut focus_from_h,
        } => match key.code {
            KeyCode::Esc | KeyCode::Enter | KeyCode::Char('K') => {}
            KeyCode::Tab => {
                focus_from_h = !focus_from_h;
                app.modal = Modal::Los {
                    target_name,
                    target_key,
                    from_lat,
                    from_lon,
                    to_lat,
                    to_lon,
                    from_h_m,
                    to_h_m,
                    freq_mhz,
                    focus_from_h,
                };
            }
            KeyCode::Right | KeyCode::Char('+') | KeyCode::Char('=') => {
                if focus_from_h {
                    from_h_m = (from_h_m + 2.0).min(300.0);
                } else {
                    to_h_m = (to_h_m + 2.0).min(300.0);
                }
                app.modal = Modal::Los {
                    target_name,
                    target_key,
                    from_lat,
                    from_lon,
                    to_lat,
                    to_lon,
                    from_h_m,
                    to_h_m,
                    freq_mhz,
                    focus_from_h,
                };
            }
            KeyCode::Left | KeyCode::Char('-') => {
                if focus_from_h {
                    from_h_m = (from_h_m - 2.0).max(0.0);
                } else {
                    to_h_m = (to_h_m - 2.0).max(0.0);
                }
                app.modal = Modal::Los {
                    target_name,
                    target_key,
                    from_lat,
                    from_lon,
                    to_lat,
                    to_lon,
                    from_h_m,
                    to_h_m,
                    freq_mhz,
                    focus_from_h,
                };
            }
            _ => {
                app.modal = Modal::Los {
                    target_name,
                    target_key,
                    from_lat,
                    from_lon,
                    to_lat,
                    to_lon,
                    from_h_m,
                    to_h_m,
                    freq_mhz,
                    focus_from_h,
                };
            }
        },

        Modal::RenameContact {
            key_hex,
            current_name,
            mut value,
            mut error,
        } => match key.code {
            KeyCode::Esc => {}
            KeyCode::Enter => match validate_contact_name(&value) {
                Ok(clean) if !clean.is_empty() => {
                    rt.send(RuntimeCmd::RenameContact {
                        key_hex,
                        name: clean.clone(),
                    });
                    app.set_toast(format!("Renamed contact to '{clean}'"));
                }
                Ok(_) => {
                    error = Some("Name cannot be empty".into());
                    app.modal = Modal::RenameContact {
                        key_hex,
                        current_name,
                        value,
                        error,
                    };
                }
                Err(e) => {
                    app.modal = Modal::RenameContact {
                        key_hex,
                        current_name,
                        value,
                        error: Some(e),
                    };
                }
            },
            KeyCode::Backspace => {
                value.pop();
                app.modal = Modal::RenameContact {
                    key_hex,
                    current_name,
                    value,
                    error: None,
                };
            }
            KeyCode::Char(c) => {
                value.push(c);
                app.modal = Modal::RenameContact {
                    key_hex,
                    current_name,
                    value,
                    error: None,
                };
            }
            _ => {
                app.modal = Modal::RenameContact {
                    key_hex,
                    current_name,
                    value,
                    error,
                };
            }
        },

        Modal::ShareContact { name, key_hex, uri } => match key.code {
            KeyCode::Esc => {}
            KeyCode::Enter | KeyCode::Char('b') => {
                rt.send(RuntimeCmd::ShareContact { key_hex });
                app.set_toast(format!("Shared contact '{name}' on air"));
            }
            _ => {
                app.modal = Modal::ShareContact { name, key_hex, uri };
            }
        },

        Modal::SerialSettings {
            port_name,
            mut baud_idx,
            mut custom_baud,
            mut editing_custom,
            mut lines_idx,
            mut field,
            mut error,
        } => {
            if editing_custom {
                match key.code {
                    KeyCode::Esc | KeyCode::Enter => {
                        editing_custom = false;
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error: None,
                        };
                    }
                    KeyCode::Backspace => {
                        custom_baud.pop();
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error: None,
                        };
                    }
                    KeyCode::Char(c) if c.is_ascii_digit() => {
                        custom_baud.push(c);
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error: None,
                        };
                    }
                    _ => {
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error,
                        };
                    }
                }
            } else {
                match key.code {
                    KeyCode::Esc => {}
                    KeyCode::Tab | KeyCode::Down | KeyCode::Char('j') => {
                        field = (field + 1) % 3;
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error,
                        };
                    }
                    KeyCode::BackTab | KeyCode::Up | KeyCode::Char('k') => {
                        field = if field == 0 { 2 } else { field - 1 };
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error,
                        };
                    }
                    KeyCode::Left => {
                        match field {
                            0 => {
                                baud_idx = if baud_idx == 0 {
                                    SERIAL_BAUDS.len() - 1
                                } else {
                                    baud_idx - 1
                                };
                                custom_baud.clear();
                            }
                            2 => {
                                lines_idx = if lines_idx == 0 {
                                    SerialLines::ALL.len() - 1
                                } else {
                                    lines_idx - 1
                                };
                            }
                            _ => {}
                        }
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error: None,
                        };
                    }
                    KeyCode::Right => {
                        match field {
                            0 => {
                                baud_idx = (baud_idx + 1) % SERIAL_BAUDS.len();
                                custom_baud.clear();
                            }
                            2 => {
                                lines_idx = (lines_idx + 1) % SerialLines::ALL.len();
                            }
                            _ => {}
                        }
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error: None,
                        };
                    }
                    KeyCode::Char('e') if field == 1 => {
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom: true,
                            lines_idx,
                            field,
                            error: None,
                        };
                    }
                    KeyCode::Char('r') => {
                        app.cfg
                            .set_serial_options(&port_name, SerialOptions::default());
                        app.save_cfg();
                        app.set_toast(format!("Reset {port_name} serial settings to default"));
                    }
                    KeyCode::Enter => {
                        if field == 1 && !editing_custom && custom_baud.is_empty() {
                            app.modal = Modal::SerialSettings {
                                port_name,
                                baud_idx,
                                custom_baud,
                                editing_custom: true,
                                lines_idx,
                                field,
                                error: None,
                            };
                        } else {
                            let baud_res = if !custom_baud.trim().is_empty() {
                                custom_baud
                                    .trim()
                                    .parse::<u32>()
                                    .map_err(|_| "Invalid baud number".to_string())
                            } else {
                                Ok(SERIAL_BAUDS[baud_idx.min(SERIAL_BAUDS.len() - 1)])
                            };
                            let lines = SerialLines::ALL[lines_idx.min(SerialLines::ALL.len() - 1)];
                            match baud_res.and_then(|b| {
                                let opts = SerialOptions::new(b, lines);
                                opts.validate().map(|()| opts)
                            }) {
                                Ok(opts) => {
                                    app.cfg.set_serial_options(&port_name, opts);
                                    app.save_cfg();
                                    let desc = if opts.is_default() {
                                        "default (115200 · auto)".to_string()
                                    } else {
                                        opts.summary()
                                    };
                                    app.set_toast(format!("Saved {port_name}: {desc}"));
                                }
                                Err(e) => {
                                    error = Some(e);
                                    app.modal = Modal::SerialSettings {
                                        port_name,
                                        baud_idx,
                                        custom_baud,
                                        editing_custom,
                                        lines_idx,
                                        field,
                                        error,
                                    };
                                }
                            }
                        }
                    }
                    _ => {
                        app.modal = Modal::SerialSettings {
                            port_name,
                            baud_idx,
                            custom_baud,
                            editing_custom,
                            lines_idx,
                            field,
                            error,
                        };
                    }
                }
            }
        }

        Modal::PortJournal {
            port_name,
            options,
            mut input,
            mut input_active,
            mut dtr,
            mut rts,
            mut lines,
            mut scroll_from_bottom,
            mut filter,
            mut editing_filter,
            mut status,
        } => {
            if input_active {
                match key.code {
                    KeyCode::Esc => input_active = false,
                    KeyCode::Enter => {
                        let cmd = input.clone();
                        input.clear();
                        if !cmd.is_empty() {
                            if let Some(j) = &app.active_journal {
                                j.send_text(&format!("{cmd}\r\n"));
                            }
                            lines.push_back(format!("→ {cmd}"));
                            scroll_from_bottom = 0;
                        }
                    }
                    KeyCode::Backspace => {
                        input.pop();
                    }
                    KeyCode::Char(c) => input.push(c),
                    _ => {}
                }
                app.modal = Modal::PortJournal {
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
                };
            } else if editing_filter {
                match key.code {
                    KeyCode::Esc | KeyCode::Enter => editing_filter = false,
                    KeyCode::Backspace => {
                        filter.pop();
                    }
                    KeyCode::Char(c) => filter.push(c),
                    _ => {}
                }
                app.modal = Modal::PortJournal {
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
                };
            } else {
                match key.code {
                    KeyCode::Esc | KeyCode::Char('q') => {
                        app.close_active_journal();
                        app.set_toast(format!("Closed Port Journal ({port_name})"));
                    }
                    KeyCode::Char('i') | KeyCode::Enter => {
                        input_active = true;
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('/') => {
                        editing_filter = true;
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('d') => {
                        dtr = !dtr;
                        if let Some(j) = &app.active_journal {
                            j.set_lines(dtr, rts);
                        }
                        status = format!("Lines updated: DTR={} RTS={}", on_off(dtr), on_off(rts));
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('r') => {
                        rts = !rts;
                        if let Some(j) = &app.active_journal {
                            j.set_lines(dtr, rts);
                        }
                        status = format!("Lines updated: DTR={} RTS={}", on_off(dtr), on_off(rts));
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('p') => {
                        if let Some(j) = &app.active_journal {
                            j.ask_radio();
                        }
                        status = "Sent CMD_DEVICE_QUERY probe".into();
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('R') => {
                        if let Some(j) = &app.active_journal {
                            j.restart_radio();
                        }
                        status = "Pulsed RTS restart (200ms)".into();
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('s') => {
                        let safe_port: String = port_name
                            .chars()
                            .map(|c| if c.is_ascii_alphanumeric() { c } else { '_' })
                            .collect();
                        let fname = format!(
                            "journal-{}-{}.log",
                            safe_port,
                            Local::now().format("%Y%m%d-%H%M%S")
                        );
                        let path = storage::data_dir().join(fname);
                        let body: String = lines.iter().map(|l| format!("{l}\n")).collect();
                        if let Some(parent) = path.parent() {
                            let _ = fs::create_dir_all(parent);
                        }
                        match fs::write(&path, body) {
                            Ok(()) => {
                                status = format!("Saved log: {}", path.display());
                                app.set_toast(format!("Journal saved to {}", path.display()));
                            }
                            Err(e) => {
                                status = format!("Save failed: {e}");
                            }
                        }
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Char('c') => {
                        lines.clear();
                        scroll_from_bottom = 0;
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Up | KeyCode::Char('k') => {
                        scroll_from_bottom = scroll_from_bottom.saturating_add(1);
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::Down | KeyCode::Char('j') => {
                        scroll_from_bottom = scroll_from_bottom.saturating_sub(1);
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::PageUp => {
                        scroll_from_bottom = scroll_from_bottom.saturating_add(10);
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    KeyCode::PageDown => {
                        scroll_from_bottom = scroll_from_bottom.saturating_sub(10);
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                    _ => {
                        app.modal = Modal::PortJournal {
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
                        };
                    }
                }
            }
        }

        Modal::RadioEdit {
            kind,
            title,
            hint,
            labels,
            mut inputs,
            mut field,
            mut error,
        } => match key.code {
            KeyCode::Esc => {}
            KeyCode::Tab | KeyCode::Down => {
                if !inputs.is_empty() {
                    field = (field + 1) % inputs.len();
                }
                app.modal = Modal::RadioEdit {
                    kind,
                    title,
                    hint,
                    labels,
                    inputs,
                    field,
                    error,
                };
            }
            KeyCode::BackTab | KeyCode::Up => {
                if !inputs.is_empty() {
                    field = if field == 0 {
                        inputs.len() - 1
                    } else {
                        field - 1
                    };
                }
                app.modal = Modal::RadioEdit {
                    kind,
                    title,
                    hint,
                    labels,
                    inputs,
                    field,
                    error,
                };
            }
            KeyCode::Enter => match submit_radio_edit(app, kind, &inputs, rt) {
                Ok(Some(next_modal)) => app.modal = next_modal,
                Ok(None) => {}
                Err(e) => {
                    error = Some(e);
                    app.modal = Modal::RadioEdit {
                        kind,
                        title,
                        hint,
                        labels,
                        inputs,
                        field,
                        error,
                    };
                }
            },
            KeyCode::Backspace => {
                if let Some(buf) = inputs.get_mut(field) {
                    buf.pop();
                }
                app.modal = Modal::RadioEdit {
                    kind,
                    title,
                    hint,
                    labels,
                    inputs,
                    field,
                    error: None,
                };
            }
            KeyCode::Char(c) => {
                if let Some(buf) = inputs.get_mut(field) {
                    buf.push(c);
                }
                app.modal = Modal::RadioEdit {
                    kind,
                    title,
                    hint,
                    labels,
                    inputs,
                    field,
                    error: None,
                };
            }
            _ => {
                app.modal = Modal::RadioEdit {
                    kind,
                    title,
                    hint,
                    labels,
                    inputs,
                    field,
                    error,
                };
            }
        },

        Modal::BackupRestorePreview {
            path,
            backup,
            preview,
        } => match key.code {
            KeyCode::Esc | KeyCode::Char('n') | KeyCode::Char('N') => {
                app.set_toast("Backup restore cancelled");
            }
            KeyCode::Enter | KeyCode::Char('y') | KeyCode::Char('Y') => {
                let snap = backup_to_session_snapshot(&backup, Some(&app.snapshot), now_ms());
                rt.send(RuntimeCmd::RestoreBackup(snap));
                app.set_toast(format!("Restoring backup '{}'...", preview.radio_name));
            }
            _ => {
                app.modal = Modal::BackupRestorePreview {
                    path,
                    backup,
                    preview,
                };
            }
        },

        Modal::Confirm {
            title,
            message,
            danger,
            action,
        } => match key.code {
            KeyCode::Esc | KeyCode::Char('n') | KeyCode::Char('N') => {
                app.set_toast("Cancelled");
            }
            KeyCode::Enter | KeyCode::Char('y') | KeyCode::Char('Y') => {
                execute_confirm(app, action, rt);
            }
            _ => {
                app.modal = Modal::Confirm {
                    title,
                    message,
                    danger,
                    action,
                };
            }
        },

        other => {
            app.modal = other;
        }
    }
}

fn on_off(v: bool) -> &'static str {
    if v {
        "on"
    } else {
        "off"
    }
}

fn submit_new_chat(
    app: &AppState,
    mode: NewChatMode,
    input1: &str,
    input2: &str,
    rt: &RuntimeHandle,
) -> Result<String, String> {
    match mode {
        NewChatMode::PasteShare => match parse_share_input(input1)? {
            ParsedShare::Contact(c) => {
                let name = if !input2.trim().is_empty() {
                    validate_contact_name(input2)?
                } else {
                    c.name.unwrap_or_else(|| {
                        crate::cli::short_key(&c.public_key).to_string()
                    })
                };
                rt.send(RuntimeCmd::AddContactByKey {
                    key_hex: c.public_key,
                    name: name.clone(),
                    kind: c.node_type.max(ADV_TYPE_CHAT),
                });
                Ok(format!("Added contact '{name}'"))
            }
            ParsedShare::Channel(ch) => {
                let slot = free_channel_slot(&app.snapshot, Some(&ch.secret_hex))
                    .ok_or_else(|| "No free channel slot available on radio".to_string())?;
                let name = if !input2.trim().is_empty() {
                    validate_contact_name(input2)?
                } else if !ch.name.is_empty() {
                    ch.name
                } else {
                    format!("Channel {slot}")
                };
                rt.send(RuntimeCmd::SetChannel {
                    index: slot,
                    name: name.clone(),
                    secret_hex: Some(ch.secret_hex),
                });
                Ok(format!("Joined channel '{name}' in slot [{slot}]"))
            }
            ParsedShare::PrivateKey { warning } => Err(warning),
        },
        NewChatMode::HashtagChannel => {
            let hc = derive_hashtag_channel(input1)?;
            let slot = free_channel_slot(&app.snapshot, Some(&hc.secret_hex))
                .ok_or_else(|| "No free channel slot available on radio".to_string())?;
            rt.send(RuntimeCmd::SetChannel {
                index: slot,
                name: hc.name.clone(),
                secret_hex: Some(hc.secret_hex),
            });
            Ok(format!("Joined {} in slot [{slot}]", hc.name))
        }
        NewChatMode::PrivateChannel => {
            let name = validate_contact_name(input1)?;
            if name.is_empty() {
                return Err("Channel name cannot be empty".into());
            }
            let secret_hex = if input2.trim().is_empty() {
                generate_private_channel_secret_hex()
            } else {
                validate_channel_secret_hex(input2)?
            };
            let slot = free_channel_slot(&app.snapshot, Some(&secret_hex))
                .ok_or_else(|| "No free channel slot available on radio".to_string())?;
            rt.send(RuntimeCmd::SetChannel {
                index: slot,
                name: name.clone(),
                secret_hex: Some(secret_hex),
            });
            Ok(format!("Created private channel '{name}' in slot [{slot}]"))
        }
    }
}

fn submit_radio_edit(
    app: &mut AppState,
    kind: RadioEditKind,
    inputs: &[String],
    rt: &RuntimeHandle,
) -> Result<Option<Modal>, String> {
    let get = |i: usize| inputs.get(i).map(String::as_str).unwrap_or("").trim();
    match kind {
        RadioEditKind::RadioName => {
            let name = validate_contact_name(get(0))?;
            if name.is_empty() {
                return Err("Radio name cannot be empty".into());
            }
            rt.send(RuntimeCmd::SetAdvertName(name.clone()));
            app.set_toast(format!("Set radio name to '{name}'"));
        }
        RadioEditKind::LatLon => {
            let lat: f64 = get(0)
                .parse()
                .map_err(|_| "Invalid latitude number".to_string())?;
            let lon: f64 = get(1)
                .parse()
                .map_err(|_| "Invalid longitude number".to_string())?;
            if !(-90.0..=90.0).contains(&lat) || !(-180.0..=180.0).contains(&lon) {
                return Err("Lat must be in [-90, 90] and Lon in [-180, 180]".into());
            }
            rt.send(RuntimeCmd::SetAdvertLatLon { lat, lon });
            app.set_toast(format!("Set location to {lat:.5}, {lon:.5}"));
        }
        RadioEditKind::CustomRf => {
            let frequency_khz: u32 = get(0)
                .parse()
                .map_err(|_| "Invalid frequency kHz (e.g. 869525)".to_string())?;
            let bandwidth_hz: u32 = get(1)
                .parse()
                .map_err(|_| "Invalid bandwidth Hz (e.g. 250000)".to_string())?;
            let spreading_factor: u8 = get(2)
                .parse()
                .map_err(|_| "Invalid spreading factor (5..=12)".to_string())?;
            let coding_rate: u8 = get(3)
                .parse()
                .map_err(|_| "Invalid coding rate (5..=8)".to_string())?;
            if !(5..=12).contains(&spreading_factor) || !(5..=8).contains(&coding_rate) {
                return Err("SF must be 5..=12 and CR must be 5..=8".into());
            }
            let rep_str = get(4).to_ascii_lowercase();
            let repeat = match rep_str.as_str() {
                "" | "keep" => None,
                "1" | "on" | "true" | "yes" => Some(true),
                "0" | "off" | "false" | "no" => Some(false),
                _ => return Err("Repeat must be blank, on, or off".into()),
            };
            rt.send(RuntimeCmd::SetRadioParamsExt {
                frequency_khz,
                bandwidth_hz,
                spreading_factor,
                coding_rate,
                repeat,
            });
            app.set_toast(format!(
                "Applied custom RF: {:.3} MHz BW {} SF{} CR4/{}",
                frequency_khz as f64 / 1000.0,
                bandwidth_hz,
                spreading_factor,
                coding_rate
            ));
        }
        RadioEditKind::TxPower => {
            let dbm: i8 = get(0)
                .parse()
                .map_err(|_| "Invalid TX power dBm".to_string())?;
            rt.send(RuntimeCmd::SetTxPower(dbm));
            app.set_toast(format!("Set TX power to {dbm} dBm"));
        }
        RadioEditKind::WifiNetwork => {
            let ssid = get(0).to_string();
            let password = inputs.get(1).cloned().unwrap_or_default();
            if ssid.is_empty() {
                return Err("SSID cannot be empty".into());
            }
            rt.send(RuntimeCmd::SetWifiNetwork {
                ssid: ssid.clone(),
                password,
            });
            app.set_toast(format!("Updated Wi-Fi network '{ssid}'"));
        }
        RadioEditKind::FloodScope => {
            let reg = get(0);
            let region = if reg.is_empty() {
                None
            } else {
                Some(reg.to_string())
            };
            rt.send(RuntimeCmd::SetDefaultFloodScope {
                region: region.clone(),
            });
            app.set_toast(match region {
                Some(r) => format!("Default flood scope set to '{r}'"),
                None => "Cleared default flood scope".into(),
            });
        }
        RadioEditKind::AutoAddConfig => {
            let config: u8 = get(0)
                .parse()
                .map_err(|_| "Invalid config byte (0..=255)".to_string())?;
            let max_hops: u8 = get(1)
                .parse()
                .map_err(|_| "Invalid max_hops (0..=64)".to_string())?;
            rt.send(RuntimeCmd::SetAutoAddConfig { config, max_hops });
            app.set_toast(format!(
                "Updated auto-add config={config}, max_hops={max_hops}"
            ));
        }
        RadioEditKind::TuningParams => {
            let rx_delay_base: f64 = get(0)
                .parse()
                .map_err(|_| "Invalid rx_delay_base number".to_string())?;
            let airtime_factor: f64 = get(1)
                .parse()
                .map_err(|_| "Invalid airtime_factor number".to_string())?;
            rt.send(RuntimeCmd::SetTuning {
                rx_delay_base,
                airtime_factor,
            });
            app.set_toast(format!(
                "Set tuning rx_delay={rx_delay_base:.2}, airtime={airtime_factor:.2}"
            ));
        }
        RadioEditKind::CustomVar => {
            let name = get(0).to_string();
            let value = get(1).to_string();
            if name.is_empty() {
                return Err("Variable name cannot be empty".into());
            }
            rt.send(RuntimeCmd::SetCustomVar {
                name: name.clone(),
                value: value.clone(),
            });
            app.set_toast(format!("Set custom var {name}={value}"));
        }
        RadioEditKind::BlePin => {
            let pin: u32 = get(0)
                .parse()
                .map_err(|_| "PIN must be a number (0 or 6 digits)".to_string())?;
            if pin != 0 && !(100_000..=999_999).contains(&pin) {
                return Err("BLE PIN must be 0 (random/off) or 6 digits (100000..999999)".into());
            }
            rt.send(RuntimeCmd::SetDevicePin(pin));
            app.set_toast(format!("Updated BLE PIN ({pin})"));
        }
        RadioEditKind::RestoreBackupPath => {
            let raw_path = get(0);
            if raw_path.is_empty() {
                return Err("Enter a path to an ommesh-backup JSON file".into());
            }
            let path = PathBuf::from(raw_path);
            let backup = read_backup_file(&path)?;
            let preview = preview_backup(&backup, Some(&app.snapshot), now_ms());
            return Ok(Some(Modal::BackupRestorePreview {
                path: path.display().to_string(),
                backup: Box::new(backup),
                preview: Box::new(preview),
            }));
        }
    }
    Ok(None)
}

fn execute_confirm(app: &mut AppState, action: ConfirmAction, rt: &RuntimeHandle) {
    match action {
        ConfirmAction::DangerousCli { target, command } => {
            app.console_history.push(mask_sensitive_command(&command));
            app.console_hist_pos = None;
            match target {
                ConsoleTarget::OwnRadio => rt.send(RuntimeCmd::RunOwnCli { command }),
                ConsoleTarget::Node { key_hex, .. } => {
                    rt.send(RuntimeCmd::SendCli { key_hex, command });
                }
            }
            app.console_input.clear();
            app.console_scroll_from_bottom = 0;
            app.set_toast("Executed confirmed CLI command");
        }
        ConfirmAction::RebootRadio => {
            rt.send(RuntimeCmd::RebootRadio);
            app.set_toast("Sent Reboot command");
        }
        ConfirmAction::PowerOff => {
            rt.send(RuntimeCmd::PowerOff);
            app.set_toast("Sent Power Off command");
        }
        ConfirmAction::FactoryReset => {
            rt.send(RuntimeCmd::FactoryReset);
            app.set_toast("Sent Factory Reset command");
        }
        ConfirmAction::DeleteMessage {
            conversation,
            message_id,
        } => {
            rt.send(RuntimeCmd::DeleteMessage {
                conversation,
                message_id,
            });
            app.chat_msg_selected = None;
            app.set_toast("Deleted message");
        }
        ConfirmAction::ClearConversation { conversation } => {
            rt.send(RuntimeCmd::DeleteConversation { conversation });
            app.chat_msg_selected = None;
            app.chat_scroll_from_bottom = 0;
            app.set_toast("Cleared conversation");
        }
        ConfirmAction::DeleteChannel { index } => {
            rt.send(RuntimeCmd::SetChannel {
                index,
                name: String::new(),
                secret_hex: None,
            });
            app.set_toast(format!("Deleted channel slot [{index}]"));
        }
        ConfirmAction::TidyRemoveAll { keys } => {
            let count = keys.len();
            for key_hex in keys {
                rt.send(RuntimeCmd::RemoveContact { key_hex });
            }
            app.set_toast(format!("Removing {count} stale contact(s)..."));
        }
    }
}

fn execute_palette_action(app: &mut AppState, action: PaletteAction, rt: &RuntimeHandle) {
    match action {
        PaletteAction::SwitchTab(tab) => switch_tab(app, tab, rt),
        PaletteAction::OpenChat(conv_id) => {
            app.chat_search.clear();
            let convs = app.conversations();
            if let Some(idx) = convs.iter().position(|c| c.conv_id() == conv_id) {
                app.chat_selected = idx;
            }
            app.chat_msg_selected = None;
            app.chat_scroll_from_bottom = 0;
            rt.send(RuntimeCmd::Focus(Some(conv_id.clone())));
            rt.send(RuntimeCmd::MarkRead(conv_id));
            app.tab = Tab::Chats;
        }
        PaletteAction::InspectNode(key_hex) => {
            app.mesh_query.search.clear();
            let filtered = app.filtered_mesh();
            if let Some(idx) = filtered
                .contacts
                .iter()
                .position(|c| c.public_key.eq_ignore_ascii_case(&key_hex))
            {
                app.mesh_selected = idx;
            }
            app.tab = Tab::Mesh;
        }
        PaletteAction::NewChat => {
            app.tab = Tab::Chats;
            app.modal = Modal::NewChat {
                mode: NewChatMode::PasteShare,
                field: 0,
                input1: String::new(),
                input2: String::new(),
                error: None,
            };
        }
        PaletteAction::WhoHears => {
            app.tab = Tab::Mesh;
            rt.send(RuntimeCmd::SendNodeDiscover { filter: 0 });
            app.modal = Modal::WhoHears {
                selected: 0,
                survey_active: false,
            };
        }
        PaletteAction::OpenTidy => {
            app.tab = Tab::Mesh;
            app.modal = Modal::Tidy {
                days_idx: 2,
                selected: 0,
                view_removed: false,
            };
        }
        PaletteAction::AdvertNearby => {
            rt.send(RuntimeCmd::SendAdvert { flood: false });
            app.set_toast("Sent zero-hop advert");
        }
        PaletteAction::AdvertFlood => {
            rt.send(RuntimeCmd::SendAdvert { flood: true });
            app.set_toast("Sent flood advert");
        }
        PaletteAction::ScanBle => {
            app.tab = Tab::Connect;
            app.start_ble_scan();
        }
        PaletteAction::RefreshSerial => {
            app.tab = Tab::Connect;
            app.refresh_serial_ports();
        }
        PaletteAction::RefreshContacts => {
            rt.send(RuntimeCmd::RefreshContacts);
            app.set_toast("Refreshing contacts...");
        }
        PaletteAction::Resync => {
            rt.send(RuntimeCmd::Resync);
            app.set_toast("Resyncing radio...");
        }
        PaletteAction::ExportBackup => do_export_backup(app),
        PaletteAction::ExportHistoryMarkdown => do_export_history(app, HistoryExportFormat::Markdown),
        PaletteAction::ToggleFrameRecording => {
            app.recording_frames = !app.recording_frames;
            rt.send(RuntimeCmd::SetRecordFrames(app.recording_frames));
            app.set_toast(format!(
                "Frame recording {}",
                if app.recording_frames { "ON" } else { "OFF" }
            ));
        }
        PaletteAction::RefreshOwnStats => {
            rt.send(RuntimeCmd::RequestOwnStats);
            rt.send(RuntimeCmd::SendOwnTelemetryReq);
            rt.send(RuntimeCmd::RefreshBattery);
            app.set_toast("Refreshing own stats & telemetry...");
        }
        PaletteAction::Disconnect => {
            rt.send(RuntimeCmd::Disconnect);
        }
    }
}

// =============================================================================
// 1:Chats
// =============================================================================

fn handle_chats_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    if app.chat_search_active {
        match key.code {
            KeyCode::Esc | KeyCode::Enter => app.chat_search_active = false,
            KeyCode::Backspace => {
                app.chat_search.pop();
                app.chat_selected = 0;
            }
            KeyCode::Char(c) => {
                app.chat_search.push(c);
                app.chat_selected = 0;
            }
            _ => {}
        }
        return;
    }

    if app.chat_input_active {
        match key.code {
            KeyCode::Esc => app.chat_input_active = false,
            KeyCode::Enter => {
                let text = app.chat_input.trim().to_string();
                if !text.is_empty() {
                    if let Some(conv) = app.selected_conversation() {
                        let budget = app.composer_budget();
                        let parts: Vec<String> = match budget {
                            Some(b) if !b.fits && b.suggested_parts.len() > 1 => b.suggested_parts,
                            _ => vec![text],
                        };
                        let flood = app.chat_flood_next;
                        let part_count = parts.len();
                        for part in parts {
                            match &conv {
                                ConversationItem::Channel { index, .. } => {
                                    rt.send(RuntimeCmd::SendChannelOptions {
                                        index: *index,
                                        text: part,
                                        original: None,
                                    });
                                }
                                ConversationItem::Direct { key_hex, .. } => {
                                    rt.send(RuntimeCmd::SendDirectOptions {
                                        key_hex: key_hex.clone(),
                                        text: part,
                                        flood,
                                        original: None,
                                    });
                                }
                            }
                        }
                        if part_count > 1 {
                            app.set_toast(format!("Sent {part_count}-part message"));
                        }
                        app.chat_flood_next = false;
                        app.chat_input.clear();
                        app.chat_scroll_from_bottom = 0;
                        app.chat_msg_selected = None;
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

    // Message selection via Alt+Up / Alt+Down or [ / ]
    if key.modifiers.contains(KeyModifiers::ALT) && key.code == KeyCode::Up {
        select_prev_chat_msg(app);
        return;
    }
    if key.modifiers.contains(KeyModifiers::ALT) && key.code == KeyCode::Down {
        select_next_chat_msg(app);
        return;
    }

    let convs = app.conversations();
    match key.code {
        KeyCode::Char('/') => {
            app.chat_search_active = true;
        }
        KeyCode::Esc => {
            if app.chat_msg_selected.is_some() {
                app.chat_msg_selected = None;
            } else if !app.chat_search.is_empty() {
                app.chat_search.clear();
                app.chat_selected = 0;
            }
        }
        KeyCode::Char('[') => select_prev_chat_msg(app),
        KeyCode::Char(']') => select_next_chat_msg(app),
        KeyCode::Char('j') | KeyCode::Down => {
            if !convs.is_empty() {
                app.chat_selected = (app.chat_selected + 1).min(convs.len() - 1);
                app.chat_scroll_from_bottom = 0;
                app.chat_msg_selected = None;
                if let Some(sel) = convs.get(app.chat_selected) {
                    let cid = sel.conv_id().to_string();
                    rt.send(RuntimeCmd::Focus(Some(cid.clone())));
                    rt.send(RuntimeCmd::SetViewing {
                        conversation: Some(cid),
                        at_bottom: true,
                    });
                }
            }
        }
        KeyCode::Char('k') | KeyCode::Up => {
            if !convs.is_empty() {
                app.chat_selected = app.chat_selected.saturating_sub(1);
                app.chat_scroll_from_bottom = 0;
                app.chat_msg_selected = None;
                if let Some(sel) = convs.get(app.chat_selected) {
                    let cid = sel.conv_id().to_string();
                    rt.send(RuntimeCmd::Focus(Some(cid.clone())));
                    rt.send(RuntimeCmd::SetViewing {
                        conversation: Some(cid),
                        at_bottom: true,
                    });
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
                let cid = sel.conv_id().to_string();
                rt.send(RuntimeCmd::MarkRead(cid.clone()));
                rt.send(RuntimeCmd::ClearUnreadReactions { conversation: cid });
            }
        }
        KeyCode::Char('p') => {
            if let Some(sel) = app.selected_conversation() {
                let cid = sel.conv_id().to_string();
                let title = sel.title();
                let pinned = app.cfg.toggle_pinned(&cid);
                app.save_cfg();
                app.set_toast(if pinned {
                    format!("Pinned {title}")
                } else {
                    format!("Unpinned {title}")
                });
            }
        }
        KeyCode::Char('n') => {
            app.modal = Modal::NewChat {
                mode: NewChatMode::PasteShare,
                field: 0,
                input1: String::new(),
                input2: String::new(),
                error: None,
            };
        }
        KeyCode::Char('c') => {
            if let Some(ConversationItem::Channel { index, conv_id, .. }) =
                app.selected_conversation()
            {
                if let Some(ch) = app.snapshot.channels.iter().find(|c| c.index == index) {
                    let region = app
                        .snapshot
                        .channel_regions
                        .get(&conv_id)
                        .cloned()
                        .unwrap_or_default();
                    app.modal = Modal::ChannelInfo {
                        index: ch.index,
                        name: ch.name.clone(),
                        secret: ch.secret.clone(),
                        region,
                        editing_region: false,
                    };
                }
            } else {
                app.set_toast("Select a channel to view channel info");
            }
        }
        KeyCode::Char('d') => {
            if let Some((conv, msg)) = app.selected_chat_message() {
                app.modal = Modal::MessageDetails {
                    conversation: conv,
                    message_id: msg.id,
                };
            } else {
                app.set_toast("No message to inspect");
            }
        }
        KeyCode::Char('e') => {
            if let Some((conv, msg)) = app.selected_chat_message() {
                app.modal = Modal::ReactionPicker {
                    conversation: conv,
                    message_id: msg.id,
                    selected: 0,
                };
            } else {
                app.set_toast("No message to react to");
            }
        }
        KeyCode::Char('R') => {
            if let Some((conv, msg)) = app.selected_chat_message() {
                let flood = app.chat_flood_next
                    || matches!(msg.status, MessageStatus::Failed | MessageStatus::Unheard);
                rt.send(RuntimeCmd::RetryMessage {
                    conversation: conv,
                    message_id: msg.id,
                    flood,
                });
                app.set_toast(if flood {
                    "Flood-retrying message..."
                } else {
                    "Retrying message..."
                });
            } else {
                app.set_toast("No message selected to retry");
            }
        }
        KeyCode::Char('x') => {
            if let Some((conv, msg)) = app.selected_chat_message() {
                let preview: String = msg.text.chars().take(40).collect();
                app.modal = Modal::Confirm {
                    title: "Delete Message".into(),
                    message: format!("Delete message \"{preview}\"?"),
                    danger: true,
                    action: ConfirmAction::DeleteMessage {
                        conversation: conv,
                        message_id: msg.id,
                    },
                };
            }
        }
        KeyCode::Char('X') => {
            if let Some(sel) = app.selected_conversation() {
                app.modal = Modal::Confirm {
                    title: "Clear Conversation".into(),
                    message: format!("Delete all messages in '{}'?", sel.title()),
                    danger: true,
                    action: ConfirmAction::ClearConversation {
                        conversation: sel.conv_id().to_string(),
                    },
                };
            }
        }
        KeyCode::Char('f') => {
            app.chat_flood_next = !app.chat_flood_next;
            app.set_toast(if app.chat_flood_next {
                "Flood mode ON for next direct send"
            } else {
                "Flood mode OFF (use learned route)"
            });
        }
        KeyCode::Char('g') => {
            if app.catchup_status.as_ref().is_some_and(|s| s.active) {
                rt.send(RuntimeCmd::RunOwnCli {
                    command: "catchup status".into(),
                });
                app.set_toast("Refreshing catch-up status...");
            } else {
                rt.send(RuntimeCmd::RunOwnCli {
                    command: "catchup".into(),
                });
                rt.send(RuntimeCmd::RunOwnCli {
                    command: "catchup status".into(),
                });
                app.catchup_peer_name = Some("Spooler".into());
                app.set_toast("Requested offline archive catch-up...");
            }
        }
        KeyCode::Char('G') => {
            rt.send(RuntimeCmd::RunOwnCli {
                command: "catchup stop".into(),
            });
            rt.send(RuntimeCmd::RunOwnCli {
                command: "catchup status".into(),
            });
            app.set_toast("Stopped companion catch-up");
        }
        _ => {}
    }
}

fn select_prev_chat_msg(app: &mut AppState) {
    let len = app.current_chat_messages().len();
    if len == 0 {
        return;
    }
    app.chat_msg_selected = Some(match app.chat_msg_selected {
        None => len - 1,
        Some(idx) => idx.saturating_sub(1),
    });
}

fn select_next_chat_msg(app: &mut AppState) {
    let len = app.current_chat_messages().len();
    if len == 0 {
        return;
    }
    app.chat_msg_selected = Some(match app.chat_msg_selected {
        None => len - 1,
        Some(idx) => (idx + 1).min(len - 1),
    });
}

// =============================================================================
// 2:Mesh
// =============================================================================

fn handle_mesh_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    if app.mesh_search_active {
        match key.code {
            KeyCode::Esc | KeyCode::Enter => app.mesh_search_active = false,
            KeyCode::Backspace => {
                app.mesh_query.search.pop();
                app.mesh_selected = 0;
            }
            KeyCode::Char(c) => {
                app.mesh_query.search.push(c);
                app.mesh_selected = 0;
            }
            _ => {}
        }
        return;
    }

    let count = app.filtered_mesh().contacts.len();
    match key.code {
        KeyCode::Char('/') => app.mesh_search_active = true,
        KeyCode::Esc => {
            if !app.mesh_query.search.is_empty() {
                app.mesh_query.search.clear();
                app.mesh_selected = 0;
            }
        }
        KeyCode::Down | KeyCode::Char('j') => {
            if count > 0 {
                app.mesh_selected = (app.mesh_selected + 1).min(count - 1);
                app.mesh_detail_scroll = 0;
            }
        }
        KeyCode::Up => {
            app.mesh_selected = app.mesh_selected.saturating_sub(1);
            app.mesh_detail_scroll = 0;
        }
        KeyCode::PageUp => {
            app.mesh_detail_scroll = app.mesh_detail_scroll.saturating_sub(6);
        }
        KeyCode::PageDown => {
            app.mesh_detail_scroll = app.mesh_detail_scroll.saturating_add(6);
        }
        KeyCode::Char('F') => {
            if app.mesh_spoolers_only {
                app.mesh_spoolers_only = false;
                app.mesh_query.filter = next_node_filter(meshcore_domain::node_order::NodeFilter::Repeaters);
            } else if app.mesh_query.filter == meshcore_domain::node_order::NodeFilter::Repeaters {
                app.mesh_spoolers_only = true;
            } else {
                app.mesh_query.filter = next_node_filter(app.mesh_query.filter);
            }
            app.mesh_selected = 0;
            app.set_toast(format!(
                "Mesh filter: {}",
                if app.mesh_spoolers_only {
                    "Spoolers"
                } else {
                    node_filter_label(app.mesh_query.filter)
                }
            ));
        }
        KeyCode::Char('S') => {
            app.mesh_query.sort = next_node_sort(app.mesh_query.sort);
            app.mesh_selected = 0;
            app.set_toast(format!(
                "Mesh sort: {}",
                node_sort_label(app.mesh_query.sort)
            ));
        }
        KeyCode::Char('H') => {
            let cur_idx = MESH_SILENT_OPTIONS
                .iter()
                .position(|&opt| opt == app.mesh_query.silent_days)
                .unwrap_or(0);
            let next = MESH_SILENT_OPTIONS[(cur_idx + 1) % MESH_SILENT_OPTIONS.len()];
            app.mesh_query.silent_days = next;
            app.mesh_selected = 0;
            app.set_toast(match next {
                None => "Hide silent: Off".into(),
                Some(d) => format!("Hide silent: >={d}d"),
            });
        }
        KeyCode::Char('v') => {
            app.mesh_subview = app.mesh_subview.next();
            app.mesh_detail_scroll = 0;
        }
        KeyCode::Char('w') => {
            rt.send(RuntimeCmd::SendNodeDiscover { filter: 0 });
            app.modal = Modal::WhoHears {
                selected: 0,
                survey_active: false,
            };
        }
        KeyCode::Char('W') => {
            rt.send(RuntimeCmd::SendSurveyAsk);
            app.modal = Modal::WhoHears {
                selected: 0,
                survey_active: true,
            };
        }
        KeyCode::Char('T') => {
            app.modal = Modal::Tidy {
                days_idx: 2,
                selected: 0,
                view_removed: false,
            };
        }
        KeyCode::Enter => {
            if let Some(node) = app.selected_node() {
                let target_conv = meshcore_session::contact_conversation(&node.public_key);
                app.chat_search.clear();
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
                    relearn_flood: false,
                };
            }
        }
        KeyCode::Char('L') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::Logout {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Logged out of {}", node.name));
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
        KeyCode::Char('N') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::RoutingFetchAllNeighbours {
                    key_hex: node.public_key,
                    force: true,
                });
                app.set_toast(format!("Fetching all neighbours from {}...", node.name));
            }
        }
        KeyCode::Char('p') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::SendPathDiscovery {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Path discovery to {}...", node.name));
            }
        }
        KeyCode::Char('P') => {
            if let Some(node) = app.selected_node() {
                let running = app
                    .routing_snapshot
                    .pings
                    .get(&node.public_key.to_ascii_lowercase())
                    .is_some_and(|p| p.running);
                if running {
                    rt.send(RuntimeCmd::RoutingStopPing {
                        key_hex: node.public_key,
                    });
                    app.set_toast(format!("Stopped ping to {}", node.name));
                } else {
                    rt.send(RuntimeCmd::RoutingPing {
                        key_hex: node.public_key,
                        via: None,
                    });
                    app.set_toast(format!("Pinging {}...", node.name));
                }
            }
        }
        KeyCode::Char('D') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::RoutingFindWayRound {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Finding detour route to {}...", node.name));
            }
        }
        KeyCode::Char('z') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::ResetContactPath {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Reset path for {}", node.name));
            }
        }
        KeyCode::Char('u') => {
            if let Some(node) = app.selected_node() {
                let pinned = app.is_contact_flood_pinned(&node.public_key);
                rt.send(RuntimeCmd::SetFloodPinned {
                    key_hex: node.public_key,
                    flood: !pinned,
                });
                app.set_toast(format!(
                    "Flood pin {} for {}",
                    if !pinned { "ON" } else { "OFF" },
                    node.name
                ));
            }
        }
        KeyCode::Char('o') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::RequestOwnerInfo {
                    key_hex: node.public_key.clone(),
                });
                rt.send(RuntimeCmd::RequestNodeMcrs {
                    key_hex: node.public_key.clone(),
                });
                rt.send(RuntimeCmd::RequestAccessList {
                    key_hex: node.public_key,
                });
                app.set_toast(format!("Requested owner/MCRS/ACL from {}", node.name));
            }
        }
        KeyCode::Char('k') | KeyCode::Char('*') => {
            if let Some(node) = app.selected_node() {
                let fav = AppState::is_contact_favourite(&node);
                rt.send(RuntimeCmd::SetContactFavourite {
                    key_hex: node.public_key,
                    favourite: !fav,
                });
                app.set_toast(if !fav {
                    format!("Starred {}", node.name)
                } else {
                    format!("Unstarred {}", node.name)
                });
            }
        }
        KeyCode::Char('m') => {
            if let Some(node) = app.selected_node() {
                app.modal = Modal::RenameContact {
                    key_hex: node.public_key,
                    current_name: node.name.clone(),
                    value: node.name,
                    error: None,
                };
            }
        }
        KeyCode::Char('g') => {
            if let Some(node) = app.selected_node() {
                let uri = contact_share_uri(&node).unwrap_or_else(|e| format!("URI error: {e}"));
                app.modal = Modal::ShareContact {
                    name: node.name,
                    key_hex: node.public_key,
                    uri,
                };
            }
        }
        KeyCode::Char('G') => {
            if let Some(node) = app.selected_node() {
                let pfx = &node.public_key[..node.public_key.len().min(12)];
                rt.send(RuntimeCmd::RunOwnCli {
                    command: format!("catchup {pfx}"),
                });
                rt.send(RuntimeCmd::RunOwnCli {
                    command: "catchup status".into(),
                });
                app.catchup_peer_name = Some(node.name.clone());
                app.set_toast(format!("Started catch-up from {}...", node.name));
            }
        }
        KeyCode::Char('U') => {
            if let Some(node) = app.selected_node() {
                rt.send(RuntimeCmd::SendCli {
                    key_hex: node.public_key.clone(),
                    command: "spooler stats".into(),
                });
                rt.send(RuntimeCmd::SendCli {
                    key_hex: node.public_key,
                    command: "spooler acl list".into(),
                });
                app.set_toast(format!("Requested Spooler stats & ACL from {}", node.name));
            }
        }
        KeyCode::Char('K') => {
            if let Some(node) = app.selected_node() {
                let (from_lat, from_lon, freq_mhz) = app
                    .snapshot
                    .self_info
                    .as_ref()
                    .map(|s| (s.lat, s.lon, s.frequency_khz as f64 / 1000.0))
                    .unwrap_or((0.0, 0.0, 869.525));
                app.modal = Modal::Los {
                    target_name: node.name,
                    target_key: node.public_key,
                    from_lat,
                    from_lon,
                    to_lat: node.lat,
                    to_lon: node.lon,
                    from_h_m: 10.0,
                    to_h_m: 10.0,
                    freq_mhz: if freq_mhz > 100.0 { freq_mhz } else { 869.525 },
                    focus_from_h: true,
                };
            } else {
                app.set_toast("Select a node first for Line-of-Sight");
            }
        }
        KeyCode::Char('r') => {
            rt.send(RuntimeCmd::RefreshContacts);
            app.set_toast("Refreshing contacts...");
        }
        _ => {}
    }
}

// =============================================================================
// 3:Console
// =============================================================================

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
                let prepared = prepare_console_command(&app.console_input);
                if !prepared.is_empty() {
                    if is_dangerous_command(&prepared) {
                        let target_label = match &app.console_target {
                            ConsoleTarget::OwnRadio => "Own Radio".to_string(),
                            ConsoleTarget::Node { name, .. } => format!("node '{name}'"),
                        };
                        let masked = mask_sensitive_command(&prepared);
                        app.modal = Modal::Confirm {
                            title: "Confirm Dangerous CLI Command".into(),
                            message: format!("Run `{masked}` on {target_label}?"),
                            danger: true,
                            action: ConfirmAction::DangerousCli {
                                target: app.console_target.clone(),
                                command: prepared,
                            },
                        };
                    } else {
                        app.console_history.push(mask_sensitive_command(&prepared));
                        app.console_hist_pos = None;
                        match &app.console_target {
                            ConsoleTarget::OwnRadio => {
                                rt.send(RuntimeCmd::RunOwnCli { command: prepared });
                            }
                            ConsoleTarget::Node { key_hex, .. } => {
                                rt.send(RuntimeCmd::SendCli {
                                    key_hex: key_hex.clone(),
                                    command: prepared,
                                });
                            }
                        }
                        app.console_input.clear();
                        app.console_scroll_from_bottom = 0;
                    }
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
                        app.set_toast("Select a node in [2:Mesh] first");
                        ConsoleTarget::OwnRadio
                    }
                }
                ConsoleTarget::Node { .. } => ConsoleTarget::OwnRadio,
            };
        }
        KeyCode::Char('C') => match &app.console_target {
            ConsoleTarget::OwnRadio => {
                rt.send(RuntimeCmd::ClearOwnConsole);
                app.set_toast("Cleared Own Radio console");
            }
            ConsoleTarget::Node { key_hex, name } => {
                rt.send(RuntimeCmd::ClearConsole {
                    key_hex: key_hex.clone(),
                });
                app.set_toast(format!("Cleared console for {name}"));
            }
        },
        KeyCode::Char('k') | KeyCode::Up => {
            app.console_scroll_from_bottom = app.console_scroll_from_bottom.saturating_add(1);
        }
        KeyCode::Char('j') | KeyCode::Down => {
            app.console_scroll_from_bottom = app.console_scroll_from_bottom.saturating_sub(1);
        }
        KeyCode::PageUp => {
            app.console_scroll_from_bottom = app.console_scroll_from_bottom.saturating_add(8);
        }
        KeyCode::PageDown => {
            app.console_scroll_from_bottom = app.console_scroll_from_bottom.saturating_sub(8);
        }
        _ => {}
    }
}

// =============================================================================
// 4:Radio
// =============================================================================

fn handle_radio_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    let total = RadioMenuItem::ALL.len();
    let item = RadioMenuItem::ALL[app.radio_selected.min(total - 1)];

    match key.code {
        KeyCode::Char('j') | KeyCode::Down => {
            app.radio_selected = (app.radio_selected + 1).min(total - 1);
        }
        KeyCode::Char('k') | KeyCode::Up => {
            app.radio_selected = app.radio_selected.saturating_sub(1);
        }
        KeyCode::Left | KeyCode::Char('-') => adjust_radio_item(app, item, -1, rt),
        KeyCode::Right | KeyCode::Char('+') | KeyCode::Char('=') => {
            adjust_radio_item(app, item, 1, rt)
        }
        KeyCode::Enter => activate_radio_item(app, item, rt),
        KeyCode::Char('r') => match item {
            RadioMenuItem::WifiRefresh | RadioMenuItem::WifiToggle | RadioMenuItem::WifiNetwork => {
                rt.send(RuntimeCmd::ReadWifi);
                app.set_toast("Reading Wi-Fi status...");
            }
            RadioMenuItem::AutoAddConfig => {
                rt.send(RuntimeCmd::GetAutoAddConfig);
                app.set_toast("Reading auto-add config...");
            }
            RadioMenuItem::TuningParams => {
                rt.send(RuntimeCmd::RefreshTuning);
                app.set_toast("Reading tuning params...");
            }
            RadioMenuItem::CustomVars => {
                rt.send(RuntimeCmd::RefreshCustomVars);
                app.set_toast("Reading custom vars...");
            }
            RadioMenuItem::CompanionAlerts => {
                let link = app.alerts.link;
                rt.send(RuntimeCmd::RequestAlerts);
                if link > 0 {
                    rt.send(RuntimeCmd::CompanionAlerts {
                        link,
                        op: alerts::GET,
                        draft: Vec::new(),
                    });
                }
                app.set_toast("Refreshing companion alerts...");
            }
            _ => {
                rt.send(RuntimeCmd::RequestOwnStats);
                rt.send(RuntimeCmd::SendOwnTelemetryReq);
                rt.send(RuntimeCmd::RefreshBattery);
                app.set_toast("Refreshed own stats & telemetry");
            }
        },
        KeyCode::Char('t') if item == RadioMenuItem::CompanionAlerts => {
            let link = app.alerts.link;
            if link > 0 {
                let profile = app
                    .alerts
                    .report
                    .as_ref()
                    .map(|r| r.profile.to_vec())
                    .unwrap_or_else(|| vec![1, 1, 0, 0xFF, 0xFF, 0xFF, 0xFF]);
                rt.send(RuntimeCmd::CompanionAlerts {
                    link,
                    op: alerts::TEST,
                    draft: profile,
                });
                app.set_toast("Triggered companion alert test");
            } else {
                app.set_toast("Companion alerts not available on this radio");
            }
        }
        KeyCode::Char('x') => match item {
            RadioMenuItem::CompanionAlerts => {
                let link = app.alerts.link;
                if link > 0 {
                    rt.send(RuntimeCmd::CompanionAlerts {
                        link,
                        op: alerts::SILENCE,
                        draft: Vec::new(),
                    });
                    app.set_toast("Silenced companion alerts");
                }
            }
            RadioMenuItem::RegionSurvey => {
                rt.send(RuntimeCmd::ClearRegionSurvey);
                app.set_toast("Cleared region survey");
            }
            _ => {}
        },
        _ => {}
    }
}

fn adjust_radio_item(app: &mut AppState, item: RadioMenuItem, delta: i32, rt: &RuntimeHandle) {
    match item {
        RadioMenuItem::ApplyPreset => {
            let len = RADIO_PRESETS.len() as i32;
            app.radio_preset_idx = (app.radio_preset_idx as i32 + delta).rem_euclid(len) as usize;
        }
        RadioMenuItem::TxPower => {
            if let Some(si) = &app.snapshot.self_info {
                let max_p = si.max_tx_power.max(1);
                let next = (si.tx_power as i32 + delta).clamp(0, max_p as i32) as i8;
                rt.send(RuntimeCmd::SetTxPower(next));
                app.set_toast(format!("Set TX power to {next} dBm"));
            }
        }
        RadioMenuItem::PathHashMode => {
            let cur = app
                .snapshot
                .device_info
                .as_ref()
                .and_then(|d| d.path_hash_mode)
                .unwrap_or(0) as i32;
            let next = (cur + delta).rem_euclid(3) as u8;
            rt.send(RuntimeCmd::SetPathHashMode(next));
            app.set_toast(format!("Set path hash mode: {}-byte", next + 1));
        }
        RadioMenuItem::SendTries => {
            let cur = app.cfg.send_tries.clamp(1, 10) as i32;
            let next = (cur + delta).clamp(1, 10) as u8;
            app.cfg.send_tries = next;
            app.save_cfg();
            rt.send(RuntimeCmd::SetSendTries(next));
            app.set_toast(format!("Send tries set to {next}"));
        }
        RadioMenuItem::BatteryChemistry => {
            let all = BatteryChemistry::ALL;
            let cur = all
                .iter()
                .position(|&c| c == app.cfg.battery_chemistry)
                .unwrap_or(0) as i32;
            let next = all[(cur + delta).rem_euclid(all.len() as i32) as usize];
            app.cfg.battery_chemistry = next;
            app.save_cfg();
            app.set_toast(format!("Battery chemistry: {}", next.code()));
        }
        RadioMenuItem::WifiToggle => {
            let cur = app
                .snapshot
                .wifi_state
                .as_ref()
                .is_some_and(|w| w.enabled);
            rt.send(RuntimeCmd::SetWifiEnabled(!cur));
            app.set_toast(format!("Wi-Fi {}", if !cur { "enabled" } else { "disabled" }));
        }
        RadioMenuItem::ExportHistory => {
            let formats = [
                HistoryExportFormat::Json,
                HistoryExportFormat::Markdown,
                HistoryExportFormat::Text,
            ];
            let cur = formats
                .iter()
                .position(|&f| f == app.history_format)
                .unwrap_or(1) as i32;
            app.history_format = formats[(cur + delta).rem_euclid(3) as usize];
        }
        _ => {}
    }
}

fn activate_radio_item(app: &mut AppState, item: RadioMenuItem, rt: &RuntimeHandle) {
    match item {
        RadioMenuItem::RadioName => {
            let cur = app
                .snapshot
                .self_info
                .as_ref()
                .map(|s| s.name.clone())
                .unwrap_or_default();
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::RadioName,
                title: "Set Radio Name".into(),
                hint: "Up to 31 UTF-8 bytes".into(),
                labels: vec!["Name".into()],
                inputs: vec![cur],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::LatLon => {
            let (lat, lon) = app
                .snapshot
                .self_info
                .as_ref()
                .map(|s| (format!("{:.6}", s.lat), format!("{:.6}", s.lon)))
                .unwrap_or_else(|| ("0.0".into(), "0.0".into()));
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::LatLon,
                title: "Set Advertised Location".into(),
                hint: "Decimal degrees (Tab to switch fields)".into(),
                labels: vec!["Latitude".into(), "Longitude".into()],
                inputs: vec![lat, lon],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::OwnShareUri => {
            if let Some(si) = &app.snapshot.self_info {
                let uri = self_share_uri(si).unwrap_or_else(|e| format!("Error: {e}"));
                app.modal = Modal::OwnUriView { uri };
            } else {
                app.set_toast("Connect a radio to view own share URI");
            }
        }
        RadioMenuItem::SyncClock => {
            rt.send(RuntimeCmd::SyncOwnClock { slack_secs: 5 });
            app.set_toast("Synced radio clock to host");
        }
        RadioMenuItem::SyncTimeZone => {
            let offset_min = Local::now().offset().local_minus_utc() / 60;
            rt.send(RuntimeCmd::SyncTimeZone {
                tz_offset_min: offset_min,
            });
            app.set_toast(format!("Synced time zone (UTC{:+})", offset_min / 60));
        }
        RadioMenuItem::ApplyPreset => {
            let p = RADIO_PRESETS[app.radio_preset_idx.min(RADIO_PRESETS.len() - 1)];
            rt.send(RuntimeCmd::SetRadioParams {
                frequency_khz: p.frequency_khz,
                bandwidth_hz: p.bandwidth_hz,
                spreading_factor: p.spreading_factor,
                coding_rate: p.coding_rate,
            });
            app.set_toast(format!("Applied preset {} ({})", p.name_en, p.id));
        }
        RadioMenuItem::CustomRf => {
            let (f, bw, sf, cr, rep) = app
                .snapshot
                .self_info
                .as_ref()
                .map(|s| {
                    let r = app
                        .snapshot
                        .device_info
                        .as_ref()
                        .and_then(|d| d.repeat_enabled)
                        .map(|b| if b { "on" } else { "off" })
                        .unwrap_or("");
                    (
                        s.frequency_khz.to_string(),
                        s.bandwidth_hz.to_string(),
                        s.spreading_factor.to_string(),
                        s.coding_rate.to_string(),
                        r.to_string(),
                    )
                })
                .unwrap_or_else(|| {
                    (
                        "869525".into(),
                        "250000".into(),
                        "11".into(),
                        "5".into(),
                        String::new(),
                    )
                });
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::CustomRf,
                title: "Custom LoRa RF Parameters".into(),
                hint: "Tab to switch fields; Repeat: blank / on / off".into(),
                labels: vec![
                    "Frequency (kHz)".into(),
                    "Bandwidth (Hz)".into(),
                    "Spreading Factor (5-12)".into(),
                    "Coding Rate (5-8)".into(),
                    "Repeat (on/off/blank)".into(),
                ],
                inputs: vec![f, bw, sf, cr, rep],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::TxPower => {
            let cur = app
                .snapshot
                .self_info
                .as_ref()
                .map(|s| s.tx_power.to_string())
                .unwrap_or_else(|| "20".into());
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::TxPower,
                title: "Set TX Power".into(),
                hint: "Transmit power in dBm (or use Left/Right inline)".into(),
                labels: vec!["TX Power (dBm)".into()],
                inputs: vec![cur],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::PathHashMode
        | RadioMenuItem::SendTries
        | RadioMenuItem::BatteryChemistry
        | RadioMenuItem::WifiToggle => {
            adjust_radio_item(app, item, 1, rt);
        }
        RadioMenuItem::WifiRefresh => {
            rt.send(RuntimeCmd::ReadWifi);
            app.set_toast("Refreshing Wi-Fi status...");
        }
        RadioMenuItem::WifiNetwork => {
            let ssid = app
                .snapshot
                .wifi_state
                .as_ref()
                .and_then(|w| w.ssid.clone())
                .unwrap_or_default();
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::WifiNetwork,
                title: "Set Wi-Fi Network".into(),
                hint: "Tab to switch between SSID and Password".into(),
                labels: vec!["SSID".into(), "Password".into()],
                inputs: vec![ssid, String::new()],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::FloodScope => {
            let cur = app.snapshot.flood_region.clone().unwrap_or_default();
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::FloodScope,
                title: "Default Flood Scope Region".into(),
                hint: "Leave blank to clear scope (global flood)".into(),
                labels: vec!["Region name".into()],
                inputs: vec![cur],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::RegionSurvey => {
            rt.send(RuntimeCmd::StartRegionSurvey {
                listen_ms: Some(15_000),
            });
            app.set_toast("Started Region Survey (listening 15s)...");
        }
        RadioMenuItem::AutoAddConfig => {
            let (cfg, hops) = app
                .snapshot
                .auto_add_config
                .map(|a| (a.config.to_string(), a.max_hops.to_string()))
                .unwrap_or_else(|| ("0".into(), "4".into()));
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::AutoAddConfig,
                title: "Auto-Add Contacts Config".into(),
                hint: "Press `r` on menu to refresh from radio first".into(),
                labels: vec!["Config bitmask (0..255)".into(), "Max hops (0..64)".into()],
                inputs: vec![cfg, hops],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::TuningParams => {
            let (rx, air) = app
                .snapshot
                .tuning
                .map(|t| (format!("{:.2}", t.rx_delay_base), format!("{:.2}", t.airtime_factor)))
                .unwrap_or_else(|| ("1.00".into(), "1.00".into()));
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::TuningParams,
                title: "Radio Tuning Params".into(),
                hint: "RX delay base & airtime factor".into(),
                labels: vec!["RX Delay Base".into(), "Airtime Factor".into()],
                inputs: vec![rx, air],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::CustomVars => {
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::CustomVar,
                title: "Set Custom Variable".into(),
                hint: "Press `r` on menu to refresh current vars".into(),
                labels: vec!["Name".into(), "Value".into()],
                inputs: vec![String::new(), String::new()],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::OwnStatsTelemetry => {
            rt.send(RuntimeCmd::RequestOwnStats);
            rt.send(RuntimeCmd::SendOwnTelemetryReq);
            rt.send(RuntimeCmd::RefreshBattery);
            app.set_toast("Requested own stats, telemetry & battery");
        }
        RadioMenuItem::CompanionAlerts => {
            let link = app.alerts.link;
            rt.send(RuntimeCmd::RequestAlerts);
            if link > 0 {
                rt.send(RuntimeCmd::CompanionAlerts {
                    link,
                    op: alerts::GET,
                    draft: Vec::new(),
                });
                app.set_toast("Refreshed Companion Alerts (t=Test, x=Silence)");
            } else {
                app.set_toast("Companion Alerts require MCEP v4 companion firmware");
            }
        }
        RadioMenuItem::SetBlePin => {
            let cur = app
                .snapshot
                .device_info
                .as_ref()
                .map(|d| d.ble_pin.to_string())
                .unwrap_or_else(|| "0".into());
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::BlePin,
                title: "Set BLE Pairing PIN".into(),
                hint: "Enter 6-digit PIN or 0 for dynamic/off".into(),
                labels: vec!["BLE PIN".into()],
                inputs: vec![cur],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::ExportPrivateKey => {
            rt.send(RuntimeCmd::ExportPrivateKey);
            app.modal = Modal::PrivateKeyView { revealed: false };
        }
        RadioMenuItem::ExportBackup => do_export_backup(app),
        RadioMenuItem::RestoreBackup => {
            let default_path = latest_backup_path()
                .map(|p| p.display().to_string())
                .unwrap_or_else(|| storage::backups_dir().display().to_string());
            app.modal = Modal::RadioEdit {
                kind: RadioEditKind::RestoreBackupPath,
                title: "Restore Backup JSON".into(),
                hint: "Path to ommesh-backup JSON file (previews before applying)".into(),
                labels: vec!["Backup File Path".into()],
                inputs: vec![default_path],
                field: 0,
                error: None,
            };
        }
        RadioMenuItem::ExportHistory => do_export_history(app, app.history_format),
        RadioMenuItem::RebootRadio => {
            app.modal = Modal::Confirm {
                title: "Reboot Radio".into(),
                message: "Reboot the connected MeshCore companion radio now?".into(),
                danger: true,
                action: ConfirmAction::RebootRadio,
            };
        }
        RadioMenuItem::PowerOff => {
            app.modal = Modal::Confirm {
                title: "Power Off Radio".into(),
                message: "Power off the connected MeshCore companion radio?".into(),
                danger: true,
                action: ConfirmAction::PowerOff,
            };
        }
        RadioMenuItem::FactoryReset => {
            app.modal = Modal::Confirm {
                title: "FACTORY RESET RADIO".into(),
                message: "ERASE ALL contacts, channels, keys & settings on radio? Cannot be undone!"
                    .into(),
                danger: true,
                action: ConfirmAction::FactoryReset,
            };
        }
    }
}

fn do_export_backup(app: &mut AppState) {
    let radio_name = app
        .snapshot
        .self_info
        .as_ref()
        .map(|s| s.name.as_str())
        .unwrap_or("radio");
    let now = now_ms();
    let tz = Local::now().offset().local_minus_utc() / 60;
    let fname = default_backup_filename(radio_name, now, tz);
    let path = storage::backup_file_path(&fname);
    let opts = BackupExportOptions::with_app_name(app.cfg.app_name.clone());
    match write_backup_file(&path, &app.snapshot, &opts, now) {
        Ok(_) => {
            app.set_toast(format!("Backup saved: {}", path.display()));
            app.push_log(format!("Exported backup to {}", path.display()));
        }
        Err(e) => {
            app.set_toast(format!("Backup failed: {e}"));
        }
    }
}

fn do_export_history(app: &mut AppState, fmt: HistoryExportFormat) {
    let radio_name = app
        .snapshot
        .self_info
        .as_ref()
        .map(|s| s.name.as_str())
        .unwrap_or("radio");
    let now = now_ms();
    let tz = Local::now().offset().local_minus_utc() / 60;
    let fname = default_history_filename(radio_name, fmt, now, tz);
    let path = storage::backup_file_path(&fname);
    match write_history_file(&path, &app.snapshot, fmt, None, &app.cfg.app_name, now) {
        Ok(count) => {
            app.set_toast(format!(
                "Exported {count} msgs ({fmt}): {}",
                path.display()
            ));
            app.push_log(format!("Exported {fmt} history to {}", path.display()));
        }
        Err(e) => {
            app.set_toast(format!("History export failed: {e}"));
        }
    }
}

fn latest_backup_path() -> Option<PathBuf> {
    let dir = storage::backups_dir();
    let mut files: Vec<_> = fs::read_dir(dir)
        .ok()?
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().and_then(|e| e.to_str()) == Some("json"))
        .collect();
    files.sort();
    files.pop()
}

// =============================================================================
// 5:Air
// =============================================================================

fn handle_air_key(app: &mut AppState, key: KeyEvent, rt: &RuntimeHandle) {
    match key.code {
        KeyCode::Char('v') => {
            app.air_subview = app.air_subview.toggle();
            app.air_scroll_from_bottom = 0;
            if app.air_subview == AirSubView::Frames {
                rt.send(RuntimeCmd::RequestRecordedFrames);
            }
        }
        KeyCode::Char('f') => {
            app.recording_frames = !app.recording_frames;
            rt.send(RuntimeCmd::SetRecordFrames(app.recording_frames));
            app.set_toast(format!(
                "Frame recording {}",
                if app.recording_frames { "ON" } else { "OFF" }
            ));
        }
        KeyCode::Char('r') => {
            rt.send(RuntimeCmd::RequestOwnStats);
            rt.send(RuntimeCmd::RequestRecordedFrames);
            app.set_toast("Refreshed air stats & recorded frames");
        }
        KeyCode::Char('k') | KeyCode::Up => {
            app.air_scroll_from_bottom = app.air_scroll_from_bottom.saturating_add(1);
        }
        KeyCode::Char('j') | KeyCode::Down => {
            app.air_scroll_from_bottom = app.air_scroll_from_bottom.saturating_sub(1);
        }
        KeyCode::PageUp => {
            app.air_scroll_from_bottom = app.air_scroll_from_bottom.saturating_add(10);
        }
        KeyCode::PageDown => {
            app.air_scroll_from_bottom = app.air_scroll_from_bottom.saturating_sub(10);
        }
        _ => {}
    }
}

// =============================================================================
// 6:Connect
// =============================================================================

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
        KeyCode::Char('A') => {
            app.cfg.auto_connect = !app.cfg.auto_connect;
            app.save_cfg();
            app.set_toast(format!(
                "Auto-connect on startup: {}",
                if app.cfg.auto_connect { "ON" } else { "OFF" }
            ));
        }
        KeyCode::Char('x') => {
            if let Some(ConnectRow::Saved(saved)) = rows.get(app.connect_selected) {
                let rid = saved.target.radio_id();
                if app.cfg.forget_radio(&rid) {
                    app.save_cfg();
                    app.connect_selected = app.connect_selected.saturating_sub(1);
                    app.set_toast(format!("Forgot saved radio {}", saved.target));
                }
            } else {
                app.set_toast("Select a Saved Radio to forget");
            }
        }
        KeyCode::Char('p') => {
            if let Some(ConnectRow::Ble(dev)) = rows.get(app.connect_selected) {
                app.start_ble_pair(dev.address.clone());
            } else {
                app.set_toast("Select a BLE device first (press `b` to scan)");
            }
        }
        KeyCode::Char('S') => {
            if let Some(port_name) = selected_serial_port_name(app, &rows) {
                let opts = app.cfg.serial_options_for(&port_name);
                let (baud_idx, custom_baud) =
                    match SERIAL_BAUDS.iter().position(|&b| b == opts.baud) {
                        Some(idx) => (idx, String::new()),
                        None => (4, opts.baud.to_string()),
                    };
                let lines_idx = SerialLines::ALL
                    .iter()
                    .position(|&l| l == opts.lines)
                    .unwrap_or(0);
                app.modal = Modal::SerialSettings {
                    port_name,
                    baud_idx,
                    custom_baud,
                    editing_custom: false,
                    lines_idx,
                    field: 0,
                    error: None,
                };
            } else {
                app.set_toast("Select a USB Serial port for Serial Settings");
            }
        }
        KeyCode::Char('J') => {
            if let Some(port_name) = selected_serial_port_name(app, &rows) {
                let opts = app.cfg.serial_options_for(&port_name);
                let (dtr, rts) = opts.lines.resolve(&port_name);
                let mut lines = VecDeque::new();
                let status = if app.hardware_io_enabled {
                    app.close_active_journal();
                    match open_serial_journal(port_name.clone(), opts) {
                        Ok(journal) => {
                            app.active_journal = Some(journal);
                            format!("Streaming {} @ {} baud", port_name, opts.baud)
                        }
                        Err(e) => {
                            lines.push_back(format!("ERROR opening {port_name}: {e}"));
                            format!("Open failed: {e}")
                        }
                    }
                } else {
                    format!("Preview mode ({} @ {})", port_name, opts.baud)
                };
                app.modal = Modal::PortJournal {
                    port_name,
                    options: opts,
                    input: String::new(),
                    input_active: false,
                    dtr,
                    rts,
                    lines,
                    scroll_from_bottom: 0,
                    filter: String::new(),
                    editing_filter: false,
                    status,
                };
            } else {
                app.set_toast("Select a USB Serial port to open Port Journal");
            }
        }
        KeyCode::Enter => {
            if let Some(row) = rows.get(app.connect_selected).cloned() {
                match row {
                    ConnectRow::Saved(saved) => {
                        let target = match saved.target {
                            TransportTarget::Serial { port_name, options } => {
                                let opts = options.or_else(|| {
                                    let p = app.cfg.serial_options_for(&port_name);
                                    (!p.is_default()).then_some(p)
                                });
                                TransportTarget::Serial {
                                    port_name,
                                    options: opts,
                                }
                            }
                            other => other,
                        };
                        rt.send(RuntimeCmd::Connect(target));
                    }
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
                        let opts = app.cfg.serial_options_for(&p.port_name);
                        rt.send(RuntimeCmd::Connect(TransportTarget::Serial {
                            port_name: p.port_name,
                            options: (!opts.is_default()).then_some(opts),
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

fn selected_serial_port_name(app: &AppState, rows: &[ConnectRow]) -> Option<String> {
    match rows.get(app.connect_selected)? {
        ConnectRow::Serial(p) => Some(p.port_name.clone()),
        ConnectRow::Saved(s) => match &s.target {
            TransportTarget::Serial { port_name, .. } => Some(port_name.clone()),
            _ => None,
        },
        _ => None,
    }
}

// =============================================================================
// 7:Logs
// =============================================================================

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
        KeyCode::Char('c') => {
            app.logs.clear();
            app.logs_scroll_from_bottom = 0;
            app.set_toast("Cleared logs");
        }
        _ => {}
    }
}
