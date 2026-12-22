//! USB Serial radio transport (`115200 8N1`) with MeshCore stream framing.

use std::io::{ErrorKind, Read, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use meshcore_protocol::codes::SERIAL_BAUD;
use meshcore_protocol::framing::{frame_for_stream, StreamFrameDecoder};
use serde::{Deserialize, Serialize};
use serialport::SerialPortType;

use super::{OpenedTransport, TransportCmd, TransportEvent, TransportHandle};

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SerialPortEntry {
    pub port_name: String,
    pub product: Option<String>,
    pub manufacturer: Option<String>,
    pub vid: Option<u16>,
    pub pid: Option<u16>,
}

impl SerialPortEntry {
    pub fn display_subtitle(&self) -> String {
        let mut parts = Vec::new();
        if let Some(p) = self.product.as_deref().filter(|s| !s.trim().is_empty()) {
            parts.push(p.trim().to_string());
        } else if let Some(m) = self.manufacturer.as_deref().filter(|s| !s.trim().is_empty()) {
            parts.push(m.trim().to_string());
        }
        if let (Some(v), Some(p)) = (self.vid, self.pid) {
            parts.push(format!("{v:04X}:{p:04X}"));
        }
        if parts.is_empty() {
            "USB / Serial".into()
        } else {
            parts.join(" · ")
        }
    }
}

pub fn list_serial_ports() -> Vec<SerialPortEntry> {
    let Ok(ports) = serialport::available_ports() else {
        return Vec::new();
    };
    let mut out: Vec<SerialPortEntry> = ports
        .into_iter()
        .map(|info| match info.port_type {
            SerialPortType::UsbPort(usb) => SerialPortEntry {
                port_name: info.port_name,
                product: usb.product,
                manufacturer: usb.manufacturer,
                vid: Some(usb.vid),
                pid: Some(usb.pid),
            },
            _ => SerialPortEntry {
                port_name: info.port_name,
                product: None,
                manufacturer: None,
                vid: None,
                pid: None,
            },
        })
        .collect();
    out.sort_by(|a, b| a.port_name.cmp(&b.port_name));
    out
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// USB-to-UART bridge vendors (CP210x, CH340/CH9102, FTDI, Prolific): leave DTR low so
/// auto-reset / BOOT straps are not triggered. Native USB CDC (nRF52840, ESP32-S3/C6) needs
/// DTR raised before the firmware transmits frames back on Windows.
fn raises_dtr(port_name: &str) -> bool {
    const BRIDGE_VENDORS: &[u16] = &[0x10C4, 0x1A86, 0x0403, 0x067B];
    let Ok(ports) = serialport::available_ports() else {
        return true;
    };
    for p in ports {
        if p.port_name.eq_ignore_ascii_case(port_name) {
            if let SerialPortType::UsbPort(usb) = p.port_type {
                return !BRIDGE_VENDORS.contains(&usb.vid);
            }
        }
    }
    true
}

pub fn open_serial(port_name: String) -> Result<OpenedTransport, String> {
    let mut port = serialport::new(&port_name, SERIAL_BAUD)
        .timeout(Duration::from_millis(15))
        .open()
        .map_err(|e| format!("{port_name}: {e}"))?;
    let _ = port.write_request_to_send(false);
    let _ = port.write_data_terminal_ready(raises_dtr(&port_name));

    let closed = Arc::new(AtomicBool::new(false));
    let (cmd_tx, cmd_rx) = async_channel::unbounded::<TransportCmd>();
    let (evt_tx, evt_rx) = async_channel::unbounded::<TransportEvent>();

    let label = format!("USB {port_name}");
    let radio_id = format!("serial-{port_name}");
    let _ = evt_tx.try_send(TransportEvent::Log(format!(
        "Serial opened {port_name} @ {SERIAL_BAUD} baud"
    )));

    // Single I/O thread: Windows serialport opens handles synchronously (non-overlapped), so
    // splitting reader/writer across two threads via `try_clone()` can serialize or deadlock
    // `WriteFile` behind a blocked `ReadFile`. Polling `cmd_rx` between short 15ms reads
    // avoids the deadlock while keeping RX latency low.
    {
        let closed = Arc::clone(&closed);
        let evt_tx = evt_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-serial-io".into())
            .spawn(move || {
                let mut decoder = StreamFrameDecoder::new();
                let mut buf = [0u8; 2048];
                let reason = loop {
                    if closed.load(Ordering::Relaxed) {
                        return;
                    }
                    // Drain any queued outbound writes before blocking on read.
                    let mut should_close = false;
                    let mut write_err: Option<String> = None;
                    while let Ok(cmd) = cmd_rx.try_recv() {
                        match cmd {
                            TransportCmd::SendFrame { write_id, bytes } => {
                                let res = frame_for_stream(&bytes)
                                    .map_err(|e| e.to_string())
                                    .and_then(|framed| {
                                        port.write_all(&framed)
                                            .and_then(|_| port.flush())
                                            .map_err(|e| e.to_string())
                                    });
                                match res {
                                    Ok(()) => {
                                        let _ = evt_tx.try_send(TransportEvent::WriteDone {
                                            write_id,
                                            ok: true,
                                            error: None,
                                        });
                                    }
                                    Err(err) => {
                                        let _ = evt_tx.try_send(TransportEvent::WriteDone {
                                            write_id,
                                            ok: false,
                                            error: Some(err.clone()),
                                        });
                                        write_err = Some(err);
                                        break;
                                    }
                                }
                            }
                            TransportCmd::Close => {
                                should_close = true;
                                break;
                            }
                        }
                    }
                    if let Some(err) = write_err {
                        break err;
                    }
                    if should_close || closed.load(Ordering::Relaxed) {
                        return;
                    }
                    match port.read(&mut buf) {
                        Ok(0) => continue,
                        Ok(n) => {
                            for frame in decoder.push(&buf[..n], now_ms()) {
                                if evt_tx.try_send(TransportEvent::Frame(frame)).is_err() {
                                    return;
                                }
                            }
                        }
                        Err(e) if matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock) => {
                            continue;
                        }
                        Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                        Err(e) => break e.to_string(),
                    }
                };
                if !closed.swap(true, Ordering::SeqCst) {
                    let _ = evt_tx.try_send(TransportEvent::Closed(reason));
                }
            })
            .map_err(|e| e.to_string())?;
    }

    Ok(OpenedTransport {
        handle: TransportHandle {
            label,
            radio_id,
            cmd_tx,
        },
        events: evt_rx,
    })
}
