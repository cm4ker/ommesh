//! Scripted Demo radio speaking real MeshCore companion protocol frames.
//!
//! Lets you test every screen, handshake, contact list, channel sync, message send/ACK,
//! and settings command locally with zero hardware on the desk (like `/?demo` in `apps/web`).

use std::collections::VecDeque;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use meshcore_protocol::codes::*;
use meshcore_protocol::group::hashtag_secret;

use super::{OpenedTransport, TransportCmd, TransportEvent, TransportHandle};

fn now_secs() -> u32 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as u32)
        .unwrap_or(1_760_000_000)
}

fn seeded_key(seed: u8) -> [u8; 32] {
    let mut key = [0u8; 32];
    let mut x: u32 = (seed as u32).wrapping_mul(0x9E37_79B9) ^ 0xA5A5_5A5A;
    for b in &mut key {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        *b = (x & 0xff) as u8;
    }
    key[0] = seed.wrapping_mul(17).wrapping_add(0x11);
    key
}

fn write_fixed(out: &mut Vec<u8>, text: &str, len: usize) {
    let bytes = text.as_bytes();
    let take = bytes.len().min(len);
    out.extend_from_slice(&bytes[..take]);
    out.resize(out.len() + (len - take), 0);
}

struct DemoContact {
    key: [u8; 32],
    kind: u8,
    flags: u8,
    hops: u8,
    name: String,
    lat: f64,
    lon: f64,
    ago_secs: u32,
}

struct DemoChannel {
    index: u8,
    name: String,
    secret: [u8; 16],
}

enum QueuedMsg {
    Direct {
        prefix: [u8; 6],
        snr_q4: i8,
        hops: u8,
        txt_type: u8,
        timestamp: u32,
        text: String,
    },
    Channel {
        index: u8,
        snr_q4: i8,
        hops: u8,
        timestamp: u32,
        text: String,
    },
}

struct DemoState {
    self_key: [u8; 32],
    name: String,
    tx_power: i8,
    freq_khz: u32,
    bw_hz: u32,
    sf: u8,
    cr: u8,
    lat: f64,
    lon: f64,
    contacts: Vec<DemoContact>,
    channels: Vec<DemoChannel>,
    inbox: VecDeque<QueuedMsg>,
    next_ack: u32,
}

impl DemoState {
    fn new() -> Self {
        let now = now_secs();
        let alice = seeded_key(1);
        let bob = seeded_key(2);
        let hill = seeded_key(3);
        let room = seeded_key(4);
        let sensor = seeded_key(5);
        let tower = seeded_key(7);
        let kolya = seeded_key(8);
        let k10 = seeded_key(10);
        let mir = seeded_key(11);

        let contacts = vec![
            DemoContact {
                key: alice,
                kind: ADV_TYPE_CHAT,
                flags: CONTACT_FLAG_FAVOURITE,
                hops: 0,
                name: "Alice".into(),
                lat: 55.044,
                lon: 73.346,
                ago_secs: 95,
            },
            DemoContact {
                key: bob,
                kind: ADV_TYPE_CHAT,
                flags: 0,
                hops: 1,
                name: "Bob (bike)".into(),
                lat: 55.012,
                lon: 73.352,
                ago_secs: 420,
            },
            DemoContact {
                key: hill,
                kind: ADV_TYPE_REPEATER,
                flags: CONTACT_FLAG_FAVOURITE,
                hops: 1,
                name: "Hill Repeater".into(),
                lat: 55.050,
                lon: 73.400,
                ago_secs: 180,
            },
            DemoContact {
                key: room,
                kind: ADV_TYPE_ROOM,
                flags: 0,
                hops: 2,
                name: "Town Room".into(),
                lat: 55.041,
                lon: 73.368,
                ago_secs: 600,
            },
            DemoContact {
                key: sensor,
                kind: ADV_TYPE_SENSOR,
                flags: 0,
                hops: OUT_PATH_UNKNOWN,
                name: "Weather sensor".into(),
                lat: 55.010,
                lon: 73.300,
                ago_secs: 900,
            },
            DemoContact {
                key: tower,
                kind: ADV_TYPE_REPEATER,
                flags: 0,
                hops: 1,
                name: "Tower Repeater".into(),
                lat: 55.090,
                lon: 73.310,
                ago_secs: 260,
            },
            DemoContact {
                key: kolya,
                kind: ADV_TYPE_CHAT,
                flags: 0,
                hops: 1,
                name: "Kolya ⛺".into(),
                lat: 55.075,
                lon: 73.430,
                ago_secs: 12_400,
            },
            DemoContact {
                key: k10,
                kind: ADV_TYPE_REPEATER,
                flags: 0,
                hops: 0,
                name: "K10 Юг Круг".into(),
                lat: 54.992,
                lon: 73.418,
                ago_secs: 300,
            },
            DemoContact {
                key: mir,
                kind: ADV_TYPE_REPEATER,
                flags: 0,
                hops: 1,
                name: "MIR".into(),
                lat: 54.982,
                lon: 73.467,
                ago_secs: 510,
            },
        ];

        // Public channel uses the well-known MeshCore public secret (8b3387e9c5cdea6ac9e5edbaa115cd72).
        let public_secret = [
            0x8b, 0x33, 0x87, 0xe9, 0xc5, 0xcd, 0xea, 0x6a, 0xc9, 0xe5, 0xed, 0xba, 0xa1, 0x15,
            0xcd, 0x72,
        ];
        let channels = vec![
            DemoChannel {
                index: 0,
                name: "Public".into(),
                secret: public_secret,
            },
            DemoChannel {
                index: 1,
                name: "#test".into(),
                secret: hashtag_secret("#test"),
            },
            DemoChannel {
                index: 2,
                name: "#omsk".into(),
                secret: hashtag_secret("#omsk"),
            },
        ];

        let mut alice_prefix = [0u8; 6];
        alice_prefix.copy_from_slice(&alice[..6]);
        let mut bob_prefix = [0u8; 6];
        bob_prefix.copy_from_slice(&bob[..6]);

        let mut inbox = VecDeque::new();
        inbox.push_back(QueuedMsg::Channel {
            index: 0,
            snr_q4: 38, // +9.5 dB
            hops: 1,
            timestamp: now.saturating_sub(920),
            text: "Alice: Всем привет в эфире! Проверил новый Hill Repeater — сигнал +9.5 dB. Карта: https://nw.ommesh.ru".into(),
        });
        inbox.push_back(QueuedMsg::Channel {
            index: 0,
            snr_q4: 22, // +5.5 dB
            hops: 2,
            timestamp: now.saturating_sub(610),
            text: "Bob (bike): Стою на набережной, отличный приём через 1 хоп geo:55.01240,73.38420;u=20".into(),
        });
        inbox.push_back(QueuedMsg::Channel {
            index: 0,
            snr_q4: 34, // +8.5 dB
            hops: 1,
            timestamp: now.saturating_sub(420),
            text: "Kolya ⛺: 📡🚀".into(),
        });
        inbox.push_back(QueuedMsg::Channel {
            index: 1,
            snr_q4: 44, // +11.0 dB
            hops: 0,
            timestamp: now.saturating_sub(300),
            text: "Kolya ⛺: Тест нативного GPUI-клиента Ommesh на Rust 🚀".into(),
        });
        inbox.push_back(QueuedMsg::Direct {
            prefix: alice_prefix,
            snr_q4: 42, // +10.5 dB
            hops: 0,
            txt_type: TXT_TYPE_PLAIN,
            timestamp: now.saturating_sub(180),
            text: "Привет! Это демо-радио на GPUI. Напиши мне что-нибудь — я отвечу с реальным ACK по протоколу MeshCore.".into(),
        });
        inbox.push_back(QueuedMsg::Direct {
            prefix: bob_prefix,
            snr_q4: 14, // +3.5 dB
            hops: 1,
            txt_type: TXT_TYPE_PLAIN,
            timestamp: now.saturating_sub(75),
            text: "Слышишь меня через Hill Repeater? Проверяю дальность на 869.618 МГц.".into(),
        });

        Self {
            self_key: seeded_key(0x42),
            name: "Demo radio".into(),
            tx_power: 20,
            freq_khz: 869_618,
            bw_hz: 62_500,
            sf: 8,
            cr: 8,
            lat: 55.030,
            lon: 73.370,
            contacts,
            channels,
            inbox,
            next_ack: 0x1020_3040,
        }
    }

    fn encode_self_info(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(96);
        out.push(RESP_SELF_INFO);
        out.push(ADV_TYPE_CHAT);
        out.push(self.tx_power as u8);
        out.push(22u8); // max tx power
        out.extend_from_slice(&self.self_key);
        out.extend_from_slice(&((self.lat * 1e6) as i32).to_le_bytes());
        out.extend_from_slice(&((self.lon * 1e6) as i32).to_le_bytes());
        out.push(0); // multi_acks
        out.push(ADVERT_LOC_SHARE);
        out.push(0); // telemetry modes
        out.push(0); // manual_add_contacts
        out.extend_from_slice(&self.freq_khz.to_le_bytes());
        out.extend_from_slice(&self.bw_hz.to_le_bytes());
        out.push(self.sf);
        out.push(self.cr);
        out.extend_from_slice(self.name.as_bytes());
        out
    }

    fn encode_device_info(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(96);
        out.push(RESP_DEVICE_INFO);
        out.push(14); // firmware ver code
        out.push(150); // max_contacts / 2 => 300
        out.push(8); // max_channels
        out.extend_from_slice(&0u32.to_le_bytes()); // ble_pin
        write_fixed(&mut out, "2026-11-29", 12);
        write_fixed(&mut out, "Ommesh Demo Radio", 40);
        write_fixed(&mut out, "v1.18.0-demo", 20);
        out.push(0); // repeat_enabled
        out.push(0); // path_hash_mode
        out
    }

    fn encode_contact(&self, c: &DemoContact, now: u32) -> Vec<u8> {
        let mut out = Vec::with_capacity(148);
        out.push(RESP_CONTACT);
        out.extend_from_slice(&c.key);
        out.push(c.kind);
        out.push(c.flags);
        out.push(c.hops);
        let mut path = [0u8; MAX_PATH_SIZE];
        if c.hops != OUT_PATH_UNKNOWN && c.hops > 0 {
            path[0] = 0x44;
        }
        out.extend_from_slice(&path);
        write_fixed(&mut out, &c.name, 32);
        let advert = now.saturating_sub(c.ago_secs);
        out.extend_from_slice(&advert.to_le_bytes());
        out.extend_from_slice(&((c.lat * 1e6) as i32).to_le_bytes());
        out.extend_from_slice(&((c.lon * 1e6) as i32).to_le_bytes());
        out.extend_from_slice(&advert.to_le_bytes());
        out
    }

    fn encode_channel(&self, idx: u8) -> Vec<u8> {
        let mut out = Vec::with_capacity(50);
        out.push(RESP_CHANNEL_INFO);
        out.push(idx);
        if let Some(ch) = self.channels.iter().find(|c| c.index == idx) {
            write_fixed(&mut out, &ch.name, 32);
            out.extend_from_slice(&ch.secret);
        } else {
            out.resize(out.len() + 32 + 16, 0);
        }
        out
    }

    fn encode_queued(msg: &QueuedMsg) -> Vec<u8> {
        let mut out = Vec::new();
        match msg {
            QueuedMsg::Direct {
                prefix,
                snr_q4,
                hops,
                txt_type,
                timestamp,
                text,
            } => {
                out.push(RESP_CONTACT_MSG_RECV_V3);
                out.push(*snr_q4 as u8);
                out.push(0);
                out.push(0);
                out.extend_from_slice(prefix);
                out.push(*hops);
                out.push(*txt_type);
                out.extend_from_slice(&timestamp.to_le_bytes());
                out.extend_from_slice(text.as_bytes());
            }
            QueuedMsg::Channel {
                index,
                snr_q4,
                hops,
                timestamp,
                text,
            } => {
                out.push(RESP_CHANNEL_MSG_RECV_V3);
                out.push(*snr_q4 as u8);
                out.push(0);
                out.push(0);
                out.push(*index);
                out.push(*hops);
                out.push(TXT_TYPE_PLAIN);
                out.extend_from_slice(&timestamp.to_le_bytes());
                out.extend_from_slice(text.as_bytes());
            }
        }
        out
    }

    fn encode_batt_storage() -> Vec<u8> {
        let mut out = Vec::with_capacity(11);
        out.push(RESP_BATT_AND_STORAGE);
        out.extend_from_slice(&4090u16.to_le_bytes()); // ~88% Li-Ion
        out.extend_from_slice(&148u32.to_le_bytes()); // 148 KB used
        out.extend_from_slice(&2048u32.to_le_bytes()); // 2048 KB total
        out
    }

    fn handle_command(
        &mut self,
        cmd: &[u8],
        evt_tx: &async_channel::Sender<TransportEvent>,
    ) {
        let Some(&opcode) = cmd.first() else {
            return;
        };
        let now = now_secs();
        match opcode {
            CMD_APP_START => {
                let _ = evt_tx.try_send(TransportEvent::Frame(self.encode_self_info()));
            }
            CMD_DEVICE_QUERY => {
                let _ = evt_tx.try_send(TransportEvent::Frame(self.encode_device_info()));
            }
            CMD_SET_DEVICE_TIME | CMD_SEND_SELF_ADVERT | CMD_REBOOT => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_GET_CONTACTS => {
                let mut start = vec![RESP_CONTACTS_START];
                start.extend_from_slice(&(self.contacts.len() as u32).to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(start));
                for c in &self.contacts {
                    let _ = evt_tx.try_send(TransportEvent::Frame(self.encode_contact(c, now)));
                }
                let mut end = vec![RESP_END_OF_CONTACTS];
                end.extend_from_slice(&now.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(end));
            }
            CMD_GET_CHANNEL => {
                let idx = cmd.get(1).copied().unwrap_or(0);
                let _ = evt_tx.try_send(TransportEvent::Frame(self.encode_channel(idx)));
            }
            CMD_SYNC_NEXT_MESSAGE => {
                if let Some(msg) = self.inbox.pop_front() {
                    let _ = evt_tx.try_send(TransportEvent::Frame(Self::encode_queued(&msg)));
                } else {
                    let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_NO_MORE_MESSAGES]));
                }
            }
            CMD_GET_BATT_AND_STORAGE => {
                let _ = evt_tx.try_send(TransportEvent::Frame(Self::encode_batt_storage()));
            }
            CMD_SEND_LOGIN => {
                // [26, pubkey(32), password...]
                self.next_ack = self.next_ack.wrapping_add(1);
                let mut sent = vec![RESP_SENT, 0];
                sent.extend_from_slice(&self.next_ack.to_le_bytes());
                sent.extend_from_slice(&2000u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));
                if cmd.len() >= 33 {
                    let mut prefix = [0u8; 6];
                    prefix.copy_from_slice(&cmd[1..7]);
                    let pwd = String::from_utf8_lossy(&cmd[33..]).trim().to_string();
                    let tx_login = evt_tx.clone();
                    let ok_pwd = pwd.is_empty() || pwd == "password" || pwd == "admin" || pwd == "guest";
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(280));
                        if ok_pwd {
                            let mut frame = vec![PUSH_LOGIN_SUCCESS, 1]; // admin_flag=1
                            frame.extend_from_slice(&prefix);
                            frame.extend_from_slice(&now.to_le_bytes());
                            frame.push(0x03); // admin permissions
                            frame.push(14); // firmware level
                            let _ = tx_login.try_send(TransportEvent::Frame(frame));
                        } else {
                            let mut frame = vec![PUSH_LOGIN_FAIL];
                            frame.extend_from_slice(&prefix);
                            let _ = tx_login.try_send(TransportEvent::Frame(frame));
                        }
                    });
                }
            }
            CMD_SEND_TXT_MSG => {
                let txt_type = cmd.get(1).copied().unwrap_or(TXT_TYPE_PLAIN);
                self.next_ack = self.next_ack.wrapping_add(1);
                let ack = self.next_ack;
                let mut sent = vec![RESP_SENT, 0];
                sent.extend_from_slice(&ack.to_le_bytes());
                sent.extend_from_slice(&2500u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));

                let mut prefix = [0u8; 6];
                if cmd.len() >= 13 {
                    prefix.copy_from_slice(&cmd[7..13]);
                }
                let user_text = if cmd.len() > 13 {
                    String::from_utf8_lossy(&cmd[13..]).trim().to_string()
                } else {
                    String::new()
                };
                let contact_name = self
                    .contacts
                    .iter()
                    .find(|c| c.key[..6] == prefix)
                    .map(|c| c.name.clone())
                    .unwrap_or_else(|| "Node".into());

                if txt_type == TXT_TYPE_CLI_DATA || txt_type == TXT_TYPE_CLI_COMMAND {
                    let (tag_pfx, cmd_body) = if user_text.len() > 4 && user_text.as_bytes()[2] == b'|' {
                        (&user_text[..3], user_text[3..].trim())
                    } else {
                        ("", user_text.as_str())
                    };
                    let body = match cmd_body.to_lowercase().as_str() {
                        "ver" | "version" => format!("{contact_name} v1.18.0-rs (Heltec V4)"),
                        "clock" => format!("UTC {}", chrono::Utc::now().format("%Y-%m-%d %H:%M:%S")),
                        "stats" => "batt=4.11V uptime=14d 06h rx=12840 tx=4912 snr=+9.5dB noise=-116dBm".into(),
                        "neighbors" | "neighbours" => "1a: K10 Юг Круг (+11.5dB, 2m)\n21: MIR (+10.5dB, 4m)\n8d: DGG-R2 (+4.0dB, 7m)".into(),
                        "get name" => format!("> {contact_name}"),
                        "get freq" => "869.525,62.5,8,8".into(),
                        _ => format!("OK: {cmd_body}"),
                    };
                    let reply = format!("{tag_pfx}{body}");
                    self.inbox.push_back(QueuedMsg::Direct {
                        prefix,
                        snr_q4: 40,
                        hops: 1,
                        txt_type: TXT_TYPE_CLI_DATA,
                        timestamp: now + 1,
                        text: reply,
                    });
                    // Mark as CLI reply by emitting directly via PUSH_MSG_WAITING
                    let tx_wait = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(320));
                        let _ = tx_wait.try_send(TransportEvent::Frame(vec![PUSH_MSG_WAITING]));
                    });
                    return;
                }

                // Schedule realistic delivery confirmation push
                let tx_ack = evt_tx.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(320));
                    let mut confirmed = vec![PUSH_SEND_CONFIRMED];
                    confirmed.extend_from_slice(&ack.to_le_bytes());
                    confirmed.extend_from_slice(&318u32.to_le_bytes());
                    let _ = tx_ack.try_send(TransportEvent::Frame(confirmed));
                });

                // Queue an automated demo reply
                if !user_text.is_empty() {
                    let reply = format!(
                        "Принято ({contact_name}): «{user_text}» — отлично слышу на GPUI!"
                    );
                    self.inbox.push_back(QueuedMsg::Direct {
                        prefix,
                        snr_q4: 36,
                        hops: 0,
                        txt_type: TXT_TYPE_PLAIN,
                        timestamp: now + 1,
                        text: reply,
                    });
                    let tx_wait = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(950));
                        let _ = tx_wait.try_send(TransportEvent::Frame(vec![PUSH_MSG_WAITING]));
                    });
                }
            }
            CMD_SEND_CHANNEL_TXT_MSG => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                let ch_idx = cmd.get(2).copied().unwrap_or(0);
                let text = if cmd.len() > 7 {
                    String::from_utf8_lossy(&cmd[7..]).trim().to_string()
                } else {
                    String::new()
                };
                if !text.is_empty() {
                    self.inbox.push_back(QueuedMsg::Channel {
                        index: ch_idx,
                        snr_q4: 34,
                        hops: 1,
                        timestamp: now + 1,
                        text: format!("Alice: Принял в канале, отличный сигнал! (+8.5 dB)"),
                    });
                    let tx_wait = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(1100));
                        let _ = tx_wait.try_send(TransportEvent::Frame(vec![PUSH_MSG_WAITING]));
                    });
                }
            }
            CMD_SET_ADVERT_NAME => {
                if cmd.len() > 1 {
                    let name = String::from_utf8_lossy(&cmd[1..]).trim().to_string();
                    if !name.is_empty() {
                        self.name = name;
                    }
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_SET_RADIO_PARAMS => {
                if cmd.len() >= 11 {
                    self.freq_khz = u32::from_le_bytes([cmd[1], cmd[2], cmd[3], cmd[4]]);
                    self.bw_hz = u32::from_le_bytes([cmd[5], cmd[6], cmd[7], cmd[8]]);
                    self.sf = cmd[9];
                    self.cr = cmd[10];
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_SET_RADIO_TX_POWER => {
                if let Some(&p) = cmd.get(1) {
                    self.tx_power = p as i8;
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_SET_ADVERT_LAT_LON => {
                if cmd.len() >= 9 {
                    let lat = i32::from_le_bytes([cmd[1], cmd[2], cmd[3], cmd[4]]);
                    let lon = i32::from_le_bytes([cmd[5], cmd[6], cmd[7], cmd[8]]);
                    self.lat = lat as f64 / 1e6;
                    self.lon = lon as f64 / 1e6;
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_RESET_PATH => {
                if cmd.len() >= 33 {
                    if let Some(c) = self.contacts.iter_mut().find(|c| c.key == cmd[1..33]) {
                        c.hops = OUT_PATH_UNKNOWN;
                    }
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_REMOVE_CONTACT => {
                if cmd.len() >= 33 {
                    self.contacts.retain(|c| c.key != cmd[1..33]);
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_SET_CHANNEL => {
                if cmd.len() >= 50 {
                    let idx = cmd[1];
                    let raw_name = &cmd[2..34];
                    let end = raw_name.iter().position(|&b| b == 0).unwrap_or(raw_name.len());
                    let name = String::from_utf8_lossy(&raw_name[..end]).to_string();
                    let mut secret = [0u8; 16];
                    secret.copy_from_slice(&cmd[34..50]);
                    self.channels.retain(|c| c.index != idx);
                    if !name.is_empty() || secret.iter().any(|&b| b != 0) {
                        self.channels.push(DemoChannel {
                            index: idx,
                            name,
                            secret,
                        });
                    }
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_GET_DEFAULT_FLOOD_SCOPE => {
                // Default unscoped ("all mesh")
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_DEFAULT_FLOOD_SCOPE]));
            }
            CMD_RUN_CLI_COMMAND => {
                let text = String::from_utf8_lossy(&cmd[1..]).trim().to_string();
                let reply = match text.to_lowercase().as_str() {
                    "ver" | "version" => "MeshCore Companion v1.18.0-demo (Heltec V3)".into(),
                    "stats" => "batt=4.01V uptime=3d 11h noise=-115dBm rx=4821 tx=912".into(),
                    "clock" => format!("UTC {}", chrono::Utc::now().format("%Y-%m-%d %H:%M:%S")),
                    "help" => "Commands: ver, stats, clock, get name, get freq, advert".into(),
                    _ => format!("OK: {text}"),
                };
                let mut f = vec![RESP_CLI_REPLY];
                f.extend_from_slice(reply.as_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_GET_STATS => {
                let kind = cmd.get(1).copied().unwrap_or(0);
                let mut f = vec![RESP_STATS, kind];
                match kind {
                    STATS_TYPE_CORE => {
                        f.extend_from_slice(&4012u16.to_le_bytes()); // battery_mv
                        f.extend_from_slice(&(3 * 86400u32 + 11 * 3600).to_le_bytes()); // uptime
                        f.extend_from_slice(&0u16.to_le_bytes()); // err_flags
                        f.push(0); // queue_len
                    }
                    STATS_TYPE_RADIO => {
                        f.extend_from_slice(&(-115i16).to_le_bytes()); // noise_floor
                        f.push((-82i8) as u8); // last_rssi
                        f.push((38i8) as u8); // last_snr (9.5 dB * 4)
                        f.extend_from_slice(&142u32.to_le_bytes()); // tx_air_secs
                        f.extend_from_slice(&890u32.to_le_bytes()); // rx_air_secs
                    }
                    _ => {
                        f.extend_from_slice(&4821u32.to_le_bytes()); // recv
                        f.extend_from_slice(&912u32.to_le_bytes()); // sent
                        f.extend_from_slice(&310u32.to_le_bytes()); // sent_flood
                        f.extend_from_slice(&602u32.to_le_bytes()); // sent_direct
                        f.extend_from_slice(&3100u32.to_le_bytes()); // recv_flood
                        f.extend_from_slice(&1721u32.to_le_bytes()); // recv_direct
                        f.extend_from_slice(&14u32.to_le_bytes()); // recv_errors
                    }
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_EXPORT_PRIVATE_KEY => {
                let mut f = vec![RESP_PRIVATE_KEY];
                f.extend_from_slice(&[0x42u8; 64]);
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_SEND_TELEMETRY_REQ => {
                let is_remote = cmd.len() >= 36;
                if is_remote {
                    self.next_ack = self.next_ack.wrapping_add(1);
                    let mut sent = vec![RESP_SENT, 0];
                    sent.extend_from_slice(&self.next_ack.to_le_bytes());
                    sent.extend_from_slice(&2500u32.to_le_bytes());
                    let _ = evt_tx.try_send(TransportEvent::Frame(sent));
                } else {
                    let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                }
                let prefix = if is_remote {
                    cmd[4..10].to_vec()
                } else {
                    vec![0u8; 6]
                };
                let tx = evt_tx.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(240));
                    // Cayenne LPP: ch1 Voltage 4.01V, ch2 Temp 22.4C, ch3 Humidity 48.0%, ch4 Barometer 1013.2 hPa
                    let mut f = vec![PUSH_TELEMETRY_RESPONSE, 0];
                    f.extend_from_slice(&prefix);
                    f.extend_from_slice(&[
                        1, 0x74, 0x01, 0x91, // 4.01 V
                        2, 0x67, 0x00, 0xE0, // 22.4 C
                        3, 0x68, 96,         // 48.0 %
                        4, 0x73, 0x27, 0x94, // 1013.2 hPa
                    ]);
                    let _ = tx.try_send(TransportEvent::Frame(f));
                });
            }
            CMD_SEND_STATUS_REQ => {
                self.next_ack = self.next_ack.wrapping_add(1);
                let mut sent = vec![RESP_SENT, 0];
                sent.extend_from_slice(&self.next_ack.to_le_bytes());
                sent.extend_from_slice(&2500u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));
                if cmd.len() >= 33 {
                    let prefix = cmd[1..7].to_vec();
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(280));
                        let mut f = vec![PUSH_STATUS_RESPONSE, 0];
                        f.extend_from_slice(&prefix);
                        f.extend_from_slice(&4110u16.to_le_bytes()); // batt mv
                        f.extend_from_slice(&0u16.to_le_bytes()); // tx_queue_len
                        f.extend_from_slice(&(-116i16).to_le_bytes()); // noise_floor
                        f.extend_from_slice(&(-78i16).to_le_bytes()); // last_rssi
                        f.extend_from_slice(&12840u32.to_le_bytes()); // packets_recv
                        f.extend_from_slice(&4912u32.to_le_bytes()); // packets_sent
                        f.extend_from_slice(&340u32.to_le_bytes()); // air_time_secs
                        f.extend_from_slice(&(14 * 86400u32).to_le_bytes()); // up_time_secs
                        f.extend_from_slice(&1200u32.to_le_bytes()); // sent_flood
                        f.extend_from_slice(&3712u32.to_le_bytes()); // sent_direct
                        f.extend_from_slice(&8400u32.to_le_bytes()); // recv_flood
                        f.extend_from_slice(&4440u32.to_le_bytes()); // recv_direct
                        f.extend_from_slice(&0u16.to_le_bytes()); // err_events
                        f.extend_from_slice(&38i16.to_le_bytes()); // last_snr (9.5 dB)
                        f.extend_from_slice(&12u16.to_le_bytes()); // direct_dups
                        f.extend_from_slice(&240u16.to_le_bytes()); // flood_dups
                        let _ = tx.try_send(TransportEvent::Frame(f));
                    });
                }
            }
            CMD_SEND_TRACE_PATH => {
                self.next_ack = self.next_ack.wrapping_add(1);
                let mut sent = vec![RESP_SENT, 0];
                sent.extend_from_slice(&self.next_ack.to_le_bytes());
                sent.extend_from_slice(&2500u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));
                if cmd.len() >= 10 {
                    let tag = u32::from_le_bytes([cmd[1], cmd[2], cmd[3], cmd[4]]);
                    let auth = u32::from_le_bytes([cmd[5], cmd[6], cmd[7], cmd[8]]);
                    let flags = cmd[9];
                    let path = cmd[10..].to_vec();
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(350));
                        let mut f = vec![PUSH_TRACE_DATA, 0, path.len() as u8, flags];
                        f.extend_from_slice(&tag.to_le_bytes());
                        f.extend_from_slice(&auth.to_le_bytes());
                        f.extend_from_slice(&path);
                        for i in 0..=path.len() {
                            f.push(((36 - (i as i8) * 6).max(-20)) as u8);
                        }
                        let _ = tx.try_send(TransportEvent::Frame(f));
                    });
                }
            }
            CMD_SEND_CONTROL_DATA => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                if cmd.len() >= 7 && (cmd[1] & 0xF0) == CTL_NODE_DISCOVER_REQ {
                    let tag_bytes = [cmd[3], cmd[4], cmd[5], cmd[6]];
                    let repeaters: Vec<([u8; 32], i8, i8)> = self
                        .contacts
                        .iter()
                        .filter(|c| c.kind == ADV_TYPE_REPEATER)
                        .take(3)
                        .enumerate()
                        .map(|(idx, c)| (c.key, 42 - (idx as i8) * 14, -74 - (idx as i8) * 9))
                        .collect();
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        for (idx, (key, snr_q4, rssi)) in repeaters.into_iter().enumerate() {
                            std::thread::sleep(Duration::from_millis(220 + idx as u64 * 180));
                            let mut f = vec![PUSH_CONTROL_DATA, snr_q4 as u8, rssi as u8, 0];
                            f.push(CTL_NODE_DISCOVER_RESP | ADV_TYPE_REPEATER);
                            f.push((snr_q4 - 4) as u8);
                            f.extend_from_slice(&tag_bytes);
                            f.extend_from_slice(&key);
                            let _ = tx.try_send(TransportEvent::Frame(f));
                        }
                    });
                }
            }
            CMD_SEND_BINARY_REQ => {
                self.next_ack = self.next_ack.wrapping_add(1);
                let tag = self.next_ack;
                let mut sent = vec![RESP_SENT, 0];
                sent.extend_from_slice(&tag.to_le_bytes());
                sent.extend_from_slice(&2500u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));
                let nbrs: Vec<([u8; 4], u32, i8)> = self
                    .contacts
                    .iter()
                    .filter(|c| c.kind == ADV_TYPE_REPEATER)
                    .take(3)
                    .enumerate()
                    .map(|(i, c)| ([c.key[0], c.key[1], c.key[2], c.key[3]], 90 + i as u32 * 140, 40 - i as i8 * 12))
                    .collect();
                let tx = evt_tx.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(260));
                    let mut f = vec![PUSH_BINARY_RESPONSE, 0];
                    f.extend_from_slice(&tag.to_le_bytes());
                    f.extend_from_slice(&(nbrs.len() as u16).to_le_bytes());
                    f.extend_from_slice(&(nbrs.len() as u16).to_le_bytes());
                    for (p, ago, snr_q4) in nbrs {
                        f.extend_from_slice(&p);
                        f.extend_from_slice(&ago.to_le_bytes());
                        f.push(snr_q4 as u8);
                    }
                    let _ = tx.try_send(TransportEvent::Frame(f));
                });
            }
            _ => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
        }
    }
}

pub fn open_demo() -> OpenedTransport {
    let (cmd_tx, cmd_rx) = async_channel::unbounded::<TransportCmd>();
    let (evt_tx, evt_rx) = async_channel::unbounded::<TransportEvent>();

    let _ = evt_tx.try_send(TransportEvent::Log(
        "Demo radio started (MeshCore v1.18 protocol simulation)".into(),
    ));

    std::thread::Builder::new()
        .name("ommesh-demo-radio".into())
        .spawn(move || {
            let mut state = DemoState::new();
            while let Ok(cmd) = cmd_rx.recv_blocking() {
                match cmd {
                    TransportCmd::SendFrame { write_id, bytes } => {
                        let _ = evt_tx.try_send(TransportEvent::WriteDone {
                            write_id,
                            ok: true,
                            error: None,
                        });
                        state.handle_command(&bytes, &evt_tx);
                    }
                    TransportCmd::Close => break,
                }
            }
        })
        .expect("spawn demo radio thread");

    OpenedTransport {
        handle: TransportHandle {
            label: "MeshCore-demo".into(),
            radio_id: "demo".into(),
            cmd_tx,
        },
        events: evt_rx,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_session::{MeshSession, SessionEffect, SessionStatus};

    #[test]
    fn demo_transport_completes_full_mesh_session_handshake() {
        let opened = open_demo();
        let mut session = MeshSession::new("OmmeshTest");
        let now = 1_760_000_000_000i64;

        let mut effects = session.connect(now);
        for _ in 0..120 {
            for eff in effects.drain(..) {
                if let SessionEffect::SendFrame { write_id, bytes } = eff {
                    opened.handle.send_frame(write_id, bytes);
                }
            }
            let snap_now = session.snapshot();
            let total_msgs: usize = snap_now.messages.values().map(|v| v.len()).sum();
            if snap_now.status == SessionStatus::Ready && snap_now.battery.is_some() && total_msgs >= 5 {
                break;
            }
            let Ok(ev) = opened.events.recv_blocking() else {
                break;
            };
            match ev {
                TransportEvent::Frame(f) => effects.extend(session.on_frame(&f, now)),
                TransportEvent::WriteDone {
                    write_id,
                    ok,
                    error,
                } => effects.extend(session.on_write_done(write_id, ok, error, now)),
                TransportEvent::Log(_) => {}
                TransportEvent::Closed(r) => panic!("demo closed unexpectedly: {r}"),
            }
        }

        let snap = session.snapshot();
        assert_eq!(snap.status, SessionStatus::Ready);
        assert_eq!(snap.self_info.as_ref().unwrap().name, "Demo radio");
        assert!(snap.contacts.len() >= 8);
        assert!(snap.channels.len() >= 3);
        assert!(snap.battery.is_some());
        assert_eq!(snap.messages.values().map(|v| v.len()).sum::<usize>(), 5);

        opened.handle.close();
    }
}

