package dev.cm4ker.meshnet.app.miniapps

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.PeerDataSendOptions
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.service.MessageNotifier
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.RadioSessionManager
import dev.cm4ker.meshnet.app.session.ScopedPeerDataDelivery
import dev.cm4ker.meshnet.app.session.ScopedPeerDataPacket
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale

data class MiniAppNotifyRequest(
    val title: String? = null,
    val body: String,
    val tag: String? = null,
    val peerPrefix: String? = null
)

data class MiniAppWorkerReply(
    val peerPrefix: String,
    val payload: ByteArray,
    val retry: Boolean = true,
    val replaceKey: String? = null,
    val directOnly: Boolean = false
)

data class MiniAppWorkerOutput(
    /** Key -> JSON-encoded value string (ready for `MiniAppsStore.kvSet`). */
    val storageSet: Map<String, String> = emptyMap(),
    val storageDelete: List<String> = emptyList(),
    val activities: List<MiniAppActivity>? = null,
    val notify: MiniAppNotifyRequest? = null,
    val send: List<MiniAppWorkerReply> = emptyList()
)

interface ForegroundMiniAppHost {
    val radioKey: String
    val appSlug: String
    val appId: Int
    /** False while the foreground WebView is still loading `window.__ommeshHost`. */
    val isReady: Boolean get() = true
    fun onIncomingPacket(packet: PeerDataPacket, peerName: String)
    fun onDeliveryUpdate(delivery: PeerDataDelivery) {}
}

/**
 * 1-to-1 port of `apps/web/src/lib/miniapps/runtime.ts` + `workerHost.ts`:
 * Routes incoming MCRS v2 `PEER_DATA` packets when a mini-app UI is closed:
 * - Active foreground app -> forwarded directly into the mounted `MiniAppHostScreen`.
 * - Installed background app with `workerJs` -> executed sequentially in an ephemeral sandboxed
 *   headless `WebView` (10s timeout, zero network) applying KV patches, hub activities,
 *   notifications via [MessageNotifier.notifyMiniApp], and optional LoRa auto-replies.
 * - Uninstalled/unknown `appId` -> buffered in [MiniAppsStore] pending inbox (max 32/appId)
 *   and notified via [MessageNotifier.notifyMiniApp]; replayed immediately upon installation.
 */
object MiniAppBackgroundRuntime {
    const val WORKER_TIMEOUT_MS = 10_000L
    const val MAX_AUTO_REPLIES = 2
    private const val WORKER_BASE_URL = "https://miniapp-worker.invalid/"

    private val packetMutex = Mutex()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    val isRunning: Boolean get() = _running.value

    @Volatile
    private var activeHost: ForegroundMiniAppHost? = null

    /** Optional hook for JVM unit tests to override headless WebView execution. */
    @Volatile
    internal var workerExecutorOverride: (suspend (MiniAppPackage, JSONObject) -> MiniAppWorkerOutput?)? = null

    fun registerActiveHost(host: ForegroundMiniAppHost): () -> Unit {
        activeHost = host
        if (host.isReady) {
            MiniAppsStore.requestRetry(resume = true)
        }
        return {
            if (activeHost === host) {
                activeHost = null
                MiniAppsStore.requestRetry(resume = true)
            }
        }
    }

    /** Called by `MiniAppHostScreen` once `WebViewClient.onPageFinished` installs `window.__ommeshHost`. */
    fun notifyActiveHostReady(host: ForegroundMiniAppHost) {
        if (activeHost === host && host.isReady) {
            MiniAppsStore.requestRetry(resume = true)
        }
    }

    /** Clears paused background retries when the user brings Ommesh back to the foreground. */
    fun onAppForeground() {
        MiniAppsStore.requestRetry(resume = true)
    }

    /** One subscriber per process/connection owner, never one per Activity. */
    fun start(context: Context, scope: CoroutineScope, controller: OmmeshController): Job {
        return start(context, scope, controller.peerDataPackets, controller.peerDataDeliveries, controller.snapshot) {
            key, peer, id, bytes, options ->
            val accepted = CompletableDeferred<Boolean>()
            controller.sendMiniAppReply(key, peer, id, bytes, options) { accepted.complete(it.isSuccess) }
            withTimeoutOrNull(10_000) { accepted.await() } ?: false
        }
    }

    /** Multi-radio subscriber routing packets/deliveries from every connected slot to its owning radio. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(context: Context, scope: CoroutineScope, manager: RadioSessionManager): Job {
        val onSend: suspend (String, String, Int, ByteArray, PeerDataSendOptions) -> Boolean =
            { key, peer, id, bytes, options ->
                val accepted = CompletableDeferred<Boolean>()
                manager.sendMiniAppReply(key, peer, id, bytes, options) { accepted.complete(it.isSuccess) }
                withTimeoutOrNull(10_000) { accepted.await() } ?: false
            }
        val visibleRadioKey = manager.activeController
            .flatMapLatest { it.snapshot }
            .map { miniAppRadioKey(it.selfInfo?.publicKey) }
            .distinctUntilChanged()
        val readyRadioKeys = manager.slotSummaries
            .map {
                manager.allSlots()
                    .mapNotNull { slot -> readyRadioKey(slot.snapshot.value) }
                    .toSet()
            }
            .distinctUntilChanged()
        val snapshotFor: (String) -> SessionSnapshot = { rk ->
            manager.slotForRadioKey(rk)?.snapshot?.value ?: manager.currentController.snapshot.value
        }
        return startMultiRadio(
            context = context,
            scope = scope,
            scopedPackets = manager.scopedPeerPackets,
            scopedDeliveries = manager.scopedPeerDeliveries,
            visibleRadioKey = visibleRadioKey,
            readyRadioKeys = readyRadioKeys,
            snapshotFor = snapshotFor,
            onSend = onSend
        )
    }

    internal fun startMultiRadio(
        context: Context,
        scope: CoroutineScope,
        scopedPackets: Flow<ScopedPeerDataPacket>,
        scopedDeliveries: Flow<ScopedPeerDataDelivery>,
        visibleRadioKey: Flow<String?>,
        readyRadioKeys: Flow<Set<String>>,
        snapshotFor: (String) -> SessionSnapshot,
        onSend: suspend (String, String, Int, ByteArray, PeerDataSendOptions) -> Boolean
    ): Job {
        val appCtx = context.applicationContext
        MiniAppsStore.ensureLoaded(appCtx)
        return scope.launch(Dispatchers.IO) {
            MiniAppsStore.setPacketReplayHandler { pkg, pending ->
                replayPacket(appCtx, pkg, pending, { snapshotFor(pending.radioKey) }, onSend)
            }
            try {
                _running.value = true
                launch {
                    scopedPackets.collect { scoped ->
                        try {
                            handleIncomingPacket(
                                context = appCtx,
                                packet = scoped.packet,
                                snapshot = scoped.snapshot,
                                current = { snapshotFor(scoped.radioKey) }
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            android.util.Log.w("MiniAppRuntime", "Could not accept packet", failure)
                        }
                    }
                }
                launch {
                    scopedDeliveries.collect { scoped ->
                        val host = activeHost
                        val snap = snapshotFor(scoped.radioKey)
                        if (host != null && host.appId == scoped.delivery.appId && host.radioKey == scoped.delivery.radioKey &&
                            readyRadioKey(snap) == scoped.delivery.radioKey
                        ) {
                            runCatching { host.onDeliveryUpdate(scoped.delivery) }
                        }
                    }
                }
                var previousReadyKeys = emptySet<String>()
                var previousInstall = -1L
                var previousResume = -1L
                val paused = mutableMapOf<Pair<String, Int>, String>()
                combine(visibleRadioKey, readyRadioKeys, MiniAppsStore.retrySignal) { visibleKey, readyKeys, signal ->
                    Triple(visibleKey, readyKeys, signal)
                }.collect { (visibleKey, readyKeys, signal) ->
                    try {
                        MiniAppsStore.setActiveRadioKey(appCtx, visibleKey.orEmpty())
                        if (signal.installs != previousInstall || signal.resumes != previousResume) {
                            paused.clear()
                        } else if (readyKeys != previousReadyKeys) {
                            val changed = (readyKeys - previousReadyKeys) + (previousReadyKeys - readyKeys)
                            paused.keys.removeAll { it.first in changed }
                        }
                        previousReadyKeys = readyKeys
                        previousInstall = signal.installs
                        previousResume = signal.resumes
                        // Replay pending inboxes across every connected ready radio, prioritizing the visible tab.
                        val orderedKeys = buildList {
                            if (visibleKey != null && visibleKey in readyKeys) add(visibleKey)
                            for (rk in readyKeys) if (rk != visibleKey) add(rk)
                        }
                        for (rk in orderedKeys) {
                            val pendingMap = MiniAppsStore.pendingForRadio(appCtx, rk)
                            for ((appId, packets) in pendingMap) {
                                val pkg = MiniAppsStore.findInstalledByAppId(appId) ?: continue
                                val pauseKey = rk to appId
                                if (paused[pauseKey] == packets.firstOrNull()?.recordId) continue
                                MiniAppsStore.retryPendingForRadio(appCtx, rk, pkg) {
                                    readyRadioKey(snapshotFor(rk)) == rk
                                }
                                val head = MiniAppsStore.pendingPacketsForRadio(appCtx, rk, appId).firstOrNull()
                                if (head != null && packets.any { it.recordId == head.recordId }) {
                                    paused[pauseKey] = head.recordId
                                } else {
                                    paused.remove(pauseKey)
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        android.util.Log.w("MiniAppRuntime", "Could not reload pending invitations", failure)
                    }
                }
            } finally {
                _running.value = false
                MiniAppsStore.setPacketReplayHandler(null)
            }
        }
    }

    internal fun start(
        context: Context, scope: CoroutineScope,
        packets: Flow<PeerDataPacket>, deliveries: Flow<PeerDataDelivery>,
        snapshots: StateFlow<SessionSnapshot>,
        onSend: suspend (String, String, Int, ByteArray, PeerDataSendOptions) -> Boolean
    ): Job {
        val appCtx = context.applicationContext
        MiniAppsStore.ensureLoaded(appCtx)
        val current = { snapshots.value }
        val job = scope.launch(Dispatchers.IO) {
            MiniAppsStore.setPacketReplayHandler { pkg, pending ->
                replayPacket(appCtx, pkg, pending, current, onSend)
            }
            try {
                _running.value = true
                launch {
                    packets.collect { pkt ->
                        // The slow WebView worker is serialized separately; never hold its
                        // lock while accepting later packets into their durable inboxes.
                        try {
                            handleIncomingPacket(appCtx, pkt, current(), current)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            android.util.Log.w("MiniAppRuntime", "Could not accept packet", failure)
                        }
                    }
                }
                launch {
                    deliveries.collect { upd ->
                        val host = activeHost
                        if (host != null && host.appId == upd.appId && host.radioKey == upd.radioKey
                            && readyRadioKey(current()) == upd.radioKey) {
                            runCatching { host.onDeliveryUpdate(upd) }
                        }
                    }
                }
                var previousKey: String? = null
                var previousInstall = -1L
                var previousResume = -1L
                val paused = mutableMapOf<Int, String>()
                combine(snapshots.map { miniAppRadioKey(it.selfInfo?.publicKey) to readyRadioKey(it) }.distinctUntilChanged(),
                        MiniAppsStore.retrySignal) { keys, signal -> Triple(keys.first, keys.second, signal) }
                    .collect { (visibleKey, readyKey, signal) ->
                    try {
                        MiniAppsStore.setActiveRadioKey(appCtx, visibleKey.orEmpty())
                        if (readyKey != previousKey || signal.installs != previousInstall || signal.resumes != previousResume) {
                            paused.clear()
                        }
                        previousKey = readyKey
                        previousInstall = signal.installs
                        previousResume = signal.resumes
                        if (readyKey != null) {
                            for ((appId, packets) in MiniAppsStore.state.value.pending) {
                                val pkg = MiniAppsStore.findInstalledByAppId(appId) ?: continue
                                // One unsuccessful attempt per head record until a manual retry,
                                // reconnection or installation, not one WebView launch per arrival.
                                if (paused[appId] == packets.firstOrNull()?.recordId) continue
                                MiniAppsStore.retryPending(appCtx, pkg)
                                val head = MiniAppsStore.pendingPackets(appId).firstOrNull()
                                if (head != null && packets.any { it.recordId == head.recordId }) {
                                    paused[appId] = head.recordId
                                } else paused.remove(appId)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        android.util.Log.w("MiniAppRuntime", "Could not reload pending invitations", failure)
                    }
                }
            } finally {
                _running.value = false
                MiniAppsStore.setPacketReplayHandler(null)
            }
        }
        return job
    }

    internal suspend fun replayPacket(
        appCtx: Context, pkg: MiniAppPackage, pending: PendingMiniAppPacket,
        current: () -> SessionSnapshot,
        onSend: suspend (String, String, Int, ByteArray, PeerDataSendOptions) -> Boolean
    ): Boolean = packetMutex.withLock {
        val snap = current()
        if (readyRadioKey(snap) != pending.radioKey) return@withLock false
        try {
            val host = activeHost
            if (host != null && host.radioKey == pending.radioKey &&
                (host.appSlug == pkg.id || host.appId == pkg.appId)
            ) {
                // While the foreground WebView is still loading, hold off instead of running
                // a competing headless worker; notifyActiveHostReady resumes direct delivery.
                if (!host.isReady) return@withLock false
                MiniAppsStore.grantPeer(appCtx, pkg.id, pending.peerPrefix)
                val packet = PeerDataPacket(pending.peerPrefix, pending.appId, pending.payload,
                    pending.timestamp, pending.snr, pending.hops, pending.radioKey)
                host.onIncomingPacket(packet, pending.peerName)
                return@withLock true
            }
            MiniAppsStore.grantPeer(appCtx, pkg.id, pending.peerPrefix)
            val packet = PeerDataPacket(pending.peerPrefix, pending.appId, pending.payload,
                pending.timestamp, pending.snr, pending.hops, pending.radioKey)
            runWorkerAndApply(appCtx, pkg, packet, pending.peerName, snap, current, onSend)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("MiniAppRuntime", "Invitation remains pending", failure)
            false
        }
    }

    private fun readyRadioKey(snapshot: SessionSnapshot): String? =
        if (snapshot.status == SessionStatus.READY) miniAppRadioKey(snapshot.selfInfo?.publicKey) else null

    /** Also used if the bounded process channel is full; persist the packet under its originating radio. */
    internal fun deferPacket(context: Context, packet: PeerDataPacket, peerName: String, requestRetry: Boolean = false) {
        val key = requireNotNull(miniAppRadioKey(packet.radioKey)) { "Mini-app packet has no radio identity" }
        val displaced = MiniAppsStore.bufferPendingPacket(context, PendingMiniAppPacket(
            appId = packet.appId, peerPrefix = packet.senderPrefix.lowercase(Locale.ROOT).take(12),
            peerName = peerName, payload = packet.payload, timestamp = packet.timestamp, snr = packet.snr,
            hops = packet.hops, radioKey = key
        ))
        if (displaced) android.util.Log.w("MiniAppRuntime", "32-packet inbox full; oldest packet displaced")
        if (requestRetry) MiniAppsStore.requestRetry()
    }

    private fun resolvePeerName(snapshot: SessionSnapshot, peerPrefix: String): String {
        val clean = peerPrefix.trim().lowercase(Locale.US).take(12)
        val found = snapshot.contacts.firstOrNull {
            it.publicKey.lowercase(Locale.US).startsWith(clean)
        }
        return found?.name?.ifBlank { clean.take(8) } ?: clean.take(8)
    }

    internal suspend fun handleIncomingPacket(
        context: Context,
        packet: PeerDataPacket,
        snapshot: SessionSnapshot,
        current: () -> SessionSnapshot
    ) {
        if (packet.appId == 0) return
        val key = requireNotNull(miniAppRadioKey(packet.radioKey))
        if (readyRadioKey(snapshot) != key) {
            deferPacket(context, packet, packet.senderPrefix.take(8))
            return
        }
        val peerPrefix = packet.senderPrefix.trim().lowercase(Locale.US).take(12)
        val peerName = resolvePeerName(snapshot, peerPrefix)
        val installed = MiniAppsStore.findInstalledByAppId(packet.appId)

        if (installed == null) {
            deferPacket(context, packet, peerName)
            val lang = OmmeshI18n.currentLang
            val catItem = MiniAppsStore.findCatalogByAppId(packet.appId)
            val appName = catItem?.localizedName(lang)
                ?: "App 0x${packet.appId.toString(16)}"
            val title = "$peerName • $appName"
            val body = OmmeshI18n.t("apps.pendingNotice", lang = lang)
            MessageNotifier.notifyMiniApp(
                context = context,
                appId = packet.appId.toString(),
                activityId = null,
                title = title,
                body = body
            )
            return
        }

        val host = activeHost
        if (host != null && host.radioKey == key && readyRadioKey(current()) == key && (host.appSlug == installed.id || host.appId == installed.appId)) {
            if (host.isReady && !MiniAppsStore.hasPendingForRadio(context, key, installed.appId)) {
                MiniAppsStore.grantPeer(context, installed.id, peerPrefix)
                host.onIncomingPacket(packet, peerName)
                return
            }
            // Keep FIFO order when earlier packets are still queued or the WebView is still loading.
            deferPacket(context, packet, peerName, requestRetry = host.isReady)
            return
        }

        // A background failure must be retryable after process restart. Journal before dispatch.
        deferPacket(context, packet, peerName, requestRetry = true)
    }

    private suspend fun runWorkerAndApply(
        context: Context,
        pkg: MiniAppPackage,
        packet: PeerDataPacket,
        peerName: String,
        snapshot: SessionSnapshot,
        current: () -> SessionSnapshot,
        onSendPeerData: suspend (String, String, Int, ByteArray, PeerDataSendOptions) -> Boolean
    ): Boolean {
        if (pkg.workerJs.isNullOrBlank()) return false
        val radioKey = miniAppRadioKey(packet.radioKey) ?: return false
        if (readyRadioKey(snapshot) != radioKey || readyRadioKey(current()) != radioKey) return false
        val lang = OmmeshI18n.currentLang
        val canStore = "storage" in pkg.permissions
        val storageObj = if (canStore) {
            MiniAppsStore.kvReadAllParsed(context, pkg.id, radioKey, pkg.permissions)
        } else {
            JSONObject()
        }

        val inputJson = buildWorkerInputJson(
            snapshot = snapshot,
            locale = lang,
            packet = packet,
            peerName = peerName,
            storage = storageObj
        )

        val worker = workerExecutorOverride
        val out = (if (worker != null) worker(pkg, inputJson) else runHeadlessWebViewWorker(context, pkg, inputJson)) ?: return false
        // The worker may have suspended while another radio was connected.
        if (readyRadioKey(current()) != radioKey) return false

        if (canStore) MiniAppsStore.applyWorkerStorage(context, pkg, radioKey, out)

        out.activities?.let { acts ->
            MiniAppsStore.setActivities(
                context = context,
                appId = pkg.id,
                list = acts,
                radioKey = radioKey
            )
        }

        val notifyReq = out.notify
        if (notifyReq != null && "notifications" in pkg.permissions) {
            val appTitle = pkg.localizedName(lang)
            val title = notifyReq.title?.takeIf { it.isNotBlank() } ?: run {
                val p = notifyReq.peerPrefix?.takeIf { it.isNotBlank() }
                if (p != null) "${resolvePeerName(snapshot, p)} • $appTitle" else appTitle
            }
            MessageNotifier.notifyMiniApp(
                context = context,
                appId = pkg.appId.toString(),
                activityId = notifyReq.tag,
                title = title,
                body = notifyReq.body
            )
        }

        if (out.send.isNotEmpty() && "peerData" in pkg.permissions && pkg.appId != 0) {
            for (reply in out.send.take(MAX_AUTO_REPLIES)) {
                val targetPrefix = reply.peerPrefix.trim().lowercase(Locale.US).take(12)
                if (targetPrefix.length < 12) continue
                if (!MiniAppsStore.hasPeerGrant(context, pkg.id, targetPrefix)) continue
                val opts = PeerDataSendOptions(
                    retry = reply.retry,
                    replaceKey = reply.replaceKey,
                    directOnly = reply.directOnly
                )
                if (readyRadioKey(current()) != radioKey ||
                    !onSendPeerData(radioKey, targetPrefix, pkg.appId, reply.payload, opts)) return false
            }
        }
        return true
    }

    internal fun buildWorkerInputJson(
        snapshot: SessionSnapshot,
        locale: String,
        packet: PeerDataPacket,
        peerName: String,
        storage: JSONObject
    ): JSONObject = JSONObject().apply {
        val self = snapshot.selfInfo
        if (self != null) {
            put(
                "self",
                JSONObject()
                    .put("keyPrefix", self.publicKey.take(12).lowercase(Locale.US))
                    .put("name", self.name)
            )
        } else {
            put("self", JSONObject.NULL)
        }
        put("locale", if (locale.lowercase(Locale.US).startsWith("ru")) "ru" else "en")
        put(
            "packet",
            JSONObject().apply {
                put("peerPrefix", packet.senderPrefix.trim().lowercase(Locale.US).take(12))
                put("peerName", peerName)
                put("payloadB64", Base64.encodeToString(packet.payload, Base64.NO_WRAP))
                put("timestamp", packet.timestamp)
                put("snr", packet.snr)
                if (packet.hops != null) put("hops", packet.hops) else put("hops", JSONObject.NULL)
            }
        )
        put("storage", storage)
    }

    internal fun parseWorkerOutputJson(raw: String): MiniAppWorkerOutput? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val storageSet = LinkedHashMap<String, String>()
        root.optJSONObject("storageSet")?.let { setObj ->
            val it = setObj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = setObj.opt(k)
                storageSet[k] = jsonValueToString(v)
            }
        }
        val storageDelete = buildList {
            val arr = root.optJSONArray("storageDelete")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val k = arr.optString(i, "")
                    if (k.isNotEmpty()) add(k)
                }
            }
        }
        val activities = if (root.has("activities") && !root.isNull("activities")) {
            root.optJSONArray("activities")?.let { MiniAppsStore.parseActivitiesJsonArray(it) }
        } else {
            null
        }
        val notify = root.optJSONObject("notify")?.let { n ->
            val body = n.optString("body", "")
            if (body.isBlank()) {
                null
            } else {
                MiniAppNotifyRequest(
                    title = if (n.has("title") && !n.isNull("title")) n.optString("title").ifBlank { null } else null,
                    body = body,
                    tag = if (n.has("tag") && !n.isNull("tag")) n.optString("tag").ifBlank { null } else null,
                    peerPrefix = if (n.has("peerPrefix") && !n.isNull("peerPrefix")) {
                        n.optString("peerPrefix").trim().lowercase(Locale.US).take(12).ifBlank { null }
                    } else null
                )
            }
        }
        val send = buildList {
            val arr = root.optJSONArray("send")
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), MAX_AUTO_REPLIES)) {
                    val item = arr.optJSONObject(i) ?: continue
                    val peer = item.optString("peerPrefix", "").trim().lowercase(Locale.US).take(12)
                    val payloadArr = item.optJSONArray("payload") ?: continue
                    val bytes = ByteArray(payloadArr.length()) { idx ->
                        (payloadArr.optInt(idx, 0) and 0xFF).toByte()
                    }
                    if (peer.length >= 12 && bytes.isNotEmpty()) {
                        add(
                            MiniAppWorkerReply(
                                peerPrefix = peer,
                                payload = bytes,
                                retry = item.optBoolean("retry", true),
                                replaceKey = if (item.has("replaceKey") && !item.isNull("replaceKey")) {
                                    item.optString("replaceKey").ifBlank { null }
                                } else null,
                                directOnly = item.optBoolean("directOnly", false)
                            )
                        )
                    }
                }
            }
        }
        return MiniAppWorkerOutput(
            storageSet = storageSet,
            storageDelete = storageDelete,
            activities = activities,
            notify = notify,
            send = send
        )
    }

    private fun jsonValueToString(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is String -> JSONObject.quote(v)
        is JSONObject, is JSONArray, is Boolean, is Number -> v.toString()
        else -> JSONObject.quote(v.toString())
    }

    private fun jsSafeJson(raw: String): String = raw
        .replace("</", "<\\/")
        .replace("\u2028", "\\u2028")
        .replace("\u2029", "\\u2029")

    internal fun buildWorkerHarnessHtml(workerJs: String, inputJson: JSONObject): String {
        val safeWorker = workerJs.replace(Regex("</script>", RegexOption.IGNORE_CASE), "<\\/script>")
        val safeInput = jsSafeJson(inputJson.toString())
        val csp = "default-src 'none'; script-src 'unsafe-inline'; style-src 'none'; img-src 'none'; font-src 'none'; connect-src 'none'; form-action 'none'; frame-src 'none';"
        return """
            <!doctype html>
            <html><head>
            <meta charset="utf-8">
            <meta http-equiv="Content-Security-Policy" content="$csp">
            <script>
            "use strict";
            (function() {
              var blocked = function() { throw new Error("network disabled in mini-app sandbox"); };
              window.fetch = function() { return Promise.reject(new Error("network disabled in mini-app sandbox")); };
              window.XMLHttpRequest = blocked;
              window.WebSocket = blocked;
              window.EventSource = blocked;
              window.importScripts = blocked;
              window.open = blocked;
              var self = window;
              try {
                $safeWorker
              } catch (loadErr) {
                if (window.OmmeshWorkerNative) {
                  window.OmmeshWorkerNative.onError(String(loadErr && loadErr.message ? loadErr.message : loadErr));
                }
                return;
              }
              function b64ToBytes(b64) {
                var bin = atob(b64 || "");
                var out = new Uint8Array(bin.length);
                for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
                return out;
              }
              function normalizeOut(out) {
                if (!out || typeof out !== "object") return {};
                if (Array.isArray(out.send)) {
                  out.send = out.send.map(function(item) {
                    if (!item || typeof item !== "object") return item;
                    var p = item.payload;
                    if (p instanceof Uint8Array || ArrayBuffer.isView(p)) {
                      return Object.assign({}, item, { payload: Array.from(new Uint8Array(p.buffer, p.byteOffset, p.byteLength)) });
                    }
                    return item;
                  });
                }
                return out;
              }
              try {
                if (typeof self.onPacket !== "function") {
                  window.OmmeshWorkerNative && window.OmmeshWorkerNative.onError("no packet handler");
                  return;
                }
                var raw = $safeInput;
                var input = {
                  self: raw.self,
                  locale: raw.locale,
                  storage: raw.storage || {},
                  packet: {
                    peerPrefix: raw.packet.peerPrefix,
                    peerName: raw.packet.peerName,
                    payload: b64ToBytes(raw.packet.payloadB64),
                    timestamp: raw.packet.timestamp,
                    snr: raw.packet.snr,
                    hops: raw.packet.hops
                  }
                };
                Promise.resolve(self.onPacket(input)).then(function(res) {
                  var json = JSON.stringify(normalizeOut(res || {}));
                  window.OmmeshWorkerNative && window.OmmeshWorkerNative.onResult(json);
                }, function(err) {
                  window.OmmeshWorkerNative && window.OmmeshWorkerNative.onError(String(err && err.message ? err.message : err));
                });
              } catch (runErr) {
                window.OmmeshWorkerNative && window.OmmeshWorkerNative.onError(String(runErr && runErr.message ? runErr.message : runErr));
              }
            })();
            </script>
            </head><body></body></html>
        """.trimIndent()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runHeadlessWebViewWorker(
        context: Context,
        pkg: MiniAppPackage,
        inputJson: JSONObject
    ): MiniAppWorkerOutput? {
        val workerJs = pkg.workerJs ?: return null
        val html = buildWorkerHarnessHtml(workerJs, inputJson)
        val resultDeferred = CompletableDeferred<MiniAppWorkerOutput?>()
        return try {
            withOwnedWorkerResource(
                dispatcher = Dispatchers.Main.immediate,
                create = { WebView(context.applicationContext) },
                initialize = {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.blockNetworkLoads = true
                    settings.blockNetworkImage = true
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onResult(json: String) {
                                resultDeferred.complete(parseWorkerOutputJson(json))
                            }

                            @JavascriptInterface
                            fun onError(message: String) {
                                android.util.Log.w("MiniAppRuntime", "Worker ${pkg.id} error: $message")
                                resultDeferred.complete(null)
                            }
                        },
                        "OmmeshWorkerNative"
                    )
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val url = request?.url?.toString().orEmpty()
                            if (url.startsWith(WORKER_BASE_URL)) return null
                            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                    }
                    loadDataWithBaseURL(WORKER_BASE_URL, html, "text/html", "utf-8", null)
                },
                release = {
                    try {
                        stopLoading()
                    } finally {
                        try {
                            removeJavascriptInterface("OmmeshWorkerNative")
                        } finally {
                            destroy()
                        }
                    }
                }
            ) {
                val res = withTimeoutOrNull(WORKER_TIMEOUT_MS) { resultDeferred.await() }
                if (res == null && !resultDeferred.isCompleted) {
                    android.util.Log.w("MiniAppRuntime", "Worker ${pkg.id} timed out after ${WORKER_TIMEOUT_MS}ms")
                }
                res
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("MiniAppRuntime", "Worker ${pkg.id} failed", failure)
            null
        }
    }
}
