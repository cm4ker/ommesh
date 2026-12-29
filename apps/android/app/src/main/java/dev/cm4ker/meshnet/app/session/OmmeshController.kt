package dev.cm4ker.meshnet.app.session

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.cm4ker.meshnet.app.location.FollowPhoneManager
import dev.cm4ker.meshnet.app.location.geoBearingDeg
import dev.cm4ker.meshnet.app.location.geoDistanceMeters
import dev.cm4ker.meshnet.app.location.hasValidCoords
import dev.cm4ker.meshnet.app.model.ChunkedMessageList
import dev.cm4ker.meshnet.app.model.ConnectStage
import dev.cm4ker.meshnet.app.model.ConnectStageMachine
import dev.cm4ker.meshnet.app.model.DiscoverHitRecord
import dev.cm4ker.meshnet.app.model.LinkReconnectState
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.MessageRecord
import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.PeerDataRouteStatus
import dev.cm4ker.meshnet.app.model.PeerDataSendOptions
import dev.cm4ker.meshnet.app.model.PeerDataSendOutcome
import dev.cm4ker.meshnet.app.model.RawProtocolFrame
import dev.cm4ker.meshnet.app.model.RelayShareStatus
import dev.cm4ker.meshnet.app.model.RestorePlanSummary
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.model.SqliteImportResult
import dev.cm4ker.meshnet.app.radio.BleDeviceInfo
import dev.cm4ker.meshnet.app.radio.BleDeviceRole
import dev.cm4ker.meshnet.app.radio.BleRelayServer
import dev.cm4ker.meshnet.app.radio.BleScanner
import dev.cm4ker.meshnet.app.radio.BleTransport
import dev.cm4ker.meshnet.app.radio.DemoTransport
import dev.cm4ker.meshnet.app.radio.RadioConnectFailure
import dev.cm4ker.meshnet.app.radio.mayConnectBle
import dev.cm4ker.meshnet.app.radio.radioConnectFailure
import dev.cm4ker.meshnet.app.radio.RadioTransport
import dev.cm4ker.meshnet.app.radio.RelayServerState
import dev.cm4ker.meshnet.app.radio.TcpTransport
import dev.cm4ker.meshnet.app.routing.NeighbourSort
import dev.cm4ker.meshnet.app.routing.RoutingBackend
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.service.DirectShareManager
import dev.cm4ker.meshnet.app.service.MeshRelayService
import dev.cm4ker.meshnet.app.service.MessageNotifier
import dev.cm4ker.meshnet.app.text.CliCatalog
import dev.cm4ker.meshnet.app.text.LinkPreviewStore
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.SharedDomainText
import dev.cm4ker.meshnet.core.Session
import dev.cm4ker.meshnet.core.SessionAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import dev.cm4ker.meshnet.app.miniapps.MiniAppBackgroundRuntime
import dev.cm4ker.meshnet.app.miniapps.miniAppRadioKey
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val line: String
)

data class SurveyAskOutcome(
    val ok: Boolean,
    val replies: List<DiscoverHitRecord>
)

data class SurveyCheckOutcome(
    val key: String,
    val ok: Boolean,
    val refused: Boolean,
    val snrs: List<Double>
)

/**
 * Clean delegate bridge for sharing the connected companion radio over BLE GATT relay
 * (`BleRelayServer` in Wave 2B) without creating cross-wave compile coupling.
 */
interface RadioRelayBridge {
    fun setSharingEnabled(enabled: Boolean, radioName: String?)
    fun onRadioFrame(frame: ByteArray)
    fun onRadioDisconnected()
}

/**
 * Native reconnect and discovery-formatting policy. Retry decisions use typed transport
 * failures; localized text and radio/host names are for display only.
 */
object ReconnectPolicy {
    const val CONNECT_TRIES = 3
    const val OPEN_TIMEOUT_MS = 45_000L
    const val RETRY_MAX_MS = 30_000L
    const val BT_OFF_RETRY_MS = 2_000L

    /** Exponential backoff: 1s -> 2s -> 4s -> 8s -> 16s -> 30s, or 2s when Bluetooth is off. */
    fun nextDelayMs(attempt: Int, btOff: Boolean): Long {
        if (btOff) return BT_OFF_RETRY_MS
        val clamped = attempt.coerceAtLeast(1)
        val exp = 1_000L shl (clamped - 1).coerceAtMost(5)
        return minOf(RETRY_MAX_MS, exp)
    }

    internal fun mayResumePermissionBlockedLink(isBle: Boolean, state: LinkReconnectState, granted: Boolean): Boolean =
        isBle && state.needsBluetoothPermission && granted

    private const val ERR_UNSUPPORTED_CMD = 1

    /** The protocol's ERR_UNSUPPORTED_CMD from APP_START, never a transport error string. */
    fun handshakeFailure(tcp: Boolean, appStartErrorCode: Int?): RadioConnectFailure =
        if (tcp && appStartErrorCode == ERR_UNSUPPORTED_CMD) RadioConnectFailure.UNSUPPORTED_COMPANION else RadioConnectFailure.TRANSIENT

    fun shouldRetryInitialConnect(tryNo: Int, maxTries: Int, failure: RadioConnectFailure): Boolean =
        tryNo < maxTries && failure == RadioConnectFailure.TRANSIENT

    fun nextDroppedState(
        prev: LinkReconnectState,
        reason: String?,
        nowMs: Long,
        failure: RadioConnectFailure
    ): Pair<LinkReconnectState, Long?> {
        val btOff = failure == RadioConnectFailure.BLUETOOTH_OFF
        val needsPair = failure == RadioConnectFailure.PAIRING
        val needsPermission = failure == RadioConnectFailure.BLUETOOTH_PERMISSION
        if (needsPair || needsPermission || failure == RadioConnectFailure.UNSUPPORTED_COMPANION) {
            return LinkReconnectState(
                dropped = true,
                reconnecting = false,
                attempt = 0,
                nextRetryAtMs = null,
                btOff = false,
                needsPairing = needsPair,
                needsBluetoothPermission = needsPermission,
                connectTry = 0,
                connectMaxTries = CONNECT_TRIES,
                lastError = reason
            ) to null
        }
        val nextAttempt = if (btOff) 0 else prev.attempt + 1
        val delayMs = nextDelayMs(nextAttempt, btOff)
        return LinkReconnectState(
            dropped = true,
            reconnecting = true,
            attempt = nextAttempt,
            nextRetryAtMs = nowMs + delayMs,
            btOff = btOff,
            needsPairing = false,
            connectTry = 0,
            connectMaxTries = CONNECT_TRIES,
            lastError = reason
        ) to delayMs
    }

    fun formatDistanceLocalized(km: Double, lang: String = OmmeshI18n.currentLang): String {
        if (km < 1.0) {
            return OmmeshI18n.t("common.meters", "value" to (km * 1000.0).roundToInt(), lang = lang)
        }
        val shown = if (km < 100.0) String.format(Locale.US, "%.1f", km) else km.roundToInt().toString()
        return OmmeshI18n.t("common.kilometers", "value" to shown, lang = lang)
    }

    private val COMPASS_POINTS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    fun compassLocalized(deg: Double, lang: String = OmmeshI18n.currentLang): String {
        val norm = ((deg % 360.0) + 360.0) % 360.0
        val idx = ((norm / 45.0).roundToInt()) % 8
        return OmmeshI18n.t("common.compass.${COMPASS_POINTS[idx]}", lang = lang)
    }

    fun parsePersistedLogs(lines: List<String>, maxLogs: Int = 400): List<LogEntry> {
        val tail = if (lines.size > maxLogs) lines.takeLast(maxLogs) else lines
        val out = ArrayList<LogEntry>(tail.size)
        var id = 1L
        for (raw in tail) {
            if (raw.isBlank()) continue
            val tab = raw.indexOf('\t')
            if (tab > 0) {
                val ts = raw.substring(0, tab).toLongOrNull()
                val text = raw.substring(tab + 1)
                if (ts != null) {
                    out.add(LogEntry(id = id++, timestampMs = ts, line = text))
                    continue
                }
            }
            out.add(LogEntry(id = id++, timestampMs = 0L, line = raw))
        }
        return out
    }

    fun serializeLogEntry(entry: LogEntry): String {
        val clean = entry.line.replace('\r', ' ').replace('\n', ' ')
        return "${entry.timestampMs}\t$clean"
    }
}

private sealed class ConnectTarget {
    abstract val label: String
    abstract val kind: String

    data class Ble(
        val address: String,
        val name: String,
        val rssi: Int? = null,
        val isRelay: Boolean = false
    ) : ConnectTarget() {
        override val label: String get() = name.ifBlank { address }
        override val kind: String get() = "ble"
    }

    data class Tcp(val host: String, val port: Int) : ConnectTarget() {
        override val label: String get() = AppSettingsStore.formatTcpAddress(host, port)
        override val kind: String get() = "tcp"
    }

    data class Demo(val throughPhone: Boolean = false) : ConnectTarget() {
        override val label: String get() = if (throughPhone) "Ommesh demo" else "Demo"
        override val kind: String get() = if (throughPhone) "demo_phone" else "demo"
    }
}

data class SavedRadioTarget(
    val kind: String, // "ble" | "tcp" | "demo" | "demo_phone"
    val label: String,
    val address: String? = null,
    val isRelay: Boolean = false,
    val host: String? = null,
    val port: Int = AppSettingsStore.DEFAULT_TCP_PORT,
    val radioKey: String? = null,
    val selfJson: String? = null,
    val deviceJson: String? = null
) {
    fun transportKey(): String = when (kind) {
        "ble" -> "ble:${address.orEmpty().trim().uppercase(Locale.ROOT)}"
        "tcp" -> "tcp:${host.orEmpty().trim().lowercase(Locale.ROOT)}:$port"
        else -> kind
    }

    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("kind", kind)
        put("label", label)
        if (!address.isNullOrBlank()) put("address", address)
        if (isRelay) put("isRelay", true)
        if (!host.isNullOrBlank()) put("host", host)
        if (kind == "tcp") put("port", port)
        if (!radioKey.isNullOrBlank()) put("radioKey", radioKey)
        if (!selfJson.isNullOrBlank()) put("selfJson", selfJson)
        if (!deviceJson.isNullOrBlank()) put("deviceJson", deviceJson)
    }

    companion object {
        fun fromJsonObject(obj: JSONObject?): SavedRadioTarget? {
            if (obj == null) return null
            val kind = obj.optString("kind", "").trim()
            if (kind.isEmpty()) return null
            return SavedRadioTarget(
                kind = kind,
                label = obj.optString("label", "").trim(),
                address = obj.optString("address", "").takeIf { it.isNotBlank() },
                isRelay = obj.optBoolean("isRelay", false),
                host = obj.optString("host", "").takeIf { it.isNotBlank() },
                port = obj.optInt("port", AppSettingsStore.DEFAULT_TCP_PORT),
                radioKey = obj.optString("radioKey", "").takeIf { it.isNotBlank() },
                selfJson = obj.optString("selfJson", "").takeIf { it.isNotBlank() },
                deviceJson = obj.optString("deviceJson", "").takeIf { it.isNotBlank() }
            )
        }
    }
}

interface MultiRadioHost {
    fun isSlotDisplayed(slotId: String): Boolean
    fun notificationSubText(slotId: String, radioName: String?): String?
    fun onSlotRelayStateChanged(slotId: String)
    fun isRadioKeyOwnedByOther(slotId: String, radioKey: String): Boolean
    fun claimRadioKey(slotId: String, radioKey: String, transportLabel: String?)
    fun onSlotTargetReady(slotId: String)
    fun onSlotLog(slotId: String, radioLabel: String?, line: String) {}
    fun onDirectShareDirty() {}
}

/**
 * Bridges the Rust UniFFI [Session] state machine with Android transports and Compose UI state.
 *
 * All Rust UniFFI calls and SQLite persistence run strictly single-threaded on a dedicated
 * background [HandlerThread] (`OmmeshSession`), keeping the Android UI main thread completely
 * free for locked 120fps Compose rendering even during 20K–50K message bursts.
 *
 * Updates apply O(1) incremental deltas to persistent [ChunkedMessageList]s and coalesce UI
 * snapshot emissions to 8ms (120Hz frame cadence).
 */
class OmmeshController(
    private val appContext: Context,
    val slotId: String = BleRelayServer.DEFAULT_SLOT_ID,
    private val multiHost: MultiRadioHost? = null,
    private val useEphemeralInitialDb: Boolean = false,
    deferSessionStart: Boolean = false
) : RoutingBackend {
    companion object {
        private const val TAG = "OmmeshNative"
        private const val BENCH_TAG = "OmmeshBench"
        private const val EPHEMERAL_DB_KEY = "__ephemeral__"
        private const val MAX_LOGS = 400
        private const val LOG_FILE_NAME = "ommesh_log.txt"
        private const val LOG_FLUSH_DEBOUNCE_MS = 500L
        private const val DIRECT_SHARE_DEBOUNCE_MS = 2_000L
        private const val FRAME_BATCH_MAX = 256
        private const val UI_PUBLISH_INTERVAL_MS = 8L
        private const val UI_BURST_PUBLISH_INTERVAL_MS = 32L
        private const val NOTIFY_MIN_INTERVAL_MS = 1_000L
        private const val INIT_PAGE_SIZE = 4_000u
        private const val CONNECT_DONE_BEAT_MS = 180L
        private const val CONNECT_RETRY_SETTLE_MS = 300L
        private const val PUSH_MSG_WAITING_BYTE = 0x83.toByte()
        private const val PUSH_CONTACTS_FULL_BYTE = 0x90
        private const val PUSH_MCRS_BYTE = 0xE0.toByte()
        private const val MCRS_SUB_PEER_DATA_WAITING_BYTE = 0x03.toByte()
        private const val PUSH_PEER_BYTE = 0xF1.toByte()
        private const val PEER_HELLO_SUB_BYTE = 0x00.toByte()

        private const val PREF_ACTIVE_RADIO_KEY = "active_radio_key"
        private const val PREF_LAST_KIND = "last_kind"
        private const val PREF_LAST_NAME = "last_name"
        private const val PREF_LAST_DETAIL = "last_detail"
        private const val PREF_LAST_ADDR = "last_addr"
        private const val PREF_LAST_IS_RELAY = "last_is_relay"
        private const val PREF_LAST_HOST = "last_host"
        private const val PREF_LAST_PORT = "last_port"
        private const val PREF_LAST_SELF_JSON = "last_self_json"
        private const val PREF_LAST_DEVICE_JSON = "last_device_json"

        /**
         * Formats the disconnect/failure event written to the diagnostic log. Distinguishes a
         * genuinely opened link that later dropped from a connect/reconnect attempt that never
         * established a transport (#232).
         */
        internal fun formatDisconnectLogLine(transportConnected: Boolean, reason: String?): String {
            val prefix = if (transportConnected) "Connection closed" else "Connect failed"
            return "$prefix${reason?.let { ": $it" } ?: ""}"
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val sessionThread = HandlerThread("OmmeshSession-$slotId").apply { start() }
    private val sessionHandler = Handler(sessionThread.looper)
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val isShutDown = AtomicBoolean(false)
    private val sessionStarted = AtomicBoolean(false)

    private var deferredLegacyKey: String? = null
    private var activeDbRadioKey: String = if (useEphemeralInitialDb) EPHEMERAL_DB_KEY else RadioDbStore.DEFAULT_KEY
    private var sessionEpoch: Long = 0L
    private var lastPeerHelloFrame: ByteArray? = null
    private val logFile = File(appContext.filesDir, LOG_FILE_NAME)
    private val appPrefs by lazy {
        appContext.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    }
    @Volatile private var sessionRef: Session? = null

    @Volatile private var transport: RadioTransport? = null
    @Volatile private var muxedBleTransport: RadioTransport? = null
    private val timers = mutableMapOf<ULong, Runnable>()
    private var bleScanStopRunnable: Runnable? = null
    private var nextLogId = 1L
    private var logFlushRunnable: Runnable? = null
    private var directShareRunnable: Runnable? = null

    // Owned exclusively by sessionHandler:
    private val messagesByConv = HashMap<String, ChunkedMessageList>()
    private val unreadByConv = HashMap<String, Int>()
    private var viewedConversation: String? = null
    private var viewedAtBottom = false
    private var cachedMeta = SessionSnapshot()
    private var metaDirty = false
    private var uiDirty = false
    private val dirtyConversations = HashSet<String>()
    private var uiPublishScheduled = false
    private var lastUiPublishElapsed = 0L
    private val publishUiRunnable = Runnable {
        uiPublishScheduled = false
        if (uiDirty) publishUiNow()
    }
    private val lastNotifyByConv = HashMap<String, Long>()
    private val pendingNotifyByConv = HashMap<String, ArrayList<MessageRecord>>()

    // Connection & reconnect state owned by sessionHandler:
    private var wantedTarget: ConnectTarget? = null
    private var currentTryNo = 1
    private var currentMaxTries = ReconnectPolicy.CONNECT_TRIES
    private var currentAttemptDropped = false
    // Set only by RESP_SELF_INFO on the current transport (never by a cached profile).
    private var currentLinkPublicKey: String? = null
    private var currentAttemptTransportConnected = false
    private var currentAttemptReachedReady = false
    private var stayInWorkspaceOnDrop = false
    private var openTimeoutRunnable: Runnable? = null
    private var retryRunnable: Runnable? = null

    // Discovery, Wi-Fi remember & FollowPhone deduplication (owned by sessionHandler):
    private val knownContactKeys = HashSet<String>()
    private var lastReadyRadioKey: String? = null
    private var lastRememberedWifiSig: String? = null
    private var lastCustomVars: Map<String, String> = emptyMap()
    private var lastSavedSelfName: String? = null
    private var directShareDirty = false

    private val pendingFrames = LinkFrameQueue<RadioTransport>()
    private val drainScheduled = AtomicBoolean(false)

    private val convFlows = ConcurrentHashMap<String, MutableStateFlow<ChunkedMessageList>>()

    private val _snapshot = MutableStateFlow(SessionSnapshot())
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()

    private val _isAppForeground = MutableStateFlow(true)
    val isAppForeground: StateFlow<Boolean> = _isAppForeground.asStateFlow()

    val routing: RoutingEngine = RoutingEngine(this)

    private val _transportLabel = MutableStateFlow<String?>(null)
    val transportLabel: StateFlow<String?> = _transportLabel.asStateFlow()

    private val _activeTargetLabel = MutableStateFlow<String?>(null)
    val activeTargetLabel: StateFlow<String?> = _activeTargetLabel.asStateFlow()

    private val _connecting = MutableStateFlow(false)
    val connecting: StateFlow<Boolean> = _connecting.asStateFlow()

    private val _connectStage = MutableStateFlow(ConnectStage.IDLE)
    val connectStage: StateFlow<ConnectStage> = _connectStage.asStateFlow()

    private val _linkState = MutableStateFlow(LinkReconnectState())
    val linkState: StateFlow<LinkReconnectState> = _linkState.asStateFlow()

    private val _relayShareStatus = MutableStateFlow(RelayShareStatus.OFF)
    val relayShareStatus: StateFlow<RelayShareStatus> = _relayShareStatus.asStateFlow()

    val relayShareError: StateFlow<String?> = BleRelayServer.shared.errorMessage

    private val _recordingFrames = MutableStateFlow(false)
    val recordingFrames: StateFlow<Boolean> = _recordingFrames.asStateFlow()

    private val _contactsFull = MutableStateFlow(false)
    val contactsFull: StateFlow<Boolean> = _contactsFull.asStateFlow()

    @Volatile private var relayBridge: RadioRelayBridge? = defaultBleRelayBridge()

    private val sharedSettingsSync: AndroidSharedSettingsSync by lazy {
        AndroidSharedSettingsSync(
            context = appContext,
            routingEngine = routing,
            sideProvider = {
                val snap = _snapshot.value
                if (snap.status == SessionStatus.READY) snap.peer else null
            },
            radioKeyProvider = { _snapshot.value.selfInfo?.publicKey },
            tellPeer = { key, value -> tellPeer(key, value) }
        )
    }

    private val startupAutoConnect = StartupAutoConnectGate()
    private val connectAttemptSeq = AtomicLong(0L)
    private var suppressSnapshotError = false
    private var connectDoneRunnable: Runnable? = null

    private val _bleDevices = MutableStateFlow<List<BleDeviceInfo>>(emptyList())
    val bleDevices: StateFlow<List<BleDeviceInfo>> = _bleDevices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _bleError = MutableStateFlow<String?>(null)
    val bleError: StateFlow<String?> = _bleError.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    // One process-owned consumer. Unlike SharedFlow(replay=0), this buffer also covers startup.
    private val _peerDataPackets = Channel<PeerDataPacket>(capacity = 64)
    val peerDataPackets = _peerDataPackets.receiveAsFlow()

    private val _peerDataDeliveries = MutableSharedFlow<PeerDataDelivery>(extraBufferCapacity = 64)
    val peerDataDeliveries: SharedFlow<PeerDataDelivery> = _peerDataDeliveries.asSharedFlow()

    private val _surveyAskResults = MutableSharedFlow<SurveyAskOutcome>(extraBufferCapacity = 16)
    val surveyAskResults: SharedFlow<SurveyAskOutcome> = _surveyAskResults.asSharedFlow()

    private val _surveyCheckResults = MutableSharedFlow<SurveyCheckOutcome>(extraBufferCapacity = 16)
    val surveyCheckResults: SharedFlow<SurveyCheckOutcome> = _surveyCheckResults.asSharedFlow()

    private val nextSignRequestId = AtomicLong(1L)
    private val signWaiters = ConcurrentHashMap<ULong, CompletableDeferred<Result<String>>>()

    private var followPhoneStop: (() -> Unit)? = null
    private var tidyRuleStop: (() -> Unit)? = null

    init {
        AppSettingsStore.currentOrLoad(appContext)
        DraftsStore.init(appContext)
        LinkPreviewStore.init(appContext)
        if (!deferSessionStart) {
            startSession()
        }
    }

    /**
     * Starts the background worker session and observers. When constructed with
     * [deferSessionStart] = true (e.g. from [RadioSessionManager] while its own fields
     * are still initializing), the host must call this once it is ready to receive
     * [MultiRadioHost] callbacks.
     */
    internal fun startSession() {
        if (!sessionStarted.compareAndSet(false, true)) return
        sessionHandler.post { initSessionOnWorker() }
        attachBackgroundManagers()
    }

    private fun attachBackgroundManagers() {
        followPhoneStop = FollowPhoneManager.attach(
            context = appContext,
            snapshotFlow = snapshot,
            foregroundFlow = isAppForeground,
            onWriteLocation = ::setFollowPhonePosition,
            onFetchCustomVars = {
                refreshCustomVars()
                snapshot.value.customVars
            },
            scope = controllerScope
        )
        tidyRuleStop = TidyRuleManager.startAutoTidy(
            snapshotFlow = snapshot,
            prefs = appPrefs,
            onRemoveContacts = { keys ->
                for (k in keys) removeContact(k)
            },
            contactsFullFlow = contactsFull,
            scope = controllerScope
        )
        sharedSettingsSync.startObserving()
        controllerScope.launch {
            BleRelayServer.shared.state.collect { serverState ->
                val owned = BleRelayServer.shared.isOwnedBy(slotId)
                _relayShareStatus.value = if (!owned) {
                    RelayShareStatus.OFF
                } else when (serverState) {
                    RelayServerState.WAITING -> RelayShareStatus.WAITING
                    RelayServerState.CONNECTED -> RelayShareStatus.CONNECTED
                    RelayServerState.OFF, RelayServerState.ERROR -> RelayShareStatus.OFF
                }
                syncRelayServiceNotification()
                if (owned && serverState == RelayServerState.CONNECTED) {
                    sharedSettingsSync.onPeerReady()
                }
            }
        }
        controllerScope.launch {
            var prevNeighbourSort: NeighbourSort? = null
            routing.state.collect { st ->
                if (prevNeighbourSort != null && prevNeighbourSort != st.neighbourSort) {
                    sharedSettingsSync.onLocalSettingsChanged()
                }
                prevNeighbourSort = st.neighbourSort
            }
        }
        controllerScope.launch {
            var prevSendTries: Int? = null
            var prevNoticeSig: String? = null
            var prevPins: Map<String, Map<String, PinEntry>>? = null
            var sawInitial = false
            AppSettingsStore.prefs.collect { prefs ->
                if (sawInitial) {
                    sharedSettingsSync.onLocalSettingsChanged()
                }
                sawInitial = true
                if (prevSendTries != null && prevSendTries != prefs.sendTries) {
                    setSendTries(prefs.sendTries)
                }
                prevSendTries = prefs.sendTries

                val noticeSig = buildString {
                    append(prefs.language).append('|')
                    append(prefs.notifyVibrate).append('|')
                    append(prefs.soundDirect).append('|')
                    append(prefs.soundChats).append('|')
                    append(prefs.soundNodes).append('|')
                    append(prefs.soundApps).append('|')
                    append(prefs.perChatSound).append('|')
                    append(prefs.perAppSound)
                }
                if (prevNoticeSig != null && prevNoticeSig != noticeSig) {
                    MessageNotifier.syncChannels(appContext, prefs)
                }
                prevNoticeSig = noticeSig

                if (prevPins != null && prevPins != prefs.pinnedByRadio) {
                    sessionHandler.post { scheduleDirectSharePublishOnWorker() }
                }
                prevPins = prefs.pinnedByRadio
            }
        }
    }

    /**
     * Returns a per-conversation [StateFlow] of immutable [ChunkedMessageList] so an open chat
     * only recomposes when its own messages change (never on bursts in other conversations).
     */
    fun messagesFlow(conversationId: String): StateFlow<ChunkedMessageList> {
        return convFlows.computeIfAbsent(conversationId) { id ->
            val current = _snapshot.value.messages[id]
            MutableStateFlow(
                if (current is ChunkedMessageList) current
                else if (current != null) ChunkedMessageList.fromList(current)
                else ChunkedMessageList.EMPTY
            )
        }.asStateFlow()
    }

    private fun initSessionOnWorker() {
        val t0 = SystemClock.elapsedRealtime()
        if (useEphemeralInitialDb) {
            switchSessionDbOnWorker(EPHEMERAL_DB_KEY, publish = true)
            return
        }
        loadPersistedLogsOnWorker()
        val prefActiveKey = appPrefs.getString(PREF_ACTIVE_RADIO_KEY, null)?.takeIf { it.isNotBlank() }
        val lastSelfKey = RadioDbStore.parseSelfPublicKeyFromJson(appPrefs.getString(PREF_LAST_SELF_JSON, null))
        val lastTargetKey = loadSavedTargetFromPrefs()?.let { expectedRadioKeyForTarget(it) }
        val migratedKey = RadioDbStore.migrateLegacySingleDbIfNeeded(
            filesDir = appContext.filesDir,
            onDeferred = {
                deferredLegacyKey = it
                Log.w(TAG, "Legacy database migration deferred; keeping the original database")
            }
        )
        val initialKey = RadioDbStore.normalizeRadioKey(
            deferredLegacyKey ?: prefActiveKey ?: migratedKey ?: lastSelfKey ?: lastTargetKey
        )
        switchSessionDbOnWorker(initialKey, publish = true)
        val restoredCount = messagesByConv.values.sumOf { it.size }
        val elapsed = SystemClock.elapsedRealtime() - t0
        Log.i(BENCH_TAG, "Session opened in ${elapsed}ms ($restoredCount messages restored, radio=$initialKey)")
    }

    private fun databasePath(key: String): String = when {
        key == EPHEMERAL_DB_KEY -> ":memory:"
        key == deferredLegacyKey -> File(appContext.filesDir, RadioDbStore.LEGACY_DB_NAME).absolutePath
        else -> RadioDbStore.dbPath(appContext.filesDir, key)
    }

    private fun currentDbPath(): String = databasePath(activeDbRadioKey)

    private fun expectedRadioKeyForTarget(target: ConnectTarget): String? = when (target) {
        is ConnectTarget.Demo -> RadioDbStore.DEMO_KEY
        is ConnectTarget.Ble -> AppSettingsStore.current.rememberedBle
            .firstOrNull { it.address.equals(target.address, ignoreCase = true) }
            ?.radioKey
            ?.takeIf { it.isNotBlank() }
        is ConnectTarget.Tcp -> AppSettingsStore.current.rememberedTcp
            .firstOrNull { it.host.equals(target.host, ignoreCase = true) && it.port == target.port }
            ?.radioKey
            ?.takeIf { it.isNotBlank() }
    }

    private fun switchSessionDbOnWorker(targetRadioKey: String, publish: Boolean = true): Boolean {
        val normKey = if (targetRadioKey == EPHEMERAL_DB_KEY) EPHEMERAL_DB_KEY else RadioDbStore.normalizeRadioKey(targetRadioKey)
        if (sessionRef != null && activeDbRadioKey == normKey) return false

        sessionRef?.let { prev ->
            runCatching { prev.flushDb() }
            runCatching { prev.close() }
        }
        sessionRef = null
        sessionEpoch += 1L

        clearTimersOnWorker()
        val prevConvKeys = messagesByConv.keys.toList()
        messagesByConv.clear()
        for (k in prevConvKeys) dirtyConversations.add(k)
        unreadByConv.clear()
        pendingNotifyByConv.clear()
        lastNotifyByConv.clear()
        knownContactKeys.clear()
        lastReadyRadioKey = null
        lastRememberedWifiSig = null
        lastCustomVars = emptyMap()
        lastSavedSelfName = null
        _contactsFull.value = false

        activeDbRadioKey = normKey
        if (normKey != EPHEMERAL_DB_KEY && normKey != RadioDbStore.DEFAULT_KEY && normKey != RadioDbStore.DEMO_KEY &&
            (multiHost == null || multiHost.isSlotDisplayed(slotId))
        ) {
            appPrefs.edit().putString(PREF_ACTIVE_RADIO_KEY, normKey).apply()
        }

        val s = Session(databasePath(normKey), "Ommesh Android")
        sessionRef = s
        val metaJson = s.metaSnapshotJson()
        val restoredCount = reloadAllMessagesFromSession(s)
        val meta = SessionSnapshot.fromMetaJson(metaJson, emptyMap())
        cachedMeta = meta
        metaDirty = false
        unreadByConv.putAll(meta.unread)
        routing.publishFromRustJson(s.routingSnapshotJson())
        if (normKey != EPHEMERAL_DB_KEY && normKey != RadioDbStore.DEFAULT_KEY &&
            (multiHost == null || multiHost.isSlotDisplayed(slotId))
        ) {
            DraftsStore.setActiveRadio(normKey)
        }
        if (publish) {
            publishUiNow()
        }
        Log.i(TAG, "Switched radio DB to $normKey ($restoredCount messages)")
        return true
    }

    private fun loadPersistedLogsOnWorker() {
        if (!logFile.exists()) return
        val restored = runCatching {
            val lines = logFile.readLines(Charsets.UTF_8)
            ReconnectPolicy.parsePersistedLogs(lines, MAX_LOGS)
        }.getOrDefault(emptyList())
        if (restored.isEmpty()) return
        main.post {
            val current = _logs.value
            val merged = (restored + current).takeLast(MAX_LOGS).mapIndexed { idx, e ->
                e.copy(id = idx + 1L)
            }
            nextLogId = (merged.lastOrNull()?.id ?: 0L) + 1L
            _logs.value = merged
        }
    }

    private fun scheduleLogFlushOnMain() {
        logFlushRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable {
            logFlushRunnable = null
            val snapshotLogs = _logs.value
            sessionHandler.post { writeLogsToDiskOnWorker(snapshotLogs) }
        }
        logFlushRunnable = r
        main.postDelayed(r, LOG_FLUSH_DEBOUNCE_MS)
    }

    private fun writeLogsToDiskOnWorker(entries: List<LogEntry>) {
        runCatching {
            val trimmed = if (entries.size > MAX_LOGS) entries.takeLast(MAX_LOGS) else entries
            val content = trimmed.joinToString("\n") { ReconnectPolicy.serializeLogEntry(it) }
            val tmp = File(logFile.parentFile, "$LOG_FILE_NAME.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(logFile)) {
                logFile.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun reloadAllMessagesFromSession(s: Session): Int {
        val grouped = HashMap<String, ArrayList<MessageRecord>>()
        var offset = 0u
        while (true) {
            val page = s.allMessagesPage(offset, INIT_PAGE_SIZE)
            if (page.isEmpty()) break
            for (ffi in page) {
                val rec = MessageRecord.fromFfi(ffi)
                grouped.getOrPut(rec.conversation) { ArrayList(64) }.add(rec)
            }
            offset += page.size.toUInt()
            if (page.size.toUInt() < INIT_PAGE_SIZE) break
        }
        val prevKeys = messagesByConv.keys.toList()
        messagesByConv.clear()
        for (k in prevKeys) dirtyConversations.add(k)
        for ((conv, list) in grouped) {
            messagesByConv[conv] = ChunkedMessageList.fromList(list)
            dirtyConversations.add(conv)
        }
        return offset.toInt()
    }

    private fun requireSession(): Session {
        return sessionRef ?: Session(currentDbPath(), "Ommesh Android").also { sessionRef = it }
    }

    private fun appendLog(line: String) {
        val label = _snapshot.value.selfInfo?.name?.takeIf { it.isNotBlank() } ?: _activeTargetLabel.value
        multiHost?.onSlotLog(slotId, label, line)
        main.post {
            val entry = LogEntry(nextLogId++, System.currentTimeMillis(), line)
            val current = _logs.value
            val next = if (current.size >= MAX_LOGS) {
                current.subList(current.size - MAX_LOGS + 1, current.size) + entry
            } else {
                current + entry
            }
            _logs.value = next
            if (multiHost == null) {
                scheduleLogFlushOnMain()
            }
        }
    }

    fun clearLogs() {
        main.post {
            logFlushRunnable?.let { main.removeCallbacks(it) }
            logFlushRunnable = null
            _logs.value = emptyList()
            sessionHandler.post { runCatching { logFile.delete() } }
        }
    }

    fun startBleScan() {
        main.post {
            bleScanStopRunnable?.let { main.removeCallbacks(it) }
            bleScanStopRunnable = null
            _bleError.value = null
            _scanning.value = true
            val seen = LinkedHashMap<String, BleDeviceInfo>()
            for (dev in BleScanner.bondedDevices(appContext)) {
                seen[dev.address.uppercase()] = dev
            }
            _bleDevices.value = seen.values.sortedWith(
                compareByDescending<BleDeviceInfo> { it.rssi != null }
                    .thenByDescending { it.rssi ?: Int.MIN_VALUE }
            )
            BleScanner.startScan(
                context = appContext,
                onResult = { dev ->
                    main.post {
                        seen[dev.address.uppercase()] = dev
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
            main.postDelayed(stop, 12_000)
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

    fun connectDemo(throughPhone: Boolean = false) {
        stopBleScan()
        connectTarget(ConnectTarget.Demo(throughPhone = throughPhone), dropped = false)
    }

    fun connectTcp(host: String, port: Int) {
        stopBleScan()
        connectTarget(ConnectTarget.Tcp(host.trim(), port), dropped = false)
    }

    fun connectBle(device: BleDeviceInfo) {
        stopBleScan()
        connectTarget(
            ConnectTarget.Ble(
                address = device.address,
                name = device.name,
                rssi = device.rssi,
                isRelay = device.role == BleDeviceRole.PHONE
            ),
            dropped = false
        )
    }

    fun connectBleAddress(address: String, name: String) {
        stopBleScan()
        val norm = address.trim()
        val remembered = AppSettingsStore.current.rememberedBle.find {
            it.address.equals(norm, ignoreCase = true)
        }
        val isRelay = remembered?.isRelay ?: (BleScanner.detectDeviceRole(name) == BleDeviceRole.PHONE)
        connectTarget(ConnectTarget.Ble(norm, name, isRelay = isRelay), dropped = false)
    }

    /** Resumes a specific saved radio target from cache (used for multi-radio startup restore). */
    fun resumeCachedTarget(saved: SavedRadioTarget, startDelayMs: Long = 0L): Boolean {
        val target = savedToConnectTarget(saved) ?: return false
        val selfJson = saved.selfJson?.takeIf { it.isNotBlank() }
        val deviceJson = saved.deviceJson?.takeIf { it.isNotBlank() }
        if (selfJson == null) {
            if (startDelayMs <= 0L) {
                connectTarget(target, dropped = false)
            } else {
                sessionHandler.postDelayed({ connectTarget(target, dropped = false) }, startDelayMs)
            }
            return true
        }
        val attemptId = connectAttemptSeq.incrementAndGet()
        _activeTargetLabel.value = target.label
        _connectStage.value = ConnectStage.READY
        _connecting.value = false
        _linkState.value = LinkReconnectState(
            dropped = true,
            reconnecting = true,
            attempt = 1,
            nextRetryAtMs = null,
            connectTry = 0,
            connectMaxTries = ReconnectPolicy.CONNECT_TRIES
        )
        sessionHandler.post {
            if (connectAttemptSeq.get() != attemptId) return@post
            wantedTarget = target
            stayInWorkspaceOnDrop = true
            val cachedKey = if (target is ConnectTarget.Demo) {
                RadioDbStore.DEMO_KEY
            } else {
                RadioDbStore.parseSelfPublicKeyFromJson(selfJson)
                    ?: saved.radioKey
                    ?: expectedRadioKeyForTarget(target)
            }
            if (cachedKey != null && multiHost?.isRadioKeyOwnedByOther(slotId, cachedKey) != true) {
                switchSessionDbOnWorker(cachedKey, publish = false)
            }
            executeOnWorker(requireSession().resumeCached(selfJson, deviceJson))
            metaDirty = true
            publishUiNow()
            val kick = Runnable {
                if (connectAttemptSeq.get() != attemptId) return@Runnable
                startAttemptOnWorker(
                    attemptId = attemptId,
                    target = target,
                    tryNo = 1,
                    maxTries = 1,
                    dropped = true
                )
            }
            if (startDelayMs <= 0L) kick.run() else sessionHandler.postDelayed(kick, startDelayMs)
        }
        return true
    }

    private fun savedToConnectTarget(saved: SavedRadioTarget): ConnectTarget? = when (saved.kind) {
        "ble" -> saved.address?.takeIf { it.isNotBlank() }?.let { addr ->
            ConnectTarget.Ble(addr, saved.label.ifBlank { addr }, isRelay = saved.isRelay)
        }
        "tcp" -> saved.host?.takeIf { it.isNotBlank() }?.let { host ->
            ConnectTarget.Tcp(host, saved.port)
        }
        "demo" -> ConnectTarget.Demo(throughPhone = false)
        "demo_phone" -> ConnectTarget.Demo(throughPhone = true)
        else -> null
    }

    fun currentSavedTarget(): SavedRadioTarget? {
        val snap = _snapshot.value
        val self = snap.selfInfo
        val dev = snap.deviceInfo
        val target = wantedTarget ?: return null
        return when (target) {
            is ConnectTarget.Ble -> SavedRadioTarget(
                kind = "ble",
                label = self?.name?.takeIf { it.isNotBlank() } ?: target.label,
                address = target.address,
                isRelay = target.isRelay || snap.peer == "computer",
                radioKey = self?.publicKey?.takeIf { it.isNotBlank() } ?: currentLinkPublicKey,
                selfJson = self?.toJson(),
                deviceJson = dev?.toJson(includeBlePin = false)
            )
            is ConnectTarget.Tcp -> SavedRadioTarget(
                kind = "tcp",
                label = self?.name?.takeIf { it.isNotBlank() } ?: target.label,
                host = target.host,
                port = target.port,
                radioKey = self?.publicKey?.takeIf { it.isNotBlank() } ?: currentLinkPublicKey,
                selfJson = self?.toJson(),
                deviceJson = dev?.toJson(includeBlePin = false)
            )
            is ConnectTarget.Demo -> SavedRadioTarget(
                kind = target.kind,
                label = self?.name?.takeIf { it.isNotBlank() } ?: target.label,
                radioKey = RadioDbStore.DEMO_KEY,
                selfJson = self?.toJson(),
                deviceJson = dev?.toJson(includeBlePin = false)
            )
        }
    }

    fun currentRadioKey(): String? {
        val live = currentLinkPublicKey?.takeIf { it.isNotBlank() }
        if (live != null) return live
        val selfKey = _snapshot.value.selfInfo?.publicKey?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        if (selfKey != null) return selfKey
        return activeDbRadioKey.takeIf {
            it != EPHEMERAL_DB_KEY && it != RadioDbStore.DEFAULT_KEY
        }
    }

    fun matchesBleAddress(address: String): Boolean {
        val t = wantedTarget as? ConnectTarget.Ble ?: return false
        return t.address.equals(address.trim(), ignoreCase = true)
    }

    fun matchesTcp(host: String, port: Int): Boolean {
        val t = wantedTarget as? ConnectTarget.Tcp ?: return false
        return t.host.equals(host.trim(), ignoreCase = true) && t.port == port
    }

    fun isDemoSlot(): Boolean = wantedTarget is ConnectTarget.Demo || transport is DemoTransport

    fun isActiveOrConnecting(): Boolean =
        _snapshot.value.status == SessionStatus.READY ||
            _snapshot.value.status == SessionStatus.CONNECTING ||
            _connecting.value ||
            _connectStage.value.isInProgress ||
            _linkState.value.dropped ||
            _linkState.value.reconnecting

    fun setSlotDisplayed(displayed: Boolean) {
        sessionHandler.post {
            val s = sessionRef ?: return@post
            if (!displayed) {
                executeOnWorker(s.setViewing(null, false))
            } else {
                val rk = cachedMeta.selfInfo?.publicKey.orEmpty()
                if (rk.isNotBlank()) {
                    DraftsStore.setActiveRadio(rk)
                }
                val conv = viewedConversation
                if (conv != null && _isAppForeground.value) {
                    MessageNotifier.withdraw(appContext, rk, conv)
                    val unreadNow = unreadByConv[conv] ?: 0
                    executeOnWorker(s.setViewing(conv, viewedAtBottom && unreadNow == 0))
                }
            }
        }
    }

    /**
     * Synchronously disconnects this slot and closes its Rust [Session] on the worker thread
     * so another slot may safely open the same SQLite database without concurrent handles.
     */
    fun closeSessionSync(reason: String? = null) {
        if (isShutDown.get()) return
        val done = java.util.concurrent.CountDownLatch(1)
        val posted = sessionHandler.post {
            try {
                disconnectOnWorker(reason)
                sessionRef?.let { s ->
                    runCatching { s.flushDb() }
                    runCatching { s.close() }
                }
                sessionRef = null
                activeDbRadioKey = EPHEMERAL_DB_KEY
            } finally {
                done.countDown()
            }
        }
        if (posted) {
            runCatching { done.await(3L, java.util.concurrent.TimeUnit.SECONDS) }
        }
    }

    /**
     * On startup when `autoConnect` is enabled and cached `last_self_json` exists,
     * opens the Workspace immediately onto stored chats via `Session.resumeCached` and
     * kicks off background reconnect in `dropped = true` mode.
     */
    fun resumeCachedLastRadio(force: Boolean = false): Boolean {
        if (!force && !AppSettingsStore.currentOrLoad(appContext).autoConnect) return false
        if (_connecting.value || _linkState.value.dropped || _snapshot.value.status == SessionStatus.READY) {
            return false
        }
        val selfJson = appPrefs.getString(PREF_LAST_SELF_JSON, null)?.takeIf { it.isNotBlank() }
            ?: return false
        val deviceJson = appPrefs.getString(PREF_LAST_DEVICE_JSON, null)?.takeIf { it.isNotBlank() }
        val target = loadSavedTargetFromPrefs() ?: return false

        val attemptId = connectAttemptSeq.incrementAndGet()
        _activeTargetLabel.value = target.label
        _connectStage.value = ConnectStage.READY
        _connecting.value = false
        _linkState.value = LinkReconnectState(
            dropped = true,
            reconnecting = true,
            attempt = 1,
            nextRetryAtMs = null,
            connectTry = 0,
            connectMaxTries = ReconnectPolicy.CONNECT_TRIES
        )
        sessionHandler.post {
            if (connectAttemptSeq.get() != attemptId) return@post
            wantedTarget = target
            stayInWorkspaceOnDrop = true
            val cachedKey = if (target is ConnectTarget.Demo) {
                RadioDbStore.DEMO_KEY
            } else {
                RadioDbStore.parseSelfPublicKeyFromJson(selfJson) ?: expectedRadioKeyForTarget(target)
            }
            if (cachedKey != null) {
                switchSessionDbOnWorker(cachedKey, publish = false)
            }
            executeOnWorker(requireSession().resumeCached(selfJson, deviceJson))
            metaDirty = true
            publishUiNow()
            startAttemptOnWorker(
                attemptId = attemptId,
                target = target,
                tryNo = 1,
                maxTries = 1,
                dropped = true
            )
        }
        return true
    }

    /** Immediately retries a dropped/waiting reconnect without waiting out its backoff timer. */
    fun reconnectNow() {
        sessionHandler.post {
            reconnectNowOnWorker()
        }
    }

    private fun reconnectNowOnWorker() {
        val target = wantedTarget ?: return
        val hasPendingTimer = retryRunnable != null
        cancelRetryOnWorker()
        if (transport != null) return
        if (!hasPendingTimer && _connecting.value) return
        val attemptId = connectAttemptSeq.get()
        startAttemptOnWorker(
            attemptId = attemptId,
            target = target,
            tryNo = 1,
            maxTries = 1,
            dropped = stayInWorkspaceOnDrop || _linkState.value.dropped
        )
    }

    /** Cancels any active/pending reconnect and returns cleanly to the Connect screen. */
    fun cancelReconnect() {
        disconnect(null)
    }

    fun claimStartupAutoConnect(): Boolean = startupAutoConnect.claim()

    /** Called after an explicit grant (or from Settings). Never requests permissions itself. */
    fun resumeAfterBlePermission() {
        sessionHandler.post { resumeAfterBlePermissionOnWorker() }
    }

    private fun resumeAfterBlePermissionOnWorker() {
        val eligible = ReconnectPolicy.mayResumePermissionBlockedLink(
            wantedTarget is ConnectTarget.Ble, _linkState.value, mayConnectBle(appContext)
        )
        if (eligible) reconnectNowOnWorker()
    }

    private var alertFocusLink = 0L
    private var alertFocusPeer: String? = null
    private val renewAlertFocus = Runnable { syncAlertFocusOnWorker(force = true) }

    /** This focus lease suppresses only the buzzer for one matching peer.
     * Firmware keeps responsibility for RX notifications when the app is absent. */
    private fun hasPhysicalBleForAlertFocus(): Boolean =
        (wantedTarget as? ConnectTarget.Ble)?.isRelay == false &&
            transport != null && muxedBleTransport === transport

    private fun syncAlertFocusOnWorker(force: Boolean = false) {
        val alerts = cachedMeta.companionAlerts
        val link = alerts.link.takeIf {
            alerts.focusSupported && cachedMeta.status == SessionStatus.READY &&
                hasPhysicalBleForAlertFocus()
        } ?: 0L
        val key = viewedConversation?.takeIf { it.startsWith("c:") }?.substring(2)
            ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c.lowercaseChar() in 'a'..'f' } }
            ?.takeIf { _isAppForeground.value && link != 0L }
        if (link != alertFocusLink) {
            sessionHandler.removeCallbacks(renewAlertFocus)
            alertFocusLink = link
            alertFocusPeer = null
        }
        if (key == null && alertFocusPeer == null) return
        if (!force && key == alertFocusPeer) return
        sessionHandler.removeCallbacks(renewAlertFocus)
        val s = sessionRef ?: return
        alertFocusPeer = key
        val bytes = key?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray() ?: byteArrayOf()
        executeOnWorker(s.companionAlerts(link.toUInt(), 4u, bytes, System.currentTimeMillis()))
        if (key != null) {
            sessionHandler.removeCallbacks(renewAlertFocus)
            sessionHandler.postDelayed(renewAlertFocus, 5_000L)
        }
    }

    fun onAppForeground() {
        val wasForeground = _isAppForeground.value
        _isAppForeground.value = true
        sessionHandler.post {
            if (!wasForeground) {
                val conv = viewedConversation
                if (conv != null) {
                    MessageNotifier.withdraw(appContext, cachedMeta.selfInfo?.publicKey.orEmpty(), conv)
                    val unreadNow = unreadByConv[conv] ?: 0
                    executeOnWorker(requireSession().setViewing(conv, viewedAtBottom && unreadNow == 0))
                }
            }
            if (cachedMeta.status == SessionStatus.READY) {
                syncMessagesOnWorker()
                syncPeerDataOnWorker()
            }
            syncAlertFocusOnWorker()
            if (_linkState.value.needsBluetoothPermission) {
                resumeAfterBlePermissionOnWorker()
            } else if (_linkState.value.dropped && retryRunnable != null) {
                reconnectNowOnWorker()
            }
        }
    }

    /** Called by MainActivity when the app moves to the background. */
    fun onAppBackground() {
        _isAppForeground.value = false
        DraftsStore.flushAsync()
        LinkPreviewStore.flushDiskCacheAsync()
        val logsNow = _logs.value
        sessionHandler.post {
            sessionRef?.let { s ->
                executeOnWorker(s.setViewing(null, false))
                s.flushDb().takeIf { it.isNotEmpty() }?.let { executeOnWorker(it) }
            }
            syncAlertFocusOnWorker()
            writeLogsToDiskOnWorker(logsNow)
        }
    }

    fun syncMessages() {
        sessionHandler.post { syncMessagesOnWorker() }
    }

    fun syncPeerData() {
        sessionHandler.post { syncPeerDataOnWorker() }
    }

    private fun syncMessagesOnWorker() {
        if (cachedMeta.status != SessionStatus.READY) return
        executeOnWorker(requireSession().fromRadio(byteArrayOf(PUSH_MSG_WAITING_BYTE), System.currentTimeMillis()))
    }

    private fun syncPeerDataOnWorker() {
        if (cachedMeta.status != SessionStatus.READY || !cachedMeta.supportsMiniApps) return
        executeOnWorker(
            requireSession().fromRadio(
                byteArrayOf(PUSH_MCRS_BYTE, MCRS_SUB_PEER_DATA_WAITING_BYTE),
                System.currentTimeMillis()
            )
        )
    }

    // ---- BLE Relay Sharing Hook ----

    private fun currentSharingServiceState(): String? {
        if (!BleRelayServer.shared.isOwnedBy(slotId)) return null
        return when (BleRelayServer.shared.state.value) {
            RelayServerState.CONNECTED -> MeshRelayService.SHARING_CONNECTED
            RelayServerState.WAITING -> MeshRelayService.SHARING_WAITING
            RelayServerState.OFF, RelayServerState.ERROR -> null
        }
    }

    fun currentRadioNotificationLabel(): String =
        _snapshot.value.selfInfo?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: _activeTargetLabel.value?.trim()?.takeIf { it.isNotEmpty() }
            ?: _transportLabel.value?.removePrefix("BLE ")?.trim()?.takeIf { it.isNotEmpty() }
            ?: ""

    fun currentRelaySlotInfo(): MeshRelayService.SlotRelayInfo? {
        val activeDemo = wantedTarget is ConnectTarget.Demo || transport is DemoTransport
        if (activeDemo) return null
        val link = _linkState.value
        if (link.needsBluetoothPermission) return null
        val live = transport != null || link.reconnecting || link.dropped || _snapshot.value.status == SessionStatus.READY
        if (!live) return null
        val reconnecting = link.reconnecting || link.dropped || _snapshot.value.status != SessionStatus.READY
        return MeshRelayService.SlotRelayInfo(
            label = currentRadioNotificationLabel(),
            reconnecting = reconnecting,
            sharingState = currentSharingServiceState()
        )
    }

    private fun syncRelayServiceNotification(reconnectingOverride: Boolean? = null) {
        if (multiHost != null) {
            multiHost.onSlotRelayStateChanged(slotId)
            return
        }
        val label = _transportLabel.value
        val activeDemo = wantedTarget is ConnectTarget.Demo || transport is DemoTransport
        if (activeDemo) return
        val isOnlineOrReconnecting = transport != null || _linkState.value.reconnecting || reconnectingOverride == true
        if (!isOnlineOrReconnecting && label == null) return
        val reconnecting = reconnectingOverride ?: (_linkState.value.reconnecting || _linkState.value.dropped)
        MeshRelayService.update(
            context = appContext,
            radioLabel = currentRadioNotificationLabel(),
            reconnecting = reconnecting,
            sharingState = currentSharingServiceState()
        )
    }

    private fun stopRelayServiceIfStandalone() {
        if (multiHost != null) {
            multiHost.onSlotRelayStateChanged(slotId)
        } else {
            MeshRelayService.stop(appContext)
        }
    }

    private fun startRelayServiceIfStandalone(radioLabel: String) {
        if (multiHost != null) {
            multiHost.onSlotRelayStateChanged(slotId)
        } else {
            MeshRelayService.start(
                context = appContext,
                radioLabel = radioLabel,
                reconnecting = false,
                sharingState = currentSharingServiceState()
            )
        }
    }

    private fun defaultBleRelayBridge(): RadioRelayBridge = object : RadioRelayBridge {
        override fun setSharingEnabled(enabled: Boolean, radioName: String?) {
            if (!BleRelayServer.shared.canAttachSlot(slotId) && enabled) {
                return
            }
            if (!radioName.isNullOrBlank()) {
                BleRelayServer.shared.updateRadioName(radioName, slotId)
            }
            if (BleRelayServer.shared.isOwnedBy(slotId)) {
                BleRelayServer.shared.setSharing(appContext, enabled)
            }
            syncRelayServiceNotification()
        }

        override fun onRadioFrame(frame: ByteArray) {
            if (BleRelayServer.shared.isOwnedBy(slotId)) {
                BleRelayServer.shared.onRadioFrame(frame)
            }
        }

        override fun onRadioDisconnected() {
            BleRelayServer.shared.stopForSlot(slotId)
        }
    }

    fun attachRelayBridge(bridge: RadioRelayBridge?) {
        relayBridge = bridge
        if (bridge == null) {
            _relayShareStatus.value = RelayShareStatus.OFF
        } else if (AppSettingsStore.current.shareRadioEnabled && _snapshot.value.status == SessionStatus.READY) {
            bridge.setSharingEnabled(true, _snapshot.value.selfInfo?.name)
        }
    }

    fun updateRelayShareStatus(status: RelayShareStatus) {
        _relayShareStatus.value = status
    }

    fun setShareRadioEnabled(enabled: Boolean) {
        AppSettingsStore.update { it.copy(shareRadioEnabled = enabled) }
        val bridge = relayBridge
        if (bridge != null) {
            bridge.setSharingEnabled(enabled, _snapshot.value.selfInfo?.name)
        } else {
            _relayShareStatus.value = if (enabled && _snapshot.value.status == SessionStatus.READY) {
                RelayShareStatus.WAITING
            } else {
                RelayShareStatus.OFF
            }
        }
    }

    /** Turns bidirectional shared-settings sync on or off (`sharedSettings.ts#setSharedSettings`). */
    fun setSharedSettingsEnabled(enabled: Boolean) {
        AppSettingsStore.update { it.copy(sharedSettingsEnabled = enabled) }
        sharedSettingsSync.onEnabledChanged(enabled)
    }

    /** Sends a `PEER_ENTRY` frame (`s:<key>` or `r:<conv>`) to the peer sharing this radio. */
    fun tellPeer(key: String, value: ByteArray) {
        val copy = value.clone()
        sessionHandler.post {
            val s = sessionRef ?: return@post
            executeOnWorker(s.tellPeer(key, copy, System.currentTimeMillis()))
        }
    }

    private fun loadSavedTargetFromPrefs(): ConnectTarget? {
        return when (appPrefs.getString(PREF_LAST_KIND, null)) {
            "ble" -> {
                val addr = appPrefs.getString(PREF_LAST_ADDR, null)?.takeIf { it.isNotBlank() } ?: return null
                val name = appPrefs.getString(PREF_LAST_NAME, null)?.takeIf { it.isNotBlank() } ?: addr
                val isRelay = appPrefs.getBoolean(PREF_LAST_IS_RELAY, false)
                ConnectTarget.Ble(addr, name, isRelay = isRelay)
            }
            "tcp" -> {
                val host = appPrefs.getString(PREF_LAST_HOST, null)?.takeIf { it.isNotBlank() } ?: return null
                val port = appPrefs.getInt(PREF_LAST_PORT, AppSettingsStore.DEFAULT_TCP_PORT)
                ConnectTarget.Tcp(host, port)
            }
            "demo" -> ConnectTarget.Demo(throughPhone = false)
            "demo_phone" -> ConnectTarget.Demo(throughPhone = true)
            else -> null
        }
    }

    private fun buildTransport(target: ConnectTarget): RadioTransport = when (target) {
        is ConnectTarget.Ble -> BleTransport(appContext, target.address, target.name)
        is ConnectTarget.Tcp -> TcpTransport(target.host, target.port)
        is ConnectTarget.Demo -> DemoTransport(throughPhone = target.throughPhone)
    }

    private fun cancelConnectDoneBeatOnWorker() {
        connectDoneRunnable?.let { sessionHandler.removeCallbacks(it) }
        connectDoneRunnable = null
    }

    private fun cancelOpenTimeoutOnWorker() {
        openTimeoutRunnable?.let { sessionHandler.removeCallbacks(it) }
        openTimeoutRunnable = null
    }

    private fun cancelRetryOnWorker() {
        retryRunnable?.let { sessionHandler.removeCallbacks(it) }
        retryRunnable = null
    }

    private fun enterConnectDoneOnWorker(attemptId: Long) {
        if (connectAttemptSeq.get() != attemptId) return
        val cur = _connectStage.value
        if (cur == ConnectStage.READY || cur == ConnectStage.DONE || cur == ConnectStage.IDLE) return
        cancelConnectDoneBeatOnWorker()
        _connectStage.value = ConnectStage.DONE
        val finish = Runnable {
            connectDoneRunnable = null
            if (connectAttemptSeq.get() == attemptId && _connectStage.value == ConnectStage.DONE) {
                _connectStage.value = ConnectStage.READY
            }
        }
        connectDoneRunnable = finish
        sessionHandler.postDelayed(finish, CONNECT_DONE_BEAT_MS)
    }

    private fun advanceConnectStageOnCommandOnWorker(cmd: Int) {
        val cur = _connectStage.value
        val nextStage = ConnectStageMachine.onOutgoingCommand(cur, cmd)
        if (nextStage == cur) return
        if (nextStage == ConnectStage.DONE) {
            enterConnectDoneOnWorker(connectAttemptSeq.get())
        } else {
            _connectStage.value = nextStage
        }
    }

    private fun connectTarget(target: ConnectTarget, dropped: Boolean) {
        startupAutoConnect.claim()
        val attemptId = connectAttemptSeq.incrementAndGet()
        val maxTries = if (target is ConnectTarget.Demo) 1 else ReconnectPolicy.CONNECT_TRIES
        _activeTargetLabel.value = target.label
        if (!dropped) {
            // Enter step 1 synchronously so the progress bar appears on the tap frame and never
            // drops back to idle or a previous error while the worker tears down any old transport.
            _connectStage.value = ConnectStage.TRANSPORT
            _connecting.value = true
            _linkState.value = LinkReconnectState(
                dropped = false,
                reconnecting = false,
                connectTry = 1,
                connectMaxTries = maxTries
            )
        }
        sessionHandler.post {
            if (connectAttemptSeq.get() != attemptId) return@post
            wantedTarget = target
            stayInWorkspaceOnDrop = dropped
            startAttemptOnWorker(
                attemptId = attemptId,
                target = target,
                tryNo = 1,
                maxTries = maxTries,
                dropped = dropped
            )
        }
    }

    private fun startAttemptOnWorker(
        attemptId: Long,
        target: ConnectTarget,
        tryNo: Int,
        maxTries: Int,
        dropped: Boolean
    ) {
        if (connectAttemptSeq.get() != attemptId) return
        cancelOpenTimeoutOnWorker()
        cancelRetryOnWorker()
        suppressSnapshotError = true
        currentTryNo = tryNo
        currentMaxTries = maxTries
        currentAttemptDropped = dropped
        currentLinkPublicKey = null
        currentAttemptTransportConnected = false
        currentAttemptReachedReady = false

        teardownForConnectOnWorker()
        val expectedKey = expectedRadioKeyForTarget(target)
        if (expectedKey != null && multiHost?.isRadioKeyOwnedByOther(slotId, expectedKey) != true) {
            switchSessionDbOnWorker(expectedKey, publish = false)
        }

        val next = buildTransport(target)
        transport = next
        _transportLabel.value = next.label
        _activeTargetLabel.value = target.label

        if (!dropped) {
            _connectStage.value = ConnectStage.TRANSPORT
            _connecting.value = true
            _linkState.value = LinkReconnectState(
                dropped = false,
                reconnecting = false,
                attempt = 0,
                nextRetryAtMs = null,
                btOff = false,
                needsPairing = false,
                connectTry = tryNo,
                connectMaxTries = maxTries,
                lastError = null
            )
        } else {
            _connectStage.value = ConnectStage.READY
            _connecting.value = false
            _linkState.value = _linkState.value.copy(
                dropped = true,
                reconnecting = true,
                nextRetryAtMs = null,
                needsPairing = false,
                needsBluetoothPermission = false
            )
        }

        appendLog("Connecting (${tryNo}/${maxTries}): ${next.label}")

        val timeoutRunnable = Runnable {
            openTimeoutRunnable = null
            if (transport !== next || connectAttemptSeq.get() != attemptId) return@Runnable
            val msg = OmmeshI18n.t(
                "connect.error.noAnswer",
                "what" to target.label,
                "seconds" to (ReconnectPolicy.OPEN_TIMEOUT_MS / 1000L).toInt()
            )
            transport = null
            runCatching { next.close() }
            handleTransportClosedOnWorker(
                attemptId = attemptId,
                target = target,
                tryNo = tryNo,
                maxTries = maxTries,
                dropped = dropped,
                reachedReadyThisAttempt = false,
                reason = msg
            )
        }
        openTimeoutRunnable = timeoutRunnable
        sessionHandler.postDelayed(timeoutRunnable, ReconnectPolicy.OPEN_TIMEOUT_MS)

        val isCurrentTransport = { transport === next && connectAttemptSeq.get() == attemptId }
        fun enqueueInboundFrame(frame: ByteArray) {
            if (!isCurrentTransport()) return
            pendingFrames.add(next, attemptId, frame)
            scheduleFrameDrain()
        }

        val useBleMux = target is ConnectTarget.Ble && !target.isRelay && BleRelayServer.shared.canAttachSlot(slotId)

        next.start(
            onConnected = connected@{
                if (!isCurrentTransport()) return@connected
                // Claim the relay mux slot and enqueue radioUp() on the dedicated relay worker
                // BEFORE posting session.connect() so no inbound BLE frame can race ahead.
                if (useBleMux && target is ConnectTarget.Ble && BleRelayServer.shared.canAttachSlot(slotId)) {
                    muxedBleTransport = next
                    val wantShare = AppSettingsStore.current.shareRadioEnabled &&
                        BleRelayServer.hasServerPermissions(appContext)
                    BleRelayServer.shared.attachRadio(
                        context = appContext,
                        radioAddress = target.address,
                        radioName = target.name.removePrefix("MeshCore-").ifBlank { target.name },
                        share = wantShare,
                        onSendToRadio = next::writeFrame,
                        onPageFrame = { pageFrame ->
                            if (muxedBleTransport === next) {
                                enqueueInboundFrame(pageFrame)
                            }
                        },
                        onPageWriteDone = { writeId, ok, err ->
                            sessionHandler.post {
                                if (transport !== next) return@post
                                executeOnWorker(
                                    requireSession().writeDone(
                                        writeId.toULong(),
                                        ok,
                                        err,
                                        System.currentTimeMillis()
                                    )
                                )
                            }
                        },
                        slotId = slotId,
                        expectedRadioKey = currentLinkPublicKey
                    )
                }
                sessionHandler.post {
                    if (transport !== next || connectAttemptSeq.get() != attemptId) return@post
                    cancelOpenTimeoutOnWorker()
                    if (!dropped && !stayInWorkspaceOnDrop) {
                        // Advance directly from TRANSPORT (1/3) to HELLO (2/3) before starting
                        // the foreground service or handshake so the card never flashes back to
                        // the idle "Connect" button or stale error state.
                        _connectStage.value = ConnectStage.HELLO
                    }
                    currentAttemptTransportConnected = true
                    appendLog("Transport connected: ${next.label}")
                    executeOnWorker(requireSession().connect(System.currentTimeMillis()))
                    suppressSnapshotError = false
                    // Publish CONNECTING snapshot immediately before clearing _connecting so
                    // observers never see a transient (connecting=false, status=DISCONNECTED) gap.
                    publishUiNow()
                    _connecting.value = false
                    if (next !is DemoTransport) {
                        startRelayServiceIfStandalone(
                            target.label.removePrefix("MeshCore-").ifBlank { target.label }
                        )
                    }
                }
            },
            onFrame = frame@{ frame ->
                if (!isCurrentTransport()) return@frame
                if (muxedBleTransport === next) {
                    BleRelayServer.shared.onRadioFrame(frame, isCurrentTransport)
                } else {
                    enqueueInboundFrame(frame)
                }
            },
            onClosed = { reason ->
                if (muxedBleTransport === next) {
                    muxedBleTransport = null
                }
                sessionHandler.post {
                    if (transport !== next) return@post
                    // The TCP reader posted every accepted frame before remote EOF. A
                    // previously scheduled drain may still have more than one batch.
                    if (next is TcpTransport) {
                        while (transport === next && pendingFrames.isNotEmpty()) {
                            drainFramesOnWorker(next, reschedule = false)
                        }
                        // Flush any handshake failure metadata (e.g. APP_START ERR_UNSUPPORTED_CMD)
                        // immediately instead of letting UI publish throttling lose it to EOF.
                        if (transport === next && metaDirty) {
                            publishUiNow()
                        }
                    }
                    if (transport !== next) return@post
                    transport = null
                    runCatching { next.close() }
                    handleTransportClosedOnWorker(
                        attemptId = attemptId,
                        target = target,
                        tryNo = tryNo,
                        maxTries = maxTries,
                        dropped = dropped,
                        reachedReadyThisAttempt = currentAttemptReachedReady,
                        reason = reason,
                        failure = radioConnectFailure(target is ConnectTarget.Ble, next.lastError)
                    )
                }
            }
        )
    }

    private fun handleTransportClosedOnWorker(
        attemptId: Long,
        target: ConnectTarget,
        tryNo: Int,
        maxTries: Int,
        dropped: Boolean,
        reachedReadyThisAttempt: Boolean,
        reason: String?,
        failure: RadioConnectFailure = RadioConnectFailure.TRANSIENT
    ) {
        cancelConnectDoneBeatOnWorker()
        cancelOpenTimeoutOnWorker()
        muxedBleTransport = null
        pendingFrames.clear()
        drainScheduled.set(false)
        _transportLabel.value = null
        clearTimersOnWorker()
        val wasTransportConnected = currentAttemptTransportConnected
        currentAttemptTransportConnected = false
        appendLog(formatDisconnectLogLine(wasTransportConnected, reason))

        if (connectAttemptSeq.get() != attemptId) {
            return
        }

        val wasDroppedOrOnline = reachedReadyThisAttempt || stayInWorkspaceOnDrop || dropped
        if (wasDroppedOrOnline && target !is ConnectTarget.Demo) {
            if (target is ConnectTarget.Ble && !target.isRelay) {
                BleRelayServer.shared.onRadioDownForSlot(slotId)
            } else {
                relayBridge?.onRadioDisconnected()
            }
            stayInWorkspaceOnDrop = true
            currentAttemptReachedReady = false
            _connecting.value = false
            // Keep ConnectStage.READY so Workspace stays mounted over cached history.
            _connectStage.value = ConnectStage.READY
            suppressSnapshotError = true
            executeOnWorker(requireSession().disconnect(reason, System.currentTimeMillis()))
            val (nextLinkState, delayMs) = ReconnectPolicy.nextDroppedState(
                prev = _linkState.value,
                reason = reason,
                nowMs = System.currentTimeMillis(),
                failure = failure
            )
            _linkState.value = nextLinkState
            if (!nextLinkState.needsBluetoothPermission && failure != RadioConnectFailure.UNSUPPORTED_COMPANION) {
                syncRelayServiceNotification(reconnectingOverride = true)
            } else {
                // This failure needs user action. No background retry is running.
                stopRelayServiceIfStandalone()
            }
            if (delayMs != null) {
                val r = Runnable {
                    retryRunnable = null
                    startAttemptOnWorker(
                        attemptId = attemptId,
                        target = target,
                        tryNo = 1,
                        maxTries = 1,
                        dropped = true
                    )
                }
                retryRunnable = r
                sessionHandler.postDelayed(r, delayMs)
            }
            publishUiNow()
            return
        }

        stopRelayServiceIfStandalone()
        relayBridge?.onRadioDisconnected()

        if (!wasDroppedOrOnline && ReconnectPolicy.shouldRetryInitialConnect(tryNo, maxTries, failure)) {
            appendLog("Attempt $tryNo/$maxTries failed${reason?.let { ": $it" } ?: ""}, retrying…")
            executeOnWorker(requireSession().disconnect(null, System.currentTimeMillis()))
            val nextTry = tryNo + 1
            val r = Runnable {
                retryRunnable = null
                startAttemptOnWorker(
                    attemptId = attemptId,
                    target = target,
                    tryNo = nextTry,
                    maxTries = maxTries,
                    dropped = false
                )
            }
            retryRunnable = r
            sessionHandler.postDelayed(r, CONNECT_RETRY_SETTLE_MS)
            return
        }

        _connecting.value = false
        _connectStage.value = ConnectStage.IDLE
        _linkState.value = LinkReconnectState(
            dropped = false,
            reconnecting = false,
            attempt = 0,
            nextRetryAtMs = null,
            btOff = failure == RadioConnectFailure.BLUETOOTH_OFF,
            needsPairing = failure == RadioConnectFailure.PAIRING,
            needsBluetoothPermission = failure == RadioConnectFailure.BLUETOOTH_PERMISSION,
            connectTry = 0,
            connectMaxTries = maxTries,
            lastError = reason
        )
        suppressSnapshotError = reason == null
        executeOnWorker(requireSession().disconnect(reason, System.currentTimeMillis()))
        publishUiNow()
    }

    private fun teardownForConnectOnWorker() {
        cancelConnectDoneBeatOnWorker()
        cancelOpenTimeoutOnWorker()
        val current = transport
        transport = null
        muxedBleTransport = null
        lastPeerHelloFrame = null
        pendingFrames.clear()
        drainScheduled.set(false)
        _transportLabel.value = null
        clearTimersOnWorker()
        if (stayInWorkspaceOnDrop && wantedTarget is ConnectTarget.Ble && !(wantedTarget as ConnectTarget.Ble).isRelay) {
            BleRelayServer.shared.onRadioDownForSlot(slotId)
        } else {
            stopRelayServiceIfStandalone()
            relayBridge?.onRadioDisconnected()
        }
        current?.close()
        executeOnWorker(requireSession().disconnect(null, System.currentTimeMillis()))
    }

    private fun handleInboundSelfInfoSwitchOnWorker(
        frames: List<ByteArray>,
        expectedTransport: RadioTransport,
        now: Long
    ): Boolean {
        for (frame in frames) {
            if (frame.size >= 2 && frame[0] == PUSH_PEER_BYTE && frame[1] == PEER_HELLO_SUB_BYTE) {
                lastPeerHelloFrame = frame.clone()
            }
        }
        var incomingKey: String? = null
        for (frame in frames) {
            val pk = RadioDbStore.extractSelfInfoPublicKeyHex(frame)
            if (pk != null) {
                incomingKey = pk
                break
            }
        }
        if (incomingKey == null) return false
        val normIncoming = RadioDbStore.normalizeRadioKey(incomingKey)
        currentLinkPublicKey = normIncoming
        if (wantedTarget is ConnectTarget.Demo || expectedTransport is DemoTransport) return false
        BleRelayServer.shared.confirmRadioKey(normIncoming, slotId)
        multiHost?.claimRadioKey(slotId, normIncoming, _transportLabel.value)
        if (normIncoming == activeDbRadioKey) return false

        Log.i(TAG, "Identified radio $normIncoming on open link (active DB was $activeDbRadioKey); switching DB")
        pendingFrames.clear()
        drainScheduled.set(false)
        switchSessionDbOnWorker(normIncoming, publish = false)
        executeOnWorker(requireSession().connect(now))
        lastPeerHelloFrame?.let { hello ->
            executeOnWorker(requireSession().fromRadioBuffered(hello, now))
        }
        return true
    }

    private fun scheduleFrameDrain() {
        if (!drainScheduled.compareAndSet(false, true)) return
        sessionHandler.post {
            val active = transport
            if (active == null) {
                // Inactive callbacks can race disconnect. Do not let a stale scheduled
                // drain own the wakeup flag after the next link appears.
                drainScheduled.set(false)
            } else {
                drainFramesOnWorker(active)
            }
        }
    }

    private fun drainFramesOnWorker(expectedTransport: RadioTransport, reschedule: Boolean = true) {
        // Old drains may still be posted during teardown. The new connection owns
        // its queue and scheduling flag; teardown already discarded the old frames.
        if (transport !== expectedTransport) return
        drainScheduled.set(false)
        val epoch = connectAttemptSeq.get()
        fun poll(): ByteArray? = pendingFrames.poll(expectedTransport, epoch)?.also { frame ->
            if (frame.isNotEmpty() && (frame[0].toInt() and 0xFF) == PUSH_CONTACTS_FULL_BYTE) {
                _contactsFull.value = true
            }
        }
        val first = poll() ?: return
        val second = poll()
        val now = System.currentTimeMillis()
        if (second == null) {
            if (handleInboundSelfInfoSwitchOnWorker(listOf(first), expectedTransport, now)) {
                return
            }
            executeOnWorker(requireSession().fromRadioBuffered(first, now))
        } else {
            val batch = ArrayList<ByteArray>(32)
            batch.add(first)
            batch.add(second)
            while (batch.size < FRAME_BATCH_MAX) {
                val next = poll() ?: break
                batch.add(next)
            }
            if (handleInboundSelfInfoSwitchOnWorker(batch, expectedTransport, now)) {
                return
            }
            executeOnWorker(requireSession().fromRadioBatch(batch, now))
        }
        if (reschedule && pendingFrames.isNotEmpty()) scheduleFrameDrain()
    }

    fun disconnect(reason: String? = null) {
        startupAutoConnect.claim()
        val attemptId = connectAttemptSeq.incrementAndGet()
        _connecting.value = false
        _connectStage.value = ConnectStage.IDLE
        _activeTargetLabel.value = null
        _linkState.value = LinkReconnectState()
        sessionHandler.post {
            if (connectAttemptSeq.get() != attemptId) return@post
            disconnectOnWorker(reason)
        }
    }

    private fun disconnectOnWorker(reason: String?) {
        cancelConnectDoneBeatOnWorker()
        cancelOpenTimeoutOnWorker()
        cancelRetryOnWorker()
        wantedTarget = null
        stayInWorkspaceOnDrop = false
        currentAttemptTransportConnected = false
        currentAttemptReachedReady = false
        val current = transport
        transport = null
        muxedBleTransport = null
        lastPeerHelloFrame = null
        pendingFrames.clear()
        drainScheduled.set(false)
        _transportLabel.value = null
        _activeTargetLabel.value = null
        _connecting.value = false
        _connectStage.value = ConnectStage.IDLE
        _linkState.value = LinkReconnectState()
        suppressSnapshotError = reason == null
        clearTimersOnWorker()
        stopRelayServiceIfStandalone()
        relayBridge?.onRadioDisconnected()
        current?.close()
        executeOnWorker(requireSession().disconnect(reason, System.currentTimeMillis()))
        publishUiNow()
    }

    fun focus(conversationId: String?) {
        if (!conversationId.isNullOrBlank()) {
            MessageNotifier.withdraw(appContext, _snapshot.value.selfInfo?.publicKey.orEmpty(), conversationId)
        }
        sessionHandler.post {
            viewedConversation = conversationId?.takeIf { it.isNotBlank() }
            viewedAtBottom = viewedConversation != null
            executeOnWorker(requireSession().focus(conversationId))
            syncAlertFocusOnWorker()
        }
    }

    /**
     * Tracks the conversation currently mounted on screen without immediately clearing its
     * unread count; messages are marked read as they scroll into view via [markReadUpTo].
     */
    fun setViewing(conversationId: String?, atBottom: Boolean) {
        val normalized = conversationId?.takeIf { it.isNotBlank() }
        if (normalized != null && _isAppForeground.value) {
            MessageNotifier.withdraw(appContext, _snapshot.value.selfInfo?.publicKey.orEmpty(), normalized)
        }
        sessionHandler.post {
            viewedConversation = normalized
            viewedAtBottom = normalized != null && atBottom
            val active = if (_isAppForeground.value) normalized else null
            executeOnWorker(requireSession().setViewing(active, active != null && atBottom))
            syncAlertFocusOnWorker()
        }
    }

    /** Advances the read watermark of [conversationId] through [messageId] (inclusive). */
    fun markReadUpTo(conversationId: String, messageId: String) {
        if (conversationId.isBlank() || messageId.isBlank()) return
        sessionHandler.post {
            executeOnWorker(requireSession().markReadUpTo(conversationId, messageId))
        }
    }

    /** Explicitly clears all unread messages and unread reactions in [conversationId]. */
    fun markRead(conversationId: String) {
        if (conversationId.isBlank()) return
        MessageNotifier.withdraw(appContext, _snapshot.value.selfInfo?.publicKey.orEmpty(), conversationId)
        sessionHandler.post {
            executeOnWorker(requireSession().markRead(conversationId))
        }
    }

    fun sendDirect(contactPubKeyHex: String, text: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().sendDirect(contactPubKeyHex, text, System.currentTimeMillis()))
        }
    }

    fun sendDirectOptions(
        contactPubKeyHex: String,
        text: String,
        flood: Boolean = false,
        original: String? = null
    ) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().sendDirectOptions(
                    contactPubKeyHex,
                    text,
                    flood,
                    original,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun sendChannel(channelIndex: Int, text: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().sendChannel(channelIndex.toUByte(), text, System.currentTimeMillis()))
        }
    }

    fun sendChannelOptions(
        channelIndex: Int,
        text: String,
        original: String? = null
    ) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().sendChannelOptions(
                    channelIndex.coerceIn(0, 255).toUByte(),
                    text,
                    original,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun setSendTries(tries: Int) {
        val clamped = tries.coerceIn(OmmeshAppPrefs.SEND_TRIES_MIN, OmmeshAppPrefs.SEND_TRIES_MAX)
        sessionHandler.post {
            executeOnWorker(requireSession().setSendTries(clamped.toUByte()))
        }
    }

    fun discardQueuedMessage(conversationId: String, messageId: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().discardQueuedMessage(conversationId, messageId))
        }
    }

    fun cancelMessageRetry(conversationId: String, messageId: String) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().cancelMessageRetry(conversationId, messageId, System.currentTimeMillis())
            )
        }
    }

    fun sendReaction(conversationId: String, messageId: String, emoji: String) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().sendReaction(
                    conversationId,
                    messageId,
                    emoji,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun markReactionsRead(conversationId: String, messageIds: List<String> = emptyList()) {
        sessionHandler.post {
            executeOnWorker(requireSession().markReactionsRead(conversationId, messageIds))
        }
    }

    fun retryReaction(conversationId: String, messageId: String, emoji: String) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().retryReaction(
                    conversationId,
                    messageId,
                    emoji,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun clearUnreadReactions(conversationId: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().clearUnreadReactions(conversationId))
        }
    }

    fun deleteMessage(conversationId: String, messageId: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().deleteMessage(conversationId, messageId))
        }
    }

    fun retryMessage(conversationId: String, messageId: String, flood: Boolean = false) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().retryMessage(conversationId, messageId, flood, System.currentTimeMillis())
            )
        }
    }

    fun addContactByKey(publicKeyHex: String, name: String, kind: Int = 1) {
        appendLog("Добавлен контакт: ${name.ifBlank { publicKeyHex.take(8) }}")
        sessionHandler.post {
            executeOnWorker(
                requireSession().addContactByKey(
                    publicKeyHex,
                    name,
                    kind.coerceIn(0, 255).toUByte(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun addHeardContact(publicKeyHex: String, kind: Int = 2) {
        appendLog("Добавлен услышанный узел: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(
                requireSession().addHeardContact(
                    publicKeyHex,
                    kind.coerceIn(0, 255).toUByte(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun setContactFavourite(publicKeyHex: String, favourite: Boolean) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().setContactFavourite(publicKeyHex, favourite, System.currentTimeMillis())
            )
        }
    }

    fun renameContact(publicKeyHex: String, name: String) {
        appendLog("Переименование узла ${publicKeyHex.take(8)}: $name")
        sessionHandler.post {
            executeOnWorker(
                requireSession().renameContact(publicKeyHex, name, System.currentTimeMillis())
            )
        }
    }

    fun shareContact(publicKeyHex: String) {
        appendLog("Отправка контакта в эфир: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().shareContact(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun resync() {
        appendLog("Повторная синхронизация с радио…")
        sessionHandler.post {
            executeOnWorker(requireSession().resync(System.currentTimeMillis()))
        }
    }

    fun setDevicePin(pin: Int) {
        appendLog(if (pin == 0) "Bluetooth PIN cleared" else "Updating Bluetooth PIN…")
        sessionHandler.post {
            executeOnWorker(
                requireSession().setDevicePin(pin.coerceIn(0, 999_999).toUInt(), System.currentTimeMillis())
            )
        }
    }

    fun setDevicePinAndReboot(pin: Int) {
        appendLog(if (pin == 0) "Clearing Bluetooth PIN and rebooting…" else "Updating Bluetooth PIN and rebooting…")
        sessionHandler.post {
            executeOnWorker(
                requireSession().setDevicePinAndReboot(
                    pin.coerceIn(0, 999_999).toUInt(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun factoryReset() {
        appendLog("Factory resetting radio…")
        sessionHandler.post {
            executeOnWorker(requireSession().factoryReset(System.currentTimeMillis()))
        }
    }

    fun powerOff() {
        appendLog("Powering off radio…")
        sessionHandler.post {
            executeOnWorker(requireSession().powerOff(System.currentTimeMillis()))
        }
    }

    fun exportPrivateKey() {
        appendLog("Exporting radio private key…")
        sessionHandler.post {
            executeOnWorker(requireSession().exportPrivateKey(System.currentTimeMillis()))
        }
    }

    fun importPrivateKey(hex: String) {
        appendLog("Importing radio private key…")
        sessionHandler.post {
            executeOnWorker(requireSession().importPrivateKey(hex.trim(), System.currentTimeMillis()))
        }
    }

    fun importPrivateKeyExt(hex: String, name: String? = null, reboot: Boolean = true) {
        appendLog("Importing radio private key (reboot=$reboot)…")
        sessionHandler.post {
            executeOnWorker(
                requireSession().importPrivateKeyExt(
                    hex.trim(),
                    name?.trim()?.ifBlank { null },
                    reboot,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun setOtherParams(
        manualAdd: Int,
        telemBase: Int,
        telemLoc: Int,
        telemEnv: Int,
        advertLoc: Int,
        multiAcks: Int
    ) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().setOtherParams(
                    manualAdd.coerceIn(0, 255).toUByte(),
                    telemBase.coerceIn(0, 255).toUByte(),
                    telemLoc.coerceIn(0, 255).toUByte(),
                    telemEnv.coerceIn(0, 255).toUByte(),
                    advertLoc.coerceIn(0, 255).toUByte(),
                    multiAcks.coerceIn(0, 255).toUByte(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun setAutoAddConfig(config: Int, maxHops: Int) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().setAutoAddConfig(
                    config.coerceIn(0, 255).toUByte(),
                    maxHops.coerceIn(0, 255).toUByte(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun getAutoAddConfig() {
        sessionHandler.post {
            executeOnWorker(requireSession().getAutoAddConfig(System.currentTimeMillis()))
        }
    }

    fun getAllowedRepeatFreq() {
        sessionHandler.post {
            executeOnWorker(requireSession().getAllowedRepeatFreq(System.currentTimeMillis()))
        }
    }

    fun refreshTuning() {
        sessionHandler.post {
            executeOnWorker(requireSession().refreshTuning(System.currentTimeMillis()))
        }
    }

    fun setTuning(rxDelayBase: Double, airtimeFactor: Double) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().setTuning(rxDelayBase, airtimeFactor, System.currentTimeMillis())
            )
        }
    }

    fun refreshContacts(force: Boolean = false) {
        sessionHandler.post {
            executeOnWorker(requireSession().refreshContacts(force, System.currentTimeMillis()))
        }
    }

    fun syncOwnClock() {
        appendLog("Syncing radio clock…")
        sessionHandler.post {
            executeOnWorker(requireSession().syncOwnClock(System.currentTimeMillis()))
        }
    }

    fun syncTimeZone() {
        val nowMs = System.currentTimeMillis()
        val offsetMin = TimeZone.getDefault().getOffset(nowMs) / 60_000
        sessionHandler.post {
            executeOnWorker(requireSession().syncTimeZone(offsetMin, nowMs))
        }
    }

    fun refreshCustomVars() {
        sessionHandler.post {
            executeOnWorker(requireSession().refreshCustomVars(System.currentTimeMillis()))
        }
    }

    fun setCustomVar(name: String, value: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().setCustomVar(name, value, System.currentTimeMillis()))
        }
    }

    fun setTrusted(publicKeyHex: String, trusted: Boolean) {
        sessionHandler.post {
            executeOnWorker(requireSession().setTrusted(publicKeyHex, trusted, System.currentTimeMillis()))
        }
    }

    fun setRemoteControl(publicKeyHex: String, allowed: Boolean) {
        sessionHandler.post {
            executeOnWorker(requireSession().setRemoteControl(publicKeyHex, allowed, System.currentTimeMillis()))
        }
    }

    fun restoreContact(publicKeyHex: String) {
        appendLog("Restoring contact: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().restoreContact(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun forgetRemoved(publicKeyHex: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().forgetRemoved(publicKeyHex))
        }
    }

    fun readWifi() {
        sessionHandler.post {
            executeOnWorker(requireSession().readWifi(System.currentTimeMillis()))
        }
    }

    fun readWifiPassword() {
        sessionHandler.post {
            executeOnWorker(requireSession().readWifiPassword(System.currentTimeMillis()))
        }
    }

    fun setWifiEnabled(enabled: Boolean) {
        appendLog(if (enabled) "Enabling radio Wi-Fi…" else "Disabling radio Wi-Fi…")
        sessionHandler.post {
            executeOnWorker(requireSession().setWifiEnabled(enabled, System.currentTimeMillis()))
        }
    }

    fun setWifiNetwork(ssid: String, password: String) {
        appendLog("Saving radio Wi-Fi network: ${ssid.trim()}")
        sessionHandler.post {
            executeOnWorker(requireSession().setWifiNetwork(ssid, password, System.currentTimeMillis()))
        }
    }

    fun requestSensorSeries(publicKeyHex: String, windowSecs: Int) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().requestSensorSeries(
                    publicKeyHex,
                    windowSecs.coerceAtLeast(60).toUInt(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun watchSensor(publicKeyHex: String, thresholdsJson: String) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().watchSensor(publicKeyHex, thresholdsJson, System.currentTimeMillis())
            )
        }
    }

    fun unwatchSensor(publicKeyHex: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().unwatchSensor(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun forgetRadio() {
        val attemptId = connectAttemptSeq.incrementAndGet()
        _connecting.value = false
        _connectStage.value = ConnectStage.IDLE
        _activeTargetLabel.value = null
        _linkState.value = LinkReconnectState()
        sessionHandler.post {
            if (connectAttemptSeq.get() != attemptId) return@post
            val radioKey = cachedMeta.selfInfo?.publicKey
            disconnectOnWorker(null)
            appPrefs.edit()
                .remove(PREF_LAST_KIND)
                .remove(PREF_LAST_NAME)
                .remove(PREF_LAST_DETAIL)
                .remove(PREF_LAST_ADDR)
                .remove(PREF_LAST_HOST)
                .remove(PREF_LAST_PORT)
                .remove(PREF_LAST_SELF_JSON)
                .remove(PREF_LAST_DEVICE_JSON)
                .apply()
            if (!radioKey.isNullOrBlank()) {
                DraftsStore.clearRadio(radioKey)
            }
            knownContactKeys.clear()
            lastReadyRadioKey = null
            lastRememberedWifiSig = null
            lastCustomVars = emptyMap()
            lastSavedSelfName = null
            _contactsFull.value = false
            DirectShareManager.clearTargets(appContext)
            executeOnWorker(requireSession().forgetRadio(System.currentTimeMillis()))
            metaDirty = true
            publishUiNow()
        }
    }

    fun setRecordFrames(enabled: Boolean) {
        _recordingFrames.value = enabled
        sessionHandler.post {
            requireSession().setRecordFrames(enabled)
        }
    }

    fun recentFrames(): List<RawProtocolFrame> {
        val raw = sessionRef?.recentFramesJson() ?: return emptyList()
        return RawProtocolFrame.parseListJson(raw)
    }

    fun sendTelemetryReq(publicKeyHex: String? = null) {
        sessionHandler.post {
            executeOnWorker(requireSession().sendTelemetryReq(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun sendStatusReq(publicKeyHex: String) {
        appendLog("Запрос статуса узла: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().sendStatusReq(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun sendNodeDiscover(filter: Int = 0x04) {
        appendLog("Запрос «Кто меня слышит»…")
        sessionHandler.post {
            executeOnWorker(
                requireSession().sendNodeDiscover(filter.coerceIn(0, 255).toUByte(), System.currentTimeMillis())
            )
        }
    }

    fun stopNodeDiscover() {
        sessionHandler.post {
            executeOnWorker(requireSession().stopNodeDiscover())
        }
    }

    /** Sends a zero-hop prefix-only repeater discover for an active coverage survey. */
    fun sendSurveyAsk() {
        sessionHandler.post {
            executeOnWorker(requireSession().sendSurveyAsk(System.currentTimeMillis()))
        }
    }

    /** Sends a one-hop trace check to a single repeater during a coverage survey. */
    fun sendSurveyCheck(keyHex: String, hashBytes: Int) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().sendSurveyCheck(
                    keyHex,
                    hashBytes.coerceIn(1, 4).toUByte(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    /** Signs arbitrary bytes with the connected radio's Ed25519 key (returns lowercase hex signature). */
    suspend fun signData(data: ByteArray): Result<String> {
        val reqId = nextSignRequestId.getAndIncrement().toULong()
        val deferred = CompletableDeferred<Result<String>>()
        signWaiters[reqId] = deferred
        sessionHandler.post {
            runCatching {
                executeOnWorker(requireSession().signData(reqId, data, System.currentTimeMillis()))
            }.onFailure { err ->
                signWaiters.remove(reqId)?.complete(Result.failure(err))
            }
        }
        return deferred.await()
    }

    fun logout(publicKeyHex: String) {
        appendLog("Выход из узла: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().logout(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun exportHistoryJson(onResult: (String?) -> Unit) {
        sessionHandler.post {
            val json = runCatching {
                requireSession().exportHistoryJson("Ommesh Android", System.currentTimeMillis())
            }.getOrNull()
            main.post { onResult(json) }
        }
    }

    fun exportFullBackupJson(onResult: (String?, RestorePlanSummary?) -> Unit) {
        sessionHandler.post {
            val result = runCatching {
                val nowMs = System.currentTimeMillis()
                sharedSettingsSync.syncScopes()
                val appSettingsJson = sharedSettingsSync.engine.snapshot().toString()
                val session = requireSession()
                val json = session.exportFullBackupJson("Ommesh Android", appSettingsJson, nowMs)
                val plan = json?.let { RestorePlanSummary.fromJson(session.planBackupRestoreJson(it, nowMs)) }
                json to plan
            }.getOrElse { null to null }
            main.post { onResult(result.first, result.second) }
        }
    }

    fun planBackupRestore(backupJson: String): RestorePlanSummary? {
        val raw = sessionRef?.planBackupRestoreJson(backupJson, System.currentTimeMillis()) ?: return null
        return RestorePlanSummary.fromJson(raw)
    }

    fun restoreBackupParts(
        backupJson: String,
        parts: List<String>,
        expectedRadioKey: String,
        onDone: (Boolean, Boolean) -> Unit
    ) {
        sessionHandler.post {
            val nowMs = System.currentTimeMillis()
            val s = requireSession()
            val lowerParts = parts.map { it.trim().lowercase(Locale.ROOT) }
            val key = cachedMeta.selfInfo?.publicKey
            val plan = RestorePlanSummary.fromJson(s.planBackupRestoreJson(backupJson, nowMs))
            val verifiedTarget = RadioDbStore.matchesRestoreTarget(
                expectedRadioKey, currentLinkPublicKey, key, activeDbRadioKey, wantedTarget is ConnectTarget.Demo
            )
            if (plan == null || !verifiedTarget || !currentAttemptReachedReady || transport == null ||
                _linkState.value.dropped || cachedMeta.status != SessionStatus.READY ||
                lowerParts.isEmpty() || lowerParts.any { it !in plan.availableParts }) {
                main.post { onDone(false, false) }
                return@post
            }
            var skippedScoped = false
            if ("app" in lowerParts) {
                val root = JSONObject(backupJson)
                root.optJSONObject("app")?.optJSONObject("settings")?.let { settings ->
                    val mapped = mapBackupSettings(settings,
                        root.optJSONObject("radio")?.optJSONArray("channels"), cachedMeta.channels, plan.sameRadio)
                    sharedSettingsSync.syncScopes()
                    sharedSettingsSync.engine.adopt(mapped.values)
                    skippedScoped = mapped.skippedScoped
                }
                if (!plan.sameRadio && root.optJSONObject("app")?.optJSONObject("routing") != null) {
                    skippedScoped = true
                }
            }
            val actions = s.restoreBackupParts(backupJson, lowerParts, nowMs)
            executeOnWorker(actions)
            metaDirty = true
            publishUiNow()
            val ok = "chats" !in lowerParts || actions.any { it is SessionAction.MessagesReloaded }
            main.post { onDone(ok, skippedScoped) }
        }
    }

    fun importMeshcoreSqliteDb(dbPath: String, onResult: (SqliteImportResult) -> Unit) {
        sessionHandler.post {
            val s = requireSession()
            val raw = s.importMeshcoreSqliteDb(dbPath, System.currentTimeMillis())
            val result = SqliteImportResult.fromJson(raw)
            if (result.ok) {
                reloadAllMessagesFromSession(s)
                metaDirty = true
                directShareDirty = true
                publishUiNow()
            }
            main.post { onResult(result) }
        }
    }

    fun restoreBackupJson(json: String, onDone: (Boolean) -> Unit = {}) {
        sessionHandler.post {
            val s = requireSession()
            val actions = s.restoreBackupJson(json)
            val ok = actions.any { it is SessionAction.MessagesReloaded }
            executeOnWorker(actions)
            if (ok) {
                executeOnWorker(s.flushDb())
            }
            publishUiNow()
            main.post { onDone(ok) }
        }
    }

    /**
     * Imports one or more per-radio `SessionSnapshot` JSON payloads strictly on `sessionHandler`
     * so no two SQLite handles touch the same `.db` file concurrently, then switches the active
     * session onto [primaryRadioKey] (when provided).
     */
    fun importMigratedRadios(
        snapshotsByRadioKey: Map<String, String>,
        primaryRadioKey: String?,
        onDone: (Int, Boolean) -> Unit = { _, _ -> }
    ) {
        val queued = sessionHandler.post {
            var imported = 0
            var ok = true
            var detached = false
            try {
                sessionRef?.let { prev ->
                    // Keep the active session alive if its own pending data cannot be saved.
                    check(prev.flushDb().none { it is SessionAction.Log })
                    prev.close()
                }
                sessionRef = null
                detached = true
                for ((key, json) in snapshotsByRadioKey) {
                    val path = databasePath(RadioDbStore.normalizeRadioKey(key))
                    if (!importVerifiedLegacyRadio(path, json)) {
                        ok = false
                        break
                    }
                    imported++
                }
            } catch (e: Exception) {
                Log.w(TAG, "Legacy history import failed", e)
                ok = false
            } finally {
                if (detached) {
                    try {
                        switchSessionDbOnWorker(if (ok) primaryRadioKey ?: activeDbRadioKey else activeDbRadioKey, publish = true)
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not reopen the active session after migration", e)
                        ok = false
                    }
                }
                main.post { onDone(imported, ok) }
            }
        }
        if (!queued) main.post { onDone(0, false) }
    }

    fun cancelPeerData(peerPrefixHex: String, appId: Int, replaceKey: String? = null) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().cancelPeerData(
                    peerPrefixHex,
                    appId.coerceIn(0, 65535).toUShort(),
                    replaceKey,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun sendAdvert(flood: Boolean) {
        appendLog(if (flood) "Анонс: на всю сеть (flood)" else "Анонс: рядом (zero-hop)")
        sessionHandler.post {
            executeOnWorker(requireSession().sendAdvert(flood, System.currentTimeMillis()))
        }
    }

    fun refreshBattery() {
        sessionHandler.post {
            executeOnWorker(requireSession().refreshBattery(System.currentTimeMillis()))
        }
    }

    fun refreshOwnReadings() {
        sessionHandler.post {
            val now = System.currentTimeMillis()
            val s = requireSession()
            executeOnWorker(s.refreshBattery(now))
            executeOnWorker(s.requestOwnStats(now))
            executeOnWorker(s.sendTelemetryReq(null, now))
        }
    }

    fun setAdvertName(name: String) {
        appendLog("Смена имени узла: $name")
        sessionHandler.post {
            executeOnWorker(requireSession().setAdvertName(name, System.currentTimeMillis()))
        }
    }

    fun companionAlerts(link: Long, op: Int, draft: ByteArray = byteArrayOf()) {
        sessionHandler.post {
            executeOnWorker(requireSession().companionAlerts(link.toUInt(), op.toUByte(), draft, System.currentTimeMillis()))
        }
    }

    fun setRadioParams(frequencyKhz: Int, bandwidthHz: Int, sf: Int, cr: Int, repeat: Boolean? = null) {
        appendLog("Параметры LoRa: ${frequencyKhz / 1000.0} МГц, SF$sf")
        sessionHandler.post {
            executeOnWorker(
                requireSession().setRadioParamsExt(
                    frequencyKhz.toUInt(),
                    bandwidthHz.toUInt(),
                    sf.toUByte(),
                    cr.toUByte(),
                    repeat,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun setPathHashMode(mode: Int) {
        appendLog("Хеш маршрута: ${mode + 1} Б")
        sessionHandler.post {
            executeOnWorker(requireSession().setPathHashMode(mode.toUByte(), System.currentTimeMillis()))
        }
    }

    fun setDefaultFloodScope(region: String?) {
        val clean = region?.trim()?.removePrefix("#")?.ifBlank { null }
        appendLog(if (clean == null) "Регион радио сброшен" else "Регион радио: $clean")
        sessionHandler.post {
            executeOnWorker(
                requireSession().setDefaultFloodScope(
                    clean,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun setChannelRegion(channelIndex: Int, region: String?) {
        val clean = region?.trim()?.ifBlank { null }
        appendLog("Регион канала $channelIndex: ${clean ?: "как у радио"}")
        sessionHandler.post {
            executeOnWorker(
                requireSession().setChannelRegion(
                    channelIndex.toUByte(),
                    clean,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun startRegionSurvey(listenMs: Long? = null) {
        appendLog("Опрос регионов у ближайших репитеров…")
        sessionHandler.post {
            executeOnWorker(
                requireSession().startRegionSurvey(
                    listenMs?.toULong(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun clearRegionSurvey() {
        sessionHandler.post {
            executeOnWorker(requireSession().clearRegionSurvey(System.currentTimeMillis()))
        }
    }

    fun setTxPower(dbm: Int) {
        appendLog("Мощность передатчика: $dbm дБм")
        sessionHandler.post {
            executeOnWorker(requireSession().setTxPower(dbm.toByte(), System.currentTimeMillis()))
        }
    }

    /** For automatic updates only: guard the target at dispatch and wait for its normal response. */
    private suspend fun setFollowPhonePosition(radioKey: String, lat: Double, lon: Double): Boolean =
        withTimeoutOrNull(7_500L) {
            val submitted = CompletableDeferred<Boolean>()
            if (!sessionHandler.post {
                val matches = FollowPhoneManager.shouldFollow(snapshot.value) == radioKey &&
                    cachedMeta.selfInfo?.publicKey == radioKey
                if (!_isAppForeground.value || transport == null || !matches) {
                    submitted.complete(false)
                } else {
                    val actions = requireSession().setAdvertLatLon(lat, lon, System.currentTimeMillis())
                    executeOnWorker(actions)
                    submitted.complete(true)
                }
            } || !submitted.await()) return@withTimeoutOrNull false

            // Rust only updates SELF_INFO position for this command after the radio answers OK.
            // Observe the active matching session, not successful enqueue or raw write.
            val report = snapshot.first { state ->
                val self = state.selfInfo
                state.status != SessionStatus.READY || self?.publicKey != radioKey ||
                    (kotlin.math.abs(self.lat - lat) < 0.000002 && kotlin.math.abs(self.lon - lon) < 0.000002)
            }
            report.status == SessionStatus.READY && report.selfInfo?.publicKey == radioKey
        } ?: false

    fun setAdvertLatLon(lat: Double, lon: Double) {
        appendLog("Координаты радио: $lat, $lon")
        sessionHandler.post {
            executeOnWorker(requireSession().setAdvertLatLon(lat, lon, System.currentTimeMillis()))
        }
    }

    fun resetContactPath(publicKeyHex: String) {
        appendLog("Сброс маршрута: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().resetContactPath(publicKeyHex, System.currentTimeMillis()))
        }
    }

    override fun setFloodPinned(publicKeyHex: String, flood: Boolean) {
        appendLog(if (flood) "Pinned flood: ${publicKeyHex.take(8)}" else "Unpinned flood: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            val actions = requireSession().setFloodPinned(publicKeyHex, flood, System.currentTimeMillis())
            executeOnWorker(actions)
            finishRouteSaveIfUnchanged(actions)
        }
    }

    override fun useLearnedRoutes(publicKeyHex: String) {
        appendLog("Auto route: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            val actions = requireSession().useLearnedRoutes(publicKeyHex, System.currentTimeMillis())
            executeOnWorker(actions)
            finishRouteSaveIfUnchanged(actions)
        }
    }

    override fun setRouteReset(publicKeyHex: String, minutes: Int?, followDefault: Boolean) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().setRouteReset(
                    publicKeyHex,
                    minutes?.toUInt(),
                    followDefault,
                    System.currentTimeMillis()
                )
            )
        }
    }

    override fun setRoutingDefaults(resetAfterMin: Int?, nodesToo: Boolean) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().setRoutingDefaults(
                    resetAfterMin?.toUInt(),
                    nodesToo,
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun sweepStaleRoutes() {
        sessionHandler.post {
            executeOnWorker(requireSession().sweepStaleRoutes(System.currentTimeMillis()))
        }
    }

    // ---- Rust RoutingEngine UniFFI Backend ----

    override fun routingOpenRoute(key: String, draft: List<String>?) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingOpenRoute(key, draft, System.currentTimeMillis()))
        }
    }

    override fun routingEditRoute(key: String, draft: List<String>) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingEditRoute(key, draft, System.currentTimeMillis()))
        }
    }

    override fun routingCancelRouteEdit() {
        sessionHandler.post {
            executeOnWorker(requireSession().routingCancelRouteEdit(System.currentTimeMillis()))
        }
    }

    override fun routingOpenSpan(from: String, to: String?) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingOpenSpan(from, to, System.currentTimeMillis()))
        }
    }

    override fun routingOpenNeighbours(key: String, link: String?) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingOpenNeighbours(key, link, System.currentTimeMillis()))
        }
    }

    override fun routingSetNeighbourLink(link: String?) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingSetNeighbourLink(link, System.currentTimeMillis()))
        }
    }

    override fun routingSetNeighbourFilterJson(filterJson: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingSetNeighbourFilterJson(filterJson, System.currentTimeMillis()))
        }
    }

    override fun routingSetNeighbourSort(order: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingSetNeighbourSort(order, System.currentTimeMillis()))
        }
    }

    override fun routingCloseTool() {
        sessionHandler.post {
            executeOnWorker(requireSession().routingCloseTool(System.currentTimeMillis()))
        }
    }

    override fun routingCloseAllTools() {
        sessionHandler.post {
            executeOnWorker(requireSession().routingCloseAllTools(System.currentTimeMillis()))
        }
    }

    override fun routingSetRoute(key: String, hashes: List<String>, learnedAt: Long?) {
        sessionHandler.post {
            val actions = requireSession().routingSetRoute(key, hashes, learnedAt, System.currentTimeMillis())
            executeOnWorker(actions)
            finishRouteSaveIfUnchanged(actions)
        }
    }

    override fun routingForgetRoute(key: String) {
        sessionHandler.post {
            val actions = requireSession().routingForgetRoute(key, System.currentTimeMillis())
            executeOnWorker(actions)
            finishRouteSaveIfUnchanged(actions)
        }
    }

    private fun finishRouteSaveIfUnchanged(actions: List<SessionAction>) {
        if (actions.any { it is SessionAction.RoutingChanged }) return
        val err = actions.filterIsInstance<SessionAction.Log>().firstOrNull()?.line
            ?.takeIf { actions.none { a -> a is SessionAction.SendFrame || a is SessionAction.MetaChanged } }
        routing.setRouteSaveResult(saving = false, error = err)
    }

    override fun routingSetWay(key: String, way: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingSetWay(key, way, System.currentTimeMillis()))
        }
    }

    override fun routingForgetWay(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingForgetWay(key, System.currentTimeMillis()))
        }
    }

    override fun routingStopPing(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingStopPing(key, System.currentTimeMillis()))
        }
    }

    override fun routingClearPing(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingClearPing(key, System.currentTimeMillis()))
        }
    }

    override fun routingSettlePing(key: String, relays: List<String>) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingSettlePing(key, relays, System.currentTimeMillis()))
        }
    }

    override fun routingSettleDirect(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingSettleDirect(key, System.currentTimeMillis()))
        }
    }

    override fun routingPingOnce(key: String, direct: Boolean) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingPingOnce(key, direct, System.currentTimeMillis()))
        }
    }

    override fun routingPing(key: String, via: List<String>?) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingPing(key, via, System.currentTimeMillis()))
        }
    }

    override fun routingFindWayRound(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingFindWayRound(key, System.currentTimeMillis()))
        }
    }

    override fun routingKeepLooking(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingKeepLooking(key, System.currentTimeMillis()))
        }
    }

    override fun routingUndoFound(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingUndoFound(key, System.currentTimeMillis()))
        }
    }

    override fun routingDiscover(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingDiscover(key, System.currentTimeMillis()))
        }
    }

    override fun routingUndoDiscovery(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingUndoDiscovery(key, System.currentTimeMillis()))
        }
    }

    override fun routingForgetDiscovery(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingForgetDiscovery(key, System.currentTimeMillis()))
        }
    }

    override fun routingPingByMessage(key: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingPingByMessage(key, System.currentTimeMillis()))
        }
    }

    override fun routingFetchAllNeighbours(key: String, force: Boolean) {
        sessionHandler.post {
            executeOnWorker(requireSession().routingFetchAllNeighbours(key, force, System.currentTimeMillis()))
        }
    }

    override fun routingOverlayJson(selectedProfileKey: String?, nowMs: Long, ru: Boolean): String {
        val s = sessionRef ?: return "{}"
        return s.routingOverlayJson(selectedProfileKey, nowMs, ru)
    }

    override fun routingRelayChoicesJson(
        prev: String,
        target: String,
        taken: List<String>,
        query: String,
        sizeBytes: Int,
        nowMs: Long
    ): String {
        val s = sessionRef ?: return "{}"
        return s.routingRelayChoicesJson(prev, target, taken, query, sizeBytes.toUInt(), nowMs)
    }

    override fun routingNeighbourRowsJson(hubKey: String, nowMs: Long, order: String): String {
        val s = sessionRef ?: return "[]"
        return s.routingNeighbourRowsJson(hubKey, nowMs, order)
    }

    fun removeContact(publicKeyHex: String) {
        appendLog("Удаление контакта: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().removeContact(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun setChannel(index: Int, name: String, secretHex: String? = null) {
        appendLog("Сохранение канала #$index: $name")
        sessionHandler.post {
            executeOnWorker(requireSession().setChannel(index.toUByte(), name, secretHex, System.currentTimeMillis()))
        }
    }

    fun rebootRadio() {
        appendLog("Перезагрузка радио…")
        sessionHandler.post {
            executeOnWorker(requireSession().rebootRadio(System.currentTimeMillis()))
        }
    }

    fun deleteConversation(conversationId: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().deleteConversation(conversationId))
        }
    }

    fun sendLogin(publicKeyHex: String, password: String) {
        appendLog("Вход в узел: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().sendLogin(publicKeyHex, password, System.currentTimeMillis()))
        }
    }

    fun relearnReturnPath(publicKeyHex: String, password: String) {
        appendLog("Обновление обратного пути: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().relearnReturnPath(publicKeyHex, password, System.currentTimeMillis()))
        }
    }

    fun placeContact(publicKeyHex: String, lat: Double, lon: Double) {
        sessionHandler.post {
            executeOnWorker(requireSession().placeContact(publicKeyHex, lat, lon, System.currentTimeMillis()))
        }
    }

    fun sendNeighboursReqOrdered(publicKeyHex: String, count: Int = 11, offset: Int = 0, order: Int = 0) {
        sessionHandler.post {
            executeOnWorker(
                requireSession().sendNeighboursReqOrdered(
                    publicKeyHex,
                    count.coerceIn(1, 255).toUByte(),
                    offset.coerceIn(0, 65535).toUShort(),
                    order.coerceIn(0, 3).toUByte(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun requestAccessList(publicKeyHex: String) {
        appendLog("Запрос списка доступа: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().requestAccessList(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun requestOwnerInfo(publicKeyHex: String) {
        appendLog("Запрос прошивки и владельца: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().requestOwnerInfo(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun requestNodeMcrs(publicKeyHex: String) {
        appendLog("Запрос сведений ommesh-fw: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().requestNodeMcrs(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun resetNodeClock(publicKeyHex: String) {
        appendLog("Сброс часов узла: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().resetNodeClock(publicKeyHex, System.currentTimeMillis()))
        }
    }

    fun forgetNode(publicKeyHex: String) {
        appendLog("Забыт узел: ${publicKeyHex.take(8)}")
        sessionHandler.post {
            executeOnWorker(requireSession().forgetNode(publicKeyHex))
        }
    }

    fun restartReadingLine(publicKeyHex: String, line: String, onCleared: (String?) -> Unit = {}) {
        sessionHandler.post {
            val res = requireSession().restartReadingLine(publicKeyHex, line)
            executeOnWorker(res.actions)
            val backup = res.backupJson
            main.post { onCleared(backup) }
        }
    }

    fun clearNodeReadings(publicKeyHex: String, onCleared: (String?) -> Unit = {}) {
        sessionHandler.post {
            val res = requireSession().clearNodeReadings(publicKeyHex)
            executeOnWorker(res.actions)
            val backup = res.backupJson
            main.post { onCleared(backup) }
        }
    }

    fun restoreNodeReadings(backupJson: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().restoreNodeReadings(backupJson))
        }
    }

    fun sendCli(publicKeyHex: String, command: String) {
        appendLog("CLI ${publicKeyHex.take(8)}: ${CliCatalog.maskSensitive(command)}")
        sessionHandler.post {
            executeOnWorker(requireSession().sendCli(publicKeyHex, command, System.currentTimeMillis()))
        }
    }

    fun runOwnCli(command: String) {
        appendLog("Radio CLI: ${CliCatalog.maskSensitive(command)}")
        sessionHandler.post {
            executeOnWorker(requireSession().runOwnCli(command, System.currentTimeMillis()))
        }
    }

    fun startMcspSync(peerKeyHex: String, mode: String = "auto", maxAgeS: Int = 0) {
        appendLog("MCSP sync start: ${peerKeyHex.take(12)} mode=$mode maxAge=${maxAgeS}s")
        sessionHandler.post {
            executeOnWorker(
                requireSession().startMcspSync(
                    peerKeyHex,
                    mode,
                    maxAgeS.coerceAtLeast(0).toUInt(),
                    System.currentTimeMillis()
                )
            )
        }
    }

    fun stopMcspSync() {
        sessionHandler.post {
            executeOnWorker(requireSession().stopMcspSync(System.currentTimeMillis()))
        }
    }

    fun dismissMcspSync() {
        sessionHandler.post {
            executeOnWorker(requireSession().dismissMcspSync())
        }
    }

    fun resetMcspCursor(peerKeyHex: String? = null) {
        sessionHandler.post {
            executeOnWorker(requireSession().resetMcspCursor(peerKeyHex))
        }
    }

    fun clearConsole(publicKeyHex: String) {
        sessionHandler.post {
            executeOnWorker(requireSession().clearConsole(publicKeyHex))
        }
    }

    fun sendPeerData(
        peerPrefixHex: String,
        appId: Int,
        payload: ByteArray,
        options: PeerDataSendOptions = PeerDataSendOptions(),
        onResult: (Result<PeerDataSendOutcome>) -> Unit = {}
    ) = dispatchPeerData(null, peerPrefixHex, appId, payload, options, onResult)

    internal fun sendMiniAppReply(
        expectedRadio: String, peerPrefixHex: String, appId: Int, payload: ByteArray,
        options: PeerDataSendOptions, onResult: (Result<PeerDataSendOutcome>) -> Unit
    ) = dispatchPeerData(expectedRadio, peerPrefixHex, appId, payload, options, onResult)

    private fun miniAppRadioOnWorker(): String? = miniAppRadioKey(activeDbRadioKey)
        ?: if (activeDbRadioKey == RadioDbStore.DEMO_KEY) miniAppRadioKey(cachedMeta.selfInfo?.publicKey) else null

    private fun dispatchPeerData(
        expectedRadio: String?, peerPrefixHex: String, appId: Int, payload: ByteArray,
        options: PeerDataSendOptions, onResult: (Result<PeerDataSendOutcome>) -> Unit
    ) {
        sessionHandler.post {
            if (expectedRadio != null && (miniAppRadioOnWorker() != expectedRadio || cachedMeta.status != SessionStatus.READY)) {
                main.post { onResult(Result.failure(IllegalStateException("Originating radio is no longer ready"))) }
                return@post
            }
            val res = requireSession().sendPeerData(
                peerPrefixHex = peerPrefixHex,
                appId = appId.toUShort(),
                payload = payload,
                retry = options.retry,
                maxAttempts = options.maxAttempts?.coerceIn(1, 255)?.toUByte(),
                replaceKey = options.replaceKey,
                directOnly = options.directOnly,
                nowMs = System.currentTimeMillis()
            )
            if (res.actions.isNotEmpty()) {
                executeOnWorker(res.actions)
            }
            val pktId = res.packetId
            val err = res.error
            main.post {
                if (pktId != null && err == null) {
                    onResult(
                        Result.success(
                            PeerDataSendOutcome(
                                packetId = pktId,
                                flood = res.flood,
                                estTimeoutMs = res.estTimeoutMs.toLong(),
                                queued = res.queued,
                                coalesced = res.coalesced
                            )
                        )
                    )
                } else {
                    onResult(Result.failure(IllegalStateException(err ?: "peerData send failed")))
                }
            }
        }
    }

    fun peerDataRouteStatus(peerPrefixHex: String): PeerDataRouteStatus? {
        val s = sessionRef ?: return null
        val r = s.peerDataRouteStatus(peerPrefixHex, System.currentTimeMillis()) ?: return null
        return PeerDataRouteStatus(
            contactKey = r.contactKey,
            peerPrefix = r.peerPrefix,
            mode = r.mode,
            hops = r.hops?.toInt(),
            manual = r.manual,
            healthy = r.healthy,
            floodCooldownRemainingMs = r.floodCooldownRemainingMs.toLong(),
            queuedCount = r.queuedCount.toInt(),
            airtimeWaitMs = r.airtimeWaitMs.toLong(),
            channelBusy = r.channelBusy
        )
    }

    /**
     * Stress-tests the full production binary protocol -> Rust MeshSession -> SQLite -> UniFFI ->
     * ChunkedMessageList -> Compose pipeline with [count] messages in [burstSize] waves.
     * Logs per-5K timings under [BENCH_TAG] to prove O(1) linear scaling (no quadratic slowdown).
     */
    fun injectStressBurst(count: Int, channelIndex: Int = 0, burstSize: Int = 250) {
        sessionHandler.post {
            val s = requireSession()
            if (cachedMeta.status != SessionStatus.READY) {
                sessionHandler.postDelayed({ injectStressBurst(count, channelIndex, burstSize) }, 150)
                return@post
            }
            val senders = arrayOf("Alice", "Bob (bike)", "Marksa", "PMK-3", "Dmitry", "Elena")
            dev.cm4ker.meshnet.app.text.LinkPreviewStore.seedStressRichPreviews()
            val samples = arrayOf(
                // 0: plain EN
                "Signal report from the ridge: SNR +7.5 dB, clear copy on 869.525",
                // 1: image preview (PICTURE card with 480x300 bitmap)
                "Снял мачту ретранслятора на гребне https://img.ommesh.ru/tower-ridge.jpg",
                // 2: exact geotag with OSM mini-map + pin + distance/bearing
                "55.0110, 73.3820 Точка ретранслятора на холме",
                // 3: formatted markdown + code + mention + spoiler
                "@[Alice] перешёл на **SF11 CR5**, проверь `get radio` и ||резервный канал||",
                // 4: web link with PAGE preview + thumbnail
                "Описание модуляции LoRa для новичков: https://en.wikipedia.org/wiki/LoRa",
                // 5: approximate geotag (~) with OSM mini-map + dashed 1km circle
                "~54.9880, 73.3510 В районе парка, слышно отлично",
                // 6: second image preview (480x320 bitmap)
                "Антенна 869 МГц на закате https://img.ommesh.ru/antenna-sunset.webp",
                // 7: quote / reply
                ">Signal report from the ridge\nПринято! У меня +9.2 дБ и 0 потерь",
                // 8: video PAGE preview (large bitmap + duration badge)
                "Записал полевой тест на 28 км https://video.ommesh.ru/field-test-sf11",
                // 9: file attachment preview card (GPX)
                "Актуальная карта ретрансляторов https://files.ommesh.ru/omsk-repeaters-2026.gpx",
                // 10: third geotag coordinate
                "54.9350, 73.3890 Маркса, питание 4.12 В",
                // 11: solo jumbo emoji
                "📡"
            )
            val baseSec = (System.currentTimeMillis() / 1000L).toInt() - count
            val totalStart = SystemClock.elapsedRealtime()
            var windowStart = totalStart
            var sent = 0

            // Kick SyncNextMessage via PUSH_MSG_WAITING if idle; if initial sync is still draining, retry shortly
            val kickActions = s.fromRadio(byteArrayOf(0x83.toByte()), System.currentTimeMillis())
            if (kickActions.none { it is SessionAction.SendFrame }) {
                sessionHandler.postDelayed({ injectStressBurst(count, channelIndex, burstSize) }, 150)
                return@post
            }
            ackWritesSync(s, kickActions)

            while (sent < count) {
                val wave = minOf(burstSize, count - sent)
                val nowMs = System.currentTimeMillis()
                val addedBatch = ArrayList<MessageRecord>(wave)
                var latestUnread: Pair<String, Int>? = null
                for (i in 0 until wave) {
                    val idx = sent + i
                    val sender = senders[idx % senders.size]
                    val rawSample = samples[idx % samples.size]
                    // Keep solo emoji & geotag wire-lines cleanly parseable while tagging sequence #
                    val body = if (rawSample == "📡") rawSample else "$rawSample (#${idx + 1})"
                    val frame = buildChannelMsgFrame(
                        channelIndex = channelIndex,
                        hops = idx % 3,
                        snrQuarter = 20 + (idx % 16),
                        tsSec = baseSec + idx,
                        text = "$sender: $body"
                    )
                    val actions = s.fromRadioBuffered(frame, nowMs + i)
                    for (action in actions) {
                        when (action) {
                            is SessionAction.SendFrame -> {
                                s.writeDone(action.writeId, true, null, nowMs + i)
                            }
                            is SessionAction.MessageAdded -> {
                                addedBatch.add(MessageRecord.fromFfi(action.message))
                            }
                            is SessionAction.UnreadChanged -> {
                                latestUnread = action.conversation to action.count.toInt()
                            }
                            else -> {}
                        }
                    }
                }
                if (addedBatch.isNotEmpty()) {
                    val conv = "ch:$channelIndex"
                    val cur = messagesByConv[conv] ?: ChunkedMessageList.EMPTY
                    messagesByConv[conv] = cur.appendAll(addedBatch)
                    dirtyConversations.add(conv)
                    uiDirty = true
                }
                latestUnread?.let { (conv, cnt) ->
                    if (cnt <= 0) unreadByConv.remove(conv) else unreadByConv[conv] = cnt
                    uiDirty = true
                }
                scheduleUiPublishOnWorker(burst = true)

                sent += wave
                if (sent % 5_000 == 0 || sent == count) {
                    val now = SystemClock.elapsedRealtime()
                    val stepMs = now - windowStart
                    val totalMs = now - totalStart
                    Log.i(
                        BENCH_TAG,
                        "BURST progress: $sent/$count msgs | last_step=${stepMs}ms | total=${totalMs}ms | avg=${String.format("%.2f", totalMs.toDouble() / sent)}ms/msg"
                    )
                    windowStart = now
                }
            }
            // Flush any buffered SQLite writes and terminate SyncNextMessage loop cleanly
            s.flushDb()
            val endActions = s.fromRadio(byteArrayOf(0x0A), System.currentTimeMillis())
            executeOnWorker(endActions)
            publishUiNow()
            val totalElapsed = SystemClock.elapsedRealtime() - totalStart
            val convTotal = messagesByConv["ch:$channelIndex"]?.size ?: 0
            Log.i(
                BENCH_TAG,
                "BURST DONE: injected=$count in ${totalElapsed}ms (conv ch:$channelIndex total=$convTotal msgs)"
            )
        }
    }

    private fun ackWritesSync(s: Session, actions: List<SessionAction>) {
        val now = System.currentTimeMillis()
        for (a in actions) {
            if (a is SessionAction.SendFrame) {
                s.writeDone(a.writeId, true, null, now)
            }
        }
    }

    private fun buildChannelMsgFrame(
        channelIndex: Int,
        hops: Int,
        snrQuarter: Int,
        tsSec: Int,
        text: String
    ): ByteArray {
        val out = ByteArrayOutputStream(text.length + 16)
        out.write(0x11) // RESP_CHANNEL_MSG_RECV_V3
        out.write(snrQuarter)
        out.write(0)
        out.write(0)
        out.write(channelIndex)
        out.write(hops)
        out.write(0) // TXT_TYPE_PLAIN
        val tsBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(tsSec).array()
        out.write(tsBuf)
        out.write(text.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    fun shutdown() {
        if (!isShutDown.compareAndSet(false, true)) return
        sharedSettingsSync.stopObserving()
        followPhoneStop?.invoke()
        followPhoneStop = null
        tidyRuleStop?.invoke()
        tidyRuleStop = null
        controllerScope.cancel()
        main.post {
            logFlushRunnable?.let { main.removeCallbacks(it) }
            logFlushRunnable = null
        }
        DraftsStore.flush()
        LinkPreviewStore.flushDiskCache()
        val logsNow = _logs.value
        val done = java.util.concurrent.CountDownLatch(1)
        val posted = sessionHandler.post {
            try {
                directShareRunnable?.let { sessionHandler.removeCallbacks(it) }
                directShareRunnable = null
                if (multiHost == null) {
                    writeLogsToDiskOnWorker(logsNow)
                }
                disconnectOnWorker(null)
                sessionRef?.let { s ->
                    runCatching { s.flushDb() }
                    runCatching { s.close() }
                }
                sessionRef = null
                activeDbRadioKey = EPHEMERAL_DB_KEY
            } finally {
                done.countDown()
            }
        }
        if (multiHost == null) {
            stopBleScan()
        }
        if (posted) {
            runCatching { done.await(3L, java.util.concurrent.TimeUnit.SECONDS) }
        }
        sessionThread.quitSafely()
    }

    private fun clearTimersOnWorker() {
        for (r in timers.values) sessionHandler.removeCallbacks(r)
        timers.clear()
    }

    private fun executeOnWorker(actions: List<SessionAction>) {
        var addedByConv: HashMap<String, ArrayList<MessageRecord>>? = null
        var anyStateDirty = false
        var pendingPeerEntries: ArrayList<Pair<String, ByteArray>>? = null
        var peerReady = false

        for (action in actions) {
            when (action) {
                is SessionAction.SendFrame -> {
                    val cmd = action.frame.firstOrNull()?.toInt()?.and(0xFF)
                    if (cmd != null) {
                        advanceConnectStageOnCommandOnWorker(cmd)
                    }
                    val active = transport
                    val writeId = action.writeId
                    if (active == null) {
                        executeOnWorker(
                            requireSession().writeDone(
                                writeId,
                                false,
                                "No active transport",
                                System.currentTimeMillis()
                            )
                        )
                    } else if (muxedBleTransport === active) {
                        BleRelayServer.shared.sendPageFrame(action.frame, writeId.toLong())
                    } else {
                        val epoch = sessionEpoch
                        active.writeFrame(action.frame) { ok, err ->
                            sessionHandler.post {
                                if (transport !== active || sessionEpoch != epoch) return@post
                                executeOnWorker(
                                    requireSession().writeDone(
                                        writeId,
                                        ok,
                                        err,
                                        System.currentTimeMillis()
                                    )
                                )
                            }
                        }
                    }
                }
                is SessionAction.SetTimer -> {
                    val timerId = action.timerId
                    val epoch = sessionEpoch
                    timers.remove(timerId)?.let { sessionHandler.removeCallbacks(it) }
                    val runnable = Runnable {
                        timers.remove(timerId)
                        if (sessionEpoch != epoch) return@Runnable
                        executeOnWorker(requireSession().timeout(timerId, System.currentTimeMillis()))
                    }
                    timers[timerId] = runnable
                    sessionHandler.postDelayed(runnable, action.millis.toLong())
                }
                is SessionAction.CancelTimer -> {
                    timers.remove(action.timerId)?.let { sessionHandler.removeCallbacks(it) }
                }
                is SessionAction.MetaChanged -> {
                    metaDirty = true
                    directShareDirty = true
                    anyStateDirty = true
                }
                is SessionAction.RoutingChanged -> {
                    routing.publishFromRustJson(requireSession().routingSnapshotJson())
                }
                is SessionAction.StateChanged -> {
                    anyStateDirty = true
                }
                is SessionAction.MessageAdded -> {
                    val rec = MessageRecord.fromFfi(action.message)
                    val map = addedByConv ?: HashMap<String, ArrayList<MessageRecord>>(4).also {
                        addedByConv = it
                    }
                    map.getOrPut(rec.conversation) { ArrayList(4) }.add(rec)
                    if (rec.direction == MessageDirection.IN && cachedMeta.status == SessionStatus.READY) {
                        val batch = pendingNotifyByConv.getOrPut(rec.conversation) { ArrayList(4) }
                        if (batch.size < 64) {
                            batch.add(rec)
                        } else {
                            batch[batch.lastIndex] = rec
                        }
                    }
                    if (rec.direction == MessageDirection.OUT) {
                        directShareDirty = true
                    }
                    anyStateDirty = true
                }
                is SessionAction.MessageUpdated -> {
                    val rec = MessageRecord.fromFfi(action.message)
                    // Flush pending adds for this conv first if any
                    addedByConv?.remove(rec.conversation)?.let { pending ->
                        val cur = messagesByConv[rec.conversation] ?: ChunkedMessageList.EMPTY
                        messagesByConv[rec.conversation] = cur.appendAll(pending)
                    }
                    val cur = messagesByConv[rec.conversation] ?: ChunkedMessageList.EMPTY
                    messagesByConv[rec.conversation] = cur.updateByIdFromEnd(rec)
                    dirtyConversations.add(rec.conversation)
                    anyStateDirty = true
                }
                is SessionAction.MessageDeleted -> {
                    addedByConv?.get(action.conversation)?.removeAll { it.id == action.messageId }
                    val cur = messagesByConv[action.conversation]
                    if (cur != null) {
                        val next = cur.removeById(action.messageId)
                        if (next.isEmpty()) messagesByConv.remove(action.conversation) else messagesByConv[action.conversation] = next
                        dirtyConversations.add(action.conversation)
                    }
                    directShareDirty = true
                    anyStateDirty = true
                }
                is SessionAction.MessagesReloaded -> {
                    addedByConv?.clear()
                    reloadAllMessagesFromSession(requireSession())
                    metaDirty = true
                    directShareDirty = true
                    anyStateDirty = true
                }
                is SessionAction.ConversationCleared -> {
                    addedByConv?.remove(action.conversation)
                    messagesByConv.remove(action.conversation)
                    dirtyConversations.add(action.conversation)
                    directShareDirty = true
                    anyStateDirty = true
                }
                is SessionAction.UnreadChanged -> {
                    val count = action.count.toInt()
                    if (count <= 0) {
                        unreadByConv.remove(action.conversation)
                        pendingNotifyByConv.remove(action.conversation)
                        MessageNotifier.withdraw(appContext, cachedMeta.selfInfo?.publicKey.orEmpty(), action.conversation)
                    } else {
                        unreadByConv[action.conversation] = count
                    }
                    anyStateDirty = true
                }
                is SessionAction.PeerDataReceived -> {
                    val p = action.packet
                    val packet = PeerDataPacket(senderPrefix = p.senderPrefix, appId = p.appId.toInt(),
                        payload = p.payload, timestamp = p.timestamp.toLong(), snr = p.snr, hops = p.hops?.toInt(),
                        radioKey = miniAppRadioOnWorker())
                    if (packet.radioKey == null) {
                        appendLog("Mini-app packet not accepted: radio identity unavailable")
                    } else if (_peerDataPackets.trySend(packet).isFailure) {
                        // Backpressure: preserve overflow in the same bounded per-radio inbox rather
                        // than dispatching it under whatever radio happens to be visible later.
                        try {
                            MiniAppBackgroundRuntime.deferPacket(appContext, packet, packet.senderPrefix.take(8), requestRetry = true)
                        } catch (failure: Exception) {
                            appendLog("Mini-app inbox write failed: ${failure.message}")
                        }
                    }
                }
                is SessionAction.PeerDataDelivery -> {
                    val u = action.update
                    if (!_peerDataDeliveries.tryEmit(
                        PeerDataDelivery(
                            packetId = u.packetId,
                            appId = u.appId.toInt(),
                            peerPrefix = u.peerPrefix,
                            status = u.status,
                            attempt = u.attempt.toInt(),
                            flood = u.flood,
                            estTimeoutMs = u.estTimeoutMs?.toLong(),
                            rttMs = u.rttMs?.toLong(),
                            retryAfterMs = u.retryAfterMs?.toLong(),
                            reason = u.reason,
                            error = u.error,
                            radioKey = miniAppRadioOnWorker()
                        )
                    )) appendLog("Mini-app delivery status queue full")
                }
                is SessionAction.PeerEntry -> {
                    val list = pendingPeerEntries ?: ArrayList<Pair<String, ByteArray>>(4).also {
                        pendingPeerEntries = it
                    }
                    list.add(action.key to action.value)
                }
                is SessionAction.PeerReady -> {
                    peerReady = true
                }
                is SessionAction.SurveyAskResult -> {
                    val replies = action.replies.map { h ->
                        DiscoverHitRecord(
                            keyHex = h.keyHex,
                            nodeType = h.nodeType.toInt(),
                            snrIn = h.snrIn,
                            snrOut = h.snrOut,
                            rssi = h.rssi.toInt(),
                            atMs = h.atMs
                        )
                    }
                    _surveyAskResults.tryEmit(SurveyAskOutcome(ok = action.ok, replies = replies))
                }
                is SessionAction.SurveyCheckResult -> {
                    _surveyCheckResults.tryEmit(
                        SurveyCheckOutcome(
                            key = action.key,
                            ok = action.ok,
                            refused = action.refused,
                            snrs = action.snrs
                        )
                    )
                }
                is SessionAction.SignResult -> {
                    val waiter = signWaiters.remove(action.requestId)
                    if (waiter != null) {
                        val sig = action.signatureHex
                        val err = action.error
                        if (sig != null && err == null) {
                            waiter.complete(Result.success(sig))
                        } else {
                            waiter.complete(Result.failure(IllegalStateException(err ?: "sign failed")))
                        }
                    }
                }
                is SessionAction.Log -> {
                    Log.i(TAG, action.line)
                    appendLog(action.line)
                }
            }
        }

        addedByConv?.forEach { (conv, list) ->
            val cur = messagesByConv[conv] ?: ChunkedMessageList.EMPTY
            messagesByConv[conv] = cur.appendAll(list)
            dirtyConversations.add(conv)
        }

        if (pendingPeerEntries != null || peerReady) {
            if (anyStateDirty || metaDirty) {
                uiDirty = true
                publishUiNow()
            }
            sharedSettingsSync.syncScopes()
            pendingPeerEntries?.forEach { (key, value) ->
                sharedSettingsSync.onPeerEntry(key, value)
            }
            if (peerReady) {
                sharedSettingsSync.onPeerReady()
            }
        } else if (anyStateDirty) {
            uiDirty = true
            scheduleUiPublishOnWorker()
        }
    }

    private fun scheduleUiPublishOnWorker(burst: Boolean = false) {
        if (uiPublishScheduled) return
        val interval = if (burst) UI_BURST_PUBLISH_INTERVAL_MS else UI_PUBLISH_INTERVAL_MS
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastUiPublishElapsed
        if (elapsed >= interval) {
            publishUiNow()
        } else {
            uiPublishScheduled = true
            sessionHandler.postDelayed(publishUiRunnable, interval - elapsed)
        }
    }

    private fun scheduleDirectSharePublishOnWorker() {
        if (multiHost != null) {
            multiHost.onDirectShareDirty()
            return
        }
        directShareRunnable?.let { sessionHandler.removeCallbacks(it) }
        val r = Runnable {
            directShareRunnable = null
            val snap = _snapshot.value
            val radioKey = snap.selfInfo?.publicKey
            if (!radioKey.isNullOrBlank()) {
                val pins = AppSettingsStore.current.pinnedChatMap(radioKey)
                DirectShareManager.publishFromSnapshot(appContext, snap, pins)
            }
        }
        directShareRunnable = r
        sessionHandler.postDelayed(r, DIRECT_SHARE_DEBOUNCE_MS)
    }

    private fun saveLastRadioPrefsOnWorker(target: ConnectTarget?, snap: SessionSnapshot) {
        val self = snap.selfInfo ?: return
        val ed = appPrefs.edit()
            .putString(PREF_LAST_NAME, self.name)
            .putString(PREF_LAST_SELF_JSON, self.toJson())
        if (target !is ConnectTarget.Demo && RadioDbStore.isRealRadioKey(self.publicKey)) {
            ed.putString(PREF_ACTIVE_RADIO_KEY, RadioDbStore.normalizeRadioKey(self.publicKey))
        }
        snap.deviceInfo?.let { dev ->
            ed.putString(PREF_LAST_DEVICE_JSON, dev.toJson(includeBlePin = false))
        }
        when (target) {
            is ConnectTarget.Ble -> {
                val isRelay = target.isRelay || snap.peer == "computer"
                ed.putString(PREF_LAST_KIND, "ble")
                    .putString(PREF_LAST_ADDR, target.address)
                    .putString(PREF_LAST_DETAIL, target.address)
                    .putBoolean(PREF_LAST_IS_RELAY, isRelay)
                AppSettingsStore.rememberBle(
                    address = target.address,
                    name = if (isRelay) target.name else self.name.ifBlank { target.name },
                    detail = target.address,
                    rssi = target.rssi,
                    radioKey = self.publicKey,
                    isRelay = isRelay
                )
                AppSettingsStore.identifyBle(target.address, self.publicKey)
            }
            is ConnectTarget.Tcp -> {
                val addr = AppSettingsStore.formatTcpAddress(target.host, target.port)
                ed.putString(PREF_LAST_KIND, "tcp")
                    .putString(PREF_LAST_HOST, target.host)
                    .putInt(PREF_LAST_PORT, target.port)
                    .putString(PREF_LAST_DETAIL, addr)
                AppSettingsStore.rememberTcp(
                    host = target.host,
                    port = target.port,
                    name = self.name.ifBlank { addr },
                    radioKey = self.publicKey
                )
            }
            is ConnectTarget.Demo -> {
                ed.putString(PREF_LAST_KIND, if (target.throughPhone) "demo_phone" else "demo")
                    .putString(PREF_LAST_DETAIL, if (target.throughPhone) "Ommesh demo" else "Demo")
            }
            null -> {}
        }
        ed.apply()
    }

    private fun rememberTargetInCatalogOnWorker(target: ConnectTarget?, snap: SessionSnapshot) {
        val self = snap.selfInfo ?: return
        when (target) {
            is ConnectTarget.Ble -> {
                val isRelay = target.isRelay || snap.peer == "computer"
                AppSettingsStore.rememberBle(
                    address = target.address,
                    name = if (isRelay) target.name else self.name.ifBlank { target.name },
                    detail = target.address,
                    rssi = target.rssi,
                    radioKey = self.publicKey,
                    isRelay = isRelay
                )
                AppSettingsStore.identifyBle(target.address, self.publicKey)
            }
            is ConnectTarget.Tcp -> {
                val addr = AppSettingsStore.formatTcpAddress(target.host, target.port)
                AppSettingsStore.rememberTcp(
                    host = target.host,
                    port = target.port,
                    name = self.name.ifBlank { addr },
                    radioKey = self.publicKey
                )
            }
            else -> {}
        }
    }

    private fun onEnteredReadyOnWorker(next: SessionSnapshot) {
        currentAttemptReachedReady = true
        val target = wantedTarget
        stayInWorkspaceOnDrop = target != null && target !is ConnectTarget.Demo
        suppressSnapshotError = false
        _linkState.value = LinkReconnectState()

        val self = next.selfInfo
        if (self != null) {
            if (lastReadyRadioKey != self.publicKey) {
                knownContactKeys.clear()
                lastReadyRadioKey = self.publicKey
                lastRememberedWifiSig = null
                lastCustomVars = emptyMap()
            }
            for (c in next.contacts) {
                knownContactKeys.add(c.publicKey.lowercase(Locale.ROOT))
            }
            lastSavedSelfName = self.name
            if (multiHost == null || multiHost.isSlotDisplayed(slotId)) {
                DraftsStore.setActiveRadio(self.publicKey)
                saveLastRadioPrefsOnWorker(target, next)
            } else {
                rememberTargetInCatalogOnWorker(target, next)
            }
            BleRelayServer.shared.updateRadioName(self.name, slotId)
            if (target is ConnectTarget.Ble && !target.isRelay && next.peer != "computer" &&
                BleRelayServer.shared.isOwnedBy(slotId) &&
                AppSettingsStore.current.shareRadioEnabled && BleRelayServer.hasServerPermissions(appContext)
            ) {
                relayBridge?.setSharingEnabled(true, self.name)
            }
            if (target !is ConnectTarget.Demo) {
                syncRelayServiceNotification(reconnectingOverride = false)
            }
            multiHost?.onSlotTargetReady(slotId)
        }

        val fw = next.deviceInfo?.firmwareVerCode ?: 0
        sessionHandler.post {
            val s = sessionRef ?: return@post
            if (cachedMeta.status != SessionStatus.READY) return@post
            val nowMs = System.currentTimeMillis()
            val tries = AppSettingsStore.current.sendTries
                .coerceIn(OmmeshAppPrefs.SEND_TRIES_MIN, OmmeshAppPrefs.SEND_TRIES_MAX)
            executeOnWorker(s.setSendTries(tries.toUByte()))
            executeOnWorker(s.getAllowedRepeatFreq(nowMs))
            executeOnWorker(s.refreshCustomVars(nowMs))
            executeOnWorker(s.getAutoAddConfig(nowMs))
            if (fw >= 14) {
                executeOnWorker(s.readWifi(nowMs))
            }
        }
        directShareDirty = true
    }

    private fun notifyNewContactsOnWorker(next: SessionSnapshot) {
        val self = next.selfInfo ?: return
        if (next.resyncProgress?.running == true) {
            for (c in next.contacts) {
                knownContactKeys.add(c.publicKey.lowercase(Locale.ROOT))
            }
            return
        }
        val selfHasCoords = hasValidCoords(self.lat, self.lon)
        for (c in next.contacts) {
            val normKey = c.publicKey.lowercase(Locale.ROOT)
            if (!knownContactKeys.add(normKey)) continue
            var distText: String? = null
            var dirText: String? = null
            if (selfHasCoords && hasValidCoords(c.lat, c.lon)) {
                val meters = geoDistanceMeters(self.lat, self.lon, c.lat, c.lon)
                val bearing = geoBearingDeg(self.lat, self.lon, c.lat, c.lon)
                distText = ReconnectPolicy.formatDistanceLocalized(meters / 1000.0)
                dirText = ReconnectPolicy.compassLocalized(bearing)
            }
            MessageNotifier.notifyNodeDiscovered(
                context = appContext,
                publicKey = c.publicKey,
                name = c.name,
                nodeType = c.type,
                distanceText = distText,
                directionText = dirText,
                radioKey = self.publicKey,
                radioSubText = multiHost?.notificationSubText(slotId, self.name)
            )
        }
    }

    private fun publishUiNow() {
        uiDirty = false
        lastUiPublishElapsed = SystemClock.elapsedRealtime()

        // Ensure any buffered SQLite writes are committed within <= 8-32ms and notify relay (`PEER_SAVED`)
        sessionRef?.flushDb()?.takeIf { it.isNotEmpty() }?.let { flushActions ->
            executeOnWorker(flushActions)
        }

        val prevStatus = cachedMeta.status
        if (metaDirty) {
            metaDirty = false
            val s = sessionRef
            if (s != null) {
                cachedMeta = SessionSnapshot.fromMetaJson(s.metaSnapshotJson(), emptyMap())
                unreadByConv.clear()
                unreadByConv.putAll(cachedMeta.unread)
            }
        }

        // Shallow-copy map of conversation keys (~10 entries) referencing immutable ChunkedMessageLists
        val messagesSnapshot = HashMap<String, List<MessageRecord>>(messagesByConv.size)
        for ((k, v) in messagesByConv) {
            messagesSnapshot[k] = v
        }
        val unreadSnapshot = HashMap<String, Int>(unreadByConv)

        val next = cachedMeta.copy(
            error = if (suppressSnapshotError) null else cachedMeta.error,
            messages = messagesSnapshot,
            unread = unreadSnapshot
        )

        // If the Rust session failed the handshake while a transport is open, close it and route
        // through handleTransportClosedOnWorker so 3-try initial connect and dropped reconnect both run.
        val handshakeDropped = next.status == SessionStatus.DISCONNECTED &&
            prevStatus != SessionStatus.DISCONNECTED &&
            transport != null
        if (handshakeDropped) {
            val stale = transport
            transport = null
            if (muxedBleTransport === stale) {
                muxedBleTransport = null
            }
            runCatching { stale?.close() }
            val target = wantedTarget
            if (target != null) {
                val failure = ReconnectPolicy.handshakeFailure(target is ConnectTarget.Tcp, next.appStartErrorCode)
                handleTransportClosedOnWorker(
                    attemptId = connectAttemptSeq.get(),
                    target = target,
                    tryNo = currentTryNo,
                    maxTries = currentMaxTries,
                    dropped = currentAttemptDropped,
                    reachedReadyThisAttempt = currentAttemptReachedReady,
                    reason = if (failure == RadioConnectFailure.UNSUPPORTED_COMPANION) {
                        OmmeshI18n.t("connect.error.unsupportedCompanion")
                    } else next.error,
                    failure = failure
                )
                return
            }
        }

        val stageByStatus = ConnectStageMachine.onSessionStatus(_connectStage.value, next.status)
        if (stageByStatus != _connectStage.value) {
            if (stageByStatus == ConnectStage.DONE) {
                enterConnectDoneOnWorker(connectAttemptSeq.get())
            } else if (stageByStatus == ConnectStage.IDLE && !stayInWorkspaceOnDrop) {
                cancelConnectDoneBeatOnWorker()
                _connectStage.value = ConnectStage.IDLE
                _connecting.value = false
                val stale = transport
                transport = null
                pendingFrames.clear()
                drainScheduled.set(false)
                _transportLabel.value = null
                clearTimersOnWorker()
                stopRelayServiceIfStandalone()
                stale?.close()
            }
        }

        // Update only changed per-conversation flows
        for (conv in dirtyConversations) {
            val flow = convFlows[conv]
            if (flow != null) {
                flow.value = messagesByConv[conv] ?: ChunkedMessageList.EMPTY
            }
        }
        dirtyConversations.clear()

        _snapshot.value = next

        if ((next.companionAlerts.focusSupported && next.status == SessionStatus.READY &&
                next.companionAlerts.link != alertFocusLink && hasPhysicalBleForAlertFocus()) ||
            ((!next.companionAlerts.focusSupported || next.status != SessionStatus.READY || !hasPhysicalBleForAlertFocus()) && alertFocusLink != 0L)
        ) {
            // Avoid re-entering the session while it is publishing a snapshot.
            sessionHandler.post { syncAlertFocusOnWorker() }
        }

        if (prevStatus != SessionStatus.READY && next.status == SessionStatus.READY) {
            onEnteredReadyOnWorker(next)
        } else if (next.status == SessionStatus.READY) {
            val self = next.selfInfo
            if (self != null) {
                if (self.name != lastSavedSelfName) {
                    lastSavedSelfName = self.name
                    appPrefs.edit()
                        .putString(PREF_LAST_NAME, self.name)
                        .putString(PREF_LAST_SELF_JSON, self.toJson())
                        .apply()
                }
                val wifiIp = next.wifiState?.ip?.trim().orEmpty()
                if (wifiIp.isNotEmpty() && wantedTarget !is ConnectTarget.Demo) {
                    val sig = "${self.publicKey}|$wifiIp|${self.name}"
                    if (sig != lastRememberedWifiSig) {
                        lastRememberedWifiSig = sig
                        AppSettingsStore.rememberRadioWifi(
                            host = wifiIp,
                            name = self.name,
                            radioKey = self.publicKey
                        )
                    }
                }
                if (next.customVars != lastCustomVars) {
                    lastCustomVars = next.customVars
                    FollowPhoneManager.updateCustomVars(self.publicKey, next.customVars, next.mcrs)
                }
                val maxContacts = next.deviceInfo?.maxContacts ?: 0
                if (maxContacts > 0 && next.contacts.size < maxContacts && _contactsFull.value) {
                    _contactsFull.value = false
                }
                notifyNewContactsOnWorker(next)
            }
        }

        if (directShareDirty && next.selfInfo != null) {
            directShareDirty = false
            scheduleDirectSharePublishOnWorker()
        }

        // Rate-limited, burst-coalesced notifications
        val isSlotOnScreen = _isAppForeground.value && (multiHost?.isSlotDisplayed(slotId) ?: true)
        if (prevStatus == SessionStatus.READY && next.status == SessionStatus.READY && pendingNotifyByConv.isNotEmpty()) {
            val now = SystemClock.elapsedRealtime()
            val wallNowMs = System.currentTimeMillis()
            AppSettingsStore.currentOrLoad(appContext)
            AppSettingsStore.expireMutes(wallNowMs)
            val prefs = AppSettingsStore.current
            val radioKey = next.selfInfo?.publicKey.orEmpty()
            val it = pendingNotifyByConv.entries.iterator()
            while (it.hasNext()) {
                val (convId, batch) = it.next()
                it.remove()
                if (batch.isEmpty()) continue
                if (isSlotOnScreen && next.focused == convId) continue
                if ((unreadSnapshot[convId] ?: 0) <= 0) continue
                val lastAt = lastNotifyByConv[convId] ?: 0L
                if (now - lastAt < NOTIFY_MIN_INTERVAL_MS) continue
                val contact = if (convId.startsWith("c:")) {
                    val key = convId.removePrefix("c:")
                    next.contacts.find { it.publicKey.equals(key, ignoreCase = true) }
                } else {
                    null
                }
                val isFavouriteContact = contact != null && (contact.flags and 1) != 0
                val selected = MessageNotifier.selectBatchCandidate(
                    items = batch,
                    prefs = prefs,
                    conversationId = convId,
                    selfName = next.selfInfo?.name,
                    nowMs = wallNowMs,
                    radioKey = radioKey
                ) { msg ->
                    val decodedText = SharedDomainText.decodeLookalikes(msg.text)
                    val body = if (!msg.senderName.isNullOrBlank() && (convId.startsWith("ch:") || msg.roomAuthorPrefix != null)) {
                        "${msg.senderName}: $decodedText"
                    } else {
                        decodedText
                    }
                    val roomSenderPrefix = msg.roomAuthorPrefix
                    val isSignedRoomPost = roomSenderPrefix != null
                    val isDirect = !convId.startsWith("ch:") && contact?.type != 3 && !isSignedRoomPost
                    MessageNotifier.BatchNoticeCandidate(
                        body = body,
                        senderName = msg.senderName,
                        senderPrefix = roomSenderPrefix,
                        isSignedRoomPost = isSignedRoomPost,
                        isDirect = isDirect,
                        isFavouriteContact = isFavouriteContact
                    )
                } ?: continue
                lastNotifyByConv[convId] = now
                val winningMsg = selected.item
                val title = resolveConversationTitle(next, convId)
                val decodedText = SharedDomainText.decodeLookalikes(winningMsg.text)
                val body = if (!winningMsg.senderName.isNullOrBlank() && (convId.startsWith("ch:") || winningMsg.roomAuthorPrefix != null)) {
                    "${winningMsg.senderName}: $decodedText"
                } else {
                    decodedText
                }
                val roomSenderPrefix = winningMsg.roomAuthorPrefix
                val isSignedRoomPost = roomSenderPrefix != null
                val isDirect = !convId.startsWith("ch:") && contact?.type != 3 && !isSignedRoomPost
                MessageNotifier.notifyMessage(
                    context = appContext,
                    radioKey = radioKey,
                    conversationId = convId,
                    title = title,
                    body = body,
                    selfName = next.selfInfo?.name,
                    senderName = winningMsg.senderName,
                    senderPrefix = roomSenderPrefix,
                    isSignedRoomPost = isSignedRoomPost,
                    isDirect = isDirect,
                    isFavouriteContact = isFavouriteContact,
                    nowMs = wallNowMs,
                    radioSubText = multiHost?.notificationSubText(slotId, next.selfInfo?.name)
                )
            }
        } else {
            pendingNotifyByConv.clear()
        }
    }

    private fun resolveConversationTitle(snap: SessionSnapshot, convId: String): String = when {
        convId.startsWith("ch:") -> {
            val idx = convId.removePrefix("ch:").toIntOrNull() ?: 0
            snap.channels.find { it.index == idx }?.name?.ifBlank {
                OmmeshI18n.t("chats.conversation.channel", "index" to idx)
            } ?: OmmeshI18n.t("chats.conversation.channel", "index" to idx)
        }
        convId.startsWith("c:") -> {
            val key = convId.removePrefix("c:")
            snap.contacts.find { it.publicKey.equals(key, ignoreCase = true) }?.name?.ifBlank { key.take(8) }
                ?: key.take(8)
        }
        else -> convId.removePrefix("p:").take(10).uppercase()
    }
}
