//! Bluetooth LE through Windows' own GATT API (ported from `apps/desktop/src-tauri/src/winble.rs`).
//!
//! The MeshCore firmware guards its UART characteristics with `SECMODE_ENC_WITH_MITM`:
//! they can only be used over a link encrypted with a bond made by PIN pairing.
//! All WinRT GATT work happens on one STA worker thread with a message pump and a stall watchdog.

use std::cell::OnceCell;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use windows::core::{RuntimeType, GUID, HSTRING};
use windows::Devices::Bluetooth::Advertisement::{
    BluetoothLEAdvertisementReceivedEventArgs, BluetoothLEAdvertisementWatcher,
    BluetoothLEScanningMode,
};
use windows::Devices::Bluetooth::GenericAttributeProfile::{
    GattCharacteristic, GattClientCharacteristicConfigurationDescriptorValue,
    GattCommunicationStatus, GattDeviceService, GattOpenStatus, GattSharingMode,
    GattValueChangedEventArgs,
};
use windows::Devices::Bluetooth::{
    BluetoothCacheMode, BluetoothConnectionStatus, BluetoothLEDevice,
};
use windows::Devices::Enumeration::{
    DeviceAccessStatus, DeviceInformationCustomPairing, DevicePairingKinds,
    DevicePairingProtectionLevel, DevicePairingRequestedEventArgs, DevicePairingResultStatus,
    DeviceUnpairingResultStatus,
};
use windows::Foundation::{Deferral, TypedEventHandler};
use windows::Storage::Streams::{DataReader, DataWriter};
use windows::Win32::System::WinRT::{RoInitialize, RO_INIT_SINGLETHREADED};
use windows::Win32::UI::WindowsAndMessaging::{
    DispatchMessageW, PeekMessageW, TranslateMessage, MSG, PM_REMOVE,
};
use windows_future::{AsyncStatus, IAsyncOperation};

use super::ble::{BleDevice, BlePairStart};
use super::{OpenedTransport, TransportCmd, TransportEvent, TransportHandle};

const SERVICE: GUID = GUID::from_u128(0x6e400001_b5a3_f393_e0a9_e50e24dcca9e);
const RX: GUID = GUID::from_u128(0x6e400002_b5a3_f393_e0a9_e50e24dcca9e);
const TX: GUID = GUID::from_u128(0x6e400003_b5a3_f393_e0a9_e50e24dcca9e);
const NAME_PREFIX: &str = "MeshCore-";
const GATT_DEADLINE: Duration = Duration::from_secs(20);
const PAIR_PIN_DEADLINE: Duration = Duration::from_secs(180);
const PAIR_CONFIRM_DEADLINE: Duration = Duration::from_secs(60);
const STALL: Duration = Duration::from_secs(15);
const STALLED: &str = "Windows stopped answering a Bluetooth call; the link starts afresh";

struct Link {
    id: u64,
    device: BluetoothLEDevice,
    service: GattDeviceService,
    rx: GattCharacteristic,
    tx: GattCharacteristic,
    value_token: i64,
    status_token: i64,
}

#[derive(Default)]
struct Worker {
    link: Option<Link>,
    opened: u64,
}

type Job = Box<dyn FnOnce(&mut Worker) + Send + 'static>;

#[derive(Default)]
struct Life {
    beat: AtomicU64,
    retired: AtomicBool,
}

struct Handle {
    jobs: Sender<Job>,
    life: Arc<Life>,
}

thread_local! {
    static LIFE: OnceCell<Arc<Life>> = const { OnceCell::new() };
}

fn spawn_worker() -> Handle {
    let (jobs, receiver) = mpsc::channel::<Job>();
    let life = Arc::new(Life::default());
    let own = life.clone();
    std::thread::Builder::new()
        .name("winble".into())
        .spawn(move || worker_main(receiver, own))
        .expect("the BLE worker thread");
    Handle { jobs, life }
}

enum PinCommand {
    Submit {
        pin: String,
        done: Sender<Result<String, String>>,
    },
    Cancel,
}

struct ActivePairing {
    id: u64,
    mac: u64,
    name: String,
    commands: Sender<PinCommand>,
    finished: Arc<Mutex<Option<Result<String, String>>>>,
    exited: Receiver<()>,
}

pub struct WinBle {
    worker: Mutex<Handle>,
    stall: Duration,
    scanning: Arc<AtomicBool>,
    scan_lock: Arc<Mutex<()>>,
    pairing: Mutex<Option<ActivePairing>>,
    next_pairing_id: AtomicU64,
}

impl Default for WinBle {
    fn default() -> Self {
        Self::with_stall(STALL)
    }
}

static INSTANCE: OnceLock<Arc<WinBle>> = OnceLock::new();

fn global() -> &'static Arc<WinBle> {
    INSTANCE.get_or_init(|| Arc::new(WinBle::default()))
}

#[derive(Debug)]
struct Stalled;

impl WinBle {
    fn with_stall(stall: Duration) -> Self {
        Self {
            worker: Mutex::new(spawn_worker()),
            stall,
            scanning: Arc::new(AtomicBool::new(false)),
            scan_lock: Arc::new(Mutex::new(())),
            pairing: Mutex::new(None),
            next_pairing_id: AtomicU64::new(1),
        }
    }

    fn cancel_pairing(&self) {
        let active = self.pairing.lock().ok().and_then(|mut slot| slot.take());
        if let Some(active) = active {
            let _ = active.commands.send(PinCommand::Cancel);
            let _ = active.exited.recv_timeout(Duration::from_secs(2));
        }
    }

    fn clear_pairing_if(&self, id: u64) {
        if let Ok(mut slot) = self.pairing.lock() {
            if slot.as_ref().is_some_and(|p| p.id == id) {
                *slot = None;
            }
        }
    }

    fn run<T, F>(&self, f: F) -> Result<Result<T, String>, Stalled>
    where
        T: Send + 'static,
        F: FnOnce(&mut Worker) -> Result<T, String> + Send + 'static,
    {
        let (answer, waiting) = mpsc::channel::<Result<T, String>>();
        let life = {
            let Ok(worker) = self.worker.lock() else {
                return Ok(Err("worker lock".into()));
            };
            let job: Job = Box::new(move |worker| {
                let _ = answer.send(f(worker));
            });
            if worker.jobs.send(job).is_err() {
                return Ok(Err("the BLE worker is gone".into()));
            }
            worker.life.clone()
        };
        match await_answer(&waiting, &life, self.stall) {
            Ok(Some(answer)) => Ok(answer),
            Ok(None) => Ok(Err("the BLE worker dropped the job".into())),
            Err(Stalled) => {
                self.replace(&life);
                Err(Stalled)
            }
        }
    }

    fn replace(&self, life: &Arc<Life>) {
        let Ok(mut worker) = self.worker.lock() else {
            return;
        };
        if !Arc::ptr_eq(&worker.life, life) {
            return;
        }
        tracing::warn!("winble: the worker made no progress in {:?}; starting another", self.stall);
        life.retired.store(true, Ordering::Relaxed);
        *worker = spawn_worker();
    }
}

fn await_answer<T>(
    waiting: &Receiver<T>,
    life: &Life,
    stall: Duration,
) -> Result<Option<T>, Stalled> {
    let tick = Duration::from_millis(250);
    let mut last = life.beat.load(Ordering::Relaxed);
    let mut quiet = Duration::ZERO;
    loop {
        match waiting.recv_timeout(tick) {
            Ok(answer) => return Ok(Some(answer)),
            Err(RecvTimeoutError::Disconnected) => return Ok(None),
            Err(RecvTimeoutError::Timeout) => {
                let beat = life.beat.load(Ordering::Relaxed);
                if beat != last {
                    last = beat;
                    quiet = Duration::ZERO;
                } else {
                    quiet += tick;
                    if quiet >= stall {
                        return Err(Stalled);
                    }
                }
            }
        }
    }
}

fn worker_main(jobs: Receiver<Job>, life: Arc<Life>) {
    // SAFETY: called once, first thing, on a thread this module owns.
    if let Err(error) = unsafe { RoInitialize(RO_INIT_SINGLETHREADED) } {
        tracing::error!("winble: RoInitialize failed: {error}");
    }
    LIFE.with(|own| {
        let _ = own.set(life.clone());
    });
    let mut worker = Worker::default();
    loop {
        match jobs.recv_timeout(Duration::from_millis(10)) {
            Ok(_) if life.retired.load(Ordering::Relaxed) => break,
            Ok(job) => job(&mut worker),
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
        pump();
    }
}

fn pump() {
    LIFE.with(|own| {
        if let Some(life) = own.get() {
            life.beat.fetch_add(1, Ordering::Relaxed);
        }
    });
    // SAFETY: plain message-loop calls on the thread that owns the queue.
    unsafe {
        let mut msg = MSG::default();
        while PeekMessageW(&mut msg, None, 0, 0, PM_REMOVE).as_bool() {
            let _ = TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
}

fn hex_address(address: u64) -> String {
    format!("{address:012X}")
}

fn parse_address(text: &str) -> Result<u64, String> {
    let clean: String = text.chars().filter(|c| c.is_ascii_hexdigit()).collect();
    u64::from_str_radix(&clean, 16).map_err(|_| format!("not a Bluetooth address: {text}"))
}

fn err(context: &str, error: windows::core::Error) -> String {
    format!(
        "{context}: {} (0x{:08X})",
        error.message(),
        error.code().0 as u32
    )
}

fn gatt_failure(what: &str, status: GattCommunicationStatus, protocol_error: Option<u8>) -> String {
    let att = protocol_error
        .map(|code| format!(", ATT 0x{code:02X}"))
        .unwrap_or_default();
    let hint = if status == GattCommunicationStatus::ProtocolError
        && matches!(protocol_error, Some(0x05 | 0x08 | 0x0F))
    {
        ". NEEDS_PAIRING"
    } else {
        ""
    };
    format!("{what}: {status:?}{att}{hint}")
}

#[derive(Debug)]
enum Refusal {
    Moved(String),
    Failed(String),
}

impl From<String> for Refusal {
    fn from(error: String) -> Self {
        Refusal::Failed(error)
    }
}

fn gatt_refusal(
    what: &str,
    status: GattCommunicationStatus,
    protocol_error: Option<u8>,
) -> Refusal {
    let error = gatt_failure(what, status, protocol_error);
    if status == GattCommunicationStatus::ProtocolError
        && matches!(protocol_error, Some(0x01 | 0x03 | 0x06 | 0x0A))
    {
        Refusal::Moved(error)
    } else {
        Refusal::Failed(error)
    }
}

fn wait<T: RuntimeType + 'static>(op: IAsyncOperation<T>, what: &str) -> Result<T, String> {
    let started = Instant::now();
    loop {
        let status = op.Status().map_err(|e| err(what, e))?;
        match status {
            AsyncStatus::Started => {
                if started.elapsed() > GATT_DEADLINE {
                    let _ = op.Cancel();
                    tracing::warn!("winble: {what} gave no answer in {:?}", started.elapsed());
                    return Err(format!(
                        "{what}: Windows gave no answer in {} s",
                        GATT_DEADLINE.as_secs()
                    ));
                }
                pump();
                std::thread::sleep(Duration::from_millis(5));
            }
            AsyncStatus::Completed => {
                tracing::debug!("winble: {what} done in {:?}", started.elapsed());
                return op.GetResults().map_err(|e| err(what, e));
            }
            _ => {
                let code = op.ErrorCode().map(|c| c.0 as u32).unwrap_or(0);
                let hint = if code & 0xFFFF_0000 == 0x8065_0000
                    && matches!(code & 0xFFFF, 0x05 | 0x08 | 0x0F)
                {
                    " NEEDS_PAIRING"
                } else {
                    ""
                };
                return Err(format!("{what}: {status:?} 0x{code:08X}{hint}"));
            }
        }
    }
}

fn scan_internal(timeout_ms: u64, keep_going: &AtomicBool) -> Result<Vec<BleDevice>, String> {
    let found = Arc::new(Mutex::new(std::collections::HashMap::<u64, BleDevice>::new()));
    let watcher = BluetoothLEAdvertisementWatcher::new().map_err(|e| err("watcher", e))?;
    watcher
        .SetScanningMode(BluetoothLEScanningMode::Active)
        .map_err(|e| err("scanning mode", e))?;
    let sink = found.clone();
    let token = watcher
        .Received(&TypedEventHandler::new(
            move |_: windows::core::Ref<BluetoothLEAdvertisementWatcher>,
                  args: windows::core::Ref<BluetoothLEAdvertisementReceivedEventArgs>| {
                let Some(args) = args.as_ref() else {
                    return Ok(());
                };
                let address = args.BluetoothAddress()?;
                let rssi = args.RawSignalStrengthInDBm()?;
                let advert = args.Advertisement()?;
                let name = advert
                    .LocalName()
                    .map(|n| n.to_string())
                    .unwrap_or_default();
                let has_service = advert
                    .ServiceUuids()
                    .map(|uuids| uuids.into_iter().any(|u| u == SERVICE))
                    .unwrap_or(false);
                let mut map = sink.lock().expect("scan lock");
                match map.entry(address) {
                    std::collections::hash_map::Entry::Occupied(mut e) => {
                        let f = e.get_mut();
                        f.rssi = rssi;
                        if f.name.is_empty() && !name.is_empty() {
                            f.name = name;
                        }
                    }
                    std::collections::hash_map::Entry::Vacant(v) => {
                        if has_service || name.starts_with(NAME_PREFIX) {
                            v.insert(BleDevice {
                                address: hex_address(address),
                                name,
                                rssi,
                            });
                        }
                    }
                }
                Ok(())
            },
        ))
        .map_err(|e| err("watch", e))?;
    watcher.Start().map_err(|e| err("scan start", e))?;
    let until = Instant::now() + Duration::from_millis(timeout_ms.clamp(500, 30_000));
    while Instant::now() < until && keep_going.load(Ordering::Relaxed) {
        pump();
        std::thread::sleep(Duration::from_millis(20));
    }
    let _ = watcher.Stop();
    let _ = watcher.RemoveReceived(token);
    let until = Instant::now() + Duration::from_millis(300);
    while Instant::now() < until {
        pump();
        std::thread::sleep(Duration::from_millis(20));
    }
    let map = found.lock().expect("scan lock");
    let mut list: Vec<BleDevice> = map
        .values()
        .filter(|f| !f.name.is_empty())
        .cloned()
        .collect();
    list.sort_by(|a, b| b.rssi.cmp(&a.rssi));
    Ok(list)
}

pub fn scan_devices(timeout_ms: u64) -> Result<Vec<BleDevice>, String> {
    let state = global();
    let keep_going = state.scanning.clone();
    let lock = state.scan_lock.clone();
    keep_going.store(true, Ordering::Relaxed);
    let _one_at_a_time = lock.lock().map_err(|_| "scan lock")?;
    let _ = unsafe { RoInitialize(RO_INIT_SINGLETHREADED) };
    scan_internal(timeout_ms, &keep_going)
}

pub fn stop_scan() {
    global().scanning.store(false, Ordering::Relaxed);
}

fn uart_services(
    device: &BluetoothLEDevice,
    mode: BluetoothCacheMode,
) -> Result<Vec<(u16, GattDeviceService)>, String> {
    let result = wait(
        device
            .GetGattServicesForUuidWithCacheModeAsync(SERVICE, mode)
            .map_err(|e| err("services", e))?,
        "service discovery",
    )?;
    let status = result.Status().map_err(|e| err("services", e))?;
    if status != GattCommunicationStatus::Success {
        return Err(format!("service discovery: {status:?}"));
    }
    let list = result.Services().map_err(|e| err("services", e))?;
    Ok(list
        .into_iter()
        .filter_map(|service| Some((service.AttributeHandle().ok()?, service)))
        .collect())
}

fn link_through<S, L>(
    mut services: impl FnMut(BluetoothCacheMode) -> Result<Vec<(u16, S)>, String>,
    mut open: impl FnMut(&S, BluetoothCacheMode) -> Result<Option<L>, Refusal>,
) -> Result<L, String> {
    let mut seen: Vec<u16> = Vec::new();
    let mut moved: Option<String> = None;
    for mode in [BluetoothCacheMode::Cached, BluetoothCacheMode::Uncached] {
        let mut listed = services(mode)?;
        if mode == BluetoothCacheMode::Uncached {
            tracing::debug!("winble: no UART service in the cache that answers; asked the device");
            listed.extend(services(BluetoothCacheMode::Cached)?);
        }
        let mut fresh: Vec<(u16, S)> = Vec::new();
        for (handle, service) in listed {
            if !seen.contains(&handle) {
                seen.push(handle);
                fresh.push((handle, service));
            }
        }
        let mut gone: Vec<u16> = Vec::new();
        for characteristics in [BluetoothCacheMode::Cached, BluetoothCacheMode::Uncached] {
            for (handle, service) in &fresh {
                if gone.contains(handle) {
                    continue;
                }
                match open(service, characteristics) {
                    Ok(Some(link)) => return Ok(link),
                    Ok(None) => {}
                    Err(Refusal::Moved(error)) => {
                        tracing::debug!(
                            "winble: the service at handle {handle} is no longer there: {error}"
                        );
                        gone.push(*handle);
                        moved = Some(error);
                    }
                    Err(Refusal::Failed(error)) => return Err(error),
                }
            }
        }
    }
    Err(moved.unwrap_or_else(|| "this device has no MeshCore UART service".into()))
}

fn characteristics_in(
    service: &GattDeviceService,
    mode: BluetoothCacheMode,
) -> Result<(Option<GattCharacteristic>, Option<GattCharacteristic>), Refusal> {
    let result = wait(
        service
            .GetCharacteristicsWithCacheModeAsync(mode)
            .map_err(|e| err("characteristics", e))?,
        "characteristic discovery",
    )?;
    let status = result.Status().map_err(|e| err("characteristics", e))?;
    if status != GattCommunicationStatus::Success {
        return Err(gatt_refusal(
            "characteristic discovery",
            status,
            result.ProtocolError().and_then(|e| e.Value()).ok(),
        ));
    }
    let mut rx = None;
    let mut tx = None;
    for c in &result.Characteristics().map_err(|e| err("characteristics", e))? {
        let uuid = c.Uuid().map_err(|e| err("characteristics", e))?;
        if uuid == RX {
            rx = Some(c);
        } else if uuid == TX {
            tx = Some(c);
        }
    }
    Ok((rx, tx))
}

struct Subscribed {
    service: GattDeviceService,
    rx: GattCharacteristic,
    tx: GattCharacteristic,
    value_token: i64,
}

fn subscribe_in(
    service: &GattDeviceService,
    mode: BluetoothCacheMode,
    evt_tx: &async_channel::Sender<TransportEvent>,
) -> Result<Option<Subscribed>, Refusal> {
    let access = wait(
        service
            .RequestAccessAsync()
            .map_err(|e| err("service access", e))?,
        "service access",
    )?;
    if access != DeviceAccessStatus::Allowed {
        return Err(format!("service access: {access:?}").into());
    }
    let opened = wait(
        service
            .OpenAsync(GattSharingMode::SharedReadAndWrite)
            .map_err(|e| err("service open", e))?,
        "service open",
    )?;
    if opened != GattOpenStatus::Success && opened != GattOpenStatus::AlreadyOpened {
        return Err(format!("service open: {opened:?}").into());
    }
    let (rx, tx) = match characteristics_in(service, mode)? {
        (Some(rx), Some(tx)) => (rx, tx),
        _ if mode == BluetoothCacheMode::Cached => return Ok(None),
        _ => {
            return Err(Refusal::Moved(
                "the UART service is missing its RX or TX characteristic".into(),
            ))
        }
    };
    tracing::debug!("winble: characteristics found, {mode:?}");

    let sink = evt_tx.clone();
    let value_token = tx
        .ValueChanged(&TypedEventHandler::new(
            move |_: windows::core::Ref<GattCharacteristic>,
                  args: windows::core::Ref<GattValueChangedEventArgs>| {
                let Some(args) = args.as_ref() else {
                    return Ok(());
                };
                let buffer = args.CharacteristicValue()?;
                let len = buffer.Length()? as usize;
                let reader = DataReader::FromBuffer(&buffer)?;
                let mut bytes = vec![0u8; len];
                reader.ReadBytes(&mut bytes)?;
                let _ = sink.try_send(TransportEvent::Frame(bytes));
                Ok(())
            },
        ))
        .map_err(|e| err("notify", e))?;

    let subscription = wait(
        tx.WriteClientCharacteristicConfigurationDescriptorWithResultAsync(
            GattClientCharacteristicConfigurationDescriptorValue::Notify,
        )
        .map_err(|e| err("subscribe", e))?,
        "subscribe",
    )
    .map_err(Refusal::Failed)
    .and_then(|result| {
        let status = result.Status().map_err(|e| err("subscribe", e))?;
        if status == GattCommunicationStatus::Success {
            Ok(())
        } else {
            Err(gatt_refusal(
                "subscribe",
                status,
                result.ProtocolError().and_then(|e| e.Value()).ok(),
            ))
        }
    });
    if let Err(refusal) = subscription {
        let _ = tx.RemoveValueChanged(value_token);
        return Err(refusal);
    }
    Ok(Some(Subscribed {
        service: service.clone(),
        rx,
        tx,
        value_token,
    }))
}

fn close_link(link: Link) {
    let _ = link.tx.RemoveValueChanged(link.value_token);
    let _ = link.device.RemoveConnectionStatusChanged(link.status_token);
    if let Ok(op) = link
        .tx
        .WriteClientCharacteristicConfigurationDescriptorAsync(
            GattClientCharacteristicConfigurationDescriptorValue::None,
        )
    {
        let _ = wait(op, "unsubscribe");
    }
    let _ = link.service.Close();
    let _ = link.device.Close();
    tracing::info!("winble: link closed");
}

fn open_link(
    id: u64,
    mac: u64,
    address: &str,
    evt_tx: async_channel::Sender<TransportEvent>,
) -> Result<Link, String> {
    let device = wait(
        BluetoothLEDevice::FromBluetoothAddressAsync(mac).map_err(|e| err("device", e))?,
        "device lookup",
    )?;
    let name = device.Name().map(|n| n.to_string()).unwrap_or_default();
    tracing::info!(
        "winble: connecting to {name} ({address}), status {:?}",
        device.ConnectionStatus().map(|s| s.0).unwrap_or(-1)
    );

    let paired = device
        .DeviceInformation()
        .and_then(|i| i.Pairing())
        .and_then(|p| p.IsPaired())
        .unwrap_or(true);
    let unpaired = |e: String| {
        if paired || e.contains("NEEDS_PAIRING") {
            e
        } else {
            format!("{e}. NEEDS_PAIRING")
        }
    };

    let Subscribed {
        service,
        rx,
        tx,
        value_token,
    } = link_through(
        |mode| uart_services(&device, mode),
        |service, mode| subscribe_in(service, mode, &evt_tx),
    )
    .map_err(unpaired)?;

    let closed_sink = evt_tx.clone();
    let status_token = device
        .ConnectionStatusChanged(&TypedEventHandler::new(
            move |sender: windows::core::Ref<BluetoothLEDevice>,
                  _: windows::core::Ref<windows::core::IInspectable>| {
                if let Some(device) = sender.as_ref() {
                    if device.ConnectionStatus()? == BluetoothConnectionStatus::Disconnected {
                        let _ = closed_sink.try_send(TransportEvent::Closed(
                            "Bluetooth device disconnected".into(),
                        ));
                    }
                }
                Ok(())
            },
        ))
        .map_err(|e| err("status", e))?;

    tracing::info!("winble: link up to {name}");
    Ok(Link {
        id,
        device,
        service,
        rx,
        tx,
        value_token,
        status_token,
    })
}

fn finish_pairing(
    finished: &Arc<Mutex<Option<Result<String, String>>>>,
    started_tx: &mut Option<Sender<Result<BlePairStart, String>>>,
    submit_tx: &mut Option<Sender<Result<String, String>>>,
    outcome: Result<String, String>,
) {
    if let Ok(mut slot) = finished.lock() {
        *slot = Some(outcome.clone());
    }
    if let Some(tx) = started_tx.take() {
        let start = match &outcome {
            Ok(name) => Ok(BlePairStart::Paired { name: name.clone() }),
            Err(error) => Err(error.clone()),
        };
        let _ = tx.send(start);
    }
    if let Some(tx) = submit_tx.take() {
        let _ = tx.send(outcome);
    }
}

fn run_pairing(
    mac: u64,
    started_tx: Sender<Result<BlePairStart, String>>,
    commands_rx: Receiver<PinCommand>,
    finished: Arc<Mutex<Option<Result<String, String>>>>,
    _exited: Sender<()>,
) {
    let mut started_tx = Some(started_tx);
    let mut submit_tx: Option<Sender<Result<String, String>>> = None;

    let _ = unsafe { RoInitialize(RO_INIT_SINGLETHREADED) };

    let setup = (|| -> Result<(String, DeviceInformationCustomPairing), String> {
        let device = wait(
            BluetoothLEDevice::FromBluetoothAddressAsync(mac).map_err(|e| err("device", e))?,
            "device lookup",
        )?;
        let name = device.Name().map(|n| n.to_string()).unwrap_or_default();
        let pairing = device
            .DeviceInformation()
            .and_then(|i| i.Pairing())
            .map_err(|e| err("pairing", e))?;
        if pairing.IsPaired().map_err(|e| err("pairing", e))? {
            tracing::info!("winble: dropping the old bond with {name}");
            let result = wait(
                pairing.UnpairAsync().map_err(|e| err("unpair", e))?,
                "unpair",
            )?;
            let status = result.Status().map_err(|e| err("unpair", e))?;
            if status != DeviceUnpairingResultStatus::Unpaired {
                return Err(format!("unpair: {status:?}"));
            }
        }
        let custom = pairing.Custom().map_err(|e| err("pairing", e))?;
        Ok((name, custom))
    })();

    let (name, custom) = match setup {
        Ok(pair) => pair,
        Err(error) => {
            finish_pairing(&finished, &mut started_tx, &mut submit_tx, Err(error));
            return;
        }
    };

    enum Requested {
        ProvidePin {
            args: DevicePairingRequestedEventArgs,
            deferral: Deferral,
        },
        Confirmed,
    }
    let (req_tx, req_rx) = mpsc::channel::<Requested>();
    let req_tx = Mutex::new(req_tx);

    let token = match custom.PairingRequested(&TypedEventHandler::new(
        move |_: windows::core::Ref<DeviceInformationCustomPairing>,
              args: windows::core::Ref<DevicePairingRequestedEventArgs>| {
            let Some(args) = args.as_ref() else {
                return Ok(());
            };
            let kind = args.PairingKind()?;
            tracing::info!("winble: pairing asks for {kind:?}");
            if kind == DevicePairingKinds::ProvidePin {
                let deferral = args.GetDeferral()?;
                if let Ok(tx) = req_tx.lock() {
                    let _ = tx.send(Requested::ProvidePin {
                        args: args.clone(),
                        deferral,
                    });
                }
            } else {
                args.Accept()?;
                if let Ok(tx) = req_tx.lock() {
                    let _ = tx.send(Requested::Confirmed);
                }
            }
            Ok(())
        },
    )) {
        Ok(token) => token,
        Err(error) => {
            finish_pairing(
                &finished,
                &mut started_tx,
                &mut submit_tx,
                Err(err("pairing", error)),
            );
            return;
        }
    };

    let kinds = DevicePairingKinds::ProvidePin
        | DevicePairingKinds::ConfirmOnly
        | DevicePairingKinds::ConfirmPinMatch;
    let op = match custom.PairWithProtectionLevelAsync(
        kinds,
        DevicePairingProtectionLevel::EncryptionAndAuthentication,
    ) {
        Ok(op) => op,
        Err(error) => {
            let _ = custom.RemovePairingRequested(token);
            finish_pairing(
                &finished,
                &mut started_tx,
                &mut submit_tx,
                Err(err("pairing", error)),
            );
            return;
        }
    };

    let mut pending_pin: Option<(DevicePairingRequestedEventArgs, Deferral)> = None;
    let mut deadline = Instant::now() + GATT_DEADLINE;
    let mut cancelled = false;

    let outcome: Result<String, String> = loop {
        pump();

        while let Ok(req) = req_rx.try_recv() {
            match req {
                Requested::ProvidePin { args, deferral } => {
                    if cancelled {
                        let _ = deferral.Complete();
                    } else {
                        pending_pin = Some((args, deferral));
                        deadline = Instant::now() + PAIR_PIN_DEADLINE;
                        if let Some(tx) = started_tx.take() {
                            let _ = tx.send(Ok(BlePairStart::Pin { name: name.clone() }));
                        }
                    }
                }
                Requested::Confirmed => {
                    deadline = Instant::now() + PAIR_CONFIRM_DEADLINE;
                }
            }
        }

        loop {
            match commands_rx.try_recv() {
                Ok(PinCommand::Submit { pin, done }) => {
                    if let Some((args, deferral)) = pending_pin.take() {
                        let hpin = HSTRING::from(pin.trim());
                        let accepted = args.AcceptWithPin(&hpin);
                        let completed = deferral.Complete();
                        if let Err(error) = accepted.and(completed) {
                            let msg = err("pairing", error);
                            let _ = done.send(Err(msg));
                            let _ = op.Cancel();
                            cancelled = true;
                            deadline = Instant::now() + Duration::from_secs(2);
                        } else {
                            submit_tx = Some(done);
                            deadline = Instant::now() + GATT_DEADLINE;
                        }
                    } else {
                        let _ = done.send(Err("pairing is not waiting for a PIN".into()));
                    }
                }
                Ok(PinCommand::Cancel) => {
                    cancelled = true;
                    if let Some((_, deferral)) = pending_pin.take() {
                        let _ = deferral.Complete();
                    }
                    let _ = op.Cancel();
                    deadline = Instant::now() + Duration::from_secs(2);
                }
                Err(std::sync::mpsc::TryRecvError::Empty) => break,
                Err(std::sync::mpsc::TryRecvError::Disconnected) => {
                    if submit_tx.is_none() && !cancelled {
                        cancelled = true;
                        if let Some((_, deferral)) = pending_pin.take() {
                            let _ = deferral.Complete();
                        }
                        let _ = op.Cancel();
                        deadline = Instant::now() + Duration::from_secs(2);
                    }
                    break;
                }
            }
        }

        let status = match op.Status() {
            Ok(s) => s,
            Err(error) => break Err(err("pairing", error)),
        };
        match status {
            AsyncStatus::Started => {
                if Instant::now() > deadline {
                    if let Some((_, deferral)) = pending_pin.take() {
                        let _ = deferral.Complete();
                    }
                    let _ = op.Cancel();
                    if cancelled {
                        break Err("pairing cancelled".into());
                    }
                    tracing::warn!("winble: pairing {name} timed out");
                    break Err(format!("pairing {name}: Windows gave no answer"));
                }
                std::thread::sleep(Duration::from_millis(5));
            }
            AsyncStatus::Completed => {
                if let Some((_, deferral)) = pending_pin.take() {
                    let _ = deferral.Complete();
                }
                match op.GetResults().and_then(|r| r.Status()) {
                    Ok(DevicePairingResultStatus::Paired) => {
                        tracing::info!("winble: paired with {name}");
                        break Ok(name.clone());
                    }
                    Ok(result_status) => {
                        tracing::warn!("winble: pairing {name} ended with {result_status:?}");
                        break Err(format!(
                            "pairing {name}: {result_status:?}. Check the PIN on the radio's screen."
                        ));
                    }
                    Err(error) => break Err(err("pairing", error)),
                }
            }
            _ => {
                if let Some((_, deferral)) = pending_pin.take() {
                    let _ = deferral.Complete();
                }
                let code = op.ErrorCode().map(|c| c.0 as u32).unwrap_or(0);
                break Err(format!("pairing {name}: {status:?} 0x{code:08X}"));
            }
        }
    };

    let _ = custom.RemovePairingRequested(token);
    finish_pairing(&finished, &mut started_tx, &mut submit_tx, outcome);
}

pub fn begin_pair(address: String) -> Result<BlePairStart, String> {
    let mac = parse_address(&address)?;
    let state = global();
    if let Ok(slot) = state.pairing.lock() {
        if let Some(active) = slot.as_ref() {
            let still_waiting = active
                .finished
                .lock()
                .map(|f| f.is_none())
                .unwrap_or(false);
            if active.mac == mac && still_waiting {
                return Ok(BlePairStart::Pin {
                    name: active.name.clone(),
                });
            }
        }
    }

    state.cancel_pairing();
    let _ = state.run(|worker| {
        if let Some(old) = worker.link.take() {
            close_link(old);
        }
        Ok(())
    });

    let (started_tx, started_rx) = mpsc::channel::<Result<BlePairStart, String>>();
    let (commands_tx, commands_rx) = mpsc::channel::<PinCommand>();
    let (exited_tx, exited_rx) = mpsc::channel::<()>();
    let finished = Arc::new(Mutex::new(None));
    let id = state.next_pairing_id.fetch_add(1, Ordering::Relaxed);

    let finished_thread = finished.clone();
    std::thread::Builder::new()
        .name("winble-pair".into())
        .spawn(move || run_pairing(mac, started_tx, commands_rx, finished_thread, exited_tx))
        .map_err(|e| format!("pairing thread: {e}"))?;

    let result = started_rx
        .recv_timeout(PAIR_CONFIRM_DEADLINE + Duration::from_secs(10))
        .map_err(|_| "pairing thread exited unexpectedly".to_string())??;

    if let BlePairStart::Pin { ref name } = result {
        if let Ok(mut slot) = state.pairing.lock() {
            *slot = Some(ActivePairing {
                id,
                mac,
                name: name.clone(),
                commands: commands_tx,
                finished,
                exited: exited_rx,
            });
        }
    }
    Ok(result)
}

pub fn submit_pin(address: String, pin: String) -> Result<String, String> {
    let mac = parse_address(&address)?;
    let state = global();
    let (id, commands, finished) = {
        let mut slot = state
            .pairing
            .lock()
            .map_err(|_| "pairing lock".to_string())?;
        match slot.as_ref() {
            Some(active) if active.mac == mac => {
                if let Some(done) = active.finished.lock().ok().and_then(|f| f.clone()) {
                    *slot = None;
                    return done;
                }
                (active.id, active.commands.clone(), active.finished.clone())
            }
            _ => {
                return Err("pairing expired before the PIN was entered; try again".into());
            }
        }
    };
    let (done_tx, done_rx) = mpsc::channel::<Result<String, String>>();
    if commands.send(PinCommand::Submit { pin, done: done_tx }).is_err() {
        state.clear_pairing_if(id);
        let prior = finished.lock().ok().and_then(|f| f.clone());
        return prior.unwrap_or_else(|| {
            Err("pairing ended before the PIN was entered; try again".into())
        });
    }
    let outcome = done_rx
        .recv_timeout(GATT_DEADLINE + Duration::from_secs(5))
        .map_err(|_| "pairing gave no answer after the PIN was entered".to_string())
        .and_then(|r| r);
    state.clear_pairing_if(id);
    outcome
}

pub fn cancel_pair() {
    global().cancel_pairing();
}

pub fn open_ble(
    address: String,
    fallback_name: Option<String>,
) -> Result<OpenedTransport, String> {
    let mac = parse_address(&address)?;
    let state = global();
    state.cancel_pairing();

    let (cmd_tx, cmd_rx) = async_channel::unbounded::<TransportCmd>();
    let (evt_tx, evt_rx) = async_channel::unbounded::<TransportEvent>();

    let evt_for_link = evt_tx.clone();
    let addr_for_worker = address.clone();
    let (device_name, link_id) = state
        .run(move |worker| {
            if let Some(old) = worker.link.take() {
                close_link(old);
            }
            worker.opened += 1;
            let id = worker.opened;
            let link = open_link(id, mac, &addr_for_worker, evt_for_link)?;
            let name = link.device.Name().map(|n| n.to_string()).unwrap_or_default();
            worker.link = Some(link);
            Ok((name, id))
        })
        .map_err(|Stalled| STALLED.to_string())??;

    let label = if !device_name.is_empty() {
        device_name
    } else {
        fallback_name.unwrap_or_else(|| format!("BLE {address}"))
    };
    let radio_id = format!("ble-{}", address.to_ascii_lowercase());
    let _ = evt_tx.try_send(TransportEvent::Log(format!(
        "WinRT BLE connected to {label} ({address})"
    )));

    // Writer / close pump thread forwarding commands onto the WinRT STA worker.
    let evt_writer = evt_tx.clone();
    std::thread::Builder::new()
        .name("ommesh-winble-io".into())
        .spawn(move || {
            let state = global();
            while let Ok(cmd) = cmd_rx.recv_blocking() {
                match cmd {
                    TransportCmd::SendFrame { write_id, bytes } => {
                        let outcome = state.run(move |worker| {
                            let link = worker
                                .link
                                .as_ref()
                                .filter(|l| l.id == link_id)
                                .ok_or("not connected")?;
                            let writer = DataWriter::new().map_err(|e| err("write", e))?;
                            writer.WriteBytes(&bytes).map_err(|e| err("write", e))?;
                            let buffer = writer.DetachBuffer().map_err(|e| err("write", e))?;
                            let result = wait(
                                link.rx
                                    .WriteValueWithResultAsync(&buffer)
                                    .map_err(|e| err("write", e))?,
                                "write",
                            )?;
                            let status = result.Status().map_err(|e| err("write", e))?;
                            if status != GattCommunicationStatus::Success {
                                return Err(format!("write: {status:?}"));
                            }
                            Ok(())
                        });
                        match outcome {
                            Ok(Ok(())) => {
                                let _ = evt_writer.try_send(TransportEvent::WriteDone {
                                    write_id,
                                    ok: true,
                                    error: None,
                                });
                            }
                            Ok(Err(err_msg)) => {
                                let _ = evt_writer.try_send(TransportEvent::WriteDone {
                                    write_id,
                                    ok: false,
                                    error: Some(err_msg),
                                });
                            }
                            Err(Stalled) => {
                                let _ = evt_writer.try_send(TransportEvent::WriteDone {
                                    write_id,
                                    ok: false,
                                    error: Some(STALLED.into()),
                                });
                                let _ = evt_writer.try_send(TransportEvent::Closed(STALLED.into()));
                                break;
                            }
                        }
                    }
                    TransportCmd::Close => {
                        let _ = state.run(move |worker| {
                            if worker.link.as_ref().is_some_and(|l| l.id == link_id) {
                                if let Some(open) = worker.link.take() {
                                    close_link(open);
                                }
                            }
                            Ok(())
                        });
                        break;
                    }
                }
            }
        })
        .map_err(|e| e.to_string())?;

    Ok(OpenedTransport {
        handle: TransportHandle {
            label,
            radio_id,
            cmd_tx,
        },
        events: evt_rx,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const CACHED: BluetoothCacheMode = BluetoothCacheMode::Cached;
    const UNCACHED: BluetoothCacheMode = BluetoothCacheMode::Uncached;

    #[allow(dead_code)]
    fn stale() -> Refusal {
        gatt_refusal("subscribe", GattCommunicationStatus::ProtocolError, Some(0x01))
    }

    #[test]
    fn a_cached_uart_does_not_query_the_device_again() {
        let link = link_through(
            |mode| {
                assert_eq!(mode, CACHED);
                Ok(vec![(265, "Android UART")])
            },
            |service, _| Ok(Some(*service)),
        )
        .unwrap();
        assert_eq!(link, "Android UART");
    }

    #[test]
    fn a_uart_published_after_the_cached_list_is_discovered_on_the_device() {
        let mut modes = Vec::new();
        let link = link_through(
            |mode| {
                modes.push(mode);
                Ok(if mode == UNCACHED {
                    vec![(40, "iPhone UART")]
                } else {
                    vec![]
                })
            },
            |service, _| Ok(Some(*service)),
        )
        .unwrap();
        assert_eq!(link, "iPhone UART");
        assert_eq!(modes, [CACHED, UNCACHED, CACHED]);
    }

    #[test]
    fn a_missing_uart_is_reported_only_after_uncached_discovery() {
        let mut modes = Vec::new();
        let result = link_through::<(), ()>(
            |mode| {
                modes.push(mode);
                Ok(vec![])
            },
            |_, _| unreachable!(),
        );
        assert_eq!(result.unwrap_err(), "this device has no MeshCore UART service");
        assert_eq!(modes, [CACHED, UNCACHED, CACHED]);
    }

    #[test]
    fn a_worker_stuck_in_a_call_is_replaced_and_what_queued_behind_it_never_runs() {
        let ble = Arc::new(WinBle::with_stall(Duration::from_millis(300)));
        let (release, hold) = mpsc::channel::<()>();
        let stuck = {
            let ble = ble.clone();
            std::thread::spawn(move || {
                ble.run(move |_| {
                    let _ = hold.recv();
                    Ok(())
                })
            })
        };
        std::thread::sleep(Duration::from_millis(50));
        let ran = Arc::new(AtomicBool::new(false));
        let behind = {
            let (ble, ran) = (ble.clone(), ran.clone());
            std::thread::spawn(move || {
                ble.run(move |_| {
                    ran.store(true, Ordering::Relaxed);
                    Ok(())
                })
            })
        };
        assert!(stuck.join().unwrap().is_err());
        assert!(behind.join().unwrap().is_err());

        assert_eq!(ble.run(|_| Ok(7)).unwrap(), Ok(7));
        release.send(()).unwrap();
        std::thread::sleep(Duration::from_millis(100));
        assert!(!ran.load(Ordering::Relaxed));
    }

    #[test]
    fn att_security_failures_request_bond_repair_and_keep_the_error_code() {
        for code in [0x05, 0x08, 0x0F] {
            let error = gatt_failure("subscribe", GattCommunicationStatus::ProtocolError, Some(code));
            assert!(error.contains("NEEDS_PAIRING"));
            assert!(error.contains(&format!("ATT 0x{code:02X}")));
        }
    }
}
