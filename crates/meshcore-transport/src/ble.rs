//! Cross-platform BLE facade for MeshCore radios.
//!
//! - On **Windows**, delegates to [`super::winble`] (native WinRT GATT with STA worker,
//!   stall watchdog, encrypted-service discovery, and interactive PIN pairing).
//! - On **Linux / macOS**, delegates to [`super::btleplug_ble`] (`btleplug`).

use serde::{Deserialize, Serialize};

use super::OpenedTransport;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct BleDevice {
    /// Device identifier: 12 uppercase hex digits (MAC without separators) on Windows/Linux,
    /// or CoreBluetooth peripheral UUID / address on macOS.
    pub address: String,
    pub name: String,
    pub rssi: i16,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum BlePairStart {
    Paired { name: String },
    Pin { name: String },
}

#[cfg(windows)]
pub fn scan(timeout_ms: u64) -> Result<Vec<BleDevice>, String> {
    super::winble::scan_devices(timeout_ms)
}

#[cfg(not(windows))]
pub fn scan(timeout_ms: u64) -> Result<Vec<BleDevice>, String> {
    super::btleplug_ble::scan_devices(timeout_ms)
}

#[cfg(windows)]
pub fn stop_scan() {
    super::winble::stop_scan();
}

#[cfg(not(windows))]
pub fn stop_scan() {
    super::btleplug_ble::stop_scan();
}

#[cfg(windows)]
pub fn begin_pair(address: String) -> Result<BlePairStart, String> {
    super::winble::begin_pair(address)
}

#[cfg(not(windows))]
pub fn begin_pair(address: String) -> Result<BlePairStart, String> {
    super::btleplug_ble::begin_pair(address)
}

#[cfg(windows)]
pub fn submit_pin(address: String, pin: String) -> Result<String, String> {
    super::winble::submit_pin(address, pin)
}

#[cfg(not(windows))]
pub fn submit_pin(_address: String, _pin: String) -> Result<String, String> {
    Err("Interactive BLE PIN submission is handled by the OS Bluetooth daemon on this platform".into())
}

#[cfg(windows)]
pub fn cancel_pair() {
    super::winble::cancel_pair();
}

#[cfg(not(windows))]
pub fn cancel_pair() {}

#[cfg(windows)]
pub fn open_ble(address: String, fallback_name: Option<String>) -> Result<OpenedTransport, String> {
    super::winble::open_ble(address, fallback_name)
}

#[cfg(not(windows))]
pub fn open_ble(address: String, fallback_name: Option<String>) -> Result<OpenedTransport, String> {
    super::btleplug_ble::open_ble(address, fallback_name)
}
