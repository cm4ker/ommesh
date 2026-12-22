//! Scripted Demo radio speaking real MeshCore companion protocol frames.
//!
//! Lets you test every screen, handshake, contact list, channel sync, message send/ACK,
//! own & remote CLI, Wi-Fi, tuning, custom vars, routing/trace/discover, binary requests,
//! and settings command locally with zero hardware on the desk (like `/?demo` in `apps/web`).

use std::collections::{BTreeMap, VecDeque};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use meshcore_protocol::codes::*;
use meshcore_protocol::group::hashtag_secret;
use meshcore_protocol::mcrs::{
    BOARD_HELTEC_V3, FEAT_ALERTS, FEAT_ALERT_EXT_LED, FEAT_ALERT_FOCUS, FEAT_ALERT_PIEZO,
    FEAT_ALERT_REMINDER, FEAT_LED, FEAT_SCREEN, FEAT_SENSORS, FEAT_WIFI, MCEP_VERSION,
    ROLE_COMPANION, ROLE_REPEATER, SUB_ALERT_FOCUS,
};
use meshcore_protocol::reaction::parse_direct_reaction;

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

/// Splits an optional `<tag>|` prefix from a MeshCore CLI command while preserving
/// the exact `<tag>|` prefix so the radio echoes it back verbatim.
fn split_cli_tag(raw: &str) -> (&str, &str) {
    let trimmed = raw.trim();
    if let Some((tag, rest)) = trimmed.split_once('|') {
        if !tag.is_empty() && tag.len() <= 8 && tag.bytes().all(|b| b.is_ascii_alphanumeric()) {
            return (&trimmed[..=tag.len()], rest.trim());
        }
    }
    ("", trimmed)
}

struct DemoContact {
    key: [u8; 32],
    kind: u8,
    flags: u8,
    hops: u8,
    out_path: Vec<u8>,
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
    private_key: [u8; 64],
    name: String,
    tx_power: i8,
    freq_khz: u32,
    bw_hz: u32,
    sf: u8,
    cr: u8,
    lat: f64,
    lon: f64,
    multi_acks: u8,
    advert_loc_policy: u8,
    telemetry_modes: u8,
    manual_add_contacts: u8,
    repeat_enabled: bool,
    path_hash_mode: u8,
    ble_pin: u32,
    rx_delay_base: f64,
    airtime_factor: f64,
    auto_add_config: u8,
    auto_add_max_hops: u8,
    custom_vars: BTreeMap<String, String>,
    default_flood_scope: Option<(String, [u8; 16])>,
    wifi_ssid: String,
    wifi_pwd: String,
    wifi_enabled: bool,
    wifi_ip: String,
    tz_offset_min: i32,
    alert_led: String,
    alert_tone: String,
    alert_pat: String,
    alert_quiet: String,
    alert_rem_min: u16,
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
                out_path: Vec::new(),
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
                out_path: vec![hill[0]],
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
                out_path: vec![k10[0]],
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
                out_path: vec![k10[0], hill[0]],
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
                out_path: Vec::new(),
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
                out_path: vec![hill[0]],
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
                out_path: vec![mir[0]],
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
                out_path: Vec::new(),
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
                out_path: vec![k10[0]],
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

        let mut custom_vars = BTreeMap::new();
        custom_vars.insert("gps".into(), "0".into());

        Self {
            self_key: seeded_key(0x42),
            private_key: [0x42u8; 64],
            name: "Demo radio".into(),
            tx_power: 20,
            freq_khz: 869_618,
            bw_hz: 62_500,
            sf: 8,
            cr: 8,
            lat: 55.030,
            lon: 73.370,
            multi_acks: 0,
            advert_loc_policy: ADVERT_LOC_SHARE,
            telemetry_modes: 0,
            manual_add_contacts: 0,
            repeat_enabled: false,
            path_hash_mode: 0,
            ble_pin: 0,
            rx_delay_base: 0.0,
            airtime_factor: 1.0,
            auto_add_config: AUTO_ADD_CHAT | AUTO_ADD_REPEATER | AUTO_ADD_ROOM | AUTO_ADD_SENSOR,
            auto_add_max_hops: 0,
            custom_vars,
            default_flood_scope: None,
            wifi_ssid: "Ommesh-Demo-WiFi".into(),
            wifi_pwd: "demo1234".into(),
            wifi_enabled: true,
            wifi_ip: "192.168.1.42".into(),
            tz_offset_min: 360,
            alert_led: "stock".into(),
            alert_tone: "bridge".into(),
            alert_pat: "tiny".into(),
            alert_quiet: "off".into(),
            alert_rem_min: 15,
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
        out.push(self.multi_acks);
        out.push(self.advert_loc_policy);
        out.push(self.telemetry_modes);
        out.push(self.manual_add_contacts);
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
        out.push(14); // firmware ver code (supports own CLI + protocol 14)
        out.push(150); // max_contacts / 2 => 300
        out.push(8); // max_channels
        out.extend_from_slice(&self.ble_pin.to_le_bytes());
        write_fixed(&mut out, "2026-11-29", 12);
        write_fixed(&mut out, "Ommesh Demo Radio", 40);
        write_fixed(&mut out, "v1.18.0-demo-rs", 20);
        out.push(if self.repeat_enabled { 1 } else { 0 });
        out.push(self.path_hash_mode);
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
        if c.hops != OUT_PATH_UNKNOWN {
            let take = c.out_path.len().min(MAX_PATH_SIZE);
            path[..take].copy_from_slice(&c.out_path[..take]);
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

    fn encode_mcrs_info(role: u8) -> Vec<u8> {
        let ver = b"v1.18.0-demo";
        let features: &[(u8, u8)] = if role == ROLE_COMPANION {
            &[
                (FEAT_SCREEN, 1),
                (FEAT_LED, 1),
                (FEAT_WIFI, 1),
                (FEAT_SENSORS, 1),
                (FEAT_ALERTS, 1),
                (FEAT_ALERT_PIEZO, 1),
                (FEAT_ALERT_EXT_LED, 1),
                (FEAT_ALERT_FOCUS, 1),
                (FEAT_ALERT_REMINDER, 1),
            ]
        } else {
            &[(FEAT_SENSORS, 1)]
        };
        let mut out = Vec::with_capacity(32);
        out.push(MCRS_SUB_INFO);
        out.push(MCEP_VERSION);
        out.push(BOARD_HELTEC_V3);
        out.push(role);
        out.extend_from_slice(&1u32.to_le_bytes());
        out.push(ver.len() as u8);
        out.extend_from_slice(ver);
        out.push(features.len() as u8);
        for &(id, fver) in features {
            out.push(id);
            out.push(fver);
        }
        out
    }

    fn format_tz_offset(&self) -> String {
        let sign = if self.tz_offset_min < 0 { "-" } else { "" };
        let abs = self.tz_offset_min.abs();
        let rem = abs % 60;
        if rem == 0 {
            format!("{sign}{}", abs / 60)
        } else {
            let frac = match rem {
                15 => ".25",
                30 => ".5",
                45 => ".75",
                _ => "",
            };
            format!("{sign}{}{frac}", abs / 60)
        }
    }

    fn run_own_cli(&mut self, cmd_body: &str) -> Option<String> {
        let lower = cmd_body.to_ascii_lowercase();
        if matches!(lower.as_str(), "poweroff" | "shutdown") {
            return None;
        }
        if let Some(val) = cmd_body.strip_prefix("set wifi.ssid ") {
            self.wifi_ssid = val.trim().chars().take(32).collect();
            return Some(format!(
                "> wifi.ssid is now {} (set wifi.pwd too, then reboot)",
                self.wifi_ssid
            ));
        }
        if let Some(val) = cmd_body.strip_prefix("set wifi.pwd ") {
            self.wifi_pwd = val.chars().take(63).collect();
            return Some("> wifi.pwd updated (reboot to apply)".into());
        }
        if let Some(val) = cmd_body.strip_prefix("set wifi.enabled ") {
            self.wifi_enabled = val.trim() != "0";
            return Some(format!(
                "> wifi.enabled is now {} (reboot to apply)",
                if self.wifi_enabled { 1 } else { 0 }
            ));
        }
        if let Some(val) = cmd_body.strip_prefix("set tz.offset ") {
            if let Ok(hours) = val.trim().parse::<f64>() {
                let mins = (hours * 60.0).round() as i32;
                if (-720..=840).contains(&mins) {
                    self.tz_offset_min = mins;
                    return Some("OK".into());
                }
            }
            return Some("ERR: tz.offset must be from -12 to +14".into());
        }
        if let Some(rest) = cmd_body.strip_prefix("set alert.reminder ") {
            if let Ok(mins) = rest.trim().parse::<u16>() {
                if mins <= 1440 {
                    self.alert_rem_min = mins;
                    return Some("OK".into());
                }
            }
            return Some("ERR: invalid reminder minutes".into());
        }
        if let Some(rest) = cmd_body.strip_prefix("set alert ") {
            let parts: Vec<&str> = rest.split_whitespace().collect();
            if parts.len() >= 4 {
                self.alert_led = parts[0].to_string();
                self.alert_tone = parts[1].to_string();
                self.alert_pat = parts[2].to_string();
                self.alert_quiet = parts[3].to_string();
                if let Some(rem) = parts.get(4).and_then(|s| s.parse::<u16>().ok()) {
                    self.alert_rem_min = rem.min(1440);
                }
                return Some("OK".into());
            }
            return Some("ERR: invalid alert settings".into());
        }
        if lower.starts_with("alert test ") || lower == "alert stop" {
            return Some("OK".into());
        }

        let reply = match lower.as_str() {
            "ver" | "version" => "MeshCore Companion v1.18.0-demo (Heltec V3)".into(),
            "board" => "Ommesh Demo Radio".into(),
            "stats" => "batt=4.01V uptime=3d 11h noise=-115dBm rx=4821 tx=912".into(),
            "clock" => format!("UTC {}", chrono::Utc::now().format("%Y-%m-%d %H:%M:%S")),
            "get wifi.ssid" => {
                if self.wifi_ssid.is_empty() {
                    "> (not set)".into()
                } else {
                    format!("> {}", self.wifi_ssid)
                }
            }
            "get wifi.pwd" => format!("> {}", self.wifi_pwd),
            "get wifi.enabled" => format!("> {}", if self.wifi_enabled { 1 } else { 0 }),
            "get wifi.status" => {
                if self.wifi_enabled && !self.wifi_ssid.is_empty() {
                    "> connected".into()
                } else {
                    "> disconnected".into()
                }
            }
            "get wifi.ip" => {
                if self.wifi_enabled && !self.wifi_ssid.is_empty() {
                    format!("> {}", self.wifi_ip)
                } else {
                    "> (not connected)".into()
                }
            }
            "set wifi.clear" => {
                self.wifi_ssid.clear();
                self.wifi_pwd.clear();
                "> wifi config cleared (reboot to apply)".into()
            }
            "get tz.offset" => format!("> {}", self.format_tz_offset()),
            "get alert" => {
                let rem = if self.alert_rem_min == 0 {
                    "off".into()
                } else {
                    format!("{}m", self.alert_rem_min)
                };
                format!(
                    "> led:{} tone:{} pat:{} quiet:{} rem:{} out:0x0F saved:1",
                    self.alert_led, self.alert_tone, self.alert_pat, self.alert_quiet, rem
                )
            }
            "get name" => format!("> {}", self.name),
            "get freq" => format!("> {:.6}", self.freq_khz as f64 / 1000.0),
            "get radio" => format!(
                "> {:.6},{},{},{}",
                self.freq_khz as f64 / 1000.0,
                self.bw_hz as f64 / 1000.0,
                self.sf,
                self.cr
            ),
            "get tx" => format!("> {}", self.tx_power),
            "get af" => format!("> {:.1}", self.airtime_factor),
            "get path.hash.mode" => format!("> {}", self.path_hash_mode),
            "get multi.acks" => format!("> {}", self.multi_acks),
            "help" => {
                "Commands: ver, board, stats, clock, get name, get freq, get radio, get wifi.ssid, get wifi.enabled, get wifi.status, get wifi.ip, get tz.offset, get alert, advert"
                    .into()
            }
            _ => format!("OK: {cmd_body}"),
        };
        Some(reply)
    }

    fn run_remote_cli(&self, contact_name: &str, cmd_body: &str) -> String {
        let lower = cmd_body.to_ascii_lowercase();
        match lower.as_str() {
            "ver" | "version" => format!("{contact_name} v1.18.0-rs (Heltec V4)"),
            "board" => "Heltec V4 (Demo)".into(),
            "clock" => format!("UTC {}", chrono::Utc::now().format("%Y-%m-%d %H:%M:%S")),
            "clock sync" => format!(
                "OK - clock set: {}",
                chrono::Utc::now().format("%H:%M - %d/%m/%Y UTC")
            ),
            "clkreboot" => "OK - clock reset".into(),
            "stats" => {
                "batt=4.11V uptime=14d 06h rx=12840 tx=4912 snr=+9.5dB noise=-116dBm".into()
            }
            "neighbors" | "neighbours" => {
                "1a: K10 Юг Круг (+11.5dB, 2m)\n21: MIR (+10.5dB, 4m)\n8d: DGG-R2 (+4.0dB, 7m)"
                    .into()
            }
            "advert" => "OK - Advert sent".into(),
            "advert.zerohop" => "OK - zerohop advert sent".into(),
            "clear stats" => "OK".into(),
            "discover.neighbors" => "OK - Discover sent".into(),
            "get name" => format!("> {contact_name}"),
            "get freq" => format!("> {:.6}", self.freq_khz as f64 / 1000.0),
            "get radio" => format!(
                "> {:.6},{},{},{}",
                self.freq_khz as f64 / 1000.0,
                self.bw_hz as f64 / 1000.0,
                self.sf,
                self.cr
            ),
            "get tx" => "> 20".into(),
            "get repeat" => "> on".into(),
            "get guest.password" => "> guest".into(),
            "get owner.info" => format!("> {contact_name} Demo Operator"),
            "powersaving" => "> off".into(),
            "help" => "Commands: ver, board, clock, clock sync, stats, neighbors, advert, get <key>, set <key> <val>".into(),
            _ if lower.starts_with("set ")
                || lower.starts_with("password ")
                || lower.starts_with("setperm ")
                || lower.starts_with("neighbor.remove ") =>
            {
                "OK".into()
            }
            _ => format!("OK: {cmd_body}"),
        }
    }

    fn build_status_payload() -> Vec<u8> {
        let mut f = Vec::with_capacity(56);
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
        f.extend_from_slice(&1820u32.to_le_bytes()); // rx_air_time_secs
        f.extend_from_slice(&14u32.to_le_bytes()); // recv_errors
        f
    }

    fn build_lpp_payload() -> Vec<u8> {
        // Cayenne LPP: ch1 Voltage 4.01V, ch2 Temp 22.4C, ch3 Humidity 48.0%, ch4 Barometer 1013.2 hPa
        vec![
            1, 0x74, 0x01, 0x91, // 4.01 V
            2, 0x67, 0x00, 0xE0, // 22.4 C
            3, 0x68, 96, // 48.0 %
            4, 0x73, 0x27, 0x94, // 1013.2 hPa
        ]
    }

    fn handle_command(&mut self, cmd: &[u8], evt_tx: &async_channel::Sender<TransportEvent>) {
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
            CMD_GET_DEVICE_TIME => {
                let mut f = vec![RESP_CURR_TIME];
                f.extend_from_slice(&now.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_SET_DEVICE_TIME | CMD_SEND_SELF_ADVERT | CMD_REBOOT | CMD_LOGOUT => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_FACTORY_RESET => {
                self.contacts.clear();
                self.channels.retain(|c| c.index == 0);
                self.ble_pin = 0;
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
            CMD_GET_CONTACT_BY_KEY => {
                if cmd.len() >= 33 {
                    if let Some(c) = self.contacts.iter().find(|c| c.key == cmd[1..33]) {
                        let _ =
                            evt_tx.try_send(TransportEvent::Frame(self.encode_contact(c, now)));
                    } else {
                        let _ =
                            evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_NOT_FOUND]));
                    }
                } else {
                    let _ =
                        evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                }
            }
            CMD_ADD_UPDATE_CONTACT => {
                if cmd.len() >= 144 {
                    let mut key = [0u8; 32];
                    key.copy_from_slice(&cmd[1..33]);
                    let kind = cmd[33];
                    let flags = cmd[34];
                    let hops = cmd[35];
                    let out_path = if hops == OUT_PATH_UNKNOWN {
                        Vec::new()
                    } else {
                        let hash_bytes = (((hops >> 6) & 0x03) as usize) + 1;
                        let hop_count = (hops & 0x3F) as usize;
                        let len = (hop_count * hash_bytes).min(MAX_PATH_SIZE);
                        cmd[36..36 + len].to_vec()
                    };
                    let raw_name = &cmd[100..132];
                    let end = raw_name
                        .iter()
                        .position(|&b| b == 0)
                        .unwrap_or(raw_name.len());
                    let name = String::from_utf8_lossy(&raw_name[..end]).to_string();
                    let lat = i32::from_le_bytes([cmd[136], cmd[137], cmd[138], cmd[139]]) as f64
                        / 1e6;
                    let lon = i32::from_le_bytes([cmd[140], cmd[141], cmd[142], cmd[143]]) as f64
                        / 1e6;
                    if let Some(existing) = self.contacts.iter_mut().find(|c| c.key == key) {
                        existing.kind = kind;
                        existing.flags = flags;
                        existing.hops = hops;
                        existing.out_path = out_path;
                        existing.name = name;
                        existing.lat = lat;
                        existing.lon = lon;
                        existing.ago_secs = 0;
                    } else {
                        self.contacts.push(DemoContact {
                            key,
                            kind,
                            flags,
                            hops,
                            out_path,
                            name,
                            lat,
                            lon,
                            ago_secs: 0,
                        });
                    }
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_EXPORT_CONTACT => {
                let mut f = vec![RESP_EXPORT_CONTACT];
                if cmd.len() >= 33 {
                    f.extend_from_slice(&cmd[1..33]);
                } else {
                    f.extend_from_slice(&self.self_key);
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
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
            CMD_MCRS => {
                let sub = cmd.get(1).copied().unwrap_or(0xff);
                match sub {
                    MCRS_SUB_INFO => {
                        let mut f = vec![RESP_MCRS];
                        f.extend_from_slice(&Self::encode_mcrs_info(ROLE_COMPANION));
                        let _ = evt_tx.try_send(TransportEvent::Frame(f));
                    }
                    SUB_ALERT_FOCUS => {
                        let _ = evt_tx
                            .try_send(TransportEvent::Frame(vec![RESP_MCRS, SUB_ALERT_FOCUS]));
                    }
                    _ => {
                        let _ = evt_tx
                            .try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_UNSUPPORTED_CMD]));
                    }
                }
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
                    let ok_pwd =
                        pwd.is_empty() || pwd == "password" || pwd == "admin" || pwd == "guest";
                    let role = if pwd == "guest" { ACL_GUEST } else { ACL_ADMIN };
                    let admin_flag = if pwd == "guest" { 0 } else { 1 };
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(80));
                        if ok_pwd {
                            let mut frame = vec![PUSH_LOGIN_SUCCESS, admin_flag];
                            frame.extend_from_slice(&prefix);
                            frame.extend_from_slice(&now.to_le_bytes());
                            frame.push(role);
                            frame.push(14); // firmware level
                            let _ = tx_login.try_send(TransportEvent::Frame(frame));
                        } else {
                            let mut frame = vec![PUSH_LOGIN_FAIL, 0];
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
                    // Direct emoji reactions travel inside TXT_TYPE_CLI_DATA; ACK without a CLI reply.
                    if parse_direct_reaction(&user_text).is_some() {
                        let tx_ack = evt_tx.clone();
                        std::thread::spawn(move || {
                            std::thread::sleep(Duration::from_millis(80));
                            let mut confirmed = vec![PUSH_SEND_CONFIRMED];
                            confirmed.extend_from_slice(&ack.to_le_bytes());
                            confirmed.extend_from_slice(&120u32.to_le_bytes());
                            let _ = tx_ack.try_send(TransportEvent::Frame(confirmed));
                        });
                        return;
                    }

                    let (tag_pfx, cmd_body) = split_cli_tag(&user_text);
                    let body = self.run_remote_cli(&contact_name, cmd_body);
                    let reply = format!("{tag_pfx}{body}");
                    self.inbox.push_back(QueuedMsg::Direct {
                        prefix,
                        snr_q4: 40,
                        hops: 1,
                        txt_type: TXT_TYPE_CLI_DATA,
                        timestamp: now + 1,
                        text: reply,
                    });
                    let tx_wait = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(90));
                        let _ = tx_wait.try_send(TransportEvent::Frame(vec![PUSH_MSG_WAITING]));
                    });
                    return;
                }

                // Schedule realistic delivery confirmation push
                let tx_ack = evt_tx.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(90));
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
                        std::thread::sleep(Duration::from_millis(240));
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
                        text: "Alice: Принял в канале, отличный сигнал! (+8.5 dB)".into(),
                    });
                    let tx_wait = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(260));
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
                    if let Some(&rep) = cmd.get(11) {
                        self.repeat_enabled = rep != 0;
                    }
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
            CMD_SET_OTHER_PARAMS => {
                if cmd.len() >= 5 {
                    self.manual_add_contacts = cmd[1];
                    self.telemetry_modes = cmd[2];
                    self.advert_loc_policy = cmd[3];
                    self.multi_acks = cmd[4];
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_SET_PATH_HASH_MODE => {
                if cmd.len() >= 3 && cmd[1] == 0 && cmd[2] < 3 {
                    self.path_hash_mode = cmd[2];
                    let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                } else {
                    let _ =
                        evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                }
            }
            CMD_SET_DEVICE_PIN => {
                if cmd.len() >= 5 {
                    let pin = u32::from_le_bytes([cmd[1], cmd[2], cmd[3], cmd[4]]);
                    if pin == 0 || (100_000..=999_999).contains(&pin) {
                        self.ble_pin = pin;
                        let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                    } else {
                        let _ = evt_tx
                            .try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                    }
                } else {
                    let _ =
                        evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                }
            }
            CMD_GET_TUNING_PARAMS => {
                let mut f = vec![RESP_TUNING_PARAMS];
                f.extend_from_slice(&((self.rx_delay_base * 1000.0).round() as u32).to_le_bytes());
                f.extend_from_slice(&((self.airtime_factor * 1000.0).round() as u32).to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_SET_TUNING_PARAMS => {
                if cmd.len() >= 9 {
                    let rx_ms = u32::from_le_bytes([cmd[1], cmd[2], cmd[3], cmd[4]]);
                    let af_ms = u32::from_le_bytes([cmd[5], cmd[6], cmd[7], cmd[8]]);
                    self.rx_delay_base = rx_ms as f64 / 1000.0;
                    self.airtime_factor = af_ms as f64 / 1000.0;
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_GET_CUSTOM_VARS => {
                let mut f = vec![RESP_CUSTOM_VARS];
                let serialized: Vec<String> = self
                    .custom_vars
                    .iter()
                    .map(|(k, v)| format!("{k}:{v}"))
                    .collect();
                f.extend_from_slice(serialized.join(",").as_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_SET_CUSTOM_VAR => {
                if cmd.len() > 1 {
                    let raw = String::from_utf8_lossy(&cmd[1..]);
                    if let Some((k, v)) = raw.split_once(':') {
                        let key = k.trim();
                        if !key.is_empty() {
                            if v.is_empty() {
                                self.custom_vars.remove(key);
                            } else {
                                self.custom_vars.insert(key.to_string(), v.to_string());
                            }
                        }
                    }
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_GET_AUTO_ADD_CONFIG => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![
                    RESP_AUTO_ADD_CONFIG,
                    self.auto_add_config,
                    self.auto_add_max_hops,
                ]));
            }
            CMD_SET_AUTO_ADD_CONFIG => {
                if let Some(&cfg) = cmd.get(1) {
                    self.auto_add_config = cfg;
                }
                if let Some(&max_hops) = cmd.get(2) {
                    self.auto_add_max_hops = max_hops;
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_GET_ALLOWED_REPEAT_FREQ => {
                let mut f = vec![RESP_ALLOWED_REPEAT_FREQ];
                for (lo, hi) in [
                    (433_050u32, 434_790u32),
                    (868_000, 869_700),
                    (902_000, 928_000),
                ] {
                    f.extend_from_slice(&lo.to_le_bytes());
                    f.extend_from_slice(&hi.to_le_bytes());
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_GET_ADVERT_PATH => {
                if cmd.len() >= 34 {
                    if let Some(c) = self.contacts.iter().find(|c| c.key == cmd[2..34]) {
                        let mut f = vec![RESP_ADVERT_PATH];
                        f.extend_from_slice(&now.saturating_sub(c.ago_secs).to_le_bytes());
                        if c.hops == OUT_PATH_UNKNOWN {
                            f.push(0);
                        } else {
                            let mut rev = c.out_path.clone();
                            rev.reverse();
                            f.push(c.hops);
                            f.extend_from_slice(&rev);
                        }
                        let _ = evt_tx.try_send(TransportEvent::Frame(f));
                    } else {
                        let _ =
                            evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_NOT_FOUND]));
                    }
                } else {
                    let _ =
                        evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                }
            }
            CMD_RESET_PATH => {
                if cmd.len() >= 33 {
                    if let Some(c) = self.contacts.iter_mut().find(|c| c.key == cmd[1..33]) {
                        c.hops = OUT_PATH_UNKNOWN;
                        c.out_path.clear();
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
                    let end = raw_name
                        .iter()
                        .position(|&b| b == 0)
                        .unwrap_or(raw_name.len());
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
                let mut f = vec![RESP_DEFAULT_FLOOD_SCOPE];
                if let Some((ref name, ref key)) = self.default_flood_scope {
                    write_fixed(&mut f, name, 31);
                    f.extend_from_slice(key);
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_SET_DEFAULT_FLOOD_SCOPE => {
                if cmd.len() >= 1 + 31 + 16 {
                    let raw_name = &cmd[1..32];
                    let end = raw_name
                        .iter()
                        .position(|&b| b == 0)
                        .unwrap_or(raw_name.len());
                    let name = String::from_utf8_lossy(&raw_name[..end]).to_string();
                    let mut key = [0u8; 16];
                    key.copy_from_slice(&cmd[32..48]);
                    self.default_flood_scope = Some((name, key));
                } else {
                    self.default_flood_scope = None;
                }
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
            }
            CMD_RUN_CLI_COMMAND => {
                let raw = String::from_utf8_lossy(&cmd[1..]).into_owned();
                let (tag_pfx, cmd_body) = split_cli_tag(&raw);
                if let Some(reply) = self.run_own_cli(cmd_body) {
                    let mut f = vec![RESP_CLI_REPLY];
                    f.extend_from_slice(tag_pfx.as_bytes());
                    f.extend_from_slice(reply.as_bytes());
                    let _ = evt_tx.try_send(TransportEvent::Frame(f));
                }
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
                f.extend_from_slice(&self.private_key);
                let _ = evt_tx.try_send(TransportEvent::Frame(f));
            }
            CMD_IMPORT_PRIVATE_KEY => {
                if cmd.len() >= 65 {
                    self.private_key.copy_from_slice(&cmd[1..65]);
                    let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                } else {
                    let _ =
                        evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                }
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
                    self.self_key[..6].to_vec()
                };
                let tx = evt_tx.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(80));
                    let mut f = vec![PUSH_TELEMETRY_RESPONSE, 0];
                    f.extend_from_slice(&prefix);
                    f.extend_from_slice(&Self::build_lpp_payload());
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
                        std::thread::sleep(Duration::from_millis(80));
                        let mut f = vec![PUSH_STATUS_RESPONSE, 0];
                        f.extend_from_slice(&prefix);
                        f.extend_from_slice(&Self::build_status_payload());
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
                    let hop_count = path.len() >> (flags & 0x03);
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(90));
                        let mut f = vec![PUSH_TRACE_DATA, 0, path.len() as u8, flags];
                        f.extend_from_slice(&tag.to_le_bytes());
                        f.extend_from_slice(&auth.to_le_bytes());
                        f.extend_from_slice(&path);
                        for i in 0..=hop_count {
                            f.push(((36 - (i as i8) * 6).max(-20)) as u8);
                        }
                        let _ = tx.try_send(TransportEvent::Frame(f));
                    });
                }
            }
            CMD_SEND_PATH_DISCOVERY_REQ => {
                // [CMD_SEND_PATH_DISCOVERY_REQ, 0, pubkey(32)]
                if cmd.len() < 34 {
                    let _ =
                        evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_ILLEGAL_ARG]));
                    return;
                }
                let target_key = &cmd[2..34];
                let Some(contact) = self.contacts.iter().find(|c| c.key == target_key) else {
                    let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_ERR, ERR_NOT_FOUND]));
                    return;
                };
                self.next_ack = self.next_ack.wrapping_add(1);
                let mut sent = vec![RESP_SENT, 1];
                sent.extend_from_slice(&self.next_ack.to_le_bytes());
                sent.extend_from_slice(&3000u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));

                let prefix = contact.key[..6].to_vec();
                let relay_byte = self
                    .contacts
                    .iter()
                    .find(|c| c.kind == ADV_TYPE_REPEATER && c.key != contact.key)
                    .map(|c| c.key[0])
                    .unwrap_or(0x44);
                let out_path = if contact.hops != OUT_PATH_UNKNOWN && !contact.out_path.is_empty() {
                    contact.out_path.clone()
                } else {
                    vec![relay_byte]
                };
                let mut in_path = out_path.clone();
                in_path.reverse();
                let tx = evt_tx.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(90));
                    let mut f = vec![PUSH_PATH_DISCOVERY_RESPONSE, 0];
                    f.extend_from_slice(&prefix);
                    f.push(out_path.len() as u8);
                    f.extend_from_slice(&out_path);
                    f.push(in_path.len() as u8);
                    f.extend_from_slice(&in_path);
                    let _ = tx.try_send(TransportEvent::Frame(f));
                });
            }
            CMD_SEND_CONTROL_DATA => {
                let _ = evt_tx.try_send(TransportEvent::Frame(vec![RESP_OK]));
                if cmd.len() >= 7 && (cmd[1] & 0xF0) == CTL_NODE_DISCOVER_REQ {
                    let prefix_only = (cmd[1] & 0x01) != 0;
                    let filter = cmd[2];
                    let tag_bytes = [cmd[3], cmd[4], cmd[5], cmd[6]];
                    let matches: Vec<([u8; 32], u8, i8, i8)> = self
                        .contacts
                        .iter()
                        .filter(|c| {
                            if filter == 0 {
                                c.kind == ADV_TYPE_REPEATER || c.kind == ADV_TYPE_ROOM
                            } else {
                                (filter & (1u8.checked_shl(u32::from(c.kind)).unwrap_or(0))) != 0
                            }
                        })
                        .take(4)
                        .enumerate()
                        .map(|(idx, c)| {
                            (c.key, c.kind, 42 - (idx as i8) * 12, -74 - (idx as i8) * 8)
                        })
                        .collect();
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        for (idx, (key, kind, snr_q4, rssi)) in matches.into_iter().enumerate() {
                            std::thread::sleep(Duration::from_millis(70 + idx as u64 * 50));
                            let mut f = vec![PUSH_CONTROL_DATA, snr_q4 as u8, rssi as u8, 0];
                            f.push(CTL_NODE_DISCOVER_RESP | (kind & 0x0F));
                            f.push((snr_q4 - 4) as u8);
                            f.extend_from_slice(&tag_bytes);
                            if prefix_only {
                                f.extend_from_slice(&key[..8]);
                            } else {
                                f.extend_from_slice(&key);
                            }
                            let _ = tx.try_send(TransportEvent::Frame(f));
                        }
                    });
                }
            }
            CMD_SEND_ANON_REQ => {
                // Region survey uses anonymous request subtype 0x01.
                self.next_ack = self.next_ack.wrapping_add(1);
                let tag = self.next_ack;
                let mut sent = vec![RESP_SENT, 0];
                sent.extend_from_slice(&tag.to_le_bytes());
                sent.extend_from_slice(&2500u32.to_le_bytes());
                let _ = evt_tx.try_send(TransportEvent::Frame(sent));
                if cmd.len() >= 34 && cmd[33] == 0x01 {
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(80));
                        let mut f = vec![PUSH_BINARY_RESPONSE, 0];
                        f.extend_from_slice(&tag.to_le_bytes());
                        f.extend_from_slice(&now.to_le_bytes());
                        f.extend_from_slice(b"#omsk\n#test\n");
                        let _ = tx.try_send(TransportEvent::Frame(f));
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

                let req = cmd.get(33..).unwrap_or(&[]);
                let req_type = req.first().copied().unwrap_or(0);
                let target_contact = cmd
                    .get(1..33)
                    .and_then(|k| self.contacts.iter().find(|c| c.key == k));
                let contact_name = target_contact
                    .map(|c| c.name.clone())
                    .unwrap_or_else(|| "Repeater".into());

                let payload: Option<Vec<u8>> = match req_type {
                    REQ_GET_STATUS => Some(Self::build_status_payload()),
                    REQ_GET_TELEMETRY_DATA => Some(Self::build_lpp_payload()),
                    REQ_GET_NEIGHBOURS => {
                        let count = req.get(2).copied().unwrap_or(10) as usize;
                        let offset = req
                            .get(3..5)
                            .map(|b| u16::from_le_bytes([b[0], b[1]]) as usize)
                            .unwrap_or(0);
                        let prefix_len = req.get(6).copied().unwrap_or(4).clamp(1, 32) as usize;
                        let all: Vec<(Vec<u8>, u32, i8)> = self
                            .contacts
                            .iter()
                            .filter(|c| c.kind == ADV_TYPE_REPEATER)
                            .enumerate()
                            .map(|(i, c)| {
                                (
                                    c.key[..prefix_len].to_vec(),
                                    90 + i as u32 * 140,
                                    40 - (i as i8) * 10,
                                )
                            })
                            .collect();
                        let total = all.len() as u16;
                        let page: Vec<_> = all.into_iter().skip(offset).take(count).collect();
                        let mut p = Vec::new();
                        p.extend_from_slice(&total.to_le_bytes());
                        p.extend_from_slice(&(page.len() as u16).to_le_bytes());
                        for (pref, ago, snr_q4) in page {
                            p.extend_from_slice(&pref);
                            p.extend_from_slice(&ago.to_le_bytes());
                            p.push(snr_q4 as u8);
                        }
                        Some(p)
                    }
                    REQ_GET_ACCESS_LIST => {
                        let mut p = Vec::new();
                        p.extend_from_slice(&self.self_key[..PUB_KEY_PREFIX_SIZE]);
                        p.push(ACL_ADMIN);
                        if let Some(alice) = self.contacts.first() {
                            p.extend_from_slice(&alice.key[..PUB_KEY_PREFIX_SIZE]);
                            p.push(ACL_READ_WRITE);
                        }
                        Some(p)
                    }
                    REQ_GET_OWNER_INFO => {
                        Some(format!("v1.18.0-demo\n{contact_name}\nOmmesh Demo Lab").into_bytes())
                    }
                    REQ_GET_AVG_MIN_MAX => {
                        let mut p = Vec::new();
                        p.extend_from_slice(&now.to_le_bytes());
                        // ch1 temp (0x67, scale 10): min 18.0, max 24.5, avg 21.2
                        p.extend_from_slice(&[1, 0x67]);
                        p.extend_from_slice(&180i16.to_be_bytes());
                        p.extend_from_slice(&245i16.to_be_bytes());
                        p.extend_from_slice(&212i16.to_be_bytes());
                        // ch1 voltage (0x74, scale 100): min 3.92, max 4.12, avg 4.01
                        p.extend_from_slice(&[1, 0x74]);
                        p.extend_from_slice(&392u16.to_be_bytes());
                        p.extend_from_slice(&412u16.to_be_bytes());
                        p.extend_from_slice(&401u16.to_be_bytes());
                        Some(p)
                    }
                    REQ_SUBSCRIBE => {
                        let secs = req
                            .get(5..7)
                            .map(|b| u16::from_le_bytes([b[0], b[1]]))
                            .unwrap_or(3600);
                        let mut p = Vec::new();
                        p.extend_from_slice(&secs.to_le_bytes());
                        p.extend_from_slice(&0u16.to_le_bytes());
                        p.extend_from_slice(b"omsk");
                        Some(p)
                    }
                    REQ_UNSUBSCRIBE => Some(vec![0u8; 10]),
                    REQ_MCRS => {
                        if req.get(1) == Some(&MCRS_SUB_INFO) {
                            Some(Self::encode_mcrs_info(ROLE_REPEATER))
                        } else {
                            None
                        }
                    }
                    _ => None,
                };

                if let Some(data) = payload {
                    let tx = evt_tx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(80));
                        let mut f = vec![PUSH_BINARY_RESPONSE, 0];
                        f.extend_from_slice(&tag.to_le_bytes());
                        f.extend_from_slice(&data);
                        let _ = tx.try_send(TransportEvent::Frame(f));
                    });
                }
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
    use meshcore_protocol::alerts;
    use meshcore_protocol::push::{PushThreshold, PushableType};
    use meshcore_session::{MeshSession, SessionEffect, SessionStatus};

    fn pump_until<F>(
        opened: &OpenedTransport,
        session: &mut MeshSession,
        mut effects: Vec<SessionEffect>,
        now: i64,
        max_steps: usize,
        mut done: F,
    ) where
        F: FnMut(&MeshSession) -> bool,
    {
        for _ in 0..max_steps {
            for eff in effects.drain(..) {
                if let SessionEffect::SendFrame { write_id, bytes } = eff {
                    opened.handle.send_frame(write_id, bytes);
                }
            }
            if done(session) {
                return;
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
        assert!(done(session), "condition not satisfied within {max_steps} steps");
    }

    #[test]
    fn split_cli_tag_strips_and_preserves_prefix() {
        assert_eq!(split_cli_tag("01|ver"), ("01|", "ver"));
        assert_eq!(split_cli_tag("ff|?"), ("ff|", "?"));
        assert_eq!(split_cli_tag("a0| get wifi.ssid "), ("a0|", "get wifi.ssid"));
        assert_eq!(split_cli_tag("ver"), ("", "ver"));
        assert_eq!(split_cli_tag("привет"), ("", "привет"));
    }

    #[test]
    fn demo_transport_completes_full_mesh_session_handshake() {
        let opened = open_demo();
        let mut session = MeshSession::new("OmmeshTest");
        let now = 1_760_000_000_000i64;

        let effects = session.connect(now);
        pump_until(&opened, &mut session, effects, now, 160, |s| {
            let snap = s.snapshot();
            let total_msgs: usize = snap.messages.values().map(|v| v.len()).sum();
            snap.status == SessionStatus::Ready && snap.battery.is_some() && total_msgs >= 5
        });

        let snap = session.snapshot();
        assert_eq!(snap.status, SessionStatus::Ready);
        assert_eq!(snap.self_info.as_ref().unwrap().name, "Demo radio");
        assert!(snap.contacts.len() >= 8);
        assert!(snap.channels.len() >= 3);
        assert!(snap.battery.is_some());
        assert!(snap.messages.values().map(|v| v.len()).sum::<usize>() >= 5);

        opened.handle.close();
    }

    #[test]
    fn demo_own_cli_wifi_stats_tuning_custom_vars_auto_add_and_key() {
        let opened = open_demo();
        let mut session = MeshSession::new("OmmeshDemoTest");
        let now = 1_760_000_000_000i64;

        let effects = session.connect(now);
        pump_until(&opened, &mut session, effects, now, 160, |s| {
            let meta = s.meta_snapshot();
            meta.status == SessionStatus::Ready
                && meta.battery.is_some()
                && meta.alerts.discovery == "supported"
        });

        let mut effects = Vec::new();
        effects.extend(session.run_own_cli("ver", now));
        effects.extend(session.run_own_cli("clock", now));
        effects.extend(session.read_wifi(now));
        effects.extend(session.request_own_stats(now));
        effects.extend(session.set_tuning(0.5, 1.25, now));
        effects.extend(session.refresh_tuning(now));
        effects.extend(session.set_custom_var("region", "omsk", now));
        effects.extend(session.refresh_custom_vars(now));
        effects.extend(session.set_auto_add_config(AUTO_ADD_CHAT | AUTO_ADD_REPEATER, 3, now));
        effects.extend(session.get_auto_add_config(now));
        effects.extend(session.get_allowed_repeat_freq(now));
        effects.extend(session.export_private_key(now));
        let link = session.meta_snapshot().alerts.link;
        effects.extend(session.companion_alerts(link, alerts::GET, &[], now));

        pump_until(&opened, &mut session, effects, now, 250, |s| {
            let snap = s.snapshot();
            let meta = s.meta_snapshot();
            snap.own_console.iter().filter(|e| e.status == "done").count() >= 2
                && snap.wifi_state.as_ref().and_then(|w| w.ip.as_ref()).is_some()
                && snap.own_stats.uptime_secs.is_some()
                && snap.own_stats.noise_floor.is_some()
                && snap.own_stats.packets_recv.is_some()
                && snap.tuning.is_some()
                && snap.custom_vars.get("region").map(String::as_str) == Some("omsk")
                && snap.auto_add_config.is_some()
                && snap.allowed_repeat_freqs.as_ref().is_some_and(|r| !r.is_empty())
                && snap.exported_private_key.is_some()
                && meta.alerts.report.is_some()
        });

        let snap = session.snapshot();
        let ver_entry = snap
            .own_console
            .iter()
            .find(|e| e.command == "ver")
            .expect("ver entry");
        assert!(ver_entry
            .reply
            .as_deref()
            .unwrap()
            .contains("v1.18.0-demo"));
        assert!(!ver_entry.reply.as_deref().unwrap().contains('|'));

        let wifi = snap.wifi_state.as_ref().unwrap();
        assert_eq!(wifi.ssid.as_deref(), Some("Ommesh-Demo-WiFi"));
        assert!(wifi.enabled);
        assert!(wifi.connected);
        assert_eq!(wifi.ip.as_deref(), Some("192.168.1.42"));

        let tuning = snap.tuning.unwrap();
        assert!((tuning.rx_delay_base - 0.5).abs() < 0.01);
        assert!((tuning.airtime_factor - 1.25).abs() < 0.01);

        let auto_add = snap.auto_add_config.unwrap();
        assert_eq!(auto_add.config, AUTO_ADD_CHAT | AUTO_ADD_REPEATER);
        assert_eq!(auto_add.max_hops, 3);

        opened.handle.close();
    }

    #[test]
    fn demo_remote_cli_trace_path_discovery_discover_and_binary_reqs() {
        let opened = open_demo();
        let mut session = MeshSession::new("OmmeshDemoRemote");
        let now = 1_760_000_000_000i64;

        let effects = session.connect(now);
        pump_until(&opened, &mut session, effects, now, 160, |s| {
            let snap = s.snapshot();
            snap.status == SessionStatus::Ready && snap.battery.is_some()
        });

        let snap = session.snapshot();
        let hill_key = snap
            .contacts
            .iter()
            .find(|c| c.name == "Hill Repeater")
            .unwrap()
            .public_key
            .clone();
        let sensor_key = snap
            .contacts
            .iter()
            .find(|c| c.name == "Weather sensor")
            .unwrap()
            .public_key
            .clone();
        let hill_hash = u8::from_str_radix(&hill_key[..2], 16).unwrap();

        let mut effects = Vec::new();
        effects.extend(session.send_login(&hill_key, "admin", now));
        effects.extend(session.send_cli(&hill_key, "ver", now));
        effects.extend(session.send_cli(&hill_key, "clock", now));
        effects.extend(session.send_cli(&hill_key, "stats", now));
        effects.extend(session.send_cli(&hill_key, "neighbors", now));
        effects.extend(session.send_trace_path(&[hill_hash], 0, now));
        effects.extend(session.send_path_discovery(&hill_key, now));
        effects.extend(session.get_advert_path(&hill_key, now));
        effects.extend(session.send_node_discover(0, now));
        effects.extend(session.send_neighbours_req(&hill_key, 10, 0, now));
        effects.extend(session.request_access_list(&hill_key, now));
        effects.extend(session.request_owner_info(&hill_key, now));
        effects.extend(session.request_node_mcrs(&hill_key, now));
        effects.extend(session.request_sensor_series(&sensor_key, 3600, now));
        effects.extend(session.watch_sensor(
            &sensor_key,
            vec![PushThreshold {
                channel: 2,
                kind: PushableType::Temperature,
                delta: 1.0,
            }],
            now,
        ));

        pump_until(&opened, &mut session, effects, now, 400, |s| {
            let snap = s.snapshot();
            let cli_done = snap
                .consoles
                .get(&hill_key)
                .map(|l| l.iter().filter(|e| e.status == "done").count())
                .unwrap_or(0);
            snap.logins.get(&hill_key).is_some_and(|l| l.ok)
                && cli_done >= 4
                && snap.last_trace.is_some()
                && snap.last_path_discovery.is_some()
                && snap.advert_paths.contains_key(&hill_key)
                && !snap.discovered_nodes.is_empty()
                && snap
                    .node_neighbours
                    .get(&hill_key)
                    .is_some_and(|v| !v.is_empty())
                && snap.access_lists.contains_key(&hill_key)
                && snap.owner_info.contains_key(&hill_key)
                && snap.node_mcrs.contains_key(&hill_key)
                && snap.sensor_series.contains_key(&sensor_key)
                && snap
                    .sensor_watches
                    .get(&sensor_key)
                    .is_some_and(|w| w.state == "on")
        });

        let final_snap = session.snapshot();
        let console = final_snap.consoles.get(&hill_key).unwrap();
        let ver_reply = console
            .iter()
            .find(|e| e.command == "ver")
            .unwrap()
            .reply
            .as_deref()
            .unwrap();
        assert!(ver_reply.contains("Hill Repeater"));
        assert!(!ver_reply.contains('|'), "tag prefix must be stripped by session");

        let trace = final_snap.last_trace.as_ref().unwrap();
        assert_eq!(trace.snrs.len(), 2);

        opened.handle.close();
    }
}
