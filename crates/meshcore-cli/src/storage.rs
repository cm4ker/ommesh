//! Persistent CLI/TUI configuration, saved radios, per-port serial settings,
//! cached session snapshots, link books, and backup file path helpers.

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

use meshcore_domain::battery::BatteryChemistry;
use meshcore_session::SessionSnapshot;
use meshcore_transport::{SerialOptions, TransportTarget, DEFAULT_TCP_PORT};
use serde::{Deserialize, Serialize};

pub const DEFAULT_SEND_TRIES: u8 = 5;

fn default_send_tries() -> u8 {
    DEFAULT_SEND_TRIES
}

/// A previously connected companion radio remembered in local CLI/TUI config.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct SavedRadio {
    pub target: TransportTarget,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    pub last_connected_ms: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub serial_opts: Option<SerialOptions>,
}

impl Default for SavedRadio {
    fn default() -> Self {
        Self {
            target: TransportTarget::Demo,
            name: None,
            last_connected_ms: 0,
            serial_opts: None,
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct CliConfig {
    pub last_target: Option<TransportTarget>,
    pub default_tcp_host: String,
    pub default_tcp_port: u16,
    pub battery_chemistry: BatteryChemistry,
    pub app_name: String,
    #[serde(default)]
    pub saved_radios: Vec<SavedRadio>,
    #[serde(default)]
    pub auto_connect: bool,
    #[serde(default)]
    pub serial_prefs: HashMap<String, SerialOptions>,
    #[serde(default)]
    pub pinned_chats: Vec<String>,
    #[serde(default = "default_send_tries")]
    pub send_tries: u8,
}

impl Default for CliConfig {
    fn default() -> Self {
        Self {
            last_target: None,
            default_tcp_host: "192.168.1.100".into(),
            default_tcp_port: DEFAULT_TCP_PORT,
            battery_chemistry: BatteryChemistry::Liion,
            app_name: "OmmeshCLI".into(),
            saved_radios: Vec::new(),
            auto_connect: false,
            serial_prefs: HashMap::new(),
            pinned_chats: Vec::new(),
            send_tries: DEFAULT_SEND_TRIES,
        }
    }
}

#[allow(dead_code)]
impl CliConfig {
    /// Upserts `target` into `saved_radios` (ordered by `last_connected_ms` descending)
    /// and updates `last_target`.
    pub fn remember_radio(
        &mut self,
        target: TransportTarget,
        name: Option<String>,
        now_ms: i64,
    ) {
        let radio_id = target.radio_id();
        let serial_opts = match &target {
            TransportTarget::Serial { port_name, options } => {
                (*options).or_else(|| self.serial_prefs.get(port_name).copied())
            }
            _ => None,
        };
        let clean_name = name
            .map(|n| n.trim().to_string())
            .filter(|n| !n.is_empty());

        if let Some(existing) = self
            .saved_radios
            .iter_mut()
            .find(|r| r.target.radio_id() == radio_id)
        {
            existing.target = target.clone();
            if clean_name.is_some() {
                existing.name = clean_name;
            }
            existing.last_connected_ms = now_ms;
            if serial_opts.is_some() {
                existing.serial_opts = serial_opts;
            }
        } else {
            self.saved_radios.push(SavedRadio {
                target: target.clone(),
                name: clean_name,
                last_connected_ms: now_ms,
                serial_opts,
            });
        }
        self.saved_radios
            .sort_by(|a, b| b.last_connected_ms.cmp(&a.last_connected_ms));
        self.last_target = Some(target);
    }

    /// Removes the saved radio matching `radio_id` (or its target display string).
    /// Returns `true` if an entry was removed.
    pub fn forget_radio(&mut self, radio_id: &str) -> bool {
        let before = self.saved_radios.len();
        self.saved_radios
            .retain(|r| r.target.radio_id() != radio_id && r.target.to_string() != radio_id);
        let removed = self.saved_radios.len() != before;
        if self.last_target.as_ref().is_some_and(|t| {
            t.radio_id() == radio_id || t.to_string() == radio_id
        }) {
            self.last_target = self.saved_radios.first().map(|r| r.target.clone());
        }
        removed
    }

    /// Returns stored serial options for `port_name`, falling back to defaults.
    pub fn serial_options_for(&self, port_name: &str) -> SerialOptions {
        self.serial_prefs
            .get(port_name)
            .copied()
            .unwrap_or_default()
    }

    /// Stores non-default serial options for `port_name`, or removes the entry when set back to default.
    pub fn set_serial_options(&mut self, port_name: &str, opts: SerialOptions) {
        if opts.is_default() {
            self.serial_prefs.remove(port_name);
        } else {
            self.serial_prefs.insert(port_name.to_string(), opts);
        }
    }

    pub fn is_pinned(&self, conv_id: &str) -> bool {
        self.pinned_chats.iter().any(|c| c == conv_id)
    }

    /// Toggles pin status for `conv_id` and returns the new pinned state.
    pub fn toggle_pinned(&mut self, conv_id: &str) -> bool {
        if let Some(pos) = self.pinned_chats.iter().position(|c| c == conv_id) {
            self.pinned_chats.remove(pos);
            false
        } else {
            self.pinned_chats.push(conv_id.to_string());
            true
        }
    }
}

pub fn data_dir() -> PathBuf {
    let base = dirs::data_local_dir()
        .or_else(dirs::config_dir)
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("ommesh-cli")
}

#[allow(dead_code)]
pub fn backups_dir() -> PathBuf {
    data_dir().join("backups")
}

#[allow(dead_code)]
pub fn backup_file_path(file_name: &str) -> PathBuf {
    let safe = file_name
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.') {
                c
            } else {
                '_'
            }
        })
        .collect::<String>();
    backups_dir().join(safe)
}

pub fn link_books_dir() -> PathBuf {
    data_dir().join("link-books")
}

fn config_path() -> PathBuf {
    data_dir().join("config.json")
}

fn sanitize_id(radio_id: &str) -> String {
    radio_id
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect()
}

fn session_path_in(base: &Path, radio_id: &str) -> PathBuf {
    base.join("sessions")
        .join(format!("{}.json", sanitize_id(radio_id)))
}

fn session_path(radio_id: &str) -> PathBuf {
    session_path_in(&data_dir(), radio_id)
}

fn link_book_path_in(base: &Path, radio_key: &str) -> PathBuf {
    base.join("link-books")
        .join(format!("{}.json", sanitize_id(radio_key)))
}

fn link_book_path(radio_key: &str) -> PathBuf {
    link_books_dir().join(format!("{}.json", sanitize_id(radio_key)))
}

fn atomic_write(path: &Path, body: &str) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("create dir {}: {e}", parent.display()))?;
    }
    let tmp = path.with_extension("json.tmp");
    fs::write(&tmp, body).map_err(|e| format!("write {}: {e}", tmp.display()))?;
    fs::rename(&tmp, path).map_err(|e| format!("commit {}: {e}", path.display()))
}

pub fn load_config() -> CliConfig {
    let path = config_path();
    let Ok(raw) = fs::read_to_string(path) else {
        return CliConfig::default();
    };
    serde_json::from_str(&raw).unwrap_or_default()
}

pub fn save_config(cfg: &CliConfig) -> Result<(), String> {
    let path = config_path();
    let body = serde_json::to_string_pretty(cfg).map_err(|e| format!("serialize config: {e}"))?;
    atomic_write(&path, &body)
}

pub fn load_session(radio_id: &str) -> Option<SessionSnapshot> {
    let path = session_path(radio_id);
    let raw = fs::read_to_string(path).ok()?;
    serde_json::from_str(&raw).ok()
}

pub fn save_session(radio_id: &str, snapshot: &SessionSnapshot) -> Result<(), String> {
    let path = session_path(radio_id);
    let body = serde_json::to_string(snapshot).map_err(|e| format!("serialize session: {e}"))?;
    atomic_write(&path, &body)
}

#[allow(dead_code)]
pub fn delete_session(radio_id: &str) {
    let _ = fs::remove_file(session_path(radio_id));
}

pub fn load_link_book(radio_key: &str) -> Option<String> {
    load_link_book_in(&data_dir(), radio_key)
}

pub fn save_link_book(radio_key: &str, json: &str) -> Result<(), String> {
    save_link_book_in(&data_dir(), radio_key, json)
}

#[allow(dead_code)]
pub fn delete_link_book(radio_key: &str) {
    let _ = fs::remove_file(link_book_path(radio_key));
}

fn load_link_book_in(base: &Path, radio_key: &str) -> Option<String> {
    fs::read_to_string(link_book_path_in(base, radio_key)).ok()
}

fn save_link_book_in(base: &Path, radio_key: &str, json: &str) -> Result<(), String> {
    atomic_write(&link_book_path_in(base, radio_key), json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_transport::SerialLines;

    #[test]
    fn sanitize_id_replaces_path_separators() {
        assert_eq!(sanitize_id("serial-/dev/ttyUSB0"), "serial-_dev_ttyUSB0");
        assert_eq!(sanitize_id("tcp-192.168.1.5-5000"), "tcp-192_168_1_5-5000");
        assert_eq!(sanitize_id("ble-aabbccddeeff"), "ble-aabbccddeeff");
    }

    #[test]
    fn legacy_config_deserializes_with_desktop_parity_defaults() {
        let legacy_json = r#"{
            "last_target": {"kind": "serial", "port_name": "COM5"},
            "default_tcp_host": "10.0.0.2",
            "default_tcp_port": 5000,
            "battery_chemistry": "liion",
            "app_name": "OmmeshCLI"
        }"#;
        let cfg: CliConfig = serde_json::from_str(legacy_json).unwrap();
        assert_eq!(
            cfg.last_target,
            Some(TransportTarget::Serial {
                port_name: "COM5".into(),
                options: None,
            })
        );
        assert!(cfg.saved_radios.is_empty());
        assert!(!cfg.auto_connect);
        assert!(cfg.serial_prefs.is_empty());
        assert!(cfg.pinned_chats.is_empty());
        assert_eq!(cfg.send_tries, DEFAULT_SEND_TRIES);

        // SerialOptions empty JSON -> defaults; custom options use kebab-case lines.
        let def_opts: SerialOptions = serde_json::from_str("{}").unwrap();
        assert_eq!(def_opts, SerialOptions::default());
        let custom_opts = SerialOptions::new(57_600, SerialLines::OffOff);
        let opts_json = serde_json::to_string(&custom_opts).unwrap();
        assert!(opts_json.contains("\"off-off\""));
        let opts_back: SerialOptions = serde_json::from_str(&opts_json).unwrap();
        assert_eq!(opts_back, custom_opts);
    }

    #[test]
    fn remember_forget_serial_prefs_and_pins_roundtrip() {
        let mut cfg = CliConfig::default();
        let opts = SerialOptions::new(57_600, SerialLines::OffOff);
        cfg.set_serial_options("COM5", opts);
        assert_eq!(cfg.serial_options_for("COM5"), opts);

        let serial_target = TransportTarget::Serial {
            port_name: "COM5".into(),
            options: Some(opts),
        };
        let tcp_target = TransportTarget::Tcp {
            host: "192.168.1.50".into(),
            port: 5000,
        };
        cfg.remember_radio(serial_target.clone(), Some("Bench V4".into()), 1_000);
        cfg.remember_radio(tcp_target.clone(), Some("Roof Node".into()), 2_000);

        assert_eq!(cfg.saved_radios.len(), 2);
        assert_eq!(cfg.saved_radios[0].target, tcp_target);
        assert_eq!(cfg.saved_radios[1].serial_opts, Some(opts));
        assert_eq!(cfg.last_target, Some(tcp_target.clone()));

        // Reconnecting to serial promotes it to the top and preserves name when None is passed.
        cfg.remember_radio(serial_target.clone(), None, 3_000);
        assert_eq!(cfg.saved_radios[0].target, serial_target);
        assert_eq!(cfg.saved_radios[0].name.as_deref(), Some("Bench V4"));

        // Forgetting serial falls back last_target to remaining radio.
        assert!(cfg.forget_radio("serial-COM5"));
        assert!(!cfg.forget_radio("serial-COM5"));
        assert_eq!(cfg.saved_radios.len(), 1);
        assert_eq!(cfg.last_target, Some(tcp_target));

        // Resetting serial prefs back to default removes the override.
        cfg.set_serial_options("COM5", SerialOptions::default());
        assert!(cfg.serial_prefs.is_empty());

        // Pin toggling.
        assert!(cfg.toggle_pinned("ch:0"));
        assert!(cfg.is_pinned("ch:0"));
        assert!(!cfg.toggle_pinned("ch:0"));
        assert!(!cfg.is_pinned("ch:0"));
    }

    #[test]
    fn link_book_persistence_and_backup_path_helpers() {
        let tmp_dir = std::env::temp_dir().join(format!(
            "ommesh-cli-storage-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&tmp_dir);

        let radio_key = "aabbccdd11223344";
        assert!(load_link_book_in(&tmp_dir, radio_key).is_none());
        let sample = r#"{"links":[{"a":"self","b":"1122","snr":8.5}]}"#;
        save_link_book_in(&tmp_dir, radio_key, sample).unwrap();
        assert_eq!(
            load_link_book_in(&tmp_dir, radio_key).as_deref(),
            Some(sample)
        );
        // Second atomic overwrite replaces cleanly on Windows too.
        let sample2 = r#"{"links":[]}"#;
        save_link_book_in(&tmp_dir, radio_key, sample2).unwrap();
        assert_eq!(
            load_link_book_in(&tmp_dir, radio_key).as_deref(),
            Some(sample2)
        );

        let bpath = backup_file_path("ommesh backup 2026:12.json");
        assert!(bpath.starts_with(backups_dir()));
        assert_eq!(
            bpath.file_name().unwrap().to_str().unwrap(),
            "ommesh_backup_2026_12.json"
        );

        let _ = fs::remove_dir_all(&tmp_dir);
    }
}
