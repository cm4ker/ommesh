package dev.cm4ker.meshnet.app.radio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.core.Client
import dev.cm4ker.meshnet.core.Effect
import dev.cm4ker.meshnet.core.Radio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.ArrayDeque

enum class RelayServerState {
    OFF,
    WAITING,
    CONNECTED,
    ERROR
}

/**
 * Android BLE GATT Peripheral Server + Rust [dev.cm4ker.meshnet.core.Radio] multiplexer.
 *
 * When the phone connects directly to a MeshCore BLE radio, ALL radio traffic flows through
 * this mux (matching `apps/mobile/android/app/src/main/java/dev/cm4ker/meshnet/MeshRelay.java`):
 * - `Client.PAGE` (this native Android app's [dev.cm4ker.meshnet.core.Session])
 * - `Client.COMPUTER` (a nearby Desktop or second device over Nordic UART Service `6E400001-...`)
 *
 * Keeping `Client.PAGE` attached to the mux for the entire BLE radio session ensures:
 * - Commands from Phone and Desktop are strictly serialized (zero firmware response collisions).
 * - The mux drains the radio's message queue once into persistent per-client SQLite inboxes.
 * - Toggling "Share this radio" on or off mid-session never drops or interrupts the radio link.
 * - `PEER_HELLO`, `PEER_KEEP`, `PEER_SAVED`, `PUSH_MIRROR`, and `PEER_ENTRY` (`r:` / `s:`)
 *   work seamlessly in both directions.
 */
@SuppressLint("MissingPermission")
class BleRelayServer {
    private val _state = MutableStateFlow(RelayServerState.OFF)
    val state: StateFlow<RelayServerState> = _state.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _ownerSlotId = MutableStateFlow<String?>(null)
    val ownerSlotIdFlow: StateFlow<String?> = _ownerSlotId.asStateFlow()

    private val _ownerRadioName = MutableStateFlow<String?>(null)
    val ownerRadioName: StateFlow<String?> = _ownerRadioName.asStateFlow()

    @Volatile private var ownerSlot: String? = null
    private var activeDbName: String? = null

    fun isOwnedBy(slotId: String): Boolean = ownerSlot == slotId

    fun canAttachSlot(slotId: String): Boolean = ownerSlot == null || ownerSlot == slotId

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var radioAddress: String? = null
    private var radioName: String = ""

    private var onSendToRadioCb: ((ByteArray, (Boolean, String?) -> Unit) -> Unit)? = null
    private var onPageFrameCb: ((ByteArray) -> Unit)? = null
    private var onPageWriteDoneCb: ((Long, Boolean, String?) -> Unit)? = null

    private var core: Radio? = null
    private var radioAttached = false
    private var sharingWanted = false
    private var server: BluetoothGattServer? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var published = false
    private var advertising = false

    private var computer: BluetoothDevice? = null
    private var computerMtu: Int = 23
    private val backlog = ArrayDeque<ByteArray>()
    private var notifying = false
    private var notifyTries = 0
    private val prepared = ByteArrayOutputStream()
    private val pageReceipts = RelayWriteReceipts { id, ok, why ->
        onPageWriteDoneCb?.invoke(id, ok, why)
    }
    private var unregisterAdapterReceiver: (() -> Unit)? = null

    /**
     * Attaches an active direct BLE radio link to the Rust mux so [Client.PAGE] and (when
     * [share] is enabled) [Client.COMPUTER] share one serialized command queue and per-client
     * message inboxes. Safe to call on the main thread right inside `BleTransport.onConnected`
     * so no inbound radio frame can race ahead of `radioUp()`.
     */
    fun attachRadio(
        context: Context,
        radioAddress: String,
        radioName: String,
        share: Boolean,
        onSendToRadio: (ByteArray, (Boolean, String?) -> Unit) -> Unit,
        onPageFrame: (ByteArray) -> Unit,
        onPageWriteDone: (writeId: Long, ok: Boolean, error: String?) -> Unit,
        slotId: String = DEFAULT_SLOT_ID
    ) {
        val ctx = context.applicationContext
        runOnMain {
            appContext = ctx
            val addressChanged = this.radioAddress != null && !this.radioAddress.equals(radioAddress, ignoreCase = true)
            if (addressChanged) {
                unpublish()
                dropComputerInternal(resumeAdvertising = false)
                core?.let { r ->
                    runCatching { r.detach(Client.COMPUTER) }
                    runCatching { r.detach(Client.PAGE) }
                    runCatching { r.radioDown() }
                    runCatching { r.close() }
                }
                core = null
                activeDbName = null
            } else {
                // Reconnecting to the same radio: hand back any un-saved page messages cleanly.
                core?.let { r ->
                    runCatching { r.detach(Client.PAGE) }
                }
            }
            pageReceipts.failAll("Link restarted")

            ownerSlot = slotId
            _ownerSlotId.value = slotId
            this.radioAddress = radioAddress
            if (radioName.isNotBlank()) {
                this.radioName = radioName
                _ownerRadioName.value = radioName
            }
            onSendToRadioCb = onSendToRadio
            onPageFrameCb = onPageFrame
            onPageWriteDoneCb = onPageWriteDone
            radioAttached = true
            sharingWanted = share

            ensureCore(ctx, radioAddress)
            watchAdapter(ctx)
            core?.let { r ->
                runEffects(r.attach(Client.PAGE))
                runEffects(r.radioUp())
            }

            if (share) {
                enableSharingInternal(ctx)
            } else {
                disableSharingInternal()
            }
        }
    }

    fun onRadioDownForSlot(slotId: String) {
        if (ownerSlot != slotId) return
        onRadioDown()
    }

    fun stopForSlot(slotId: String) {
        if (ownerSlot != slotId) return
        stop()
    }

    /**
     * Enables or disables GATT peripheral sharing for a computer without disturbing
     * the phone's own muxed connection to the radio.
     */
    fun setSharing(context: Context, enabled: Boolean): Boolean {
        val ctx = context.applicationContext
        if (enabled) {
            if (!hasServerPermissions(ctx)) {
                _errorMessage.value = OmmeshI18n.t("connect.error.blePermission")
                _state.value = RelayServerState.ERROR
                return false
            }
            val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) {
                _errorMessage.value = OmmeshI18n.t("connect.error.bluetoothOff")
                _state.value = RelayServerState.ERROR
                return false
            }
            if (adapter.bluetoothLeAdvertiser == null) {
                _errorMessage.value = OmmeshI18n.t("connect.error.noGatt")
                _state.value = RelayServerState.ERROR
                return false
            }
        }
        runOnMain {
            appContext = ctx
            sharingWanted = enabled
            if (!radioAttached) {
                if (!enabled) {
                    disableSharingInternal()
                }
                return@runOnMain
            }
            if (enabled) {
                enableSharingInternal(ctx)
            } else {
                disableSharingInternal()
            }
        }
        return true
    }

    fun updateRadioName(name: String, slotId: String? = null) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        runOnMain {
            if (slotId != null && ownerSlot != slotId) return@runOnMain
            radioName = clean
            _ownerRadioName.value = clean
        }
    }

    /**
     * Notifies the mux that the underlying BLE radio link temporarily dropped while auto-reconnecting.
     * Keeps the GATT server and per-client inboxes intact so the computer stays paired and resumes
     * cleanly once the radio comes back.
     */
    fun onRadioDown() {
        runOnMain {
            if (!radioAttached && core == null) return@runOnMain
            radioAttached = false
            onSendToRadioCb = null
            onPageFrameCb = null
            pageReceipts.failAll("Link dropped")
            onPageWriteDoneCb = null
            core?.let { r ->
                runEffects(r.detach(Client.PAGE))
                runEffects(r.radioDown())
            }
        }
    }

    /** Full teardown when the user explicitly disconnects or switches to a non-BLE/phone target. */
    fun stop() {
        runOnMain {
            if (!radioAttached && !sharingWanted && server == null && core == null) {
                _state.value = RelayServerState.OFF
                _errorMessage.value = null
                return@runOnMain
            }
            radioAttached = false
            sharingWanted = false
            radioAddress = null
            ownerSlot = null
            _ownerSlotId.value = null
            _ownerRadioName.value = null
            activeDbName = null
            main.removeCallbacksAndMessages(null)
            unregisterAdapterReceiver?.invoke()
            unregisterAdapterReceiver = null
            unpublish()
            dropComputerInternal(resumeAdvertising = false)
            pageReceipts.failAll("Disconnected")
            core?.let { r ->
                runCatching { r.detach(Client.COMPUTER) }
                runCatching { r.detach(Client.PAGE) }
                runCatching { r.radioDown() }
                runCatching { r.close() }
            }
            core = null
            onSendToRadioCb = null
            onPageFrameCb = null
            onPageWriteDoneCb = null
            _errorMessage.value = null
            _state.value = RelayServerState.OFF
        }
    }

    /** Feeds an inbound frame from the physical MeshCore radio into the Rust relay mux. */
    fun onRadioFrame(frame: ByteArray, stillCurrent: () -> Boolean = { true }) {
        if (frame.isEmpty()) return
        val copy = frame.clone()
        runOnMain {
            // The BLE callback can post to main immediately before this mux is attached to a
            // different transport. Recheck its source when the posted frame is delivered.
            if (!radioAttached || !stillCurrent()) return@runOnMain
            val r = core ?: return@runOnMain
            runEffects(r.fromRadio(copy))
        }
    }

    /**
     * Routes an outbound frame from the phone's [dev.cm4ker.meshnet.core.Session] through the
     * Rust mux (`Client.PAGE`). Calls `onPageWriteDone(writeId, ok, err)` once Android completes
     * the physical GATT write (or answers it locally from inbox / peer queue).
     */
    fun sendPageFrame(frame: ByteArray, writeId: Long) {
        if (frame.isEmpty()) {
            runOnMain { onPageWriteDoneCb?.invoke(writeId, false, "Empty frame") }
            return
        }
        val copy = frame.clone()
        runOnMain {
            val r = core
            if (!radioAttached || r == null) {
                onPageWriteDoneCb?.invoke(writeId, false, "Radio relay not attached")
                return@runOnMain
            }
            pageReceipts.register(writeId)
            runEffects(r.fromClient(Client.PAGE, copy, writeId))
        }
    }

    private fun enableSharingInternal(ctx: Context) {
        if (!hasServerPermissions(ctx)) {
            reportError(OmmeshI18n.t("connect.error.blePermission"))
            return
        }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            reportError(OmmeshI18n.t("connect.error.bluetoothOff"))
            return
        }
        if (adapter.bluetoothLeAdvertiser == null) {
            reportError(OmmeshI18n.t("connect.error.noGatt"))
            return
        }
        _errorMessage.value = null
        _state.value = if (computer != null) RelayServerState.CONNECTED else RelayServerState.WAITING
        if (!published) {
            publish()
        } else if (computer == null && !advertising) {
            startAdvertising()
        }
    }

    private fun disableSharingInternal() {
        unpublish()
        dropComputerInternal(resumeAdvertising = false)
        _errorMessage.value = null
        _state.value = RelayServerState.OFF
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            main.post(block)
        }
    }

    private fun ensureCore(ctx: Context, address: String? = radioAddress) {
        val wantedFile = inboxDbFileName(address)
        if (core != null && activeDbName == wantedFile) return
        core?.let { r ->
            runCatching { r.close() }
        }
        core = null
        activeDbName = wantedFile
        val dbPath = runCatching {
            File(ctx.noBackupFilesDir, wantedFile).path
        }.getOrElse { ":memory:" }
        core = runCatching {
            Radio(dbPath, ByteArray(0), ByteArray(0), emptyList())
        }.getOrElse {
            Radio(":memory:", ByteArray(0), ByteArray(0), emptyList())
        }
    }

    private fun runEffects(effects: List<Effect>) {
        pageReceipts.dispatch(effects, send = { frame, complete ->
            val send = onSendToRadioCb
            if (send == null) complete(false, "Radio relay not attached") else send(frame, complete)
        }) { effect ->
            when (effect) {
                is Effect.ToRadio, is Effect.Written -> error("write effects already handled")
                is Effect.ToClient -> {
                    when (effect.client) {
                        Client.COMPUTER -> toComputer(effect.frame)
                        Client.PAGE -> onPageFrameCb?.invoke(effect.frame)
                    }
                }
                is Effect.Wait -> {
                    val delay = effect.millis.coerceAtLeast(0L)
                    main.postDelayed({
                        val r = core ?: return@postDelayed
                        runEffects(r.timeout(effect.timer, System.currentTimeMillis()))
                    }, delay)
                }
                is Effect.Log -> {
                    Log.w(TAG, effect.line)
                }
                is Effect.Post,
                is Effect.Withdraw,
                Effect.SurveyChanged -> {
                    // Handled by native OmmeshController notifications and survey manager.
                }
            }
        }
    }

    private fun manager(): BluetoothManager? =
        appContext?.getSystemService(BluetoothManager::class.java)

    private fun poweredOn(): Boolean {
        val adapter = manager()?.adapter ?: return false
        return adapter.isEnabled
    }

    private fun advertiser(): BluetoothLeAdvertiser? =
        manager()?.adapter?.bluetoothLeAdvertiser

    private fun publish() {
        val ctx = appContext ?: return
        if (!sharingWanted) return
        if (!poweredOn()) {
            reportError(OmmeshI18n.t("connect.error.bluetoothOff"))
            return
        }
        if (published) {
            startAdvertising()
            return
        }
        val gattServer = runCatching {
            manager()?.openGattServer(ctx, serverCallback)
        }.onFailure { err ->
            val msg = if (err is SecurityException) {
                OmmeshI18n.t("connect.error.blePermission")
            } else {
                err.message ?: OmmeshI18n.t("connect.error.noGatt")
            }
            reportError(msg)
        }.getOrNull()

        if (gattServer == null) {
            if (_state.value != RelayServerState.ERROR) {
                reportError(OmmeshI18n.t("connect.error.noGatt"))
            }
            return
        }

        val rx = BluetoothGattCharacteristic(
            BleScanner.NUS_RX,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED
        )
        val tx = BluetoothGattCharacteristic(
            BleScanner.NUS_TX,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
        )
        tx.addDescriptor(
            BluetoothGattDescriptor(
                BleScanner.CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED
            )
        )
        val service = BluetoothGattService(
            BleScanner.NUS_SERVICE,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        service.addCharacteristic(rx)
        service.addCharacteristic(tx)

        server = gattServer
        txChar = tx
        published = true
        val added = runCatching { gattServer.addService(service) }.getOrDefault(false)
        if (!added) {
            published = false
            runCatching { gattServer.close() }
            server = null
            txChar = null
            reportError(OmmeshI18n.t("connect.error.noGatt"))
        }
    }

    private fun unpublish() {
        stopAdvertising()
        val srv = server
        if (srv != null) {
            val comp = computer
            if (comp != null) runCatching { srv.cancelConnection(comp) }
            runCatching { srv.close() }
        }
        server = null
        txChar = null
        published = false
    }

    private fun startAdvertising() {
        if (!sharingWanted || !published || computer != null || advertising || !poweredOn()) return
        val adv = advertiser()
        if (adv == null) {
            reportError(OmmeshI18n.t("connect.error.noGatt"))
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // The 128-bit NUS UUID fills most of the primary packet; phone name goes in scan response.
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(BleScanner.NUS_SERVICE))
            .build()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()
        advertising = true
        runCatching {
            adv.startAdvertising(settings, data, response, advertiseCallback)
        }.onFailure { err ->
            advertising = false
            val msg = if (err is SecurityException) {
                OmmeshI18n.t("connect.error.blePermission")
            } else {
                err.message ?: OmmeshI18n.t("connect.error.noGatt")
            }
            reportError(msg)
        }
    }

    private fun stopAdvertising() {
        if (!advertising) return
        advertising = false
        val adv = advertiser()
        if (adv != null && poweredOn()) {
            runCatching { adv.stopAdvertising(advertiseCallback) }
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            main.post {
                if (!sharingWanted) return@post
                _errorMessage.value = null
                _state.value = if (computer != null) RelayServerState.CONNECTED else RelayServerState.WAITING
            }
        }

        override fun onStartFailure(errorCode: Int) {
            main.post {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return@post
                Log.w(TAG, "BLE relay advertising failed: $errorCode")
                advertising = false
                if (sharingWanted) {
                    reportError(OmmeshI18n.t("common.error.refused", "reason" to "BLE advertise ($errorCode)"))
                }
            }
        }
    }

    private fun attachComputer(device: BluetoothDevice) {
        if (!sharingWanted) return
        if (computer == device) return
        Log.i(TAG, "computer subscribed: ${device.address} (radio=$radioName)")
        computer = device
        backlog.clear()
        notifying = false
        notifyTries = 0
        stopAdvertising()
        _errorMessage.value = null
        _state.value = RelayServerState.CONNECTED
        core?.let { r -> runEffects(r.attach(Client.COMPUTER)) }
    }

    private fun dropComputerInternal(resumeAdvertising: Boolean) {
        if (computer == null) return
        computer = null
        computerMtu = 23
        backlog.clear()
        notifying = false
        notifyTries = 0
        prepared.reset()
        core?.let { r -> runEffects(r.detach(Client.COMPUTER)) }
        if (sharingWanted && resumeAdvertising) {
            _state.value = RelayServerState.WAITING
            startAdvertising()
        }
    }

    private fun toComputer(frame: ByteArray) {
        if (computer == null) return
        backlog.add(frame)
        if (!notifying) sendNext()
    }

    @Suppress("DEPRECATION")
    private fun sendNext() {
        val frame = backlog.poll()
        val srv = server
        val tx = txChar
        val comp = computer
        if (frame == null || srv == null || tx == null || comp == null) {
            notifying = false
            return
        }
        if (frame.size > computerMtu - 3) {
            Log.w(TAG, "frame of ${frame.size} bytes exceeds computer MTU $computerMtu")
        }
        val queued = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                srv.notifyCharacteristicChanged(comp, tx, false, frame) == BluetoothStatusCodes.SUCCESS
            } else {
                tx.value = frame
                srv.notifyCharacteristicChanged(comp, tx, false)
            }
        }.getOrDefault(false)
        notifying = true
        if (queued) {
            notifyTries = 0
        } else if (++notifyTries < MAX_NOTIFY_TRIES) {
            backlog.addFirst(frame)
            main.postDelayed({ sendNext() }, NOTIFY_RETRY_MS)
        } else {
            Log.w(TAG, "dropping frame for computer after $MAX_NOTIFY_TRIES failed notifies")
            notifyTries = 0
            main.post { sendNext() }
        }
    }

    private fun respond(
        device: BluetoothDevice,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray?
    ) {
        val srv = server ?: return
        runCatching { srv.sendResponse(device, requestId, status, offset, value) }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            main.post {
                if (!sharingWanted) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "NUS service add failed: $status")
                    published = false
                    reportError(OmmeshI18n.t("connect.error.noGatt"))
                    return@post
                }
                startAdvertising()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            Log.i(TAG, "computer ${device.address} state=$newState status=$status")
            main.post {
                if (newState == BluetoothProfile.STATE_DISCONNECTED && device == computer) {
                    dropComputerInternal(resumeAdvertising = true)
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            main.post {
                if (device == computer || computer == null) {
                    computerMtu = mtu
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            val value = if (device == computer) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (responseNeeded) {
                respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            }
            if (descriptor.uuid != BleScanner.CCCD || descriptor.characteristic?.uuid != BleScanner.NUS_TX) {
                return
            }
            val subscribed = value != null && value.isNotEmpty() && (value[0].toInt() and 0x01) != 0
            main.post {
                if (!sharingWanted) return@post
                if (subscribed) {
                    attachComputer(device)
                } else if (device == computer) {
                    dropComputerInternal(resumeAdvertising = true)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (responseNeeded) {
                respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
            if (characteristic.uuid != BleScanner.NUS_RX || value == null) return
            val bytes = value.clone()
            main.post {
                if (!sharingWanted) return@post
                // A computer that stayed connected across an app restart writes without re-subscribing.
                if (computer == null) attachComputer(device)
                if (device != computer) return@post
                if (preparedWrite) {
                    prepared.write(bytes)
                } else if (bytes.isNotEmpty()) {
                    core?.let { r -> runEffects(r.fromClient(Client.COMPUTER, bytes, null)) }
                }
            }
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            main.post {
                val frame = prepared.toByteArray()
                prepared.reset()
                if (sharingWanted && execute && frame.isNotEmpty() && device == computer) {
                    core?.let { r -> runEffects(r.fromClient(Client.COMPUTER, frame, null)) }
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            main.post { sendNext() }
        }
    }

    private fun watchAdapter(ctx: Context) {
        unregisterAdapterReceiver?.invoke()
        unregisterAdapterReceiver = BleScanner.registerBluetoothStateReceiver(ctx) { enabled ->
            main.post {
                if (!sharingWanted) return@post
                if (!enabled) {
                    advertising = false
                    runCatching { server?.close() }
                    server = null
                    txChar = null
                    published = false
                    dropComputerInternal(resumeAdvertising = false)
                    reportError(OmmeshI18n.t("connect.error.bluetoothOff"))
                } else {
                    _errorMessage.value = null
                    _state.value = RelayServerState.WAITING
                    publish()
                }
            }
        }
    }

    private fun reportError(message: String) {
        _errorMessage.value = message
        _state.value = RelayServerState.ERROR
    }

    companion object {
        private const val TAG = "BleRelayServer"
        private const val DATABASE_FILE = "relay_inboxes.db"
        const val DEFAULT_SLOT_ID = "default"
        private val UNSAFE_DB_CHARS = Regex("[^a-z0-9_-]")

        internal fun inboxDbFileName(radioAddress: String?): String {
            val clean = radioAddress?.trim()?.lowercase()?.let { UNSAFE_DB_CHARS.replace(it, "_") }?.trim('_')
            return if (clean.isNullOrEmpty()) DATABASE_FILE else "relay_inboxes_$clean.db"
        }
        private const val MAX_NOTIFY_TRIES = 50
        private const val NOTIFY_RETRY_MS = 20L
        const val PEER_CODE = 0xF1
        const val PEER_ENTRY = 0x01

        val shared: BleRelayServer by lazy { BleRelayServer() }

        /** Checks whether Android 12+ BLE peripheral advertising & connection permissions are granted. */
        fun hasServerPermissions(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            val adv = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED
            val conn = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            return adv && conn
        }

        /**
         * Whether this Android device can act as a BLE GATT peripheral to share its radio.
         * Matches `MeshRelay.java` (does not over-filter on `isMultipleAdvertisementSupported`,
         * which can false-negative on some Android 10–11 handsets).
         */
        fun isAdvertisingSupported(context: Context): Boolean {
            val adapter: BluetoothAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: return false
            if (!adapter.isEnabled) return true
            return adapter.bluetoothLeAdvertiser != null
        }

        /** Builds a wire `PEER_ENTRY` frame (`[0xF1, 0x01, keyLen, key..., value...]`). */
        fun buildPeerEntryFrame(key: String, value: ByteArray): ByteArray? {
            val keyBytes = key.toByteArray(Charsets.UTF_8)
            if (keyBytes.isEmpty() || keyBytes.size > 255) return null
            val out = ByteArray(3 + keyBytes.size + value.size)
            out[0] = PEER_CODE.toByte()
            out[1] = PEER_ENTRY.toByte()
            out[2] = keyBytes.size.toByte()
            keyBytes.copyInto(out, 3)
            value.copyInto(out, 3 + keyBytes.size)
            return out
        }
    }
}
