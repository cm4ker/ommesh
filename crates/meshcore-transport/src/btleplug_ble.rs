//! Cross-platform BLE transport for Linux and macOS built on `btleplug`.
//!
//! Talks to the MeshCore Nordic UART Service (NUS):
//! - Service: `6e400001-b5a3-f393-e0a9-e50e24dcca9e`
//! - RX (app -> radio): `6e400002-b5a3-f393-e0a9-e50e24dcca9e`
//! - TX (radio -> app notifications): `6e400003-b5a3-f393-e0a9-e50e24dcca9e`

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use btleplug::api::{
    Central, Manager as _, Peripheral as _, ScanFilter, WriteType,
};
use btleplug::platform::{Adapter, Manager, Peripheral};
use futures::StreamExt;
use uuid::Uuid;

use super::ble::{BleDevice, BlePairStart};
use super::{OpenedTransport, TransportCmd, TransportEvent, TransportHandle};

const SERVICE_UUID: Uuid = Uuid::from_u128(0x6e400001_b5a3_f393_e0a9_e50e24dcca9e);
const RX_UUID: Uuid = Uuid::from_u128(0x6e400002_b5a3_f393_e0a9_e50e24dcca9e);
const TX_UUID: Uuid = Uuid::from_u128(0x6e400003_b5a3_f393_e0a9_e50e24dcca9e);
const NAME_PREFIX: &str = "MeshCore-";

static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
static SCAN_CANCEL: AtomicBool = AtomicBool::new(false);

fn runtime() -> Result<&'static tokio::runtime::Runtime, String> {
    if let Some(rt) = RUNTIME.get() {
        return Ok(rt);
    }
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .thread_name("meshcore-btleplug")
        .build()
        .map_err(|e| format!("failed to start BLE runtime: {e}"))?;
    let _ = RUNTIME.set(rt);
    Ok(RUNTIME.get().expect("BLE runtime initialized"))
}

async fn default_adapter() -> Result<Adapter, String> {
    let manager = Manager::new()
        .await
        .map_err(|e| format!("Bluetooth manager unavailable: {e}"))?;
    let adapters = manager
        .adapters()
        .await
        .map_err(|e| format!("Failed to list Bluetooth adapters: {e}"))?;
    adapters
        .into_iter()
        .next()
        .ok_or_else(|| "No Bluetooth adapter found".into())
}

fn normalize_id(s: &str) -> String {
    s.chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_uppercase())
        .collect()
}

fn peripheral_id_string(p: &Peripheral, addr_str: &str) -> String {
    let compact = normalize_id(addr_str);
    // On macOS, BDAddr is 00:00:00:00:00:00, so fall back to PeripheralId string.
    if compact.len() == 12 && compact.chars().any(|c| c != '0') {
        compact
    } else {
        p.id().to_string()
    }
}

fn is_meshcore_device(name: Option<&str>, services: &[Uuid]) -> bool {
    services.contains(&SERVICE_UUID)
        || name.is_some_and(|n| n.starts_with(NAME_PREFIX))
}

pub fn stop_scan() {
    SCAN_CANCEL.store(true, Ordering::SeqCst);
}

pub fn scan_devices(timeout_ms: u64) -> Result<Vec<BleDevice>, String> {
    let rt = runtime()?;
    SCAN_CANCEL.store(false, Ordering::SeqCst);

    rt.block_on(async move {
        let adapter = default_adapter().await?;
        adapter
            .start_scan(ScanFilter {
                services: vec![SERVICE_UUID],
            })
            .await
            .or_else(|_| {
                // Some BlueZ versions reject filtered scans; retry unfiltered.
                Ok::<(), btleplug::Error>(())
            })
            .ok();
        let _ = adapter.start_scan(ScanFilter::default()).await;

        let deadline = Instant::now() + Duration::from_millis(timeout_ms.clamp(500, 30_000));
        let mut found: HashMap<String, BleDevice> = HashMap::new();

        while Instant::now() < deadline && !SCAN_CANCEL.load(Ordering::Relaxed) {
            if let Ok(peripherals) = adapter.peripherals().await {
                for p in peripherals {
                    if let Ok(Some(props)) = p.properties().await {
                        let name = props.local_name.as_deref();
                        if !is_meshcore_device(name, &props.services) {
                            continue;
                        }
                        let addr = peripheral_id_string(&p, &props.address.to_string());
                        let rssi = props.rssi.unwrap_or(-100);
                        let display_name = name
                            .filter(|s| !s.is_empty())
                            .map(ToString::to_string)
                            .unwrap_or_else(|| format!("MeshCore ({addr})"));
                        found
                            .entry(addr.clone())
                            .and_modify(|entry| {
                                if rssi > entry.rssi {
                                    entry.rssi = rssi;
                                }
                                if !display_name.is_empty() {
                                    entry.name = display_name.clone();
                                }
                            })
                            .or_insert(BleDevice {
                                address: addr,
                                name: display_name,
                                rssi,
                            });
                    }
                }
            }
            tokio::time::sleep(Duration::from_millis(200)).await;
        }

        let _ = adapter.stop_scan().await;

        let mut list: Vec<BleDevice> = found.into_values().collect();
        list.sort_by(|a, b| b.rssi.cmp(&a.rssi).then_with(|| a.name.cmp(&b.name)));
        Ok(list)
    })
}

async fn find_peripheral(adapter: &Adapter, target: &str) -> Result<(Peripheral, String), String> {
    let want_norm = normalize_id(target);
    let _ = adapter.start_scan(ScanFilter::default()).await;
    let deadline = Instant::now() + Duration::from_secs(8);

    while Instant::now() < deadline {
        if let Ok(peripherals) = adapter.peripherals().await {
            for p in peripherals {
                if let Ok(Some(props)) = p.properties().await {
                    let id = peripheral_id_string(&p, &props.address.to_string());
                    let id_norm = normalize_id(&id);
                    let pid_norm = normalize_id(&p.id().to_string());
                    let name = props.local_name.clone().unwrap_or_default();
                    if id_norm == want_norm
                        || pid_norm == want_norm
                        || id.eq_ignore_ascii_case(target)
                        || (!name.is_empty() && name.eq_ignore_ascii_case(target))
                    {
                        let _ = adapter.stop_scan().await;
                        return Ok((p, name));
                    }
                }
            }
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
    }

    let _ = adapter.stop_scan().await;
    Err(format!("BLE device '{target}' not found during scan"))
}

pub fn begin_pair(address: String) -> Result<BlePairStart, String> {
    let rt = runtime()?;
    rt.block_on(async move {
        let adapter = default_adapter().await?;
        let (peripheral, name) = find_peripheral(&adapter, &address).await?;
        peripheral
            .connect()
            .await
            .map_err(|e| format!("BLE connect/pair failed: {e}"))?;
        let _ = peripheral.disconnect().await;
        Ok(BlePairStart::Paired {
            name: if name.is_empty() { address } else { name },
        })
    })
}

pub fn open_ble(address: String, fallback_name: Option<String>) -> Result<OpenedTransport, String> {
    let rt = runtime()?;
    let (cmd_tx, cmd_rx) = async_channel::unbounded::<TransportCmd>();
    let (evt_tx, evt_rx) = async_channel::unbounded::<TransportEvent>();

    let (peripheral, label, radio_id) = rt.block_on(async {
        let adapter = default_adapter().await?;
        let (peripheral, discovered_name) = find_peripheral(&adapter, &address).await?;

        if !peripheral.is_connected().await.unwrap_or(false) {
            peripheral
                .connect()
                .await
                .map_err(|e| format!("BLE connect failed: {e}"))?;
        }
        peripheral
            .discover_services()
            .await
            .map_err(|e| format!("BLE service discovery failed: {e}"))?;

        let chars = peripheral.characteristics();
        let rx_char = chars
            .iter()
            .find(|c| c.uuid == RX_UUID && c.service_uuid == SERVICE_UUID)
            .or_else(|| chars.iter().find(|c| c.uuid == RX_UUID))
            .cloned()
            .ok_or_else(|| "MeshCore UART RX characteristic not found".to_string())?;
        let tx_char = chars
            .iter()
            .find(|c| c.uuid == TX_UUID && c.service_uuid == SERVICE_UUID)
            .or_else(|| chars.iter().find(|c| c.uuid == TX_UUID))
            .cloned()
            .ok_or_else(|| "MeshCore UART TX characteristic not found".to_string())?;

        peripheral
            .subscribe(&tx_char)
            .await
            .map_err(|e| format!("BLE subscribe to TX notifications failed: {e}"))?;

        let display_name = if !discovered_name.is_empty() {
            discovered_name
        } else {
            fallback_name.unwrap_or_else(|| address.clone())
        };
        let radio_id = format!("ble-{}", normalize_id(&address).to_ascii_lowercase());
        let _ = evt_tx.try_send(TransportEvent::Log(format!(
            "BLE connected to {display_name} ({address})"
        )));

        Ok::<_, String>((
            (peripheral, rx_char, tx_char),
            format!("BLE {display_name}"),
            radio_id,
        ))
    })?;

    let (peripheral, rx_char, tx_char) = peripheral;
    let closed = Arc::new(AtomicBool::new(false));

    // Notification reader task
    {
        let peripheral = peripheral.clone();
        let evt_tx = evt_tx.clone();
        let closed = Arc::clone(&closed);
        rt.spawn(async move {
            match peripheral.notifications().await {
                Ok(mut stream) => {
                    while let Some(note) = stream.next().await {
                        if closed.load(Ordering::Relaxed) {
                            break;
                        }
                        if note.uuid == tx_char.uuid && !note.value.is_empty() {
                            if evt_tx.try_send(TransportEvent::Frame(note.value)).is_err() {
                                break;
                            }
                        }
                    }
                }
                Err(e) => {
                    if !closed.swap(true, Ordering::SeqCst) {
                        let _ = evt_tx.try_send(TransportEvent::Closed(format!(
                            "BLE notification stream failed: {e}"
                        )));
                    }
                    return;
                }
            }
            if !closed.swap(true, Ordering::SeqCst) {
                let _ = evt_tx.try_send(TransportEvent::Closed("BLE connection closed".into()));
            }
        });
    }

    // Writer task
    {
        let peripheral = peripheral.clone();
        let evt_tx = evt_tx.clone();
        let closed = Arc::clone(&closed);
        rt.spawn(async move {
            while let Ok(cmd) = cmd_rx.recv().await {
                match cmd {
                    TransportCmd::SendFrame { write_id, bytes } => {
                        let res = match peripheral
                            .write(&rx_char, &bytes, WriteType::WithoutResponse)
                            .await
                        {
                            Ok(()) => Ok(()),
                            Err(_) => {
                                peripheral
                                    .write(&rx_char, &bytes, WriteType::WithResponse)
                                    .await
                            }
                        };
                        match res {
                            Ok(()) => {
                                let _ = evt_tx.try_send(TransportEvent::WriteDone {
                                    write_id,
                                    ok: true,
                                    error: None,
                                });
                            }
                            Err(e) => {
                                let msg = format!("BLE write failed: {e}");
                                let _ = evt_tx.try_send(TransportEvent::WriteDone {
                                    write_id,
                                    ok: false,
                                    error: Some(msg.clone()),
                                });
                                if !closed.swap(true, Ordering::SeqCst) {
                                    let _ = evt_tx.try_send(TransportEvent::Closed(msg));
                                }
                                break;
                            }
                        }
                    }
                    TransportCmd::Close => {
                        closed.store(true, Ordering::SeqCst);
                        let _ = peripheral.unsubscribe(&tx_char).await;
                        let _ = peripheral.disconnect().await;
                        break;
                    }
                }
            }
        });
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
