//! TCP radio transport (`host:port`, default 5000) with MeshCore stream framing.
//!
//! Disables Nagle, enables TCP keepalive, and decodes incoming `'<' / '>'` frames
//! through `meshcore_protocol::framing`.

use std::io::{ErrorKind, Read, Write};
use std::net::{Shutdown, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use meshcore_protocol::framing::{frame_for_stream, StreamFrameDecoder};
use socket2::{SockRef, TcpKeepalive};

use super::{OpenedTransport, TransportCmd, TransportEvent, TransportHandle};

const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const WRITE_DEADLINE: Duration = Duration::from_secs(10);
const READ_TICK: Duration = Duration::from_millis(250);

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn connect_stream(host: &str, port: u16) -> Result<TcpStream, String> {
    let addresses: Vec<_> = (host, port)
        .to_socket_addrs()
        .map_err(|e| format!("{host}:{port}: {e}"))?
        .collect();
    let mut last = format!("{host}:{port}: no address resolved");
    for addr in addresses {
        match TcpStream::connect_timeout(&addr, CONNECT_TIMEOUT) {
            Ok(stream) => return Ok(stream),
            Err(e) => last = format!("{addr}: {e}"),
        }
    }
    Err(last)
}

fn tune(stream: &TcpStream) -> std::io::Result<()> {
    stream.set_nodelay(true)?;
    stream.set_write_timeout(Some(WRITE_DEADLINE))?;
    stream.set_read_timeout(Some(READ_TICK))?;
    let keepalive = TcpKeepalive::new()
        .with_time(Duration::from_secs(10))
        .with_interval(Duration::from_secs(2));
    SockRef::from(stream).set_tcp_keepalive(&keepalive)
}

pub fn open_tcp(host: String, port: u16) -> Result<OpenedTransport, String> {
    let stream = connect_stream(&host, port)?;
    tune(&stream).map_err(|e| e.to_string())?;
    let stream = Arc::new(stream);
    let closed = Arc::new(AtomicBool::new(false));

    let (cmd_tx, cmd_rx) = async_channel::unbounded::<TransportCmd>();
    let (evt_tx, evt_rx) = async_channel::unbounded::<TransportEvent>();

    let label = format!("TCP {host}:{port}");
    let radio_id = format!("tcp-{host}-{port}");
    let _ = evt_tx.try_send(TransportEvent::Log(format!("TCP connected to {host}:{port}")));

    // Reader thread
    {
        let stream = Arc::clone(&stream);
        let closed = Arc::clone(&closed);
        let evt_tx = evt_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-tcp-read".into())
            .spawn(move || {
                let mut decoder = StreamFrameDecoder::new();
                let mut buf = [0u8; 4096];
                let reason = loop {
                    if closed.load(Ordering::Relaxed) {
                        return;
                    }
                    match (&*stream).read(&mut buf) {
                        Ok(0) => break "Connection closed by radio".to_string(),
                        Ok(n) => {
                            for frame in decoder.push(&buf[..n], now_ms()) {
                                if evt_tx.try_send(TransportEvent::Frame(frame)).is_err() {
                                    return;
                                }
                            }
                        }
                        Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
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

    // Writer thread
    {
        let stream = Arc::clone(&stream);
        let closed = Arc::clone(&closed);
        let evt_tx = evt_tx.clone();
        std::thread::Builder::new()
            .name("ommesh-tcp-write".into())
            .spawn(move || {
                while let Ok(cmd) = cmd_rx.recv_blocking() {
                    match cmd {
                        TransportCmd::SendFrame { write_id, bytes } => {
                            let res = frame_for_stream(&bytes)
                                .map_err(|e| e.to_string())
                                .and_then(|framed| {
                                    (&*stream)
                                        .write_all(&framed)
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
                                    if !closed.swap(true, Ordering::SeqCst) {
                                        let _ = stream.shutdown(Shutdown::Both);
                                        let _ = evt_tx.try_send(TransportEvent::Closed(err));
                                    }
                                    break;
                                }
                            }
                        }
                        TransportCmd::Close => {
                            closed.store(true, Ordering::SeqCst);
                            let _ = stream.shutdown(Shutdown::Both);
                            break;
                        }
                    }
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
