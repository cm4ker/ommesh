package dev.cm4ker.meshnet.app.radio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.location.LocationManagerCompat
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object BleScanner {
    val NUS_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    val NUS_RX: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    val NUS_TX: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    private const val FALLBACK_RADIO_NAME = "MeshCore"

    private var activeCallback: ScanCallback? = null
    private val scanSeenNames = ConcurrentHashMap<String, String>()

    internal fun cleanName(raw: String?): String? {
        val trimmed = raw?.trimEnd('\u0000')?.trim()
        return if (trimmed.isNullOrEmpty()) null else trimmed
    }

    /**
     * Extracts Complete (0x09) or Shortened (0x08) Local Name from raw BLE advertisement
     * bytes (ADV_IND + SCAN_RSP), recovering the live name when the OS cache is empty.
     * Mirrors `apps/web/src/transports/capacitorBle.ts::advertisedName`.
     */
    fun advertisedName(raw: ByteArray?): String? {
        if (raw == null || raw.isEmpty()) return null
        var shortened: String? = null
        var offset = 0
        while (offset < raw.size) {
            val length = raw[offset].toInt() and 0xFF
            if (length == 0) break
            val end = offset + 1 + length
            if (end > raw.size) break
            val type = raw[offset + 1].toInt() and 0xFF
            if (type == 0x09 || type == 0x08) {
                val name = cleanName(String(raw, offset + 2, length - 1, Charsets.UTF_8))
                if (name != null) {
                    if (type == 0x09) return name
                    if (shortened == null) shortened = name
                }
            }
            offset = end
        }
        return shortened
    }

    /**
     * Classifies a BLE peripheral name as a MeshCore radio vs. a phone sharing its radio,
     * matching `apps/web/src/transports/role.ts`.
     */
    fun detectDeviceRole(name: String?): BleDeviceRole {
        val clean = cleanName(name) ?: return BleDeviceRole.RADIO
        if (clean.startsWith("Ommesh", ignoreCase = true) ||
            clean.contains("Relay", ignoreCase = true)
        ) {
            return BleDeviceRole.PHONE
        }
        if (clean.startsWith("MeshCore", ignoreCase = true) ||
            clean.startsWith("Whisper", ignoreCase = true)
        ) {
            return BleDeviceRole.RADIO
        }
        return BleDeviceRole.PHONE
    }

    /** Whether a name from Android's system bonded/connected lists belongs to a MeshCore radio or Ommesh relay. */
    fun isMeshCoreOrRelayName(name: String?): Boolean {
        val clean = cleanName(name) ?: return false
        return clean.startsWith("MeshCore", ignoreCase = true) ||
            clean.startsWith("Whisper", ignoreCase = true) ||
            clean.startsWith("Ommesh", ignoreCase = true) ||
            clean.contains("Relay", ignoreCase = true)
    }

    @SuppressLint("MissingPermission")
    private fun isMeshCoreOrRelayDevice(device: BluetoothDevice): Boolean {
        val uuids = runCatching { device.uuids }.getOrNull()
        if (uuids != null && uuids.any { it.uuid == NUS_SERVICE }) return true
        return isMeshCoreOrRelayName(runCatching { device.name }.getOrNull())
    }

    /**
     * Lists MeshCore / Ommesh peripherals already connected to this phone over GATT
     * (which stop advertising and would otherwise be invisible to BLE scans).
     */
    @SuppressLint("MissingPermission")
    fun getConnectedMeshCoreDevices(context: Context): List<BleDeviceInfo> {
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return emptyList()
        val adapter = manager.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val connected = runCatching {
            manager.getConnectedDevices(BluetoothProfile.GATT)
        }.getOrNull() ?: return emptyList()
        val now = System.currentTimeMillis()
        return connected.mapNotNull { device ->
            if (!isMeshCoreOrRelayDevice(device)) return@mapNotNull null
            val name = cleanName(runCatching { device.name }.getOrNull()) ?: FALLBACK_RADIO_NAME
            val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
            BleDeviceInfo(
                address = device.address,
                name = name,
                rssi = null,
                bonded = bonded,
                role = detectDeviceRole(name),
                connected = true,
                seenAtMs = now
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun bondedDevices(context: Context): List<BleDeviceInfo> {
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val bonded = runCatching { adapter.bondedDevices }.getOrNull() ?: return emptyList()
        val connectedAddresses = getConnectedMeshCoreDevices(context)
            .map { it.address.uppercase() }
            .toHashSet()
        return bonded.mapNotNull { device ->
            if (!isMeshCoreOrRelayDevice(device)) return@mapNotNull null
            val name = cleanName(runCatching { device.name }.getOrNull()) ?: FALLBACK_RADIO_NAME
            BleDeviceInfo(
                address = device.address,
                name = name,
                rssi = null,
                bonded = true,
                role = detectDeviceRole(name),
                connected = device.address.uppercase() in connectedAddresses,
                seenAtMs = 0L
            )
        }
    }

    /**
     * Flags for registering a dynamic receiver for Bluetooth broadcasts.
     *
     * On Android 13+ (API 33+), Bluetooth broadcasts come from the privileged Bluetooth
     * process rather than the core `system` UID, so [Context.RECEIVER_EXPORTED] is required
     * to receive `ACTION_BOND_STATE_CHANGED` and `ACTION_STATE_CHANGED`.
     */
    internal fun bluetoothReceiverFlags(sdkInt: Int = Build.VERSION.SDK_INT): Int? =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) Context.RECEIVER_EXPORTED else null

    internal fun registerBluetoothReceiver(
        context: Context,
        receiver: BroadcastReceiver,
        filter: IntentFilter
    ) {
        val flags = bluetoothReceiverFlags()
        if (flags != null) {
            context.registerReceiver(receiver, filter, flags)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
    }

    /**
     * Observes system Bluetooth adapter on/off transitions.
     * Returns an idempotent unregister lambda.
     */
    fun registerBluetoothStateReceiver(
        context: Context,
        onStateChanged: (enabled: Boolean) -> Unit
    ): () -> Unit {
        val appCtx = context.applicationContext
        val unregistered = AtomicBoolean(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_ON -> onStateChanged(true)
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> onStateChanged(false)
                }
            }
        }
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        runCatching {
            registerBluetoothReceiver(appCtx, receiver, filter)
        }
        return {
            if (unregistered.compareAndSet(false, true)) {
                runCatching { appCtx.unregisterReceiver(receiver) }
            }
        }
    }

    /**
     * Whether system Location is enabled (used on Android 10–11 to warn after an empty BLE scan).
     */
    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(true)
    }

    @SuppressLint("MissingPermission")
    fun startScan(
        context: Context,
        onResult: (BleDeviceInfo) -> Unit,
        onError: (String) -> Unit
    ) {
        stopScan(context)
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter: BluetoothAdapter? = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onError(OmmeshI18n.t("connect.error.bluetoothOff"))
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            onError(OmmeshI18n.t("connect.error.noGatt"))
            return
        }
        scanSeenNames.clear()
        val connectedDevices = getConnectedMeshCoreDevices(context)
        for (dev in connectedDevices) {
            if (dev.name != FALLBACK_RADIO_NAME) {
                scanSeenNames[dev.address.uppercase()] = dev.name
            }
            onResult(dev)
        }
        fun handleResult(result: ScanResult) {
            val device = result.device ?: return
            val addrKey = device.address.uppercase()
            val previous = scanSeenNames[addrKey]
            val liveName = advertisedName(result.scanRecord?.bytes)
                ?: cleanName(result.scanRecord?.deviceName)
            val resolvedName = liveName
                ?: previous
                ?: cleanName(runCatching { device.name }.getOrNull())
                ?: FALLBACK_RADIO_NAME
            if (resolvedName != FALLBACK_RADIO_NAME) {
                scanSeenNames[addrKey] = resolvedName
            }
            val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
            onResult(
                BleDeviceInfo(
                    address = device.address,
                    name = resolvedName,
                    rssi = result.rssi,
                    bonded = bonded,
                    role = detectDeviceRole(resolvedName),
                    connected = false,
                    seenAtMs = System.currentTimeMillis()
                )
            )
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) handleResult(r)
            }

            override fun onScanFailed(errorCode: Int) {
                onError(
                    if (errorCode == SCAN_FAILED_APPLICATION_REGISTRATION_FAILED) {
                        OmmeshI18n.t("connect.error.blePermission")
                    } else {
                        OmmeshI18n.t("common.error.refused", "reason" to "BLE scan ($errorCode)")
                    }
                )
            }
        }
        activeCallback = callback
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(NUS_SERVICE))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching {
            scanner.startScan(listOf(filter), settings, callback)
        }.onFailure { err ->
            activeCallback = null
            val msg = if (err is SecurityException) {
                OmmeshI18n.t("connect.error.blePermission")
            } else {
                err.message ?: OmmeshI18n.t("connect.error.linkDropped")
            }
            onError(msg)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan(context: Context) {
        val cb = activeCallback ?: return
        activeCallback = null
        val manager = context.getSystemService(BluetoothManager::class.java)
        runCatching { manager?.adapter?.bluetoothLeScanner?.stopScan(cb) }
    }
}

/** One accepted HIGH request per active period on the same GATT. */
internal class BlePriorityGate<G : Any>(
    private val restartIdleTimer: (Long) -> Boolean,
    private val requestHigh: (G) -> Boolean,
    private val requestBalanced: (G) -> Unit
) {
    private var boosted: G? = null

    fun activity(gatt: G) {
        // Even a coalesced request must postpone the return to BALANCED.
        if (!restartIdleTimer(BleTransport.PRIORITY_IDLE_MS)) {
            if (boosted === gatt) idle(gatt)
            return
        }
        if (boosted !== gatt) boosted = if (requestHigh(gatt)) gatt else null
    }

    fun idle(gatt: G) {
        reset()
        requestBalanced(gatt)
    }

    fun reset() { boosted = null }
}

/**
 * Direct Android BLE GATT client for MeshCore Nordic UART Service.
 *
 * Includes:
 * - Explicit bonding (`createBond`) before CCCD subscribe and on auth/encryption errors (40s wait).
 * - Service discovery retries and one fresh GATT before any application writes.
 * - Dynamic connection priority boost (`CONNECTION_PRIORITY_HIGH` while active, dropping to
 *   `CONNECTION_PRIORITY_BALANCED` after 15s idle).
 * - Live Bluetooth adapter state observation and typed localized errors.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val context: Context,
    private val address: String,
    private val deviceName: String,
    private val onError: ((Throwable) -> Unit)? = null
) : RadioTransport {
    override val label: String = "BLE $deviceName"

    override var lastError: Throwable? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var onConnectedCb: (() -> Unit)? = null
    private var onFrameCb: ((ByteArray) -> Unit)? = null
    private var onClosedCb: ((String?) -> Unit)? = null

    private var closed = false
    private var ready = false
    private val hello = BleHelloGate<BluetoothGatt, BluetoothGattDescriptor>()
    private var discoveryStarted = false
    private var discoverRetries = 0
    private var remakingGatt = false
    private var reopenRunnable: Runnable? = null
    private var writeRetries = 0

    private var bondingAttempted = false
    private var bondingInProgress = false
    private var bondReceiver: BroadcastReceiver? = null
    private var unregisterAdapterReceiver: (() -> Unit)? = null
    private var releaseConnectPermit: (() -> Unit)? = null

    private val mtuTimeout = object : Runnable {
        override fun run() {
            val g = gatt ?: return
            if (closed || ready || discoveryStarted) return
            // A PIN prompt currently shown by Android can pause MTU exchange; keep waiting while bonding.
            if (runCatching { g.device.bondState }.getOrNull() == BluetoothDevice.BOND_BONDING) {
                main.postDelayed(this, MTU_TIMEOUT_MS)
                return
            }
            retryOrFailHandshake(mtuFailure())
        }
    }

    private val requestLinkMtu = Runnable {
        val g = gatt ?: return@Runnable
        if (closed || ready || discoveryStarted) return@Runnable
        // Give encryption a chance to settle. Do not start a parallel priority update.
        // A false return can still be followed by the shared ACL's callback.
        val accepted = try {
            g.requestMtu(512)
        } catch (se: SecurityException) {
            failWith(BleConnectPermissionException(se))
            return@Runnable
        }
        main.removeCallbacks(mtuTimeout)
        main.postDelayed(mtuTimeout, if (accepted) MTU_TIMEOUT_MS else BleHelloGate.LATE_MTU_MS)
    }

    private val rediscoverRunnable = Runnable {
        val g = gatt ?: return@Runnable
        if (!closed && !ready) {
            startServiceDiscovery(g)
        }
    }

    private val subscribeTimeout = object : Runnable {
        override fun run() {
            val g = gatt ?: return
            if (closed || ready) return
            // A PIN prompt currently shown by Android pauses CCCD write; keep waiting while bonding.
            if (runCatching { g.device.bondState }.getOrNull() == BluetoothDevice.BOND_BONDING) {
                main.postDelayed(this, SUBSCRIBE_TIMEOUT_MS)
                return
            }
            retryOrFailHandshake()
        }
    }

    private var bondTimeoutRunnable: Runnable? = null
    private var bondPollRunnable: Runnable? = null

    private val easePriorityRunnable: Runnable = Runnable {
        if (!closed) gatt?.let { priority.idle(it) }
    }
    private val priority = BlePriorityGate<BluetoothGatt>(
        restartIdleTimer = { delay ->
            main.removeCallbacks(easePriorityRunnable)
            main.postDelayed(easePriorityRunnable, delay)
        },
        requestHigh = { g ->
            runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }.getOrDefault(false)
        },
        requestBalanced = { g ->
            runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) }
        }
    )

    private val retryWrite = Runnable { pumpWrites() }
    // A missing GATT callback leaves Android's single-write slot indeterminate.
    // Tear down the old link; never replay a possibly-applied command.
    private val writeTimeout = Runnable {
        if (!closed && writing != null) {
            failWith(TransportTimeoutException(OmmeshI18n.t(
                "connect.error.noAnswer", "what" to deviceName, "seconds" to WRITE_TIMEOUT_MS / 1000L
            )))
        }
    }

    private data class PendingWrite(val data: ByteArray, val cb: (Boolean, String?) -> Unit)
    private val writeQueue = ArrayDeque<PendingWrite>()
    private var writing: PendingWrite? = null

    override fun start(
        onConnected: () -> Unit,
        onFrame: (ByteArray) -> Unit,
        onClosed: (String?) -> Unit
    ) {
        onConnectedCb = onConnected
        onFrameCb = onFrame
        onClosedCb = onClosed
        lastError = null
        if (!mayConnectBle(context)) {
            failWith(BleConnectPermissionException())
            return
        }

        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            val err = BluetoothOffException(OmmeshI18n.t("connect.error.bluetoothOff"))
            lastError = err
            onError?.invoke(err)
            onClosed(err.message)
            return
        }
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
        if (device == null) {
            val err = TransportException(OmmeshI18n.t("connect.error.noGatt"))
            lastError = err
            onError?.invoke(err)
            onClosed(err.message)
            return
        }

        unregisterAdapterReceiver = BleScanner.registerBluetoothStateReceiver(context) { enabled ->
            if (!enabled) {
                main.post {
                    if (!closed) {
                        failWith(BluetoothOffException(OmmeshI18n.t("connect.error.bluetoothOff")))
                    }
                }
            }
        }

        releaseConnectPermit = BleConnectQueue.shared.enqueue {
            if (!closed) {
                connectGattInternal(device)
            } else {
                releaseConnectPermit?.invoke()
                releaseConnectPermit = null
            }
        }
    }

    private fun connectGattInternal(device: BluetoothDevice) {
        try {
            val next = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (next == null) {
                failWith(TransportException(OmmeshI18n.t("connect.error.noGatt")))
                return
            }
            gatt = next
            hello.reset(next)
        } catch (se: SecurityException) {
            failWith(BleConnectPermissionException(se))
        } catch (t: Throwable) {
            failWith(TransportException(t.message ?: OmmeshI18n.t("connect.error.linkDropped"), t))
        }
    }

    override fun writeFrame(frame: ByteArray, onResult: (ok: Boolean, error: String?) -> Unit) {
        main.post {
            if (closed || !ready) {
                onResult(false, OmmeshI18n.t("common.error.notConnected"))
                return@post
            }
            quickenPriority(gatt)
            writeQueue.add(PendingWrite(frame, onResult))
            pumpWrites()
        }
    }

    override fun close() {
        main.post {
            if (closed) return@post
            closed = true
            ready = false
            clearTimersAndReceivers()
            releaseConnectPermit?.invoke()
            releaseConnectPermit = null
            failPendingWrites(OmmeshI18n.t("connect.error.connectionClosed"))
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            gatt = null
        }
    }

    private fun quickenPriority(g: BluetoothGatt?) {
        if (!closed && g != null && g === gatt) priority.activity(g)
    }

    private fun isAuthOrEncryptionError(status: Int): Boolean =
        status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
            status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION ||
            status == GATT_AUTH_FAIL

    private fun cleanupBonding() {
        bondingInProgress = false
        bondTimeoutRunnable?.let { main.removeCallbacks(it) }
        bondTimeoutRunnable = null
        bondPollRunnable?.let { main.removeCallbacks(it) }
        bondPollRunnable = null
        val r = bondReceiver
        bondReceiver = null
        if (r != null) {
            runCatching { context.applicationContext.unregisterReceiver(r) }
        }
    }

    private fun startBonding(g: BluetoothGatt, onBonded: () -> Unit) {
        if (closed) return
        if (bondingInProgress) return
        if (bondingAttempted) {
            failWith(
                NeedsPairingException(
                    OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                    deviceName
                )
            )
            return
        }
        val device = g.device
        val currentState = runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
        if (currentState == BluetoothDevice.BOND_BONDED) {
            onBonded()
            return
        }

        bondingAttempted = true
        bondingInProgress = true

        val timeout = Runnable {
            if (!bondingInProgress || closed) return@Runnable
            cleanupBonding()
            // Re-check actual system bondState before giving up, in case a ROM dropped the broadcast.
            if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                onBonded()
                return@Runnable
            }
            failWith(
                NeedsPairingException(
                    OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                    deviceName
                )
            )
        }
        bondTimeoutRunnable = timeout
        main.postDelayed(timeout, PAIR_TIMEOUT_MS)

        val poll = object : Runnable {
            override fun run() {
                if (!bondingInProgress || closed) return
                if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                    cleanupBonding()
                    onBonded()
                    return
                }
                main.postDelayed(this, BOND_POLL_MS)
            }
        }
        bondPollRunnable = poll

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val extraDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (extraDevice?.address?.equals(address, ignoreCase = true) != true) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                main.post {
                    if (!bondingInProgress || closed) return@post
                    when (state) {
                        BluetoothDevice.BOND_BONDED -> {
                            cleanupBonding()
                            onBonded()
                        }
                        BluetoothDevice.BOND_NONE -> {
                            if (prev == BluetoothDevice.BOND_BONDING || prev == BluetoothDevice.BOND_BONDED) {
                                cleanupBonding()
                                failWith(
                                    NeedsPairingException(
                                        OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                                        deviceName
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        bondReceiver = receiver
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        val appCtx = context.applicationContext
        runCatching {
            BleScanner.registerBluetoothReceiver(appCtx, receiver, filter)
        }

        // Bonding could have completed in the window between the initial check and registerReceiver.
        if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
            cleanupBonding()
            onBonded()
            return
        }
        main.postDelayed(poll, BOND_POLL_MS)

        if (currentState == BluetoothDevice.BOND_NONE) {
            val started = runCatching { device.createBond() }.getOrDefault(false)
            if (!started) {
                if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                    cleanupBonding()
                    onBonded()
                    return
                }
                cleanupBonding()
                failWith(
                    NeedsPairingException(
                        OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                        deviceName
                    )
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun subscribeToTx(g: BluetoothGatt, tx: BluetoothGattCharacteristic) {
        if (closed || g !== gatt) return
        val cccd = tx.getDescriptor(BleScanner.CCCD)
        if (cccd == null) {
            retryOrFailHandshake("NUS TX CCCD")
            return
        }
        val localEnabled = try {
            g.setCharacteristicNotification(tx, true)
        } catch (se: SecurityException) {
            failWith(BleConnectPermissionException(se))
            return
        }
        if (!hello.expectCccd(g, cccd, localEnabled)) {
            retryOrFailHandshake("NUS TX CCCD")
            return
        }
        main.removeCallbacks(subscribeTimeout)
        main.postDelayed(subscribeTimeout, SUBSCRIBE_TIMEOUT_MS)
        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            } else {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(cccd)
            }
        } catch (se: SecurityException) {
            main.removeCallbacks(subscribeTimeout)
            failWith(BleConnectPermissionException(se))
            return
        }
        if (!started) {
            main.removeCallbacks(subscribeTimeout)
            retryOrFailHandshake("NUS TX CCCD write")
        }
    }

    private fun mtuFailure(): String {
        val detail = hello.rejection ?: "MTU=${hello.mtu ?: "?"}"
        return "BLE $detail, min=${BleHelloGate.MIN_MTU}"
    }

    private fun writeMtuFailure(g: BluetoothGatt, frameSize: Int): String =
        if (hello.canStart(g)) {
            val negotiated = hello.mtu ?: 0
            "BLE MTU=$negotiated, maxFrame=${(negotiated - 3).coerceAtLeast(0)}, frame=$frameSize"
        } else {
            "${mtuFailure()}, frame=$frameSize"
        }

    private fun startServiceDiscovery(g: BluetoothGatt): Boolean =
        try {
            g.discoverServices()
        } catch (se: SecurityException) {
            failWith(BleConnectPermissionException(se))
            false
        }

    private fun discoverWhenReady(g: BluetoothGatt) {
        if (discoveryStarted || !hello.canDiscover(g)) return
        main.removeCallbacks(requestLinkMtu)
        main.removeCallbacks(mtuTimeout)
        discoveryStarted = true
        if (!startServiceDiscovery(g) && !closed) retryOrFailHandshake("GATT")
    }

    private fun failHandshake(reason: String?) {
        if (reason != null) {
            failWith(TransportException("${OmmeshI18n.t("connect.error.linkDropped")} ($reason)"))
        } else {
            failWith(
                TransportTimeoutException(
                    OmmeshI18n.t(
                        "connect.error.noAnswer",
                        "what" to deviceName,
                        "seconds" to ((SUBSCRIBE_TIMEOUT_MS * (MAX_SUBSCRIBE_RETRIES + 1)) / 1000L).toInt()
                    )
                )
            )
        }
    }

    private fun retryOrFailHandshake(reason: String? = null) {
        if (closed || ready) return
        // At most one fresh GATT for an incompatible or unconfirmed link. No command has run.
        if (hello.takeRetry()) {
            val old = gatt
            val device = old?.device
            if (device == null) {
                failHandshake(reason)
                return
            }
            remakingGatt = true
            reopenRunnable?.let { main.removeCallbacks(it) }
            reopenRunnable = null
            main.removeCallbacks(requestLinkMtu)
            main.removeCallbacks(mtuTimeout)
            main.removeCallbacks(rediscoverRunnable)
            main.removeCallbacks(subscribeTimeout)
            main.removeCallbacks(easePriorityRunnable)
            priority.reset()
            hello.reset()
            discoveryStarted = false
            discoverRetries = 0
            rxChar = null
            txChar = null
            gatt = null
            runCatching { old.disconnect() }
            runCatching { old.close() }
            val reopen = Runnable {
                reopenRunnable = null
                remakingGatt = false
                if (!closed) connectGattInternal(device)
            }
            reopenRunnable = reopen
            main.postDelayed(reopen, BleHelloGate.REOPEN_DELAY_MS)
        } else {
            failHandshake(reason)
        }
    }

    private fun markReady(g: BluetoothGatt) {
        if (closed || ready || g !== gatt) return
        if (!hello.canStart(g)) {
            retryOrFailHandshake(mtuFailure())
            return
        }
        main.removeCallbacks(subscribeTimeout)
        ready = true
        releaseConnectPermit?.invoke()
        releaseConnectPermit = null
        quickenPriority(g)
        onConnectedCb?.invoke()
        // The session and optional relay mux can consume notifications only now.
        while (!closed && ready && g === gatt) {
            val frame = hello.pollEarlyFrame(g) ?: break
            onFrameCb?.invoke(frame)
        }
    }

    private fun receiveNotification(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, frame: ByteArray) {
        if (closed || g !== gatt || characteristic.uuid != BleScanner.NUS_TX) return
        if (!ready) {
            if (!hello.holdEarlyFrame(g, frame)) retryOrFailHandshake("NUS TX before CCCD")
            return
        }
        quickenPriority(g)
        onFrameCb?.invoke(frame)
    }

    @Suppress("DEPRECATION")
    private fun pumpWrites() {
        if (writing != null || closed) return
        val next = writeQueue.poll() ?: return
        val g = gatt
        val rx = rxChar
        if (g == null || rx == null) {
            next.cb(false, OmmeshI18n.t("connect.error.noGatt"))
            pumpWrites()
            return
        }
        if (!hello.canWrite(g, next.data.size)) {
            next.cb(false, writeMtuFailure(g, next.data.size))
            main.post { pumpWrites() }
            return
        }
        quickenPriority(g)
        writing = next
        // Prefer WRITE_TYPE_DEFAULT (with response): MeshCore Nordic UART RX requires BLE encryption/bonding.
        val writeType = if ((rx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(rx, next.data, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                rx.writeType = writeType
                rx.value = next.data
                g.writeCharacteristic(rx)
            }
        } catch (se: SecurityException) {
            writing = null
            writeQueue.addFirst(next)
            failWith(BleConnectPermissionException(se))
            return
        }
        if (started) {
            main.removeCallbacks(writeTimeout)
            main.postDelayed(writeTimeout, WRITE_TIMEOUT_MS)
            writeRetries = 0
        } else if (++writeRetries < MAX_WRITE_RETRIES) {
            writing = null
            writeQueue.addFirst(next)
            main.postDelayed(retryWrite, WRITE_RETRY_MS)
        } else {
            writeRetries = 0
            writing = null
            next.cb(false, OmmeshI18n.t("common.error.refused", "reason" to "BLE write"))
            pumpWrites()
        }
    }

    private fun failPendingWrites(reason: String) {
        writing?.cb?.invoke(false, reason)
        writing = null
        while (writeQueue.isNotEmpty()) {
            writeQueue.poll()?.cb?.invoke(false, reason)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (closed || g !== gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    if (!hello.connect(g)) return@post
                    discoverRetries = 0
                    if (hello.canDiscover(g)) {
                        discoverWhenReady(g)
                    } else {
                        main.postDelayed(requestLinkMtu, BleHelloGate.MTU_SETTLE_MS)
                    }
                } else {
                    if (remakingGatt) return@post
                    val err: Throwable = if (bondingInProgress || isAuthOrEncryptionError(status)) {
                        NeedsPairingException(
                            OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                            deviceName
                        )
                    } else {
                        TransportException(OmmeshI18n.t("connect.error.linkDropped"))
                    }
                    failWith(err)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                if (closed || g !== gatt) return@post
                hello.onMtu(g, mtu, status == BluetoothGatt.GATT_SUCCESS, status)
                if (ready && !hello.canStart(g)) {
                    // No replay of outstanding writes on a changed link.
                    failWith(TransportException("${OmmeshI18n.t("connect.error.linkDropped")} (${mtuFailure()})"))
                    return@post
                }
                if (!discoveryStarted && hello.isConnected(g) && hello.rejection != null && !hello.canDiscover(g)) {
                    // Out-of-order callbacks from this ACL can still report a valid shared MTU.
                    main.removeCallbacks(mtuTimeout)
                    main.postDelayed(mtuTimeout, BleHelloGate.LATE_MTU_MS)
                }
                discoverWhenReady(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (closed || ready || g !== gatt || !discoveryStarted) return@post
                if (isAuthOrEncryptionError(status)) {
                    val bondState = runCatching { g.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
                    if (!bondingAttempted && bondState != BluetoothDevice.BOND_BONDED) {
                        startBonding(g) {
                            if (!closed && g === gatt) startServiceDiscovery(g)
                        }
                    } else {
                        failWith(
                            NeedsPairingException(
                                OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                                deviceName
                            )
                        )
                    }
                    return@post
                }
                val svc = if (status == BluetoothGatt.GATT_SUCCESS) {
                    g.getService(BleScanner.NUS_SERVICE)
                } else {
                    null
                }
                val rx = svc?.getCharacteristic(BleScanner.NUS_RX)
                val tx = svc?.getCharacteristic(BleScanner.NUS_TX)
                if (status != BluetoothGatt.GATT_SUCCESS || svc == null || rx == null || tx == null) {
                    if (++discoverRetries < MAX_DISCOVER_RETRIES) {
                        main.removeCallbacks(rediscoverRunnable)
                        main.postDelayed(rediscoverRunnable, DISCOVER_RETRY_MS)
                        return@post
                    }
                    failWith(TransportException(OmmeshI18n.t("connect.error.noGatt")))
                    return@post
                }
                discoverRetries = 0
                rxChar = rx
                txChar = tx
                if (runCatching { g.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) != BluetoothDevice.BOND_BONDED) {
                    startBonding(g) {
                        subscribeToTx(g, tx)
                    }
                } else {
                    subscribeToTx(g, tx)
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (closed || ready || g !== gatt) return@post
                if (!hello.onCccd(g, descriptor, status == BluetoothGatt.GATT_SUCCESS)) return@post
                main.removeCallbacks(subscribeTimeout)
                when {
                    status == BluetoothGatt.GATT_SUCCESS -> markReady(g)
                    isAuthOrEncryptionError(status) -> {
                        val tx = txChar
                        val bondState = runCatching { g.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
                        if (!bondingAttempted && tx != null && bondState != BluetoothDevice.BOND_BONDED) {
                            startBonding(g) { subscribeToTx(g, tx) }
                        } else {
                            failWith(
                                NeedsPairingException(
                                    OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                                    deviceName
                                )
                            )
                        }
                    }
                    else -> retryOrFailHandshake("NUS TX CCCD ($status)")
                }
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            main.post {
                if (g !== gatt) return@post
                main.removeCallbacks(writeTimeout)
                val done = writing
                writing = null
                if (done != null) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        done.cb(true, null)
                    } else if (isAuthOrEncryptionError(status)) {
                        val bondState = runCatching { g.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
                        if (!bondingAttempted && bondState != BluetoothDevice.BOND_BONDED) {
                            writeQueue.addFirst(done)
                            startBonding(g) { pumpWrites() }
                            return@post
                        }
                        val err = NeedsPairingException(
                            OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                            deviceName
                        )
                        done.cb(false, err.message)
                        failWith(err)
                        return@post
                    } else {
                        done.cb(false, OmmeshI18n.t("common.error.refused", "reason" to "BLE ($status)"))
                    }
                }
                pumpWrites()
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            val copy = value.clone()
            main.post { receiveNotification(g, characteristic, copy) }
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val bytes = characteristic.value?.clone() ?: return
                main.post { receiveNotification(g, characteristic, bytes) }
            }
        }
    }

    private fun clearTimersAndReceivers() {
        hello.reset()
        reopenRunnable?.let { main.removeCallbacks(it) }
        reopenRunnable = null
        remakingGatt = false
        main.removeCallbacks(requestLinkMtu)
        discoveryStarted = false
        priority.reset()
        main.removeCallbacks(mtuTimeout)
        main.removeCallbacks(rediscoverRunnable)
        main.removeCallbacks(subscribeTimeout)
        main.removeCallbacks(easePriorityRunnable)
        main.removeCallbacks(retryWrite)
        main.removeCallbacks(writeTimeout)
        cleanupBonding()
        unregisterAdapterReceiver?.invoke()
        unregisterAdapterReceiver = null
    }

    private fun failWith(error: Throwable) {
        if (closed) return
        lastError = error
        onError?.invoke(error)
        closeWithError(error.message ?: OmmeshI18n.t("connect.error.linkDropped"))
    }

    private fun closeWithError(msg: String) {
        closed = true
        ready = false
        clearTimersAndReceivers()
        releaseConnectPermit?.invoke()
        releaseConnectPermit = null
        failPendingWrites(msg)
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        onClosedCb?.invoke(msg)
    }

    companion object {
        // Longer than the explicit pairing window; do not time out a usable link during a PIN dialog.
        private const val WRITE_TIMEOUT_MS = 45_000L
        const val PAIR_TIMEOUT_MS = 40_000L
        const val BOND_POLL_MS = 1_000L
        const val MTU_TIMEOUT_MS = 4_000L
        const val DISCOVER_RETRY_MS = 1_000L
        const val MAX_DISCOVER_RETRIES = 5
        const val SUBSCRIBE_TIMEOUT_MS = 6_000L
        const val MAX_SUBSCRIBE_RETRIES = 1
        const val PRIORITY_IDLE_MS = 15_000L
        private const val MAX_WRITE_RETRIES = 50
        private const val WRITE_RETRY_MS = 20L
        private const val GATT_AUTH_FAIL = 137

        /**
         * Ensures [device] is bonded before subscribing/writing, waiting up to [timeoutMs] (40s).
         * Throws [NeedsPairingException] if bonding fails, is cancelled, or times out.
         */
        @SuppressLint("MissingPermission")
        suspend fun ensureBonded(
            context: Context,
            device: BluetoothDevice,
            deviceName: String = BleScanner.cleanName(runCatching { device.name }.getOrNull()) ?: "MeshCore",
            timeoutMs: Long = PAIR_TIMEOUT_MS
        ) {
            val initialState = runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
            if (initialState == BluetoothDevice.BOND_BONDED) return

            suspendCancellableCoroutine<Unit> { cont ->
                val appCtx = context.applicationContext
                val mainHandler = Handler(Looper.getMainLooper())
                val finished = AtomicBoolean(false)
                var receiver: BroadcastReceiver? = null
                lateinit var timeoutRunnable: Runnable
                lateinit var pollRunnable: Runnable

                fun finishSuccess() {
                    if (finished.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(timeoutRunnable)
                        mainHandler.removeCallbacks(pollRunnable)
                        receiver?.let { runCatching { appCtx.unregisterReceiver(it) } }
                        cont.resume(Unit)
                    }
                }

                fun finishFailure() {
                    if (finished.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(timeoutRunnable)
                        mainHandler.removeCallbacks(pollRunnable)
                        receiver?.let { runCatching { appCtx.unregisterReceiver(it) } }
                        cont.resumeWithException(
                            NeedsPairingException(
                                OmmeshI18n.t("connect.error.phonePairing", "name" to deviceName),
                                deviceName
                            )
                        )
                    }
                }

                timeoutRunnable = Runnable {
                    if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                        finishSuccess()
                    } else {
                        finishFailure()
                    }
                }

                pollRunnable = object : Runnable {
                    override fun run() {
                        if (finished.get()) return
                        if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                            finishSuccess()
                            return
                        }
                        mainHandler.postDelayed(this, BOND_POLL_MS)
                    }
                }

                receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                        val extraDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                        if (extraDevice?.address?.equals(device.address, ignoreCase = true) != true) return
                        val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                        val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                        if (state == BluetoothDevice.BOND_BONDED) {
                            finishSuccess()
                        } else if (state == BluetoothDevice.BOND_NONE &&
                            (prev == BluetoothDevice.BOND_BONDING || prev == BluetoothDevice.BOND_BONDED)
                        ) {
                            finishFailure()
                        }
                    }
                }

                val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                runCatching {
                    BleScanner.registerBluetoothReceiver(appCtx, receiver, filter)
                }
                if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                    finishSuccess()
                    return@suspendCancellableCoroutine
                }
                mainHandler.postDelayed(timeoutRunnable, timeoutMs)
                mainHandler.postDelayed(pollRunnable, BOND_POLL_MS)

                cont.invokeOnCancellation {
                    if (finished.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(timeoutRunnable)
                        mainHandler.removeCallbacks(pollRunnable)
                        receiver?.let { runCatching { appCtx.unregisterReceiver(it) } }
                    }
                }

                if (initialState == BluetoothDevice.BOND_NONE) {
                    val started = runCatching { device.createBond() }.getOrDefault(false)
                    if (!started) {
                        if (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) == BluetoothDevice.BOND_BONDED) {
                            finishSuccess()
                        } else {
                            finishFailure()
                        }
                    }
                }
            }
        }
    }
}
