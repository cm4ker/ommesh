package dev.cm4ker.meshnet.app.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import dev.cm4ker.meshnet.app.model.ConnectStage
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.PeerDataSendOptions
import dev.cm4ker.meshnet.app.model.PeerDataSendOutcome
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.radio.BleDeviceInfo
import dev.cm4ker.meshnet.app.radio.BleScanner
import dev.cm4ker.meshnet.app.service.DirectShareManager
import dev.cm4ker.meshnet.app.service.MeshRelayService
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class RadioSlotSummary(
    val slotId: String,
    val radioKey: String?,
    val name: String,
    val transportLabel: String?,
    val freqLabel: String?,
    val online: Boolean,
    val reconnecting: Boolean,
    val connecting: Boolean,
    val dropped: Boolean,
    val batteryMv: Int?,
    val unread: Int,
    val hasUnreadReactions: Boolean,
    val isActive: Boolean,
    val isDemo: Boolean,
    val bleAddress: String?,
    val tcpId: String?
)

data class MultiRadioToast(
    val seq: Int,
    val text: String
)

data class ScopedPeerDataPacket(
    val radioKey: String,
    val packet: PeerDataPacket,
    val snapshot: SessionSnapshot
)

data class ScopedPeerDataDelivery(
    val radioKey: String,
    val delivery: PeerDataDelivery
)

/**
 * Coordinates up to [MAX_RADIOS] concurrent [OmmeshController] slots in a single process.
 *
 * Each radio slot keeps its own Rust [dev.cm4ker.meshnet.core.Session] pinned to
 * `<filesDir>/radios/<radioKey>.db`, its own transport, and its own worker thread.
 * The manager guarantees that at most one open Session ever touches a given `<radioKey>.db`,
 * aggregates the single [MeshRelayService] foreground notification, routes notification taps
 * to the originating radio, and persists active multi-radio sets across app restarts.
 */
class RadioSessionManager(private val appContext: Context) : MultiRadioHost {
    companion object {
        const val MAX_RADIOS = 4
        const val PREF_ACTIVE_RADIOS_JSON = "active_radios_json"
        const val PREF_ACTIVE_SLOT_RADIO_KEY = "active_slot_radio_key"
        private const val PRIMARY_SLOT_ID = "slot-1"
        private const val STARTUP_STAGGER_MS = 450L
        private const val MAX_LOGS = 400
        private const val LOG_FILE_NAME = "ommesh_log.txt"
        private const val LOG_FLUSH_DEBOUNCE_MS = 500L

        internal fun parseSavedRadiosJson(raw: String?): List<SavedRadioTarget> {
            if (raw.isNullOrBlank()) return emptyList()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val seen = HashSet<String>()
            val out = ArrayList<SavedRadioTarget>(arr.length())
            for (i in 0 until arr.length()) {
                val item = SavedRadioTarget.fromJsonObject(arr.optJSONObject(i)) ?: continue
                if (item.kind == "demo" || item.kind == "demo_phone") continue
                if (seen.add(item.transportKey())) {
                    out.add(item)
                }
            }
            return out.take(MAX_RADIOS)
        }

        internal fun serializeSavedRadiosJson(targets: List<SavedRadioTarget>): String {
            val arr = JSONArray()
            val seen = HashSet<String>()
            for (t in targets) {
                if (t.kind == "demo" || t.kind == "demo_phone") continue
                if (seen.add(t.transportKey())) {
                    arr.put(t.toJsonObject())
                }
            }
            return arr.toString()
        }
    }

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val slotSeq = AtomicInteger(1)
    private val toastSeq = AtomicInteger(0)
    private val logSeq = AtomicLong(1L)
    private val appPrefs by lazy {
        appContext.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val logFile = File(appContext.filesDir, LOG_FILE_NAME)
    private var logFlushRunnable: Runnable? = null
    private var directShareRunnable: Runnable? = null
    private var bleScanStopRunnable: Runnable? = null

    private val slotsMap = LinkedHashMap<String, OmmeshController>()
    private val slotJobs = HashMap<String, List<Job>>()
    private var addSlotJob: Job? = null

    private val _activeSlotId = MutableStateFlow(PRIMARY_SLOT_ID)
    val activeSlotId: StateFlow<String> = _activeSlotId.asStateFlow()

    private val _slotSummaries = MutableStateFlow<List<RadioSlotSummary>>(emptyList())
    val slotSummaries: StateFlow<List<RadioSlotSummary>> = _slotSummaries.asStateFlow()

    private val _addSlot = MutableStateFlow<OmmeshController?>(null)
    val addSlot: StateFlow<OmmeshController?> = _addSlot.asStateFlow()

    private val _toast = MutableStateFlow<MultiRadioToast?>(null)
    val toast: StateFlow<MultiRadioToast?> = _toast.asStateFlow()

    private val _bleDevices = MutableStateFlow<List<BleDeviceInfo>>(emptyList())
    val bleDevices: StateFlow<List<BleDeviceInfo>> = _bleDevices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _bleError = MutableStateFlow<String?>(null)
    val bleError: StateFlow<String?> = _bleError.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _scopedPeerPackets = MutableSharedFlow<ScopedPeerDataPacket>(extraBufferCapacity = 64)
    val scopedPeerPackets: SharedFlow<ScopedPeerDataPacket> = _scopedPeerPackets.asSharedFlow()

    private val _scopedPeerDeliveries = MutableSharedFlow<ScopedPeerDataDelivery>(extraBufferCapacity = 64)
    val scopedPeerDeliveries: SharedFlow<ScopedPeerDataDelivery> = _scopedPeerDeliveries.asSharedFlow()

    private val primarySlot: OmmeshController = OmmeshController(
        appContext = appContext,
        slotId = PRIMARY_SLOT_ID,
        multiHost = this,
        useEphemeralInitialDb = false,
        deferSessionStart = true
    )

    private val _activeController = MutableStateFlow(primarySlot)
    val activeController: StateFlow<OmmeshController> = _activeController.asStateFlow()

    init {
        loadPersistedLogs()
        synchronized(lock) {
            slotsMap[primarySlot.slotId] = primarySlot
        }
        observeSlot(primarySlot)
        primarySlot.startSession()
        primarySlot.setSlotDisplayed(true)
        refreshSummaries()
    }

    /** Primary/active controller accessor for legacy single-controller call sites. */
    val currentController: OmmeshController get() = _activeController.value

    private fun nextSlotId(): String = "slot-${slotSeq.incrementAndGet()}"

    private fun emitToast(text: String) {
        _toast.value = MultiRadioToast(toastSeq.incrementAndGet(), text)
    }

    fun consumeToast(seq: Int) {
        val cur = _toast.value
        if (cur != null && cur.seq == seq) _toast.value = null
    }

    private fun observeSlot(slot: OmmeshController) {
        val jobs = ArrayList<Job>(3)
        jobs.add(
            scope.launch {
                combine(
                    slot.snapshot,
                    slot.linkState,
                    slot.connecting,
                    slot.connectStage,
                    slot.transportLabel
                ) { _, _, _, _, _ -> Unit }.collect {
                    refreshSummaries()
                }
            }
        )
        jobs.add(
            scope.launch {
                slot.peerDataPackets.collect { pkt ->
                    val snap = slot.snapshot.value
                    val rk = snap.selfInfo?.publicKey?.lowercase(Locale.ROOT).orEmpty()
                    if (rk.isNotEmpty()) {
                        _scopedPeerPackets.tryEmit(ScopedPeerDataPacket(rk, pkt, snap))
                    }
                }
            }
        )
        jobs.add(
            scope.launch {
                slot.peerDataDeliveries.collect { del ->
                    val rk = slot.snapshot.value.selfInfo?.publicKey?.lowercase(Locale.ROOT).orEmpty()
                    if (rk.isNotEmpty()) {
                        _scopedPeerDeliveries.tryEmit(ScopedPeerDataDelivery(rk, del))
                    }
                }
            }
        )
        synchronized(lock) {
            slotJobs[slot.slotId]?.forEach { it.cancel() }
            slotJobs[slot.slotId] = jobs
        }
    }

    private fun cancelSlotJobs(slotId: String) {
        val old = synchronized(lock) { slotJobs.remove(slotId) }
        old?.forEach { it.cancel() }
    }

    private fun buildSummary(slot: OmmeshController, activeId: String): RadioSlotSummary {
        val snap = slot.snapshot.value
        val link = slot.linkState.value
        val stage = slot.connectStage.value
        val self = snap.selfInfo
        val target = slot.currentSavedTarget()
        val name = self?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: slot.activeTargetLabel.value?.trim()?.takeIf { it.isNotEmpty() }
            ?: slot.transportLabel.value?.removePrefix("BLE ")?.trim()?.takeIf { it.isNotEmpty() }
            ?: OmmeshI18n.t("connect.rail.theRadio")
        val freqLabel = self?.let { s ->
            val mhz = s.frequencyKhz / 1000.0
            if (mhz > 0.0) OmmeshI18n.t("common.megahertz", "value" to String.format(Locale.US, "%.3f", mhz))
            else DomainHelpers.presetLabel(s.frequencyKhz, s.bandwidthHz, s.spreadingFactor, s.codingRate)
        }
        val tcpId = if (target?.kind == "tcp" && !target.host.isNullOrBlank()) {
            AppSettingsStore.formatTcpAddress(target.host, target.port)
        } else null
        return RadioSlotSummary(
            slotId = slot.slotId,
            radioKey = slot.currentRadioKey(),
            name = name,
            transportLabel = slot.transportLabel.value ?: target?.let {
                when (it.kind) {
                    "ble" -> "BLE"
                    "tcp" -> tcpId
                    else -> "Demo"
                }
            },
            freqLabel = freqLabel,
            online = snap.status == SessionStatus.READY,
            reconnecting = link.reconnecting,
            connecting = slot.connecting.value || stage.isInProgress || snap.status == SessionStatus.CONNECTING,
            dropped = link.dropped,
            batteryMv = snap.battery?.batteryMv?.takeIf { it > 0 },
            unread = snap.totalUnread,
            hasUnreadReactions = snap.unreadReactionCounts.values.sum() > 0 || snap.unreadReactions.isNotEmpty(),
            isActive = slot.slotId == activeId,
            isDemo = slot.isDemoSlot(),
            bleAddress = if (target?.kind == "ble") target.address else null,
            tcpId = tcpId
        )
    }

    private fun refreshSummaries() {
        val activeId = _activeSlotId.value
        val list = synchronized(lock) {
            slotsMap.values.filter { it.isActiveOrConnecting() || slotsMap.size == 1 }
                .map { buildSummary(it, activeId) }
        }
        _slotSummaries.value = list
    }

    fun connectedSlotCount(): Int = synchronized(lock) {
        slotsMap.values.count { it.isActiveOrConnecting() }
    }

    fun connectedBleAddresses(): Set<String> = synchronized(lock) {
        slotsMap.values
            .filter { it.isActiveOrConnecting() }
            .mapNotNull { it.currentSavedTarget()?.takeIf { t -> t.kind == "ble" }?.address?.trim()?.uppercase(Locale.ROOT) }
            .toSet()
    }

    fun connectedTcpIds(): Set<String> = synchronized(lock) {
        slotsMap.values
            .filter { it.isActiveOrConnecting() }
            .mapNotNull { t ->
                val saved = t.currentSavedTarget()
                if (saved?.kind == "tcp" && !saved.host.isNullOrBlank()) {
                    AppSettingsStore.formatTcpAddress(saved.host, saved.port).lowercase(Locale.ROOT)
                } else null
            }
            .toSet()
    }

    fun slotForRadioKey(radioKey: String?): OmmeshController? {
        val norm = radioKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (norm.isEmpty()) return null
        return synchronized(lock) {
            slotsMap.values.firstOrNull { slot ->
                slot.currentRadioKey()?.equals(norm, ignoreCase = true) == true
            }
        }
    }

    fun allSlots(): List<OmmeshController> = synchronized(lock) { slotsMap.values.toList() }

    /** Switches the displayed radio in the UI without interrupting background connections. */
    fun selectSlot(slotId: String): Boolean {
        val (prev, next) = synchronized(lock) {
            val target = slotsMap[slotId] ?: return false
            val current = _activeController.value
            if (current.slotId == target.slotId) return true
            current to target
        }
        prev.setSlotDisplayed(false)
        _activeSlotId.value = next.slotId
        _activeController.value = next
        next.setSlotDisplayed(true)
        next.currentRadioKey()?.let { key ->
            appPrefs.edit().putString(PREF_ACTIVE_SLOT_RADIO_KEY, key).apply()
        }
        refreshSummaries()
        return true
    }

    /** Switches to the connected slot owning [radioKey], returning true if found. */
    fun selectRadioByKey(radioKey: String?): Boolean {
        val slot = slotForRadioKey(radioKey) ?: return false
        return selectSlot(slot.slotId)
    }

    /** Cycles to the next connected radio (prefers one with unread messages when available). */
    fun switchToNextSlot(): Boolean {
        val list = synchronized(lock) {
            slotsMap.values.filter { it.isActiveOrConnecting() }
        }
        if (list.size < 2) return false
        val activeId = _activeSlotId.value
        val withUnread = list.firstOrNull { it.slotId != activeId && it.snapshot.value.totalUnread > 0 }
        val target = withUnread ?: run {
            val idx = list.indexOfFirst { it.slotId == activeId }
            list[(idx + 1) % list.size]
        }
        return selectSlot(target.slotId)
    }

    // ---- Add-another-radio workflow ----

    fun startAddRadio(): Boolean {
        if (connectedSlotCount() >= MAX_RADIOS) {
            emitToast(OmmeshI18n.t("connect.multi.limitReached", "max" to MAX_RADIOS))
            return false
        }
        val existing = _addSlot.value
        if (existing != null) return true

        val candidate = OmmeshController(
            appContext = appContext,
            slotId = nextSlotId(),
            multiHost = this,
            useEphemeralInitialDb = true
        )
        _addSlot.value = candidate
        addSlotJob?.cancel()
        addSlotJob = scope.launch {
            combine(candidate.snapshot, candidate.connectStage) { snap, stage ->
                snap.status == SessionStatus.READY || stage == ConnectStage.READY
            }.collect { ready ->
                if (ready) {
                    promoteAddSlot(candidate)
                }
            }
        }
        return true
    }

    private fun promoteAddSlot(candidate: OmmeshController) {
        var promoted = false
        var prevActive: OmmeshController? = null
        synchronized(lock) {
            if (_addSlot.value !== candidate) return
            addSlotJob?.cancel()
            addSlotJob = null
            _addSlot.value = null
            prevActive = _activeController.value
            slotsMap[candidate.slotId] = candidate
            promoted = true
        }
        if (!promoted) return
        observeSlot(candidate)
        prevActive?.setSlotDisplayed(false)
        _activeSlotId.value = candidate.slotId
        _activeController.value = candidate
        candidate.setSlotDisplayed(true)
        persistActiveRadios()
        refreshSummaries()
        syncRelayService()
    }

    fun cancelAddRadio() {
        val candidate = synchronized(lock) {
            addSlotJob?.cancel()
            addSlotJob = null
            val c = _addSlot.value
            _addSlot.value = null
            c
        }
        if (candidate != null) {
            scope.launch(Dispatchers.IO) { candidate.shutdown() }
        }
        syncRelayService()
    }

    fun connectBleInAddMode(device: BleDeviceInfo) {
        stopBleScan()
        val existing = synchronized(lock) {
            slotsMap.values.firstOrNull { it.isActiveOrConnecting() && it.matchesBleAddress(device.address) }
        }
        if (existing != null) {
            cancelAddRadio()
            selectSlot(existing.slotId)
            emitToast(OmmeshI18n.t("connect.multi.alreadyConnected", "name" to existing.currentRadioNotificationLabel()))
            return
        }
        val candidate = _addSlot.value ?: run {
            if (!startAddRadio()) return
            _addSlot.value ?: return
        }
        candidate.connectBle(device)
    }

    fun connectTcpInAddMode(host: String, port: Int) {
        stopBleScan()
        val existing = synchronized(lock) {
            slotsMap.values.firstOrNull { it.isActiveOrConnecting() && it.matchesTcp(host, port) }
        }
        if (existing != null) {
            cancelAddRadio()
            selectSlot(existing.slotId)
            emitToast(OmmeshI18n.t("connect.multi.alreadyConnected", "name" to existing.currentRadioNotificationLabel()))
            return
        }
        val candidate = _addSlot.value ?: run {
            if (!startAddRadio()) return
            _addSlot.value ?: return
        }
        candidate.connectTcp(host, port)
    }

    fun connectDemoInAddMode(throughPhone: Boolean = false) {
        stopBleScan()
        val existing = synchronized(lock) {
            slotsMap.values.firstOrNull { it.isActiveOrConnecting() && it.isDemoSlot() }
        }
        if (existing != null) {
            cancelAddRadio()
            selectSlot(existing.slotId)
            emitToast(OmmeshI18n.t("connect.multi.alreadyConnected", "name" to existing.currentRadioNotificationLabel()))
            return
        }
        val candidate = _addSlot.value ?: run {
            if (!startAddRadio()) return
            _addSlot.value ?: return
        }
        candidate.connectDemo(throughPhone)
    }

    // ---- Disconnect ----

    fun disconnectSlot(slotId: String, reason: String? = null) {
        var toShutdown: OmmeshController? = null
        var singleToDisconnect: OmmeshController? = null
        var nextActive: OmmeshController? = null

        synchronized(lock) {
            val target = slotsMap[slotId] ?: return
            if (slotsMap.size <= 1) {
                singleToDisconnect = target
            } else {
                slotsMap.remove(slotId)
                toShutdown = target
                if (_activeSlotId.value == slotId) {
                    nextActive = slotsMap.values.firstOrNull()
                }
            }
        }

        if (singleToDisconnect != null) {
            singleToDisconnect!!.disconnect(reason)
            clearSavedActiveRadios()
            refreshSummaries()
            syncRelayService()
            return
        }

        cancelSlotJobs(slotId)
        nextActive?.let { next ->
            _activeSlotId.value = next.slotId
            _activeController.value = next
            next.setSlotDisplayed(true)
        }
        toShutdown?.let { doomed ->
            scope.launch(Dispatchers.IO) { doomed.shutdown() }
        }
        persistActiveRadios()
        refreshSummaries()
        syncRelayService()
        onDirectShareDirty()
    }

    fun disconnectActive(reason: String? = null) {
        disconnectSlot(_activeSlotId.value, reason)
    }

    fun disconnectAll() {
        cancelAddRadio()
        val toShutdown = ArrayList<OmmeshController>()
        var kept: OmmeshController? = null
        synchronized(lock) {
            val all = slotsMap.values.toList()
            kept = all.firstOrNull()
            for (slot in all.drop(1)) {
                slotsMap.remove(slot.slotId)
                toShutdown.add(slot)
            }
        }
        for (slot in toShutdown) {
            cancelSlotJobs(slot.slotId)
            scope.launch(Dispatchers.IO) { slot.shutdown() }
        }
        kept?.let { first ->
            _activeSlotId.value = first.slotId
            _activeController.value = first
            first.setSlotDisplayed(true)
            first.disconnect(null)
        }
        clearSavedActiveRadios()
        refreshSummaries()
        MeshRelayService.stop(appContext)
    }

    // ---- Startup restore ----

    fun restoreSavedRadiosOnStartup(): Boolean {
        if (!AppSettingsStore.currentOrLoad(appContext).autoConnect) return false
        val saved = parseSavedRadiosJson(appPrefs.getString(PREF_ACTIVE_RADIOS_JSON, null))
        if (saved.size <= 1) {
            return primarySlot.resumeCachedLastRadio()
        }
        if (!primarySlot.claimStartupAutoConnect()) return false

        val preferredKey = appPrefs.getString(PREF_ACTIVE_SLOT_RADIO_KEY, null)?.trim()?.lowercase(Locale.ROOT)
        val ordered = if (!preferredKey.isNullOrBlank()) {
            val preferred = saved.firstOrNull { it.radioKey?.equals(preferredKey, ignoreCase = true) == true }
            if (preferred != null) listOf(preferred) + saved.filterNot { it === preferred } else saved
        } else {
            saved
        }

        primarySlot.resumeCachedTarget(ordered.first(), startDelayMs = 0L)
        ordered.drop(1).forEachIndexed { idx, target ->
            val extra = OmmeshController(
                appContext = appContext,
                slotId = nextSlotId(),
                multiHost = this,
                useEphemeralInitialDb = true
            )
            synchronized(lock) {
                slotsMap[extra.slotId] = extra
            }
            observeSlot(extra)
            extra.setSlotDisplayed(false)
            extra.resumeCachedTarget(target, startDelayMs = (idx + 1) * STARTUP_STAGGER_MS)
        }
        refreshSummaries()
        syncRelayService()
        return true
    }

    private fun persistActiveRadios() {
        val targets = synchronized(lock) {
            slotsMap.values.mapNotNull { slot ->
                if (!slot.isActiveOrConnecting() || slot.isDemoSlot()) null
                else slot.currentSavedTarget()
            }
        }
        val activeKey = _activeController.value.currentRadioKey()
        appPrefs.edit()
            .putString(PREF_ACTIVE_RADIOS_JSON, serializeSavedRadiosJson(targets))
            .apply {
                if (!activeKey.isNullOrBlank()) putString(PREF_ACTIVE_SLOT_RADIO_KEY, activeKey)
            }
            .apply()
    }

    private fun clearSavedActiveRadios() {
        appPrefs.edit().remove(PREF_ACTIVE_RADIOS_JSON).apply()
    }

    // ---- App lifecycle & permissions ----

    fun onAppForeground() {
        for (slot in allSlots()) {
            slot.onAppForeground()
        }
        _addSlot.value?.onAppForeground()
    }

    fun onAppBackground() {
        for (slot in allSlots()) {
            slot.onAppBackground()
        }
        _addSlot.value?.onAppBackground()
        flushLogsToDiskAsync()
    }

    fun resumeAfterBlePermission() {
        for (slot in allSlots()) {
            slot.resumeAfterBlePermission()
        }
        _addSlot.value?.resumeAfterBlePermission()
    }

    // ---- Shared BLE scan ----

    fun startBleScan() {
        main.post {
            bleScanStopRunnable?.let { main.removeCallbacks(it) }
            bleScanStopRunnable = null
            _bleError.value = null
            _scanning.value = true
            val seen = LinkedHashMap<String, BleDeviceInfo>()
            for (dev in BleScanner.bondedDevices(appContext)) {
                seen[dev.address.uppercase(Locale.ROOT)] = dev
            }
            _bleDevices.value = seen.values.sortedWith(
                compareByDescending<BleDeviceInfo> { it.rssi != null }
                    .thenByDescending { it.rssi ?: Int.MIN_VALUE }
            )
            BleScanner.startScan(
                context = appContext,
                onResult = { dev ->
                    main.post {
                        seen[dev.address.uppercase(Locale.ROOT)] = dev
                        _bleDevices.value = seen.values.sortedWith(
                            compareByDescending<BleDeviceInfo> { it.rssi != null }
                                .thenByDescending { it.rssi ?: Int.MIN_VALUE }
                        )
                    }
                },
                onError = { err ->
                    main.post {
                        stopBleScan()
                        _bleError.value = err
                    }
                }
            )
            val stop = Runnable { stopBleScan() }
            bleScanStopRunnable = stop
            main.postDelayed(stop, 12_000L)
        }
    }

    fun stopBleScan() {
        main.post {
            bleScanStopRunnable?.let { main.removeCallbacks(it) }
            bleScanStopRunnable = null
            BleScanner.stopScan(appContext)
            _scanning.value = false
        }
    }

    // ---- Mini-app reply routing ----

    fun sendMiniAppReply(
        radioKey: String,
        peerPrefixHex: String,
        appId: Int,
        payload: ByteArray,
        options: PeerDataSendOptions,
        onResult: (Result<PeerDataSendOutcome>) -> Unit
    ) {
        val target = slotForRadioKey(radioKey)
        if (target == null) {
            onResult(Result.failure(IllegalStateException("Originating radio is no longer connected")))
            return
        }
        target.sendMiniAppReply(radioKey, peerPrefixHex, appId, payload, options, onResult)
    }

    // ---- Logs ----

    private fun loadPersistedLogs() {
        scope.launch(Dispatchers.IO) {
            if (!logFile.exists()) return@launch
            val restored = runCatching {
                ReconnectPolicy.parsePersistedLogs(logFile.readLines(Charsets.UTF_8), MAX_LOGS)
            }.getOrDefault(emptyList())
            if (restored.isEmpty()) return@launch
            main.post {
                val merged = (restored + _logs.value).takeLast(MAX_LOGS).mapIndexed { idx, e ->
                    e.copy(id = idx + 1L)
                }
                logSeq.set((merged.lastOrNull()?.id ?: 0L) + 1L)
                _logs.value = merged
            }
        }
    }

    private fun flushLogsToDiskAsync() {
        val snapshot = _logs.value
        scope.launch(Dispatchers.IO) {
            runCatching {
                val trimmed = if (snapshot.size > MAX_LOGS) snapshot.takeLast(MAX_LOGS) else snapshot
                val content = trimmed.joinToString("\n") { ReconnectPolicy.serializeLogEntry(it) }
                val tmp = File(logFile.parentFile, "$LOG_FILE_NAME.tmp")
                tmp.writeText(content, Charsets.UTF_8)
                if (!tmp.renameTo(logFile)) {
                    logFile.writeText(content, Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    fun clearLogs() {
        main.post {
            logFlushRunnable?.let { main.removeCallbacks(it) }
            logFlushRunnable = null
            _logs.value = emptyList()
            for (slot in allSlots()) slot.clearLogs()
            scope.launch(Dispatchers.IO) { runCatching { logFile.delete() } }
        }
    }

    // ---- MultiRadioHost callbacks ----

    override fun isSlotDisplayed(slotId: String): Boolean = _activeSlotId.value == slotId

    override fun notificationSubText(slotId: String, radioName: String?): String? {
        if (connectedSlotCount() < 2) return null
        return radioName?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun onSlotRelayStateChanged(slotId: String) {
        syncRelayService()
    }

    fun syncRelayService() {
        val infos = synchronized(lock) {
            val all = slotsMap.values.toMutableList()
            _addSlot.value?.let { all.add(it) }
            all.mapNotNull { it.currentRelaySlotInfo() }
        }
        MeshRelayService.syncSlots(appContext, infos)
    }

    override fun isRadioKeyOwnedByOther(slotId: String, radioKey: String): Boolean {
        val norm = RadioDbStore.normalizeRadioKey(radioKey)
        if (!RadioDbStore.isRealRadioKey(norm)) return false
        return synchronized(lock) {
            slotsMap.values.any { other ->
                other.slotId != slotId && other.currentRadioKey()?.equals(norm, ignoreCase = true) == true
            }
        }
    }

    /**
     * Enforces the single-owner invariant for `<filesDir>/radios/<radioKey>.db`:
     * if another slot already holds [radioKey], synchronously closes that slot's Session
     * before the newly identified slot opens the SQLite file (seamless transport handover).
     */
    override fun claimRadioKey(slotId: String, radioKey: String, transportLabel: String?) {
        val norm = RadioDbStore.normalizeRadioKey(radioKey)
        if (!RadioDbStore.isRealRadioKey(norm)) return

        val duplicates = synchronized(lock) {
            slotsMap.values.filter { other ->
                other.slotId != slotId && other.currentRadioKey()?.equals(norm, ignoreCase = true) == true
            }
        }
        if (duplicates.isEmpty()) return

        var wasActive = false
        for (dup in duplicates) {
            dup.closeSessionSync(null)
            cancelSlotJobs(dup.slotId)
            synchronized(lock) {
                slotsMap.remove(dup.slotId)
                if (_activeSlotId.value == dup.slotId) wasActive = true
            }
            scope.launch(Dispatchers.IO) { dup.shutdown() }
        }

        // If the claiming slot was still in addSlot, promote it into slotsMap immediately.
        val addCandidate = _addSlot.value
        if (addCandidate != null && addCandidate.slotId == slotId) {
            promoteAddSlot(addCandidate)
        } else if (wasActive) {
            selectSlot(slotId)
        }

        val label = transportLabel?.takeIf { it.isNotBlank() } ?: norm.take(8)
        emitToast(OmmeshI18n.t("connect.multi.handover", "link" to label))
        persistActiveRadios()
        refreshSummaries()
        syncRelayService()
    }

    override fun onSlotTargetReady(slotId: String) {
        persistActiveRadios()
        refreshSummaries()
        syncRelayService()
    }

    override fun onSlotLog(slotId: String, radioLabel: String?, line: String) {
        val multi = connectedSlotCount() >= 2
        val formatted = if (multi && !radioLabel.isNullOrBlank()) "[$radioLabel] $line" else line
        main.post {
            val entry = LogEntry(logSeq.getAndIncrement(), System.currentTimeMillis(), formatted)
            val current = _logs.value
            _logs.value = if (current.size >= MAX_LOGS) {
                current.subList(current.size - MAX_LOGS + 1, current.size) + entry
            } else {
                current + entry
            }
            logFlushRunnable?.let { main.removeCallbacks(it) }
            val r = Runnable {
                logFlushRunnable = null
                flushLogsToDiskAsync()
            }
            logFlushRunnable = r
            main.postDelayed(r, LOG_FLUSH_DEBOUNCE_MS)
        }
    }

    override fun onDirectShareDirty() {
        main.post {
            directShareRunnable?.let { main.removeCallbacks(it) }
            val r = Runnable {
                directShareRunnable = null
                val active = _activeController.value
                val snap = active.snapshot.value
                val radioKey = snap.selfInfo?.publicKey
                if (!radioKey.isNullOrBlank()) {
                    val pins = AppSettingsStore.current.pinnedChatMap(radioKey)
                    DirectShareManager.publishFromSnapshot(appContext, snap, pins)
                }
            }
            directShareRunnable = r
            main.postDelayed(r, 2_000L)
        }
    }
}
