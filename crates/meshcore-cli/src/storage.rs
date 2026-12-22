//! Persistent CLI/TUI configuration and cached session snapshots.

use std::fs;
use std::path::PathBuf;

use meshcore_domain::battery::BatteryChemistry;
use meshcore_session::SessionSnapshot;
use meshcore_transport::{TransportTarget, DEFAULT_TCP_PORT};
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct CliConfig {
    pub last_target: Option<TransportTarget>,
    pub default_tcp_host: String,
    pub default_tcp_port: u16,
    pub battery_chemistry: BatteryChemistry,
    pub app_name: String,
}

impl Default for CliConfig {
    fn default() -> Self {
        Self {
            last_target: None,
            default_tcp_host: "192.168.1.100".into(),
            default_tcp_port: DEFAULT_TCP_PORT,
            battery_chemistry: BatteryChemistry::Liion,
            app_name: "OmmeshCLI".into(),
        }
    }
}

pub fn data_dir() -> PathBuf {
    let base = dirs::data_local_dir()
        .or_else(dirs::config_dir)
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("ommesh-cli")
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

fn session_path(radio_id: &str) -> PathBuf {
    data_dir()
        .join("sessions")
        .join(format!("{}.json", sanitize_id(radio_id)))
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
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("create config dir: {e}"))?;
    }
    let body = serde_json::to_string_pretty(cfg).map_err(|e| format!("serialize config: {e}"))?;
    fs::write(&path, body).map_err(|e| format!("write config {}: {e}", path.display()))
}

pub fn load_session(radio_id: &str) -> Option<SessionSnapshot> {
    let path = session_path(radio_id);
    let raw = fs::read_to_string(path).ok()?;
    serde_json::from_str(&raw).ok()
}

pub fn save_session(radio_id: &str, snapshot: &SessionSnapshot) -> Result<(), String> {
    let path = session_path(radio_id);
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("create sessions dir: {e}"))?;
    }
    let tmp = path.with_extension("json.tmp");
    let body = serde_json::to_string(snapshot).map_err(|e| format!("serialize session: {e}"))?;
    fs::write(&tmp, body).map_err(|e| format!("write {}: {e}", tmp.display()))?;
    fs::rename(&tmp, &path).map_err(|e| format!("commit {}: {e}", path.display()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitize_id_replaces_path_separators() {
        assert_eq!(sanitize_id("serial-/dev/ttyUSB0"), "serial-_dev_ttyUSB0");
        assert_eq!(sanitize_id("tcp-192.168.1.5-5000"), "tcp-192_168_1_5-5000");
        assert_eq!(sanitize_id("ble-aabbccddeeff"), "ble-aabbccddeeff");
    }
}
