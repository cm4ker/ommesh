//! USB Serial radio transport (`115200 8N1` default) with MeshCore stream framing,
//! configurable baud rate and DTR/RTS lines, and a diagnostic Port Journal stream.

use std::fmt;
use std::io::{ErrorKind, Read, Write};
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use async_channel::{Receiver, Sender};
use meshcore_protocol::codes::{APP_PROTOCOL_VERSION, MAX_FRAME_SIZE, SERIAL_BAUD};
use meshcore_protocol::commands::device_query;
use meshcore_protocol::frames::{decode_frame, Frame};
use meshcore_protocol::framing::{frame_for_stream, StreamFrameDecoder};
use serde::{Deserialize, Serialize};
use serialport::SerialPortType;

use super::{OpenedTransport, TransportCmd, TransportEvent, TransportHandle};

/// Standard baud rates offered in desktop Port Settings (`apps/web/src/transports/portSettings.ts`).
pub const SERIAL_BAUDS: &[u32] = &[
    9_600, 19_200, 38_400, 57_600, 115_200, 230_400, 460_800, 921_600,
];

/// USB-to-UART bridge vendors: Silicon Labs (CP210x), WCH (CH340/CH9102), FTDI, Prolific.
/// Leave DTR low on these so auto-reset / BOOT straps are not triggered.
const BRIDGE_VENDORS: &[u16] = &[0x10C4, 0x1A86, 0x0403, 0x067B];

/// Radio-to-app stream framing lead byte (`'>'`).
const FRAME_START_RADIO: u8 = b'>';
/// Maximum bytes held in the journal decoder before flushing as a loose chunk.
const JOURNAL_MAX_HELD: usize = 512;
/// Quiet period after which partial text/bytes in the journal are flushed.
const JOURNAL_QUIET_MS: u64 = 150;
/// Hard-reset RTS pulse width for ESP32 boards (esptool convention).
const RESTART_PULSE_MS: u64 = 200;

/// Returns whether `baud` is a valid serial speed for opening a MeshCore radio.
///
/// Rejects `1200` baud because opening/closing a native USB port at 1200 baud
/// triggers the bootloader on nRF52, RP2040, and some ESP32 boards.
pub fn valid_baud(baud: u32) -> bool {
    (300..=4_000_000).contains(&baud) && baud != 1200
}

/// DTR / RTS modem control line policy, mirroring `LinesChoice` in
/// `apps/web/src/transports/portSettings.ts`.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum SerialLines {
    /// Choose lines automatically by USB VID: native USB boards (nRF52, ESP32-S3/C6)
    /// raise DTR and leave RTS low; USB-UART bridges (CP210x, CH340, FTDI, Prolific)
    /// leave both DTR and RTS low.
    #[default]
    Auto,
    /// DTR off, RTS off.
    OffOff,
    /// DTR off, RTS on.
    OffOn,
    /// DTR on, RTS off.
    OnOff,
    /// DTR on, RTS on.
    OnOn,
}

impl SerialLines {
    pub const ALL: [Self; 5] = [
        Self::Auto,
        Self::OffOff,
        Self::OffOn,
        Self::OnOff,
        Self::OnOn,
    ];

    /// Resolves `(dtr, rts)` for a known USB vendor ID (pure, deterministic helper).
    pub fn resolve_for_vid(self, vid: Option<u16>) -> (bool, bool) {
        match self {
            Self::Auto => {
                let is_bridge = vid.is_some_and(|v| BRIDGE_VENDORS.contains(&v));
                (!is_bridge, false)
            }
            Self::OffOff => (false, false),
            Self::OffOn => (false, true),
            Self::OnOff => (true, false),
            Self::OnOn => (true, true),
        }
    }

    /// Resolves `(dtr, rts)` for `port_name`, probing OS USB metadata when `Auto`.
    pub fn resolve(self, port_name: &str) -> (bool, bool) {
        match self {
            Self::Auto => (raises_dtr(port_name), false),
            other => other.resolve_for_vid(None),
        }
    }

    /// Human-readable short label for UI summaries.
    pub fn label(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::OffOff => "DTR off, RTS off",
            Self::OffOn => "DTR off, RTS on",
            Self::OnOff => "DTR on, RTS off",
            Self::OnOn => "DTR on, RTS on",
        }
    }

    /// Canonical kebab-case token used in CLI flags and config files.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::OffOff => "off-off",
            Self::OffOn => "off-on",
            Self::OnOff => "on-off",
            Self::OnOn => "on-on",
        }
    }
}

impl fmt::Display for SerialLines {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

impl FromStr for SerialLines {
    type Err = String;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        match s.trim().to_ascii_lowercase().as_str() {
            "auto" => Ok(Self::Auto),
            "off-off" | "offoff" | "00" | "none" => Ok(Self::OffOff),
            "off-on" | "offon" | "01" | "rts" => Ok(Self::OffOn),
            "on-off" | "onoff" | "10" | "dtr" => Ok(Self::OnOff),
            "on-on" | "onon" | "11" | "both" => Ok(Self::OnOn),
            other => Err(format!(
                "invalid serial lines '{other}'; expected auto, off-off, off-on, on-off, or on-on"
            )),
        }
    }
}

fn default_baud() -> u32 {
    SERIAL_BAUD
}

/// Per-port serial configuration (baud rate + DTR/RTS lines), defaulting to `115200` / `Auto`.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(default)]
pub struct SerialOptions {
    #[serde(default = "default_baud")]
    pub baud: u32,
    #[serde(default)]
    pub lines: SerialLines,
}

impl Default for SerialOptions {
    fn default() -> Self {
        Self {
            baud: SERIAL_BAUD,
            lines: SerialLines::Auto,
        }
    }
}

impl SerialOptions {
    pub fn new(baud: u32, lines: SerialLines) -> Self {
        Self { baud, lines }
    }

    pub fn is_default(&self) -> bool {
        self.baud == SERIAL_BAUD && self.lines == SerialLines::Auto
    }

    pub fn validate(&self) -> Result<(), String> {
        if self.baud == 1200 {
            return Err(
                "1200 baud is reserved for USB bootloader reset; choose another baud rate".into(),
            );
        }
        if !valid_baud(self.baud) {
            return Err(format!(
                "invalid baud rate {} (expected 300..=4000000 excluding 1200)",
                self.baud
            ));
        }
        Ok(())
    }

    /// Compact summary of non-default settings (e.g. `"57600 · DTR off, RTS off"`),
    /// or empty string when equal to defaults.
    pub fn summary(&self) -> String {
        let mut parts = Vec::new();
        if self.baud != SERIAL_BAUD {
            parts.push(self.baud.to_string());
        }
        if self.lines != SerialLines::Auto {
            parts.push(self.lines.label().to_string());
        }
        parts.join(" · ")
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SerialPortEntry {
    pub port_name: String,
    pub product: Option<String>,
    pub manufacturer: Option<String>,
    pub vid: Option<u16>,
    pub pid: Option<u16>,
}

impl SerialPortEntry {
    pub fn is_bridge(&self) -> bool {
        self.vid.is_some_and(|v| BRIDGE_VENDORS.contains(&v))
    }

    /// Recommended `(dtr, rts)` line levels when `SerialLines::Auto` is active.
    pub fn auto_lines(&self) -> (bool, bool) {
        SerialLines::Auto.resolve_for_vid(self.vid)
    }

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

fn release_lines(port: &mut dyn serialport::SerialPort, dtr: bool, rts: bool) {
    // Lower RTS first so an ESP32 on native USB does not enter its ROM loader on close.
    if rts {
        let _ = port.write_request_to_send(false);
    }
    if dtr {
        let _ = port.write_data_terminal_ready(false);
    }
}

/// Opens a MeshCore serial port using default options (`115200` baud, `SerialLines::Auto`).
pub fn open_serial(port_name: String) -> Result<OpenedTransport, String> {
    open_serial_with_options(port_name, SerialOptions::default())
}

/// Opens a MeshCore serial port with explicit baud rate and DTR/RTS line settings.
pub fn open_serial_with_options(
    port_name: String,
    opts: SerialOptions,
) -> Result<OpenedTransport, String> {
    opts.validate()?;

    let mut port = serialport::new(&port_name, opts.baud)
        .timeout(Duration::from_millis(15))
        .open()
        .map_err(|e| format!("{port_name}: {e}"))?;

    let (dtr, rts) = opts.lines.resolve(&port_name);
    let _ = port.write_request_to_send(rts);
    let _ = port.write_data_terminal_ready(dtr);

    let closed = Arc::new(AtomicBool::new(false));
    let (cmd_tx, cmd_rx) = async_channel::unbounded::<TransportCmd>();
    let (evt_tx, evt_rx) = async_channel::unbounded::<TransportEvent>();

    let label = format!("USB {port_name}");
    let radio_id = format!("serial-{port_name}");
    let _ = evt_tx.try_send(TransportEvent::Log(format!(
        "Serial opened {port_name} @ {} baud (DTR {}, RTS {})",
        opts.baud,
        if dtr { "on" } else { "off" },
        if rts { "on" } else { "off" },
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
                        release_lines(port.as_mut(), dtr, rts);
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
                        release_lines(port.as_mut(), dtr, rts);
                        return;
                    }
                    match port.read(&mut buf) {
                        Ok(0) => continue,
                        Ok(n) => {
                            for frame in decoder.push(&buf[..n], now_ms()) {
                                if evt_tx.try_send(TransportEvent::Frame(frame)).is_err() {
                                    release_lines(port.as_mut(), dtr, rts);
                                    return;
                                }
                            }
                        }
                        Err(e)
                            if matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock) =>
                        {
                            continue;
                        }
                        Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                        Err(e) => break e.to_string(),
                    }
                };
                release_lines(port.as_mut(), dtr, rts);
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

/// Interactive control commands accepted by an open [`SerialJournal`].
#[derive(Clone, Debug)]
pub enum SerialJournalCmd {
    /// Send raw bytes (e.g. console command with line ending) to the serial port.
    SendBytes(Vec<u8>),
    /// Send a MeshCore `CMD_DEVICE_QUERY` stream frame to probe companion firmware.
    AskRadio,
    /// Manually set DTR and RTS line levels.
    SetLines { dtr: bool, rts: bool },
    /// Pulse RTS high for 200 ms with DTR low (ESP32 hard reset).
    RestartRadio,
    /// Close the serial port and stop streaming.
    Close,
}

/// Live raw diagnostic journal attached to a serial port (mirroring `PortJournal.tsx`).
///
/// Streams decoded UTF-8/lossy log lines and decoded MeshCore frame summaries on [`Self::lines`]
/// until closed or dropped.
pub struct SerialJournal {
    pub port_name: String,
    pub options: SerialOptions,
    pub lines: Receiver<String>,
    pub cmd_tx: Sender<SerialJournalCmd>,
    closed: Arc<AtomicBool>,
}

impl SerialJournal {
    /// Writes UTF-8 text (include `\r\n` or `\n` as needed) to the open port.
    pub fn send_text(&self, text: &str) {
        let _ = self
            .cmd_tx
            .try_send(SerialJournalCmd::SendBytes(text.as_bytes().to_vec()));
    }

    /// Writes raw bytes to the open port.
    pub fn send_bytes(&self, bytes: Vec<u8>) {
        let _ = self.cmd_tx.try_send(SerialJournalCmd::SendBytes(bytes));
    }

    /// Sends a MeshCore `CMD_DEVICE_QUERY` frame to check whether companion firmware answers.
    pub fn ask_radio(&self) {
        let _ = self.cmd_tx.try_send(SerialJournalCmd::AskRadio);
    }

    /// Sets the port's DTR and RTS lines manually.
    pub fn set_lines(&self, dtr: bool, rts: bool) {
        let _ = self.cmd_tx.try_send(SerialJournalCmd::SetLines { dtr, rts });
    }

    /// Restarts an ESP32 board by pulsing RTS high with DTR low for 200 ms.
    pub fn restart_radio(&self) {
        let _ = self.cmd_tx.try_send(SerialJournalCmd::RestartRadio);
    }

    /// Closes the journal and releases the serial port.
    pub fn close(&self) {
        self.closed.store(true, Ordering::SeqCst);
        let _ = self.cmd_tx.try_send(SerialJournalCmd::Close);
    }
}

impl Drop for SerialJournal {
    fn drop(&mut self) {
        self.close();
    }
}

/// Pure splitter converting a raw serial byte stream into diagnostic journal lines:
/// MeshCore `>` frames, newline-delimited UTF-8/lossy text lines, and hex-formatted noise.
#[derive(Default)]
pub struct SerialJournalDecoder {
    held: Vec<u8>,
}

impl SerialJournalDecoder {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn push(&mut self, chunk: &[u8]) -> Vec<String> {
        self.held.extend_from_slice(chunk);
        self.take(false)
    }

    pub fn flush(&mut self) -> Vec<String> {
        self.take(true)
    }

    pub fn is_empty(&self) -> bool {
        self.held.is_empty()
    }

    fn take(&mut self, all: bool) -> Vec<String> {
        let mut out = Vec::new();
        let mut start = 0usize;
        let mut i = 0usize;
        let mut waiting = false;

        while i < self.held.len() {
            if self.held[i] == FRAME_START_RADIO {
                let whole = i + 2 < self.held.len();
                let length = if whole {
                    u16::from_le_bytes([self.held[i + 1], self.held[i + 2]]) as usize
                } else {
                    0
                };
                let plausible = (1..=MAX_FRAME_SIZE).contains(&length);
                if whole && plausible && i + 3 + length <= self.held.len() {
                    if let Some(line) = format_loose_chunk(&self.held[start..i]) {
                        out.push(line);
                    }
                    let payload = &self.held[i + 3..i + 3 + length];
                    out.push(format_incoming_frame(payload));
                    i += 3 + length;
                    start = i;
                    continue;
                }
                if (!whole || plausible) && !all {
                    waiting = true;
                    break;
                }
            }
            if self.held[i] == b'\n' {
                if let Some(line) = format_loose_chunk(&self.held[start..=i]) {
                    out.push(line);
                }
                start = i + 1;
            }
            i += 1;
        }

        if all || (!waiting && self.held.len().saturating_sub(start) > JOURNAL_MAX_HELD) {
            if let Some(line) = format_loose_chunk(&self.held[start..]) {
                out.push(line);
            }
            start = self.held.len();
        }

        if start > 0 {
            self.held.drain(..start);
        }
        out
    }
}

fn format_hex_preview(bytes: &[u8], max_bytes: usize) -> String {
    let shown = bytes.len().min(max_bytes);
    let mut s = String::with_capacity(shown * 3 + 2);
    for (idx, b) in bytes[..shown].iter().enumerate() {
        if idx > 0 {
            s.push(' ');
        }
        let _ = fmt::Write::write_fmt(&mut s, format_args!("{b:02x}"));
    }
    if bytes.len() > max_bytes {
        s.push_str(" …");
    }
    s
}

fn format_incoming_frame(payload: &[u8]) -> String {
    let code = payload.first().copied().unwrap_or(0);
    let summary = match decode_frame(payload) {
        Frame::DeviceInfo { info } => format!(
            "DeviceInfo {} ({})",
            if info.manufacturer.is_empty() {
                "?"
            } else {
                &info.manufacturer
            },
            if info.firmware_version.is_empty() {
                "?"
            } else {
                &info.firmware_version
            }
        ),
        Frame::SelfInfo { info } => format!("SelfInfo \"{}\"", info.name),
        Frame::CliReply { text } => format!("CliReply {text}"),
        Frame::Ok => "Ok".into(),
        Frame::Err { code } => format!("Err({code})"),
        _ => format!("frame 0x{code:02x} ({} B)", payload.len()),
    };
    format!("← [frame] {summary}  [{}]", format_hex_preview(payload, 24))
}

fn format_loose_chunk(bytes: &[u8]) -> Option<String> {
    if bytes.is_empty() {
        return None;
    }
    // Check if the chunk is mostly non-printable binary noise (e.g. wrong baud rate).
    let control_bytes = bytes
        .iter()
        .filter(|&&b| (b < 0x20 && !matches!(b, b'\t' | b'\n' | b'\r')) || b == 0x7f)
        .count();
    if control_bytes * 4 > bytes.len() {
        return Some(format!(
            "← [bytes {} B] {}",
            bytes.len(),
            format_hex_preview(bytes, 32)
        ));
    }
    let decoded = String::from_utf8_lossy(bytes);
    let trimmed = decoded.trim_end_matches(['\r', '\n']);
    if trimmed.trim().is_empty() {
        return None;
    }
    // Replace stray control characters (other than tab) with the Unicode replacement char
    // so terminal UIs never receive raw escape/control codes from noisy serial lines.
    let clean: String = trimmed
        .chars()
        .map(|c| {
            if c.is_control() && c != '\t' {
                '\u{FFFD}'
            } else {
                c
            }
        })
        .collect();
    Some(clean)
}

/// Opens a serial port in raw diagnostic Port Journal mode and streams decoded UTF-8/lossy
/// log lines (and decoded MeshCore frame summaries) until closed or dropped.
pub fn open_serial_journal(port_name: String, opts: SerialOptions) -> Result<SerialJournal, String> {
    opts.validate()?;

    let mut port = serialport::new(&port_name, opts.baud)
        .timeout(Duration::from_millis(25))
        .open()
        .map_err(|e| format!("{port_name}: {e}"))?;

    let (mut cur_dtr, mut cur_rts) = opts.lines.resolve(&port_name);
    let _ = port.write_request_to_send(cur_rts);
    let _ = port.write_data_terminal_ready(cur_dtr);

    let closed = Arc::new(AtomicBool::new(false));
    let (line_tx, line_rx) = async_channel::unbounded::<String>();
    let (cmd_tx, cmd_rx) = async_channel::unbounded::<SerialJournalCmd>();

    let _ = line_tx.try_send(format!(
        "● Opened {port_name} @ {} baud (DTR {}, RTS {})",
        opts.baud,
        if cur_dtr { "on" } else { "off" },
        if cur_rts { "on" } else { "off" },
    ));

    {
        let closed = Arc::clone(&closed);
        let port_label = port_name.clone();
        std::thread::Builder::new()
            .name("ommesh-serial-journal".into())
            .spawn(move || {
                let mut decoder = SerialJournalDecoder::new();
                let mut buf = [0u8; 2048];
                let mut last_rx: Option<Instant> = None;

                let close_reason: Option<String> = loop {
                    if closed.load(Ordering::Relaxed) {
                        break None;
                    }
                    let mut should_close = false;
                    while let Ok(cmd) = cmd_rx.try_recv() {
                        match cmd {
                            SerialJournalCmd::SendBytes(bytes) => {
                                match port.write_all(&bytes).and_then(|_| port.flush()) {
                                    Ok(()) => {
                                        let preview = String::from_utf8_lossy(&bytes);
                                        let _ = line_tx.try_send(format!(
                                            "→ {}",
                                            preview.trim_end_matches(['\r', '\n'])
                                        ));
                                    }
                                    Err(err) => {
                                        let _ = line_tx
                                            .try_send(format!("● Write error: {err}"));
                                    }
                                }
                            }
                            SerialJournalCmd::AskRadio => {
                                let query = device_query(APP_PROTOCOL_VERSION);
                                match frame_for_stream(&query)
                                    .map_err(|e| e.to_string())
                                    .and_then(|framed| {
                                        port.write_all(&framed)
                                            .and_then(|_| port.flush())
                                            .map_err(|e| e.to_string())
                                    }) {
                                    Ok(()) => {
                                        let _ = line_tx.try_send(format!(
                                            "→ [frame] DeviceQuery  [{}]",
                                            format_hex_preview(&query, 24)
                                        ));
                                    }
                                    Err(err) => {
                                        let _ =
                                            line_tx.try_send(format!("● Probe error: {err}"));
                                    }
                                }
                            }
                            SerialJournalCmd::SetLines { dtr, rts } => {
                                cur_dtr = dtr;
                                cur_rts = rts;
                                let _ = port.write_request_to_send(rts);
                                let _ = port.write_data_terminal_ready(dtr);
                                let _ = line_tx.try_send(format!(
                                    "● Lines set: DTR {}, RTS {}",
                                    if dtr { "on" } else { "off" },
                                    if rts { "on" } else { "off" },
                                ));
                            }
                            SerialJournalCmd::RestartRadio => {
                                let _ = line_tx.try_send("● Restarting radio (RTS pulse)".into());
                                let _ = port.write_data_terminal_ready(false);
                                let _ = port.write_request_to_send(true);
                                std::thread::sleep(Duration::from_millis(RESTART_PULSE_MS));
                                let _ = port.write_request_to_send(false);
                                cur_dtr = false;
                                cur_rts = false;
                            }
                            SerialJournalCmd::Close => {
                                should_close = true;
                                break;
                            }
                        }
                    }
                    if should_close || closed.load(Ordering::Relaxed) {
                        break None;
                    }

                    match port.read(&mut buf) {
                        Ok(0) => {}
                        Ok(n) => {
                            last_rx = Some(Instant::now());
                            for line in decoder.push(&buf[..n]) {
                                if line_tx.try_send(line).is_err() {
                                    should_close = true;
                                    break;
                                }
                            }
                            if should_close {
                                break None;
                            }
                        }
                        Err(e)
                            if matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock) =>
                        {
                            if !decoder.is_empty()
                                && last_rx.is_some_and(|t| {
                                    t.elapsed() >= Duration::from_millis(JOURNAL_QUIET_MS)
                                })
                            {
                                for line in decoder.flush() {
                                    if line_tx.try_send(line).is_err() {
                                        should_close = true;
                                        break;
                                    }
                                }
                                if should_close {
                                    break None;
                                }
                            }
                        }
                        Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                        Err(e) => break Some(e.to_string()),
                    }
                };

                for line in decoder.flush() {
                    let _ = line_tx.try_send(line);
                }
                release_lines(port.as_mut(), cur_dtr, cur_rts);
                if let Some(reason) = close_reason {
                    let _ = line_tx.try_send(format!("● Closed ({port_label}): {reason}"));
                }
                closed.store(true, Ordering::SeqCst);
            })
            .map_err(|e| e.to_string())?;
    }

    Ok(SerialJournal {
        port_name,
        options: opts,
        lines: line_rx,
        cmd_tx,
        closed,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn serial_options_default_and_summary() {
        let def = SerialOptions::default();
        assert_eq!(def.baud, 115_200);
        assert_eq!(def.lines, SerialLines::Auto);
        assert!(def.is_default());
        assert_eq!(def.summary(), "");
        assert!(def.validate().is_ok());

        let custom = SerialOptions {
            baud: 57_600,
            lines: SerialLines::OffOff,
        };
        assert!(!custom.is_default());
        assert_eq!(custom.summary(), "57600 · DTR off, RTS off");
        assert!(custom.validate().is_ok());

        let baud_only = SerialOptions::new(230_400, SerialLines::Auto);
        assert_eq!(baud_only.summary(), "230400");

        let lines_only = SerialOptions::new(115_200, SerialLines::OnOff);
        assert_eq!(lines_only.summary(), "DTR on, RTS off");
    }

    #[test]
    fn serial_lines_resolve_native_vs_bridge_and_explicit() {
        // Native USB boards (Adafruit/nRF52, Espressif S3/C6, unknown) raise DTR, keep RTS off.
        assert_eq!(SerialLines::Auto.resolve_for_vid(Some(0x239A)), (true, false));
        assert_eq!(SerialLines::Auto.resolve_for_vid(Some(0x303A)), (true, false));
        assert_eq!(SerialLines::Auto.resolve_for_vid(None), (true, false));

        // USB-UART bridges (CP210x, CH340, FTDI, Prolific) leave both DTR and RTS off.
        for vid in [0x10C4, 0x1A86, 0x0403, 0x067B] {
            assert_eq!(SerialLines::Auto.resolve_for_vid(Some(vid)), (false, false));
        }

        // Manual overrides ignore VID.
        assert_eq!(SerialLines::OffOff.resolve_for_vid(Some(0x303A)), (false, false));
        assert_eq!(SerialLines::OffOn.resolve_for_vid(Some(0x10C4)), (false, true));
        assert_eq!(SerialLines::OnOff.resolve_for_vid(Some(0x10C4)), (true, false));
        assert_eq!(SerialLines::OnOn.resolve_for_vid(Some(0x10C4)), (true, true));

        // FromStr / Display roundtrip.
        for choice in SerialLines::ALL {
            assert_eq!(choice.to_string().parse::<SerialLines>().unwrap(), choice);
        }
        assert!("bogus".parse::<SerialLines>().is_err());
    }

    #[test]
    fn serial_options_rejects_bootloader_baud_and_out_of_range() {
        assert!(!valid_baud(1200));
        assert!(!valid_baud(0));
        assert!(!valid_baud(299));
        assert!(!valid_baud(4_000_001));
        assert!(valid_baud(9600));
        assert!(valid_baud(115_200));
        assert!(valid_baud(921_600));

        let boot = SerialOptions::new(1200, SerialLines::Auto);
        let err = boot.validate().unwrap_err();
        assert!(err.contains("1200"));
        assert!(open_serial_with_options("COM999".into(), boot).is_err());
        assert!(open_serial_journal("COM999".into(), boot).is_err());
    }

    #[test]
    fn serial_journal_decoder_handles_text_lossy_utf8_and_frames() {
        let mut dec = SerialJournalDecoder::new();

        // Plain CRLF log lines + partial trailing line.
        let lines = dec.push(b"ESP-ROM:esp32s3\r\nMeshCore boot\npartial");
        assert_eq!(lines, vec!["ESP-ROM:esp32s3", "MeshCore boot"]);
        assert!(!dec.is_empty());

        // Complete the trailing line with an invalid UTF-8 byte (lossy decode) followed by a MeshCore frame.
        let mut chunk = Vec::new();
        chunk.extend_from_slice(b" \xFFok\n");
        // Radio-to-app stream frame: '>' + len_le(1) + RESP_OK(0)
        chunk.extend_from_slice(&[b'>', 1, 0, 0]);
        let more = dec.push(&chunk);
        assert_eq!(more.len(), 2);
        assert!(more[0].starts_with("partial "));
        assert!(more[0].contains('\u{FFFD}'));
        assert!(more[0].ends_with("ok"));
        assert!(more[1].starts_with("← [frame] Ok"));

        // Heavy binary garbage formats as hex instead of garbled control codes.
        let noise = dec.push(&[0x01, 0x02, 0x03, 0x04, 0x05, 0x06]);
        assert!(noise.is_empty());
        let flushed = dec.flush();
        assert_eq!(flushed.len(), 1);
        assert!(flushed[0].starts_with("← [bytes 6 B] 01 02 03 04 05 06"));
    }
}
