//! Cross-platform transport abstraction and implementations for talking to a MeshCore radio.
//!
//! Each transport exchanges raw companion-protocol frames (without stream framing headers on
//! the caller side) with a runtime driving `meshcore_session::MeshSession`.
//!
//! Supported transports:
//! - **BLE** ([`ble`]): WinRT GATT with PIN pairing on Windows, `btleplug` on Linux and macOS.
//! - **USB Serial** ([`serial`]): `115200 8N1` (configurable baud & DTR/RTS) with `'<' / '>'` stream framing and Port Journal.
//! - **TCP / Wi-Fi** ([`tcp`]): `host:port` (default `5000`) with keepalive and stream framing.
//! - **Demo** ([`demo`]): In-process scripted MeshCore radio for testing without hardware.

pub mod ble;
#[cfg(not(windows))]
pub mod btleplug_ble;
pub mod demo;
pub mod serial;
pub mod tcp;
#[cfg(windows)]
pub mod winble;

use std::fmt;
use std::str::FromStr;

use async_channel::{Receiver, Sender};
use serde::{Deserialize, Serialize};

pub use serial::{
    open_serial, open_serial_journal, open_serial_with_options, SerialJournal, SerialJournalCmd,
    SerialLines, SerialOptions, SERIAL_BAUDS,
};

pub const DEFAULT_TCP_PORT: u16 = 5000;

#[derive(Clone, Debug)]
pub enum TransportEvent {
    Frame(Vec<u8>),
    WriteDone {
        write_id: u64,
        ok: bool,
        error: Option<String>,
    },
    Closed(String),
    Log(String),
}

#[derive(Clone, Debug)]
pub enum TransportCmd {
    SendFrame { write_id: u64, bytes: Vec<u8> },
    Close,
}

#[derive(Clone)]
pub struct TransportHandle {
    pub label: String,
    pub radio_id: String,
    pub cmd_tx: Sender<TransportCmd>,
}

impl TransportHandle {
    pub fn send_frame(&self, write_id: u64, bytes: Vec<u8>) {
        let _ = self
            .cmd_tx
            .try_send(TransportCmd::SendFrame { write_id, bytes });
    }

    pub fn close(&self) {
        let _ = self.cmd_tx.try_send(TransportCmd::Close);
    }
}

pub struct OpenedTransport {
    pub handle: TransportHandle,
    pub events: Receiver<TransportEvent>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum TransportTarget {
    Demo,
    Serial {
        port_name: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        options: Option<SerialOptions>,
    },
    Tcp {
        host: String,
        port: u16,
    },
    Ble {
        address: String,
        #[serde(default)]
        name: Option<String>,
    },
}

impl TransportTarget {
    pub fn radio_id(&self) -> String {
        match self {
            Self::Demo => "demo".into(),
            Self::Serial { port_name, .. } => format!("serial-{port_name}"),
            Self::Tcp { host, port } => format!("tcp-{host}-{port}"),
            Self::Ble { address, .. } => format!("ble-{}", address.to_ascii_lowercase()),
        }
    }

    pub fn open(&self) -> Result<OpenedTransport, String> {
        match self {
            Self::Demo => Ok(demo::open_demo()),
            Self::Serial { port_name, options } => {
                serial::open_serial_with_options(port_name.clone(), options.unwrap_or_default())
            }
            Self::Tcp { host, port } => tcp::open_tcp(host.clone(), *port),
            Self::Ble { address, name } => ble::open_ble(address.clone(), name.clone()),
        }
    }
}

impl fmt::Display for TransportTarget {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Demo => f.write_str("demo"),
            Self::Serial { port_name, options } => {
                if let Some(opts) = options.filter(|o| !o.is_default()) {
                    write!(f, "serial:{port_name} ({})", opts.summary())
                } else {
                    write!(f, "serial:{port_name}")
                }
            }
            Self::Tcp { host, port } => write!(f, "tcp:{host}:{port}"),
            Self::Ble { address, name } => {
                if let Some(name) = name.as_deref().filter(|s| !s.is_empty()) {
                    write!(f, "ble:{address} ({name})")
                } else {
                    write!(f, "ble:{address}")
                }
            }
        }
    }
}

/// Parses a `host` or `host:port` string into `(host, port)`, defaulting to [`DEFAULT_TCP_PORT`].
pub fn parse_tcp_addr(raw: &str) -> Result<(String, u16), String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("TCP address cannot be empty".into());
    }
    if let Some(rest) = trimmed.strip_prefix('[') {
        let (host, after) = rest
            .split_once(']')
            .ok_or_else(|| format!("invalid IPv6 address: {trimmed}"))?;
        let port = if let Some(p) = after.strip_prefix(':') {
            p.parse::<u16>()
                .map_err(|_| format!("invalid TCP port: {p}"))?
        } else if after.is_empty() {
            DEFAULT_TCP_PORT
        } else {
            return Err(format!("invalid TCP address: {trimmed}"));
        };
        return Ok((host.to_string(), port));
    }
    if let Some((host, port_str)) = trimmed.rsplit_once(':') {
        if !host.contains(':') {
            let port = port_str
                .parse::<u16>()
                .map_err(|_| format!("invalid TCP port: {port_str}"))?;
            if host.is_empty() {
                return Err("TCP host cannot be empty".into());
            }
            return Ok((host.to_string(), port));
        }
    }
    Ok((trimmed.to_string(), DEFAULT_TCP_PORT))
}

fn parse_serial_spec(raw: &str) -> Result<(String, Option<SerialOptions>), String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("serial port name cannot be empty".into());
    }
    let Some((port_raw, opts_raw)) = trimmed.split_once('@') else {
        return Ok((trimmed.to_string(), None));
    };
    let port = port_raw.trim();
    if port.is_empty() {
        return Err("serial port name cannot be empty".into());
    }
    let mut opts = SerialOptions::default();
    for part in opts_raw.split(',').map(str::trim).filter(|s| !s.is_empty()) {
        if let Ok(baud) = part.parse::<u32>() {
            opts.baud = baud;
        } else {
            opts.lines = part.parse::<SerialLines>()?;
        }
    }
    opts.validate()?;
    Ok((port.to_string(), Some(opts)))
}

impl FromStr for TransportTarget {
    type Err = String;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        let trimmed = s.trim();
        if trimmed.eq_ignore_ascii_case("demo") {
            return Ok(Self::Demo);
        }
        if let Some(rest) = trimmed.strip_prefix("serial:") {
            let (port_name, options) = parse_serial_spec(rest)?;
            return Ok(Self::Serial { port_name, options });
        }
        if let Some(rest) = trimmed.strip_prefix("tcp:") {
            let (host, port) = parse_tcp_addr(rest)?;
            return Ok(Self::Tcp { host, port });
        }
        if let Some(rest) = trimmed.strip_prefix("ble:") {
            let addr = rest.trim();
            if addr.is_empty() {
                return Err("BLE address cannot be empty".into());
            }
            return Ok(Self::Ble {
                address: addr.to_string(),
                name: None,
            });
        }
        Err(format!(
            "unrecognized target '{trimmed}'; use demo, serial:<port>[@baud[,lines]], tcp:<host[:port]>, or ble:<addr>"
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_tcp_addr_defaults_and_custom_ports() {
        assert_eq!(
            parse_tcp_addr("192.168.1.10").unwrap(),
            ("192.168.1.10".into(), 5000)
        );
        assert_eq!(
            parse_tcp_addr("radio.local:5500").unwrap(),
            ("radio.local".into(), 5500)
        );
        assert_eq!(
            parse_tcp_addr("[::1]:5001").unwrap(),
            ("::1".into(), 5001)
        );
        assert!(parse_tcp_addr("").is_err());
        assert!(parse_tcp_addr("host:99999").is_err());
    }

    #[test]
    fn transport_target_from_str_and_legacy_serde() {
        assert_eq!(
            "demo".parse::<TransportTarget>().unwrap(),
            TransportTarget::Demo
        );
        assert_eq!(
            "serial:COM5".parse::<TransportTarget>().unwrap(),
            TransportTarget::Serial {
                port_name: "COM5".into(),
                options: None,
            }
        );
        assert_eq!(
            "serial:COM5@57600,off-off".parse::<TransportTarget>().unwrap(),
            TransportTarget::Serial {
                port_name: "COM5".into(),
                options: Some(SerialOptions {
                    baud: 57_600,
                    lines: SerialLines::OffOff,
                }),
            }
        );
        assert!("serial:COM5@1200".parse::<TransportTarget>().is_err());
        assert_eq!(
            "tcp:10.0.0.5:5000".parse::<TransportTarget>().unwrap(),
            TransportTarget::Tcp {
                host: "10.0.0.5".into(),
                port: 5000
            }
        );
        assert_eq!(
            "ble:AA:BB:CC:DD:EE:FF".parse::<TransportTarget>().unwrap(),
            TransportTarget::Ble {
                address: "AA:BB:CC:DD:EE:FF".into(),
                name: None
            }
        );

        let serial = "serial:COM5@57600,off-off".parse::<TransportTarget>().unwrap();
        assert_eq!(serial.radio_id(), "serial-COM5");
        assert_eq!(serial.to_string(), "serial:COM5 (57600 · DTR off, RTS off)");
    }
}
