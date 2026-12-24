package dev.cm4ker.meshnet.app.model

import androidx.compose.runtime.Immutable
import dev.cm4ker.meshnet.core.FfiMessage
import dev.cm4ker.meshnet.core.domainBatteryPercent
import dev.cm4ker.meshnet.app.text.countUnreadBubbles
import org.json.JSONArray
import org.json.JSONObject

enum class SessionStatus {
    DISCONNECTED,
    CONNECTING,
    SYNCING,
    READY;

    companion object {
        fun parse(raw: String?): SessionStatus = when (raw) {
            "connecting" -> CONNECTING
            "syncing" -> SYNCING
            "ready" -> READY
            else -> DISCONNECTED
        }
    }
}

/**
 * Explicit connection handshake stage driving the 3-step connect progress bar
 * (matching web `RadioCard.tsx` and `session.connectStep`).
 */
enum class ConnectStage {
    IDLE,
    TRANSPORT,
    HELLO,
    HISTORY,
    DONE,
    READY;

    val isBusy: Boolean
        get() = this == TRANSPORT || this == HELLO || this == HISTORY

    val isInProgress: Boolean
        get() = isBusy || this == DONE
}

/**
 * Pure transition helper for [ConnectStage] on outgoing MeshCore handshake commands,
 * kept pure so unit tests can cover every real-device transition without Android runtime.
 */
object ConnectStageMachine {
    const val CMD_GET_CONTACTS = 0x04
    const val CMD_SET_DEVICE_TIME = 0x06

    fun onOutgoingCommand(current: ConnectStage, commandOpcode: Int): ConnectStage = when {
        current == ConnectStage.HELLO && commandOpcode == CMD_SET_DEVICE_TIME -> ConnectStage.HISTORY
        (current == ConnectStage.HELLO || current == ConnectStage.HISTORY) &&
            commandOpcode == CMD_GET_CONTACTS -> ConnectStage.DONE
        else -> current
    }

    fun onSessionStatus(current: ConnectStage, status: SessionStatus): ConnectStage = when {
        status == SessionStatus.READY && (current == ConnectStage.HELLO || current == ConnectStage.HISTORY) ->
            ConnectStage.DONE
        status == SessionStatus.DISCONNECTED &&
            (current == ConnectStage.HELLO || current == ConnectStage.HISTORY || current == ConnectStage.DONE) ->
            ConnectStage.IDLE
        else -> current
    }
}

@Immutable
data class SelfInfo(
    val advType: Int,
    val txPower: Int,
    val maxTxPower: Int,
    val publicKey: String,
    val lat: Double,
    val lon: Double,
    val frequencyKhz: Long,
    val bandwidthHz: Long,
    val spreadingFactor: Int,
    val codingRate: Int,
    val name: String,
    val telemetryModeBase: Int = 0,
    val telemetryModeLocation: Int = 0,
    val telemetryModeEnvironment: Int = 0,
    val manualAddContacts: Int = 0,
    val advertLocPolicy: Int = 0,
    val multiAcks: Int = 0
) {
    /** Serializes in canonical Rust `SelfInfoRecord` camelCase JSON for `Session.resumeCached`. */
    fun toJson(): String = JSONObject()
        .put("advType", advType)
        .put("txPower", txPower)
        .put("maxTxPower", maxTxPower)
        .put("publicKey", publicKey)
        .put("lat", lat)
        .put("lon", lon)
        .put("multiAcks", multiAcks)
        .put("advertLocPolicy", advertLocPolicy)
        .put("telemetryModeBase", telemetryModeBase)
        .put("telemetryModeLocation", telemetryModeLocation)
        .put("telemetryModeEnvironment", telemetryModeEnvironment)
        .put("manualAddContacts", manualAddContacts)
        .put("frequencyKhz", frequencyKhz)
        .put("bandwidthHz", bandwidthHz)
        .put("spreadingFactor", spreadingFactor)
        .put("codingRate", codingRate)
        .put("name", name)
        .toString()
}

@Immutable
data class DeviceInfo(
    val firmwareVerCode: Int,
    val maxContacts: Int,
    val maxChannels: Int,
    val buildDate: String,
    val manufacturer: String,
    val firmwareVersion: String,
    val repeatEnabled: Boolean? = null,
    val pathHashMode: Int? = null,
    val blePin: Int? = null
) {
    /**
     * Serializes in canonical Rust `DeviceInfo` camelCase JSON for `Session.resumeCached`.
     * Omits the BLE PIN (`0`) by default so the PIN is never persisted on disk (`link.ts`).
     */
    fun toJson(includeBlePin: Boolean = false): String = JSONObject()
        .put("firmwareVerCode", firmwareVerCode)
        .put("maxContacts", maxContacts)
        .put("maxChannels", maxChannels)
        .put("blePin", if (includeBlePin) (blePin ?: 0) else 0)
        .put("buildDate", buildDate)
        .put("manufacturer", manufacturer)
        .put("firmwareVersion", firmwareVersion)
        .put("repeatEnabled", repeatEnabled ?: JSONObject.NULL)
        .put("pathHashMode", pathHashMode ?: JSONObject.NULL)
        .toString()
}

@Immutable
data class OwnStats(
    val uptimeSecs: Long? = null,
    val noiseFloor: Int? = null,
    val lastRssi: Int? = null,
    val lastSnr: Double? = null,
    val txAirSecs: Long? = null,
    val rxAirSecs: Long? = null,
    val packetsRecv: Long? = null,
    val packetsSent: Long? = null,
    val recvErrors: Long? = null,
    val atMs: Long = 0L,
    val radioAtMs: Long = 0L,
    val radioFailedAtMs: Long = 0L
)

@Immutable
data class LppReadingRecord(
    val channel: Int,
    val type: String,
    val value: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val alt: Double? = null,
    val x: Double? = null,
    val y: Double? = null,
    val z: Double? = null,
    val colourHex: String? = null
)

@Immutable
data class TelemetryRecord(
    val readings: List<LppReadingRecord> = emptyList(),
    val atMs: Long = 0L
)

@Immutable
data class BatteryInfo(
    val batteryMv: Int,
    val storageUsedKb: Long,
    val storageTotalKb: Long
) {
    /** Canonical OCV discharge-curve battery percentage computed in Rust (`meshcore-domain::battery`). */
    fun percent(chemistry: String = "liion"): Int? =
        domainBatteryPercent(chemistry, batteryMv.coerceIn(0, 65535).toUShort())?.toInt()

    val percent: Int
        get() = percent("liion") ?: 0
}

@Immutable
data class ContactRecord(
    val publicKey: String,
    val type: Int,
    val flags: Int,
    val outPathLen: Int,
    val outPath: String,
    val name: String,
    val lastAdvert: Long,
    val lat: Double,
    val lon: Double,
    val lastMod: Long,
    val lastHeardAt: Long? = null,
    val pathSince: Long? = null
) {
    val lowerKey: String = publicKey.lowercase(java.util.Locale.ROOT)

    val conversationId: String get() = "c:$lowerKey"

    /**
     * Canonical `heard_at` in ms, mirroring Rust `meshcore_domain::tidy::contact_heard_at_ms`
     * without crossing UniFFI/JNA on every frame in map and list loops.
     */
    val heardAtMs: Long = run {
        val advertSecs = lastAdvert.coerceIn(0L, UInt.MAX_VALUE.toLong())
        val modSecs = lastMod.coerceIn(0L, UInt.MAX_VALUE.toLong())
        val effectiveSecs = if (modSecs > 0L) minOf(advertSecs, modSecs) else advertSecs
        maxOf(lastHeardAt ?: 0L, effectiveSecs * 1000L, 0L)
    }

    /** Canonical `heard_at` in seconds. */
    val heardAtSecs: Long get() = heardAtMs / 1000L

    /** Canonical Rust `last_word` in ms (`meshcore_domain::tidy::contact_last_word_ms`). */
    fun lastWordMs(nowMs: Long = System.currentTimeMillis()): Long =
        DomainHelpers.contactLastWordMs(this, nowMs)

    val typeLabel: String
        get() = when (type) {
            1 -> "Chat"
            2 -> "Repeater"
            3 -> "Room"
            4 -> "Sensor"
            else -> "Node"
        }
}

@Immutable
data class RoutePolicyRecord(
    val flood: Boolean = false,
    val manual: String? = null,
    val resetAfterMin: Int? = null
)

@Immutable
data class RoutingConfigRecord(
    val resetAfterMin: Int? = null,
    val nodesToo: Boolean = false,
    val contacts: Map<String, RoutePolicyRecord> = emptyMap()
)

@Immutable
data class NeighbourRecord(
    val prefixHex: String,
    val heardSecsAgo: Long,
    val snr: Double
)

@Immutable
data class NodeNeighboursMeta(
    val total: Int = 0,
    val order: Int = 0,
    val atMs: Long = 0L
)

@Immutable
data class TraceRecord(
    val tag: Long,
    val pathHex: String,
    val hashesHex: String,
    val snrs: List<Double>,
    val rttMs: Long? = null,
    val atMs: Long
)

@Immutable
data class PathDiscoveryRecord(
    val key: String,
    val outPathLen: Int,
    val outPath: String,
    val inPathLen: Int,
    val inPath: String,
    val changed: Boolean,
    val kept: Boolean,
    val atMs: Long
)

@Immutable
data class AdvertPathRecord(
    val key: String,
    val receivedAt: Long,
    val pathLen: Int,
    val path: String,
    val atMs: Long
)

@Immutable
data class AirPacketRecord(
    val atMs: Long,
    val snr: Double,
    val rssi: Int,
    val routeType: Int,
    val payloadType: Int,
    val hops: Int,
    val size: Int,
    val rawHex: String,
    val flood: Boolean = false,
    val pathHashes: List<String> = emptyList(),
    val originKey: String? = null
)

@Immutable
data class ChannelRecord(
    val index: Int,
    val name: String,
    val secret: String
) {
    val conversationId: String get() = "ch:$index"
}

enum class MessageDirection { IN, OUT }

enum class MessageStatus {
    SENDING,
    SENT,
    DELIVERED,
    FAILED,
    QUEUED,
    UNHEARD,
    UNCONFIRMED
}

@Immutable
data class MessageEcho(
    val snr: Double,
    val hops: Int,
    val pathHex: String,
    val path: List<String> = emptyList(),
    val byName: String? = null
)

@Immutable
data class ReactionRecord(
    val emoji: String,
    val by: String,
    val stamp: Long = 0L,
    val mine: Boolean = false,
    val relays: Int = 0,
    val unheard: Boolean = false,
    val unread: Boolean = false,
    val at: Long = 0L
)

@Immutable
data class ReactionGroup(
    val emoji: String,
    val count: Int,
    val mine: Boolean,
    val names: List<String>
)

fun isOwnReaction(r: ReactionRecord, selfName: String?): Boolean =
    r.mine || (!selfName.isNullOrBlank() && r.by == selfName)

fun ownReactionEmoji(reactions: List<ReactionRecord>, selfName: String?): String? =
    reactions.firstOrNull { isOwnReaction(it, selfName) }?.emoji

fun groupReactions(reactions: List<ReactionRecord>, selfName: String?): List<ReactionGroup> {
    if (reactions.isEmpty()) return emptyList()
    val order = LinkedHashMap<String, MutableList<ReactionRecord>>()
    for (r in reactions) {
        order.getOrPut(r.emoji) { ArrayList(2) }.add(r)
    }
    return order.map { (emoji, list) ->
        var mine = false
        val names = ArrayList<String>(list.size)
        for (r in list) {
            if (isOwnReaction(r, selfName)) {
                mine = true
            } else if (r.by.isNotBlank() && r.by !in names) {
                names.add(r.by)
            }
        }
        ReactionGroup(
            emoji = emoji,
            count = list.size,
            mine = mine,
            names = names
        )
    }
}

@Immutable
data class MessageRecord(
    val id: String,
    val conversation: String,
    val direction: MessageDirection,
    val text: String,
    val senderName: String?,
    val timestamp: Long,
    val receivedAt: Long,
    val snr: Double?,
    val hops: Int?,
    val status: MessageStatus,
    val ackTag: Long?,
    val roundTripMs: Long?,
    val error: String?,
    val reactions: List<ReactionRecord> = emptyList(),
    val echoes: List<MessageEcho> = emptyList(),
    val routeHex: String? = null,
    val flood: Boolean = false,
    val original: String? = null,
    val sentAt: Long = 0L,
    val attempt: Int = 0,
    val maxAttempts: Int = 0,
    val nextRetryAt: Long? = null,
    val roomAuthorPrefix: String? = null
) {
    companion object {
        fun parseEchoesJson(raw: String?): List<MessageEcho> {
            if (raw.isNullOrBlank() || raw == "[]") return emptyList()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            if (arr.length() == 0) return emptyList()
            val out = ArrayList<MessageEcho>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pathArr = o.optJSONArray("path")
                val pathList = if (pathArr != null && pathArr.length() > 0) {
                    List(pathArr.length()) { idx -> pathArr.optString(idx) }.filter { it.isNotEmpty() }
                } else {
                    emptyList()
                }
                val byName = if (o.has("byName") && !o.isNull("byName")) {
                    o.optString("byName").ifEmpty { null }
                } else null
                out.add(
                    MessageEcho(
                        snr = o.optDouble("snr", 0.0),
                        hops = o.optInt("hops", pathList.size),
                        pathHex = o.optString("pathHex", ""),
                        path = pathList,
                        byName = byName
                    )
                )
            }
            return out
        }

        fun fromFfi(m: FfiMessage): MessageRecord = MessageRecord(
            id = m.id,
            conversation = m.conversation,
            direction = if (m.isOut) MessageDirection.OUT else MessageDirection.IN,
            text = m.text,
            senderName = m.senderName,
            roomAuthorPrefix = m.roomAuthorPrefix,
            timestamp = m.timestamp.toLong(),
            receivedAt = m.receivedAt,
            snr = m.snr,
            hops = m.hops?.toInt(),
            status = when (m.status.toInt()) {
                0 -> MessageStatus.SENDING
                1 -> MessageStatus.SENT
                2 -> MessageStatus.DELIVERED
                3 -> MessageStatus.FAILED
                4 -> MessageStatus.QUEUED
                5 -> MessageStatus.UNHEARD
                6 -> MessageStatus.UNCONFIRMED
                else -> MessageStatus.DELIVERED
            },
            ackTag = m.ackTag?.toLong(),
            roundTripMs = m.roundTripMs?.toLong(),
            error = m.error,
            reactions = if (m.reactions.isEmpty()) {
                emptyList()
            } else {
                m.reactions.map { r ->
                    ReactionRecord(
                        emoji = r.emoji,
                        by = r.by,
                        stamp = r.stamp.toLong(),
                        mine = r.mine,
                        relays = r.relays.toInt(),
                        unheard = r.unheard,
                        unread = r.unread,
                        at = r.at
                    )
                }
            },
            echoes = parseEchoesJson(m.echoesJson),
            routeHex = m.routeHex,
            flood = m.flood,
            original = m.original,
            sentAt = m.sentAt,
            attempt = m.attempt.toInt(),
            maxAttempts = m.maxAttempts.toInt(),
            nextRetryAt = m.nextRetryAt
        )
    }
}

@Immutable
data class ClockReadingRecord(
    val drift: Long,
    val atMs: Long,
    val reset: Boolean = false
)

@Immutable
data class LoginRecord(
    val ok: Boolean,
    val role: Int?,
    val firmwareLevel: Int? = null,
    val serverTime: Long? = null,
    val clock: ClockReadingRecord? = null,
    val atMs: Long
) {
    /** A legacy "OK" sign-in names no role; it came from firmware that let only admins in. */
    val isAdmin: Boolean get() = ok && (role == null || (role and 3) == 3)
}

@Immutable
data class NodeStatsData(
    val batteryMv: Int,
    val txQueueLen: Int,
    val noiseFloor: Int,
    val lastRssi: Int,
    val packetsRecv: Long,
    val packetsSent: Long,
    val airTimeSecs: Long,
    val upTimeSecs: Long,
    val sentFlood: Long,
    val sentDirect: Long,
    val recvFlood: Long,
    val recvDirect: Long,
    val errEvents: Int,
    val lastSnr: Double,
    val directDups: Int,
    val floodDups: Int,
    val rxAirTimeSecs: Long? = null,
    val recvErrors: Long? = null,
    val posted: Int? = null,
    val postPushes: Int? = null
)

@Immutable
data class NodeStatsRecord(
    val stats: NodeStatsData,
    val atMs: Long
)

@Immutable
data class NodeRawStatusRecord(
    val rawLen: Int,
    val atMs: Long
)

@Immutable
data class StatusSampleRecord(
    val atMs: Long,
    val batteryMv: Int? = null,
    val noiseFloor: Int? = null
)

@Immutable
data class BatterySampleRecord(
    val atMs: Long,
    val mv: Int,
    val n: Int = 1
)

@Immutable
data class ReadingSampleRecord(
    val atMs: Long,
    val value: Double
)

@Immutable
data class OwnerInfoRecord(
    val firmware: String,
    val name: String,
    val owner: String,
    val atMs: Long
)

@Immutable
data class NodeMcrsRecord(
    val version: Int,
    val board: Int,
    val role: Int,
    val counter: Long,
    val caps: Long,
    val productVersion: String,
    val features: List<McepFeature> = emptyList(),
    val atMs: Long
) {
    fun toMcrsInfo(): McrsInfo = McrsInfo(
        version = version,
        board = board,
        role = role,
        counter = counter,
        caps = caps,
        productVersion = productVersion,
        features = features
    )
}

@Immutable
data class AccessEntryRecord(
    val prefix: String,
    val permissions: Int
)

@Immutable
data class AccessListRecord(
    val entries: List<AccessEntryRecord> = emptyList(),
    val atMs: Long = 0L
)

@Immutable
data class NodeSettingRecord(
    val value: String,
    val atMs: Long
)

@Immutable
data class RemoteJobRecord(
    val id: String,
    val key: String,
    val label: String,
    val startedAtMs: Long,
    val untilMs: Long? = null
)

@Immutable
data class ConsoleEntryRecord(
    val id: String,
    val command: String,
    val tag: String = "",
    val reply: String?,
    val status: String,
    val error: String? = null,
    val atMs: Long
)

@Immutable
data class McepFeature(
    val id: Int,
    val version: Int
)

object McepFeatures {
    const val SCREEN = 0x01
    const val LED = 0x02
    const val GPS = 0x03
    const val WIFI = 0x04
    const val FEM_LNA = 0x05
    const val ADC_MULT = 0x06
    const val OTA = 0x07
    const val ROLLBACK = 0x08
    const val TIME_SYNC = 0x09
    const val SENSORS = 0x0A
    const val ROOM = 0x0B
    const val BLE_OTA = 0x0C
    const val WIFI_OTA = 0x0D
    const val POWERSAVING = 0x0E
    const val MQTT = 0x0F
    const val PEER_DATA = 0x10
    const val ACL_PAGES = 0x11
    const val ALERTS = 0x12
    const val ALERT_PIEZO = 0x13
    const val ALERT_EXT_LED = 0x14
    const val ALERT_FOCUS = 0x15
    const val ALERT_REMINDER = 0x16
    const val TX_QUEUE = 0x17
    const val SPOOLER = 0x18
    const val SPOOLER_CLIENT = 0x19
}

@Immutable
data class SpoolerStatsRecord(
    val enabled: Boolean,
    val mode: String,
    val epoch: Long,
    val dm: Int,
    val grp: Int,
    val served: Long,
    val ttlH: Int,
    val fillPct: Int,
    val needsFormat: Boolean,
    val timesync: Boolean,
    val atMs: Long = 0L
)

@Immutable
data class CatchupStatusRecord(
    val active: Boolean,
    val page: Int,
    val ram: Long,
    val flash: Long,
    val gap: Boolean,
    val deferred: Int,
    val rxItems: Int,
    val remaining: Int,
    val atMs: Long = 0L
)

@Immutable
data class McspSpoolerCursorRecord(
    val epochId: Long = 0L,
    val covered: List<Pair<Long, Long>> = emptyList(),
    val oldestTs: Long? = null,
    val newestTs: Long? = null,
    val hasOlder: Boolean = false,
    val lastSyncAt: Long = 0L
) {
    companion object {
        fun parse(obj: JSONObject?): McspSpoolerCursorRecord {
            if (obj == null) return McspSpoolerCursorRecord()
            val cov = mutableListOf<Pair<Long, Long>>()
            val arr = obj.optJSONArray("covered")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val pair = arr.optJSONArray(i) ?: continue
                    if (pair.length() >= 2) {
                        cov.add(pair.optLong(0) to pair.optLong(1))
                    }
                }
            }
            return McspSpoolerCursorRecord(
                epochId = obj.optLong("epochId", 0L),
                covered = cov,
                oldestTs = if (obj.has("oldestTs") && !obj.isNull("oldestTs")) obj.optLong("oldestTs") else null,
                newestTs = if (obj.has("newestTs") && !obj.isNull("newestTs")) obj.optLong("newestTs") else null,
                hasOlder = obj.optBoolean("hasOlder", false),
                lastSyncAt = obj.optLong("lastSyncAt", 0L)
            )
        }
    }
}

@Immutable
data class McspPersistedStateRecord(
    val liveHashSeq: Long = 0L,
    val knownHashesCount: Int = 0,
    val spoolers: Map<String, McspSpoolerCursorRecord> = emptyMap()
) {
    companion object {
        fun parse(obj: JSONObject?): McspPersistedStateRecord {
            if (obj == null) return McspPersistedStateRecord()
            val spoolers = mutableMapOf<String, McspSpoolerCursorRecord>()
            val spObj = obj.optJSONObject("spoolers")
            if (spObj != null) {
                val keys = spObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    spoolers[k.lowercase(java.util.Locale.ROOT)] = McspSpoolerCursorRecord.parse(spObj.optJSONObject(k))
                }
            }
            return McspPersistedStateRecord(
                liveHashSeq = obj.optLong("liveHashSeq", 0L),
                knownHashesCount = obj.optJSONArray("knownHashes")?.length() ?: 0,
                spoolers = spoolers
            )
        }
    }
}

@Immutable
data class McspSyncStatusRecord(
    val active: Boolean = false,
    val peerKey: String? = null,
    val peerName: String = "",
    val phase: String = "",
    val pages: Int = 0,
    val scannedItems: Int = 0,
    val missingTotal: Int = 0,
    val fetchedItems: Int = 0,
    val ingestedCount: Int = 0,
    val skippedKnown: Int = 0,
    val oldestTs: Long? = null,
    val newestTs: Long? = null,
    val historyGap: Boolean = false,
    val hasOlder: Boolean = false,
    val proto: String = "",
    val finishedAt: Long? = null,
    val error: String? = null
) {
    companion object {
        fun parse(obj: JSONObject?): McspSyncStatusRecord {
            if (obj == null) return McspSyncStatusRecord()
            return McspSyncStatusRecord(
                active = obj.optBoolean("active", false),
                peerKey = obj.optString("peerKey", "").takeIf { it.isNotEmpty() && !obj.isNull("peerKey") },
                peerName = obj.optString("peerName", ""),
                phase = obj.optString("phase", ""),
                pages = obj.optInt("pages", 0),
                scannedItems = obj.optInt("scannedItems", 0),
                missingTotal = obj.optInt("missingTotal", 0),
                fetchedItems = obj.optInt("fetchedItems", 0),
                ingestedCount = obj.optInt("ingestedCount", 0),
                skippedKnown = obj.optInt("skippedKnown", 0),
                oldestTs = if (obj.has("oldestTs") && !obj.isNull("oldestTs")) obj.optLong("oldestTs") else null,
                newestTs = if (obj.has("newestTs") && !obj.isNull("newestTs")) obj.optLong("newestTs") else null,
                historyGap = obj.optBoolean("historyGap", false),
                hasOlder = obj.optBoolean("hasOlder", false),
                proto = obj.optString("proto", ""),
                finishedAt = if (obj.has("finishedAt") && !obj.isNull("finishedAt")) obj.optLong("finishedAt") else null,
                error = obj.optString("error", "").takeIf { it.isNotEmpty() && !obj.isNull("error") }
            )
        }
    }
}

object SpoolerParsers {
    private fun stripPrompt(raw: String): String {
        val t = raw.trim()
        return if (t.startsWith(">")) t.substring(1).trim() else t
    }

    fun parseStats(raw: String, atMs: Long = 0L): SpoolerStatsRecord? {
        val body = stripPrompt(raw)
        var enabled: Boolean? = null
        var mode = "public"
        var epoch = 0L
        var dm = 0
        var grp = 0
        var served = 0L
        var ttlH = 72
        var fillPct = 0
        var needsFormat = false
        var timesync = false
        for (tok in body.split(Regex("\\s+"))) {
            val idx = tok.indexOf('=')
            if (idx <= 0) continue
            val k = tok.substring(0, idx)
            val v = tok.substring(idx + 1)
            when (k) {
                "en" -> enabled = v == "1" || v.equals("true", ignoreCase = true)
                "mode" -> mode = if (v.equals("acl", ignoreCase = true)) "acl" else "public"
                "ep" -> epoch = v.toLongOrNull() ?: return null
                "dm" -> dm = v.toIntOrNull() ?: return null
                "grp" -> grp = v.toIntOrNull() ?: return null
                "srv" -> served = v.toLongOrNull() ?: return null
                "ttl" -> ttlH = v.toIntOrNull() ?: ttlH
                "fill" -> fillPct = (v.toIntOrNull() ?: 0).coerceIn(0, 100)
                "nf" -> needsFormat = v == "1" || v.equals("true", ignoreCase = true)
                "ts" -> timesync = v == "1" || v.equals("true", ignoreCase = true)
            }
        }
        val en = enabled ?: return null
        return SpoolerStatsRecord(en, mode, epoch, dm, grp, served, ttlH, fillPct, needsFormat, timesync, atMs)
    }

    fun parseAcl(raw: String): List<String>? {
        val parts = stripPrompt(raw).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty() || !parts[0].startsWith("acl=")) return null
        parts[0].substring(4).toIntOrNull() ?: return null
        return parts.drop(1).map { it.lowercase(java.util.Locale.ROOT) }.filter { it.length >= 12 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
    }

    fun parseCatchupStatus(raw: String, atMs: Long = 0L): CatchupStatusRecord? {
        val body = stripPrompt(raw)
        var active: Boolean? = null
        var page = 0
        var ram = 0L
        var flash = 0L
        var gap = false
        var deferred = 0
        var rxItems = 0
        var remaining = 0
        for (tok in body.split(Regex("\\s+"))) {
            val idx = tok.indexOf('=')
            if (idx <= 0) continue
            val k = tok.substring(0, idx)
            val v = tok.substring(idx + 1)
            when (k) {
                "act" -> active = v == "1" || v.equals("true", ignoreCase = true)
                "pg" -> page = v.toIntOrNull() ?: 0
                "ram" -> ram = v.toLongOrNull() ?: 0L
                "fl" -> flash = v.toLongOrNull() ?: 0L
                "gap" -> gap = v != "0" && !v.equals("false", ignoreCase = true)
                "def" -> deferred = v.toIntOrNull() ?: 0
                "rx" -> rxItems = v.toIntOrNull() ?: 0
                "rem" -> remaining = v.toIntOrNull() ?: 0
            }
        }
        val act = active ?: return null
        return CatchupStatusRecord(act, page, ram, flash, gap, deferred, rxItems, remaining, atMs)
    }

    fun latestSpoolerStats(snapshot: SessionSnapshot?, keyLower: String): SpoolerStatsRecord? {
        val entries = snapshot?.consoles?.get(keyLower) ?: return null
        for (i in entries.lastIndex downTo 0) {
            val e = entries[i]
            val reply = e.reply ?: continue
            if (e.command.trim() == "spooler stats") {
                parseStats(reply, e.atMs)?.let { return it }
            }
        }
        return null
    }

    fun latestCatchupStatus(snapshot: SessionSnapshot?): CatchupStatusRecord? {
        val selfKey = snapshot?.selfInfo?.publicKey?.lowercase(java.util.Locale.ROOT) ?: return null
        val entries = snapshot.consoles[selfKey] ?: return null
        for (i in entries.lastIndex downTo 0) {
            val e = entries[i]
            val reply = e.reply ?: continue
            if (e.command.trim() == "catchup status") {
                parseCatchupStatus(reply, e.atMs)?.let { return it }
            }
        }
        return null
    }

    fun isNodeSpooler(snapshot: SessionSnapshot?, contact: ContactRecord): Boolean {
        if (contact.type != 2 || snapshot == null) return false
        val k = contact.publicKey.lowercase(java.util.Locale.ROOT)
        if (snapshot.nodeMcrs[k]?.toMcrsInfo()?.hasFeature(McepFeatures.SPOOLER, 1) == true) return true
        val st = latestSpoolerStats(snapshot, k)
        if (st != null && (st.enabled || st.needsFormat)) return true
        val raw = snapshot.nodeSettings[k]?.get("spooler")?.value?.trim()?.lowercase(java.util.Locale.ROOT)
        return raw != null && (raw == "on" || raw.startsWith("on ") || raw.contains("needs_format"))
    }

    fun isSpoolerOnly(snapshot: SessionSnapshot?, contact: ContactRecord): Boolean {
        if (!isNodeSpooler(snapshot, contact)) return false
        val k = contact.publicKey.lowercase(java.util.Locale.ROOT)
        val rep = snapshot?.nodeSettings?.get(k)?.get("repeat")?.value?.trim()?.lowercase(java.util.Locale.ROOT)
        return rep == "off" || rep == "0"
    }
}

@Immutable
data class McrsInfo(
    val version: Int = 0,
    val board: Int = 0,
    val role: Int = 0,
    val counter: Long = 0,
    val caps: Long = 0,
    val productVersion: String = "",
    val features: List<McepFeature> = emptyList()
) {
    fun featureVersion(id: Int): Int? {
        features.firstOrNull { it.id == id }?.let { return it.version }
        // Legacy fallback when constructed with v1..v3 caps only.
        val legacyBit = when (id) {
            McepFeatures.SCREEN -> 1L shl 0
            McepFeatures.LED -> 1L shl 1
            McepFeatures.GPS -> 1L shl 3
            McepFeatures.WIFI -> 1L shl 4
            McepFeatures.FEM_LNA -> 1L shl 5
            McepFeatures.ADC_MULT -> 1L shl 6
            McepFeatures.OTA -> 1L shl 7
            McepFeatures.ROLLBACK -> 1L shl 8
            McepFeatures.TIME_SYNC -> 1L shl 9
            McepFeatures.SENSORS -> 1L shl 10
            McepFeatures.ROOM -> 1L shl 11
            McepFeatures.BLE_OTA -> 1L shl 12
            McepFeatures.WIFI_OTA -> 1L shl 13
            McepFeatures.POWERSAVING -> 1L shl 14
            McepFeatures.MQTT -> 1L shl 15
            McepFeatures.PEER_DATA -> 1L shl 16
            McepFeatures.ACL_PAGES -> 1L shl 17
            McepFeatures.ALERTS -> 1L shl 18
            McepFeatures.ALERT_EXT_LED -> 1L shl 19
            McepFeatures.ALERT_PIEZO -> 1L shl 20
            McepFeatures.ALERT_FOCUS -> 1L shl 21
            McepFeatures.ALERT_REMINDER -> 1L shl 24
            else -> 0L
        }
        return if (legacyBit != 0L && (caps and legacyBit) != 0L) 1 else null
    }

    fun hasFeature(id: Int, minVersion: Int = 1): Boolean =
        (featureVersion(id) ?: 0) >= minVersion

    val supportsPeerData: Boolean get() = hasFeature(McepFeatures.PEER_DATA, 1)
    val supportsSpoolerDirect: Boolean get() = hasFeature(McepFeatures.SPOOLER_CLIENT, 2)
}

/**
 * Recognizes firmware version strings from `ommesh-fw` (`ommesh-fw ...`)
 * and legacy `meshcore-rs` (`...-rs`) builds that speak MCEP/MCRS (`0x70`).
 * Mirrors `meshcore_protocol::mcrs::is_meshcore_rs_version`.
 */
fun isMcepFirmwareVersion(firmwareVersion: String?): Boolean {
    val trimmed = firmwareVersion?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    if (trimmed.endsWith("-rs")) return true
    val lower = trimmed.lowercase(java.util.Locale.ROOT)
    return lower == "ommesh-fw" || lower.startsWith("ommesh-fw ") || lower.startsWith("ommesh-fw-")
}

data class PeerDataPacket(
    val senderPrefix: String,
    val appId: Int,
    val payload: ByteArray,
    val timestamp: Long,
    val snr: Double,
    val hops: Int?,
    val radioKey: String? = null
)

data class PeerDataDelivery(
    val packetId: String,
    val appId: Int,
    val peerPrefix: String,
    val status: String,
    val attempt: Int,
    val flood: Boolean? = null,
    val estTimeoutMs: Long? = null,
    val rttMs: Long? = null,
    val retryAfterMs: Long? = null,
    val reason: String? = null,
    val error: String? = null,
    val radioKey: String? = null
)

data class PeerDataSendOptions(
    val retry: Boolean = true,
    val maxAttempts: Int? = null,
    val replaceKey: String? = null,
    val directOnly: Boolean = false
)

data class PeerDataSendOutcome(
    val packetId: String,
    val flood: Boolean,
    val estTimeoutMs: Long,
    val queued: Boolean,
    val coalesced: Boolean
)

data class PeerDataRouteStatus(
    val contactKey: String,
    val peerPrefix: String,
    val mode: String,
    val hops: Int?,
    val manual: Boolean,
    val healthy: Boolean,
    val floodCooldownRemainingMs: Long,
    val queuedCount: Int,
    val airtimeWaitMs: Long,
    val channelBusy: Boolean
)

@Immutable
data class RegionSurveyEntry(
    val name: String,
    val repeaters: Int
)

@Immutable
data class RegionSurveyState(
    val phase: String,
    val done: Int = 0,
    val total: Int = 0,
    val asked: Int = 0,
    val answered: Int = 0,
    val regions: List<RegionSurveyEntry> = emptyList(),
    val error: String? = null
) {
    val busy: Boolean get() = phase == "listening" || phase == "asking"
}

@Immutable
data class DiscoverHitRecord(
    val keyHex: String,
    val nodeType: Int,
    val snrIn: Double,
    val snrOut: Double,
    val rssi: Int,
    val atMs: Long
)

@Immutable
data class WhoHearsState(
    val listening: Boolean = false,
    val startedAtMs: Long? = null,
    val atMs: Long? = null,
    val asks: List<Long> = emptyList(),
    val error: String? = null
) {
    companion object {
        const val LISTEN_MS = 10_000L
        const val LIMIT = 4
        const val WINDOW_MS = 120_000L
    }

    /** Remaining asks before repeaters stop answering (4 in 2 min) and when the next slot opens. */
    fun asksLeft(nowMs: Long = System.currentTimeMillis()): Pair<Int, Long?> {
        val recent = asks.filter { nowMs - it < WINDOW_MS }.sorted()
        val left = (LIMIT - recent.size).coerceAtLeast(0)
        val nextAt = if (recent.size >= LIMIT) recent.first() + WINDOW_MS else null
        return left to nextAt
    }
}

@Immutable
data class AutoAddConfig(
    val config: Int,
    val maxHops: Int
)

@Immutable
data class AllowedRepeatFreq(
    val lowerKhz: Int,
    val upperKhz: Int
)

@Immutable
data class RadioTuning(
    val rxDelayBase: Double,
    val airtimeFactor: Double
)

@Immutable
data class ResyncProgress(
    val step: String,
    val done: Int,
    val total: Int,
    val running: Boolean,
    val newContacts: Int,
    val newMessages: Int,
    val error: String? = null
)

@Immutable
data class RemovedContactRecord(
    val contact: ContactRecord,
    val atMs: Long,
    val by: String
)

@Immutable
data class WifiState(
    val ssid: String? = null,
    val enabled: Boolean = false,
    val connected: Boolean = false,
    val ip: String? = null,
    val pending: Boolean = false,
    val password: String? = null
)

@Immutable
data class SensorSeriesPoint(
    val atMs: Long,
    val value: Double
)

@Immutable
data class SensorSeriesChannel(
    val channel: Int,
    val lppType: Int,
    val min: Double,
    val max: Double,
    val avg: Double,
    val points: List<SensorSeriesPoint> = emptyList()
)

@Immutable
data class SensorSeriesData(
    val windowSecs: Int,
    val time: Long,
    val series: List<SensorSeriesChannel> = emptyList(),
    val atMs: Long = 0L
)

@Immutable
data class SensorThreshold(
    val channel: Int,
    val type: String,
    val delta: Double
) {
    fun toJson(): JSONObject = JSONObject()
        .put("channel", channel)
        .put("type", type)
        .put("delta", delta)

    companion object {
        fun listToJson(thresholds: List<SensorThreshold>): String {
            val arr = JSONArray()
            for (t in thresholds) arr.put(t.toJson())
            return arr.toString()
        }
    }
}

@Immutable
data class SensorWatchData(
    val tag: Long = 0L,
    val thresholds: List<SensorThreshold> = emptyList(),
    val state: String = "",
    val untilMs: Long? = null,
    val region: String? = null,
    val askedAtMs: Long = 0L
)

@Immutable
data class RawProtocolFrame(
    val atMs: Long,
    val direction: String,
    val hex: String,
    val kind: String
) {
    companion object {
        fun parseListJson(raw: String?): List<RawProtocolFrame> {
            if (raw.isNullOrBlank() || raw == "[]") return emptyList()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val out = ArrayList<RawProtocolFrame>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    RawProtocolFrame(
                        atMs = o.optLong("atMs", 0L),
                        direction = o.optString("direction", ""),
                        hex = o.optString("hex", ""),
                        kind = o.optString("kind", "")
                    )
                )
            }
            return out
        }
    }
}

@Immutable
data class RestorePlanSummary(
    val savedMs: Long,
    val sameRadio: Boolean,
    val radioName: String,
    val radioKey: String,
    val hasPrivateKey: Boolean,
    val contactsToAdd: Int,
    val room: Int?,
    val overflow: Int,
    val channelsToAdd: Int,
    val totalChannels: Int,
    val messages: Int,
    val chats: Int,
    val availableParts: List<String> = emptyList()
) {
    companion object {
        fun fromJson(raw: String?): RestorePlanSummary? {
            if (raw.isNullOrBlank()) return null
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val partsArr = o.optJSONArray("availableParts")
            val parts = if (partsArr != null) {
                List(partsArr.length()) { idx -> partsArr.optString(idx) }.filter { it.isNotEmpty() }
            } else emptyList()
            return RestorePlanSummary(
                savedMs = o.optLong("savedMs", 0L),
                sameRadio = o.optBoolean("sameRadio", false),
                radioName = o.optString("radioName", ""),
                radioKey = o.optString("radioKey", ""),
                hasPrivateKey = o.optBoolean("hasPrivateKey", false),
                contactsToAdd = o.optInt("contactsToAdd", 0),
                room = if (o.has("room") && !o.isNull("room")) o.optInt("room") else null,
                overflow = o.optInt("overflow", 0),
                channelsToAdd = o.optInt("channelsToAdd", 0),
                totalChannels = o.optInt("totalChannels", 0),
                messages = o.optInt("messages", 0),
                chats = o.optInt("chats", 0),
                availableParts = parts
            )
        }
    }
}

@Immutable
data class SqliteImportResult(
    val ok: Boolean,
    val radioKey: String? = null,
    val contactsAdded: Int = 0,
    val channelsAdded: Int = 0,
    val messagesAdded: Int = 0,
    val consoleSkipped: Int = 0,
    val error: String? = null
) {
    companion object {
        fun fromJson(raw: String?): SqliteImportResult {
            if (raw.isNullOrBlank()) return SqliteImportResult(ok = false, error = "empty response")
            val o = runCatching { JSONObject(raw) }.getOrNull()
                ?: return SqliteImportResult(ok = false, error = "invalid json")
            return SqliteImportResult(
                ok = o.optBoolean("ok", false),
                radioKey = if (o.has("radioKey") && !o.isNull("radioKey")) o.optString("radioKey").ifEmpty { null } else null,
                contactsAdded = o.optInt("contactsAdded", 0),
                channelsAdded = o.optInt("channelsAdded", 0),
                messagesAdded = o.optInt("messagesAdded", 0),
                consoleSkipped = o.optInt("consoleSkipped", 0),
                error = if (o.has("error") && !o.isNull("error")) o.optString("error").ifEmpty { null } else null
            )
        }
    }
}

@Immutable
data class LinkReconnectState(
    val dropped: Boolean = false,
    val reconnecting: Boolean = false,
    val attempt: Int = 0,
    val nextRetryAtMs: Long? = null,
    val btOff: Boolean = false,
    val needsPairing: Boolean = false,
    val connectTry: Int = 0,
    val connectMaxTries: Int = 3,
    val lastError: String? = null,
    val needsBluetoothPermission: Boolean = false
)

enum class RelayShareStatus {
    OFF,
    WAITING,
    CONNECTED
}

@Immutable
data class SessionSnapshot(
    val status: SessionStatus = SessionStatus.DISCONNECTED,
    val selfInfo: SelfInfo? = null,
    val deviceInfo: DeviceInfo? = null,
    val mcrs: McrsInfo? = null,
    val companionAlerts: CompanionAlerts = CompanionAlerts(),
    val mcspSync: McspSyncStatusRecord = McspSyncStatusRecord(),
    val mcspState: McspPersistedStateRecord = McspPersistedStateRecord(),
    val battery: BatteryInfo? = null,
    val contacts: List<ContactRecord> = emptyList(),
    val channels: List<ChannelRecord> = emptyList(),
    val messages: Map<String, List<MessageRecord>> = emptyMap(),
    val unread: Map<String, Int> = emptyMap(),
    val unreadReactions: Map<String, String> = emptyMap(),
    val focused: String? = null,
    val error: String? = null,
    val appStartErrorCode: Int? = null,
    val logins: Map<String, LoginRecord> = emptyMap(),
    val consoles: Map<String, List<ConsoleEntryRecord>> = emptyMap(),
    val ownStats: OwnStats = OwnStats(),
    val telemetry: Map<String, TelemetryRecord> = emptyMap(),
    val nodeStats: Map<String, NodeStatsRecord> = emptyMap(),
    val nodeStatsRaw: Map<String, NodeRawStatusRecord> = emptyMap(),
    val statusHistory: Map<String, List<StatusSampleRecord>> = emptyMap(),
    val batteryHistory: Map<String, List<BatterySampleRecord>> = emptyMap(),
    val readingHistory: Map<String, Map<String, List<ReadingSampleRecord>>> = emptyMap(),
    val ownerInfo: Map<String, OwnerInfoRecord> = emptyMap(),
    val nodeMcrs: Map<String, NodeMcrsRecord> = emptyMap(),
    val accessLists: Map<String, AccessListRecord> = emptyMap(),
    val nodeSettings: Map<String, Map<String, NodeSettingRecord>> = emptyMap(),
    val remoteActive: RemoteJobRecord? = null,
    val floodRegion: String? = null,
    val floodRegionLoaded: Boolean = false,
    val channelRegions: Map<String, String> = emptyMap(),
    val regionSurvey: RegionSurveyState? = null,
    val routing: RoutingConfigRecord = RoutingConfigRecord(),
    val nodeNeighbours: Map<String, List<NeighbourRecord>> = emptyMap(),
    val nodeNeighboursMeta: Map<String, NodeNeighboursMeta> = emptyMap(),
    val lastTrace: TraceRecord? = null,
    val lastPathDiscovery: PathDiscoveryRecord? = null,
    val advertPaths: Map<String, AdvertPathRecord> = emptyMap(),
    val discoveredNodes: List<DiscoverHitRecord> = emptyList(),
    val whoHears: WhoHearsState = WhoHearsState(),
    val airPackets: List<AirPacketRecord> = emptyList(),
    val exportedPrivateKey: String? = null,
    val autoAddConfig: AutoAddConfig? = null,
    val allowedRepeatFreqs: List<AllowedRepeatFreq>? = null,
    val customVars: Map<String, String> = emptyMap(),
    val tuning: RadioTuning? = null,
    val sendTries: Int = 5,
    val sharedAt: Long? = null,
    val resyncProgress: ResyncProgress? = null,
    val removedContacts: Map<String, RemovedContactRecord> = emptyMap(),
    val wifiState: WifiState? = null,
    val sensorSeries: Map<String, SensorSeriesData> = emptyMap(),
    val sensorWatches: Map<String, SensorWatchData> = emptyMap(),
    val unreadReactionCounts: Map<String, Int> = emptyMap(),
    val unreadReactionMsgIds: Map<String, List<String>> = emptyMap(),
    val contactsCursor: Int = 0,
    val peer: String? = null,
    val radioSelfReads: Long = 0,
    val radioDeviceReads: Long = 0
) {
    private val unreadBubblesByConv: Map<String, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (unread.isEmpty()) emptyMap()
        else buildMap(unread.size) {
            for ((convId, rawCount) in unread) {
                if (rawCount <= 0) continue
                put(convId, countUnreadBubbles(messages[convId].orEmpty(), rawCount))
            }
        }
    }

    fun unreadBubbleCount(conversationId: String): Int = unreadBubblesByConv[conversationId] ?: 0

    val totalUnread: Int get() = unreadBubblesByConv.values.sum()
    val supportsMiniApps: Boolean get() = mcrs != null && mcrs.version >= 2 && mcrs.supportsPeerData

    companion object {
        private fun JSONObject.optNullableString(key: String): String? =
            if (isNull(key)) null else optString(key).ifEmpty { null }

        private fun parseContactObject(o: JSONObject): ContactRecord = ContactRecord(
            publicKey = o.optString("publicKey"),
            type = o.optInt("type"),
            flags = o.optInt("flags"),
            outPathLen = o.optInt("outPathLen"),
            outPath = o.optString("outPath"),
            name = o.optString("name"),
            lastAdvert = o.optLong("lastAdvert"),
            lat = o.optDouble("lat", 0.0),
            lon = o.optDouble("lon", 0.0),
            lastMod = o.optLong("lastMod"),
            lastHeardAt = if (o.has("lastHeardAt") && !o.isNull("lastHeardAt")) o.optLong("lastHeardAt") else null,
            pathSince = if (o.has("pathSince") && !o.isNull("pathSince")) o.optLong("pathSince") else null
        )

        fun fromMetaJson(
            json: String,
            messages: Map<String, List<MessageRecord>> = emptyMap()
        ): SessionSnapshot {
            val root = runCatching { JSONObject(json) }.getOrNull()
                ?: return SessionSnapshot(messages = messages)
            return parseMeta(root, messages)
        }

        private fun parseMeta(
            root: JSONObject,
            messages: Map<String, List<MessageRecord>>
        ): SessionSnapshot {
            val selfInfo = root.optJSONObject("selfInfo")?.let { o ->
                SelfInfo(
                    advType = o.optInt("advType"),
                    txPower = o.optInt("txPower"),
                    maxTxPower = o.optInt("maxTxPower"),
                    publicKey = o.optString("publicKey"),
                    lat = o.optDouble("lat", 0.0),
                    lon = o.optDouble("lon", 0.0),
                    frequencyKhz = o.optLong("frequencyKhz"),
                    bandwidthHz = o.optLong("bandwidthHz"),
                    spreadingFactor = o.optInt("spreadingFactor"),
                    codingRate = o.optInt("codingRate"),
                    name = o.optString("name"),
                    telemetryModeBase = o.optInt("telemetryModeBase", 0),
                    telemetryModeLocation = o.optInt("telemetryModeLocation", 0),
                    telemetryModeEnvironment = o.optInt("telemetryModeEnvironment", 0),
                    manualAddContacts = o.optInt("manualAddContacts", 0),
                    advertLocPolicy = o.optInt("advertLocPolicy", 0),
                    multiAcks = o.optInt("multiAcks", 0)
                )
            }
            val deviceInfo = root.optJSONObject("deviceInfo")?.let { o ->
                DeviceInfo(
                    firmwareVerCode = o.optInt("firmwareVerCode"),
                    maxContacts = o.optInt("maxContacts"),
                    maxChannels = o.optInt("maxChannels"),
                    buildDate = o.optString("buildDate"),
                    manufacturer = o.optString("manufacturer"),
                    firmwareVersion = o.optString("firmwareVersion"),
                    repeatEnabled = if (o.isNull("repeatEnabled") || !o.has("repeatEnabled")) null else o.optBoolean("repeatEnabled"),
                    pathHashMode = if (o.isNull("pathHashMode") || !o.has("pathHashMode")) null else o.optInt("pathHashMode"),
                    blePin = if (o.isNull("blePin") || !o.has("blePin")) null else o.optInt("blePin")
                )
            }
            val mcrs = root.optJSONObject("mcrs")?.let { o ->
                val feats = buildList {
                    val arr = o.optJSONArray("features")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val f = arr.optJSONObject(i) ?: continue
                            val id = f.optInt("id", 0)
                            val ver = f.optInt("version", 0)
                            if (id > 0 && ver > 0) add(McepFeature(id, ver))
                        }
                    }
                }
                McrsInfo(
                    version = o.optInt("version"),
                    board = o.optInt("board"),
                    role = o.optInt("role"),
                    counter = o.optLong("counter"),
                    caps = o.optLong("caps"),
                    productVersion = o.optString("productVersion"),
                    features = feats
                )
            }
            val battery = root.optJSONObject("battery")?.let { o ->
                BatteryInfo(
                    batteryMv = o.optInt("batteryMv"),
                    storageUsedKb = o.optLong("storageUsedKb"),
                    storageTotalKb = o.optLong("storageTotalKb")
                )
            }
            val contacts = buildList {
                val arr = root.optJSONArray("contacts")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(
                            ContactRecord(
                                publicKey = o.optString("publicKey"),
                                type = o.optInt("type"),
                                flags = o.optInt("flags"),
                                outPathLen = o.optInt("outPathLen"),
                                outPath = o.optString("outPath"),
                                name = o.optString("name"),
                                lastAdvert = o.optLong("lastAdvert"),
                                lat = o.optDouble("lat", 0.0),
                                lon = o.optDouble("lon", 0.0),
                                lastMod = o.optLong("lastMod"),
                                lastHeardAt = if (o.has("lastHeardAt") && !o.isNull("lastHeardAt")) o.optLong("lastHeardAt") else null,
                                pathSince = if (o.has("pathSince") && !o.isNull("pathSince")) o.optLong("pathSince") else null
                            )
                        )
                    }
                }
            }
            val channels = buildList {
                val arr = root.optJSONArray("channels")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(
                            ChannelRecord(
                                index = o.optInt("index"),
                                name = o.optString("name"),
                                secret = o.optString("secret")
                            )
                        )
                    }
                }
            }
            val unread = mutableMapOf<String, Int>()
            root.optJSONObject("unread")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val conv = keys.next()
                    unread[conv] = mapObj.optInt(conv)
                }
            }
            val unreadReactions = mutableMapOf<String, String>()
            root.optJSONObject("unreadReactions")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val conv = keys.next()
                    val msgId = mapObj.optString(conv)
                    if (msgId.isNotEmpty()) unreadReactions[conv] = msgId
                }
            }
            val logins = mutableMapOf<String, LoginRecord>()
            root.optJSONObject("logins")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    val clockObj = o.optJSONObject("clock")
                    val clock = clockObj?.let { co ->
                        ClockReadingRecord(
                            drift = co.optLong("drift", 0L),
                            atMs = co.optLong("atMs", 0L),
                            reset = co.optBoolean("reset", false)
                        )
                    }
                    logins[k.lowercase()] = LoginRecord(
                        ok = o.optBoolean("ok", false),
                        role = if (o.isNull("role") || !o.has("role")) null else o.optInt("role"),
                        firmwareLevel = if (o.isNull("firmwareLevel") || !o.has("firmwareLevel")) null else o.optInt("firmwareLevel"),
                        serverTime = if (o.isNull("serverTime") || !o.has("serverTime")) null else o.optLong("serverTime"),
                        clock = clock,
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }
            val consoles = mutableMapOf<String, List<ConsoleEntryRecord>>()
            root.optJSONObject("consoles")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = mapObj.optJSONArray(k) ?: continue
                    consoles[k.lowercase()] = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(
                                ConsoleEntryRecord(
                                    id = o.optString("id"),
                                    command = o.optString("command"),
                                    tag = o.optString("tag", ""),
                                    reply = o.optNullableString("reply"),
                                    status = o.optString("status", "done"),
                                    error = o.optNullableString("error"),
                                    atMs = o.optLong("atMs", 0L)
                                )
                            )
                        }
                    }
                }
            }
            val ownStats = root.optJSONObject("ownStats")?.let { o ->
                OwnStats(
                    uptimeSecs = if (o.isNull("uptimeSecs") || !o.has("uptimeSecs")) null else o.optLong("uptimeSecs"),
                    noiseFloor = if (o.isNull("noiseFloor") || !o.has("noiseFloor")) null else o.optInt("noiseFloor"),
                    lastRssi = if (o.isNull("lastRssi") || !o.has("lastRssi")) null else o.optInt("lastRssi"),
                    lastSnr = if (o.isNull("lastSnr") || !o.has("lastSnr")) null else o.optDouble("lastSnr"),
                    txAirSecs = if (o.isNull("txAirSecs") || !o.has("txAirSecs")) null else o.optLong("txAirSecs"),
                    rxAirSecs = if (o.isNull("rxAirSecs") || !o.has("rxAirSecs")) null else o.optLong("rxAirSecs"),
                    packetsRecv = if (o.isNull("packetsRecv") || !o.has("packetsRecv")) null else o.optLong("packetsRecv"),
                    packetsSent = if (o.isNull("packetsSent") || !o.has("packetsSent")) null else o.optLong("packetsSent"),
                    recvErrors = if (o.isNull("recvErrors") || !o.has("recvErrors")) null else o.optLong("recvErrors"),
                    atMs = o.optLong("atMs", 0L),
                    radioAtMs = o.optLong("radioAtMs", 0L),
                    radioFailedAtMs = o.optLong("radioFailedAtMs", 0L)
                )
            } ?: OwnStats()
            val telemetry = mutableMapOf<String, TelemetryRecord>()
            root.optJSONObject("telemetry")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val recObj = mapObj.optJSONObject(k) ?: continue
                    val arr = recObj.optJSONArray("readings")
                    val readings = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val ro = arr.optJSONObject(i) ?: continue
                                val type = ro.optString("type")
                                val ch = ro.optInt("channel", 1)
                                val numValue = when (type) {
                                    "temperature" -> ro.optDouble("celsius")
                                    "humidity", "percentage" -> ro.optDouble("percent")
                                    "barometer" -> ro.optDouble("hpa")
                                    "voltage" -> ro.optDouble("volts")
                                    "current" -> ro.optDouble("amps")
                                    "luminosity" -> ro.optDouble("lux")
                                    "power" -> ro.optDouble("watts")
                                    "energy" -> ro.optDouble("kwh")
                                    "altitude", "distance" -> ro.optDouble("meters")
                                    "concentration" -> ro.optDouble("ppm")
                                    "frequency" -> ro.optDouble("hz")
                                    "direction" -> ro.optDouble("degrees")
                                    "unixTime" -> ro.optDouble("seconds")
                                    else -> if (ro.has("value") && !ro.isNull("value")) ro.optDouble("value") else Double.NaN
                                }.takeUnless { it.isNaN() }
                                add(
                                    LppReadingRecord(
                                        channel = ch,
                                        type = type,
                                        value = numValue,
                                        lat = if (type == "gps") ro.optDouble("lat").takeUnless { it.isNaN() } else null,
                                        lon = if (type == "gps") ro.optDouble("lon").takeUnless { it.isNaN() } else null,
                                        alt = if (type == "gps") ro.optDouble("alt").takeUnless { it.isNaN() } else null,
                                        x = if (ro.has("x") && !ro.isNull("x")) ro.optDouble("x") else null,
                                        y = if (ro.has("y") && !ro.isNull("y")) ro.optDouble("y") else null,
                                        z = if (ro.has("z") && !ro.isNull("z")) ro.optDouble("z") else null,
                                        colourHex = if (type == "colour") {
                                            // LPP 0x87 sends RGB bytes. Axis fields belong to motion sensors.
                                            fun component(key: String): Int? {
                                                val n = (ro.opt(key) as? Number)?.toDouble() ?: return null
                                                return n.toInt().takeIf { it in 0..255 && it.toDouble() == n }
                                            }
                                            val r = component("r")
                                            val g = component("g")
                                            val b = component("b")
                                            if (r != null && g != null && b != null) {
                                                String.format(java.util.Locale.ROOT, "#%02X%02X%02X", r, g, b)
                                            } else null
                                        } else null
                                    )
                                )
                            }
                        }
                    }
                    telemetry[k.lowercase()] = TelemetryRecord(
                        readings = readings,
                        atMs = recObj.optLong("atMs", 0L)
                    )
                }
            }
            val routing = root.optJSONObject("routing")?.let { rObj ->
                val contactPolicies = mutableMapOf<String, RoutePolicyRecord>()
                rObj.optJSONObject("contacts")?.let { cMap ->
                    val keys = cMap.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val po = cMap.optJSONObject(k) ?: continue
                        contactPolicies[k.lowercase()] = RoutePolicyRecord(
                            flood = po.optBoolean("flood", false),
                            manual = po.optNullableString("manual"),
                            resetAfterMin = if (po.has("resetAfterMin") && !po.isNull("resetAfterMin")) {
                                po.optInt("resetAfterMin")
                            } else null
                        )
                    }
                }
                RoutingConfigRecord(
                    resetAfterMin = if (rObj.has("resetAfterMin") && !rObj.isNull("resetAfterMin")) {
                        rObj.optInt("resetAfterMin")
                    } else null,
                    nodesToo = rObj.optBoolean("nodesToo", false),
                    contacts = contactPolicies
                )
            } ?: RoutingConfigRecord()

            val nodeNeighbours = mutableMapOf<String, List<NeighbourRecord>>()
            root.optJSONObject("nodeNeighbours")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = mapObj.optJSONArray(k) ?: continue
                    nodeNeighbours[k.lowercase()] = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(
                                NeighbourRecord(
                                    prefixHex = o.optString("prefixHex").lowercase(),
                                    heardSecsAgo = o.optLong("heardSecsAgo", 0L),
                                    snr = o.optDouble("snr", 0.0)
                                )
                            )
                        }
                    }
                }
            }

            val nodeNeighboursMeta = mutableMapOf<String, NodeNeighboursMeta>()
            root.optJSONObject("nodeNeighboursMeta")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    nodeNeighboursMeta[k.lowercase()] = NodeNeighboursMeta(
                        total = o.optInt("total", 0),
                        order = o.optInt("order", 0),
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }

            val nodeStats = mutableMapOf<String, NodeStatsRecord>()
            root.optJSONObject("nodeStats")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val rec = mapObj.optJSONObject(k) ?: continue
                    val s = rec.optJSONObject("stats") ?: continue
                    nodeStats[k.lowercase()] = NodeStatsRecord(
                        stats = NodeStatsData(
                            batteryMv = s.optInt("batteryMv", 0),
                            txQueueLen = s.optInt("txQueueLen", 0),
                            noiseFloor = s.optInt("noiseFloor", 0),
                            lastRssi = s.optInt("lastRssi", 0),
                            packetsRecv = s.optLong("packetsRecv", 0L),
                            packetsSent = s.optLong("packetsSent", 0L),
                            airTimeSecs = s.optLong("airTimeSecs", 0L),
                            upTimeSecs = s.optLong("upTimeSecs", 0L),
                            sentFlood = s.optLong("sentFlood", 0L),
                            sentDirect = s.optLong("sentDirect", 0L),
                            recvFlood = s.optLong("recvFlood", 0L),
                            recvDirect = s.optLong("recvDirect", 0L),
                            errEvents = s.optInt("errEvents", 0),
                            lastSnr = s.optDouble("lastSnr", 0.0),
                            directDups = s.optInt("directDups", 0),
                            floodDups = s.optInt("floodDups", 0),
                            rxAirTimeSecs = if (s.has("rxAirTimeSecs") && !s.isNull("rxAirTimeSecs")) s.optLong("rxAirTimeSecs") else null,
                            recvErrors = if (s.has("recvErrors") && !s.isNull("recvErrors")) s.optLong("recvErrors") else null,
                            posted = if (s.has("posted") && !s.isNull("posted")) s.optInt("posted") else null,
                            postPushes = if (s.has("postPushes") && !s.isNull("postPushes")) s.optInt("postPushes") else null
                        ),
                        atMs = rec.optLong("atMs", 0L)
                    )
                }
            }

            val nodeStatsRaw = mutableMapOf<String, NodeRawStatusRecord>()
            root.optJSONObject("nodeStatsRaw")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    nodeStatsRaw[k.lowercase()] = NodeRawStatusRecord(
                        rawLen = o.optInt("rawLen", 0),
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }

            val statusHistory = mutableMapOf<String, List<StatusSampleRecord>>()
            root.optJSONObject("statusHistory")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = mapObj.optJSONArray(k) ?: continue
                    statusHistory[k.lowercase()] = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(
                                StatusSampleRecord(
                                    atMs = o.optLong("atMs", 0L),
                                    batteryMv = if (o.has("batteryMv") && !o.isNull("batteryMv")) o.optInt("batteryMv") else null,
                                    noiseFloor = if (o.has("noiseFloor") && !o.isNull("noiseFloor")) o.optInt("noiseFloor") else null
                                )
                            )
                        }
                    }
                }
            }

            val batteryHistory = mutableMapOf<String, List<BatterySampleRecord>>()
            root.optJSONObject("batteryHistory")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = mapObj.optJSONArray(k) ?: continue
                    batteryHistory[k.lowercase()] = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(
                                BatterySampleRecord(
                                    atMs = o.optLong("atMs", 0L),
                                    mv = o.optInt("mv", 0),
                                    n = o.optInt("n", 1)
                                )
                            )
                        }
                    }
                }
            }

            val readingHistory = mutableMapOf<String, Map<String, List<ReadingSampleRecord>>>()
            root.optJSONObject("readingHistory")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val linesObj = mapObj.optJSONObject(k) ?: continue
                    val linesMap = mutableMapOf<String, List<ReadingSampleRecord>>()
                    val lKeys = linesObj.keys()
                    while (lKeys.hasNext()) {
                        val lk = lKeys.next()
                        val arr = linesObj.optJSONArray(lk) ?: continue
                        linesMap[lk] = buildList {
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                add(
                                    ReadingSampleRecord(
                                        atMs = o.optLong("atMs", 0L),
                                        value = o.optDouble("value", 0.0)
                                    )
                                )
                            }
                        }
                    }
                    readingHistory[k.lowercase()] = linesMap
                }
            }

            val ownerInfo = mutableMapOf<String, OwnerInfoRecord>()
            root.optJSONObject("ownerInfo")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    ownerInfo[k.lowercase()] = OwnerInfoRecord(
                        firmware = o.optString("firmware"),
                        name = o.optString("name"),
                        owner = o.optString("owner"),
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }

            val nodeMcrs = mutableMapOf<String, NodeMcrsRecord>()
            root.optJSONObject("nodeMcrs")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    val featList = mutableListOf<McepFeature>()
                    o.optJSONArray("features")?.let { fa ->
                        for (fi in 0 until fa.length()) {
                            val fo = fa.optJSONObject(fi) ?: continue
                            featList.add(McepFeature(id = fo.optInt("id", 0), version = fo.optInt("version", 0)))
                        }
                    }
                    nodeMcrs[k.lowercase()] = NodeMcrsRecord(
                        version = o.optInt("version", 0),
                        board = o.optInt("board", 0),
                        role = o.optInt("role", 0),
                        counter = o.optLong("counter", 0L),
                        caps = o.optLong("caps", 0L),
                        productVersion = o.optString("productVersion"),
                        features = featList,
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }

            val accessLists = mutableMapOf<String, AccessListRecord>()
            root.optJSONObject("accessLists")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    val arr = o.optJSONArray("entries")
                    val entries = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val eo = arr.optJSONObject(i) ?: continue
                                add(
                                    AccessEntryRecord(
                                        prefix = eo.optString("prefix").lowercase(),
                                        permissions = eo.optInt("permissions", 0)
                                    )
                                )
                            }
                        }
                    }
                    accessLists[k.lowercase()] = AccessListRecord(
                        entries = entries,
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }

            val nodeSettings = mutableMapOf<String, Map<String, NodeSettingRecord>>()
            root.optJSONObject("nodeSettings")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val sObj = mapObj.optJSONObject(k) ?: continue
                    val sMap = mutableMapOf<String, NodeSettingRecord>()
                    val sKeys = sObj.keys()
                    while (sKeys.hasNext()) {
                        val sk = sKeys.next()
                        val vo = sObj.optJSONObject(sk) ?: continue
                        sMap[sk] = NodeSettingRecord(
                            value = vo.optString("value"),
                            atMs = vo.optLong("atMs", 0L)
                        )
                    }
                    nodeSettings[k.lowercase()] = sMap
                }
            }

            val remoteActive = root.optJSONObject("remoteActive")?.let { o ->
                RemoteJobRecord(
                    id = o.optString("id"),
                    key = o.optString("key").lowercase(),
                    label = o.optString("label"),
                    startedAtMs = o.optLong("startedAtMs", 0L),
                    untilMs = if (o.has("untilMs") && !o.isNull("untilMs")) o.optLong("untilMs") else null
                )
            }

            val lastTrace = root.optJSONObject("lastTrace")?.let { o ->
                val snrArr = o.optJSONArray("snrs")
                val snrs = buildList {
                    if (snrArr != null) {
                        for (i in 0 until snrArr.length()) add(snrArr.optDouble(i, 0.0))
                    }
                }
                TraceRecord(
                    tag = o.optLong("tag", 0L),
                    pathHex = o.optString("pathHex").lowercase(),
                    hashesHex = o.optString("hashesHex").lowercase(),
                    snrs = snrs,
                    rttMs = if (o.has("rttMs") && !o.isNull("rttMs")) o.optLong("rttMs") else null,
                    atMs = o.optLong("atMs", 0L)
                )
            }

            val lastPathDiscovery = root.optJSONObject("lastPathDiscovery")?.let { o ->
                PathDiscoveryRecord(
                    key = o.optString("key").lowercase(),
                    outPathLen = o.optInt("outPathLen", 0xFF),
                    outPath = o.optString("outPath").lowercase(),
                    inPathLen = o.optInt("inPathLen", 0xFF),
                    inPath = o.optString("inPath").lowercase(),
                    changed = o.optBoolean("changed", false),
                    kept = o.optBoolean("kept", false),
                    atMs = o.optLong("atMs", 0L)
                )
            }

            val advertPaths = mutableMapOf<String, AdvertPathRecord>()
            root.optJSONObject("advertPaths")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val o = mapObj.optJSONObject(k) ?: continue
                    advertPaths[k.lowercase()] = AdvertPathRecord(
                        key = o.optString("key", k).lowercase(),
                        receivedAt = o.optLong("receivedAt", 0L),
                        pathLen = o.optInt("pathLen", 0xFF),
                        path = o.optString("path").lowercase(),
                        atMs = o.optLong("atMs", 0L)
                    )
                }
            }

            val airPackets = buildList {
                val arr = root.optJSONArray("airPackets")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val phArr = o.optJSONArray("pathHashes")
                        val phList = buildList {
                            if (phArr != null) {
                                for (j in 0 until phArr.length()) {
                                    val s = phArr.optString(j)
                                    if (s.isNotEmpty()) add(s.lowercase())
                                }
                            }
                        }
                        add(
                            AirPacketRecord(
                                atMs = o.optLong("atMs", 0L),
                                snr = o.optDouble("snr", 0.0),
                                rssi = o.optInt("rssi", 0),
                                routeType = o.optInt("routeType", 0),
                                payloadType = o.optInt("payloadType", 0),
                                hops = o.optInt("hops", 0),
                                size = o.optInt("size", 0),
                                rawHex = o.optString("rawHex").lowercase(),
                                flood = o.optBoolean("flood", false),
                                pathHashes = phList,
                                originKey = o.optNullableString("originKey")?.lowercase()
                            )
                        )
                    }
                }
            }

            val channelRegions = LinkedHashMap<String, String>()
            root.optJSONObject("channelRegions")?.let { crObj ->
                val keys = crObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = crObj.optString(k)
                    if (v.isNotEmpty()) channelRegions[k.lowercase()] = v
                }
            }

            val regionSurvey = root.optJSONObject("regionSurvey")?.let { rsObj ->
                val list = ArrayList<RegionSurveyEntry>()
                rsObj.optJSONArray("regions")?.let { rArr ->
                    for (i in 0 until rArr.length()) {
                        val o = rArr.optJSONObject(i) ?: continue
                        val name = o.optString("name")
                        if (name.isNotEmpty()) {
                            list.add(RegionSurveyEntry(name = name, repeaters = o.optInt("repeaters", 0)))
                        }
                    }
                }
                RegionSurveyState(
                    phase = rsObj.optString("phase", "done"),
                    done = rsObj.optInt("done", 0),
                    total = rsObj.optInt("total", 0),
                    asked = rsObj.optInt("asked", 0),
                    answered = rsObj.optInt("answered", 0),
                    regions = list,
                    error = rsObj.optNullableString("error")
                )
            }

            val discoveredNodes = buildList {
                val arr = root.optJSONArray("discoveredNodes")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val key = o.optString("keyHex").lowercase()
                        if (key.isEmpty()) continue
                        add(
                            DiscoverHitRecord(
                                keyHex = key,
                                nodeType = o.optInt("nodeType", 2),
                                snrIn = o.optDouble("snrIn", 0.0),
                                snrOut = o.optDouble("snrOut", 0.0),
                                rssi = o.optInt("rssi", 0),
                                atMs = o.optLong("atMs", 0L)
                            )
                        )
                    }
                }
            }

            val whoHears = root.optJSONObject("whoHears")?.let { wh ->
                val asksArr = wh.optJSONArray("asks")
                val asksList = buildList {
                    if (asksArr != null) {
                        for (i in 0 until asksArr.length()) {
                            add(asksArr.optLong(i, 0L))
                        }
                    }
                }
                WhoHearsState(
                    listening = wh.optBoolean("listening", false),
                    startedAtMs = if (wh.has("startedAtMs") && !wh.isNull("startedAtMs")) wh.optLong("startedAtMs") else null,
                    atMs = if (wh.has("atMs") && !wh.isNull("atMs")) wh.optLong("atMs") else null,
                    asks = asksList,
                    error = wh.optNullableString("error")
                )
            } ?: WhoHearsState()

            val exportedPrivateKey = root.optNullableString("exportedPrivateKey")

            val autoAddConfig = root.optJSONObject("autoAddConfig")?.let { o ->
                AutoAddConfig(
                    config = o.optInt("config", 0),
                    maxHops = o.optInt("maxHops", 0)
                )
            }

            val allowedRepeatFreqs = if (root.has("allowedRepeatFreqs") && !root.isNull("allowedRepeatFreqs")) {
                val arr = root.optJSONArray("allowedRepeatFreqs")
                if (arr != null) {
                    val list = ArrayList<AllowedRepeatFreq>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        list.add(
                            AllowedRepeatFreq(
                                lowerKhz = o.optInt("lowerKhz", 0),
                                upperKhz = o.optInt("upperKhz", 0)
                            )
                        )
                    }
                    list
                } else null
            } else null

            val customVars = LinkedHashMap<String, String>()
            root.optJSONObject("customVars")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (!mapObj.isNull(k)) customVars[k] = mapObj.optString(k, "")
                }
            }

            val tuning = root.optJSONObject("tuning")?.let { o ->
                RadioTuning(
                    rxDelayBase = o.optDouble("rxDelayBase", 0.0),
                    airtimeFactor = o.optDouble("airtimeFactor", 0.0)
                )
            }

            val sendTries = root.optInt("sendTries", 5)
            val sharedAt = if (root.has("sharedAt") && !root.isNull("sharedAt")) root.optLong("sharedAt") else null

            val resyncProgress = root.optJSONObject("resyncProgress")?.let { o ->
                ResyncProgress(
                    step = o.optString("step", ""),
                    done = o.optInt("done", 0),
                    total = o.optInt("total", 0),
                    running = o.optBoolean("running", false),
                    newContacts = o.optInt("newContacts", 0),
                    newMessages = o.optInt("newMessages", 0),
                    error = o.optNullableString("error")
                )
            }

            val removedContacts = LinkedHashMap<String, RemovedContactRecord>()
            root.optJSONObject("removedContacts")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val ro = mapObj.optJSONObject(k) ?: continue
                    val co = ro.optJSONObject("contact") ?: continue
                    removedContacts[k.lowercase()] = RemovedContactRecord(
                        contact = parseContactObject(co),
                        atMs = ro.optLong("atMs", 0L),
                        by = ro.optString("by", "you")
                    )
                }
            }

            val wifiState = root.optJSONObject("wifiState")?.let { o ->
                WifiState(
                    ssid = o.optNullableString("ssid"),
                    enabled = o.optBoolean("enabled", false),
                    connected = o.optBoolean("connected", false),
                    ip = o.optNullableString("ip"),
                    pending = o.optBoolean("pending", false),
                    password = o.optNullableString("password")
                )
            }

            val sensorSeries = LinkedHashMap<String, SensorSeriesData>()
            root.optJSONObject("sensorSeries")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val so = mapObj.optJSONObject(k) ?: continue
                    val sArr = so.optJSONArray("series")
                    val channelsList = buildList {
                        if (sArr != null) {
                            for (i in 0 until sArr.length()) {
                                val co = sArr.optJSONObject(i) ?: continue
                                val pArr = co.optJSONArray("points")
                                val pts = buildList {
                                    if (pArr != null) {
                                        for (j in 0 until pArr.length()) {
                                            val po = pArr.optJSONObject(j) ?: continue
                                            add(
                                                SensorSeriesPoint(
                                                    atMs = po.optLong("atMs", 0L),
                                                    value = po.optDouble("value", 0.0)
                                                )
                                            )
                                        }
                                    }
                                }
                                add(
                                    SensorSeriesChannel(
                                        channel = co.optInt("channel", 0),
                                        lppType = co.optInt("lppType", 0),
                                        min = co.optDouble("min", 0.0),
                                        max = co.optDouble("max", 0.0),
                                        avg = co.optDouble("avg", 0.0),
                                        points = pts
                                    )
                                )
                            }
                        }
                    }
                    sensorSeries[k.lowercase()] = SensorSeriesData(
                        windowSecs = so.optInt("windowSecs", 0),
                        time = so.optLong("time", 0L),
                        series = channelsList,
                        atMs = so.optLong("atMs", 0L)
                    )
                }
            }

            val sensorWatches = LinkedHashMap<String, SensorWatchData>()
            root.optJSONObject("sensorWatches")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val wo = mapObj.optJSONObject(k) ?: continue
                    val tArr = wo.optJSONArray("thresholds")
                    val thresholds = buildList {
                        if (tArr != null) {
                            for (i in 0 until tArr.length()) {
                                val to = tArr.optJSONObject(i) ?: continue
                                add(
                                    SensorThreshold(
                                        channel = to.optInt("channel", 0),
                                        type = to.optString("type", ""),
                                        delta = to.optDouble("delta", 0.0)
                                    )
                                )
                            }
                        }
                    }
                    sensorWatches[k.lowercase()] = SensorWatchData(
                        tag = wo.optLong("tag", 0L),
                        thresholds = thresholds,
                        state = wo.optString("state", ""),
                        untilMs = if (wo.has("untilMs") && !wo.isNull("untilMs")) wo.optLong("untilMs") else null,
                        region = wo.optNullableString("region"),
                        askedAtMs = wo.optLong("askedAtMs", 0L)
                    )
                }
            }

            val unreadReactionCounts = LinkedHashMap<String, Int>()
            root.optJSONObject("unreadReactionCounts")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val conv = keys.next()
                    val cnt = mapObj.optInt(conv, 0)
                    if (cnt > 0) unreadReactionCounts[conv] = cnt
                }
            }

            val unreadReactionMsgIds = LinkedHashMap<String, List<String>>()
            root.optJSONObject("unreadReactionMsgIds")?.let { mapObj ->
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val conv = keys.next()
                    val arr = mapObj.optJSONArray(conv) ?: continue
                    val ids = buildList {
                        for (i in 0 until arr.length()) {
                            val id = arr.optString(i)
                            if (id.isNotEmpty()) add(id)
                        }
                    }
                    if (ids.isNotEmpty()) unreadReactionMsgIds[conv] = ids
                }
            }

            val contactsCursor = root.optInt("contactsCursor", 0)
            val peer = root.optNullableString("peer")

            return SessionSnapshot(
                status = SessionStatus.parse(root.optString("status")),
                selfInfo = selfInfo,
                deviceInfo = deviceInfo,
                mcrs = mcrs,
                companionAlerts = CompanionAlerts.parse(root.optJSONObject("alerts")),
                mcspSync = McspSyncStatusRecord.parse(root.optJSONObject("mcspSync")),
                mcspState = McspPersistedStateRecord.parse(root.optJSONObject("mcspState")),
                battery = battery,
                contacts = contacts,
                channels = channels,
                messages = messages,
                unread = unread,
                unreadReactions = unreadReactions,
                focused = root.optNullableString("focused"),
                error = root.optNullableString("error"),
                appStartErrorCode = root.optInt("appStartErrorCode", -1).takeIf { it in 0..255 },
                logins = logins,
                consoles = consoles,
                ownStats = ownStats,
                telemetry = telemetry,
                nodeStats = nodeStats,
                nodeStatsRaw = nodeStatsRaw,
                statusHistory = statusHistory,
                batteryHistory = batteryHistory,
                readingHistory = readingHistory,
                ownerInfo = ownerInfo,
                nodeMcrs = nodeMcrs,
                accessLists = accessLists,
                nodeSettings = nodeSettings,
                remoteActive = remoteActive,
                floodRegion = root.optNullableString("floodRegion"),
                floodRegionLoaded = root.optBoolean("floodRegionLoaded", false),
                channelRegions = channelRegions,
                regionSurvey = regionSurvey,
                routing = routing,
                nodeNeighbours = nodeNeighbours,
                nodeNeighboursMeta = nodeNeighboursMeta,
                lastTrace = lastTrace,
                lastPathDiscovery = lastPathDiscovery,
                advertPaths = advertPaths,
                discoveredNodes = discoveredNodes,
                whoHears = whoHears,
                airPackets = airPackets,
                exportedPrivateKey = exportedPrivateKey,
                autoAddConfig = autoAddConfig,
                radioSelfReads = root.optLong("radioSelfReads"),
                radioDeviceReads = root.optLong("radioDeviceReads"),
                allowedRepeatFreqs = allowedRepeatFreqs,
                customVars = customVars,
                tuning = tuning,
                sendTries = sendTries,
                sharedAt = sharedAt,
                resyncProgress = resyncProgress,
                removedContacts = removedContacts,
                wifiState = wifiState,
                sensorSeries = sensorSeries,
                sensorWatches = sensorWatches,
                unreadReactionCounts = unreadReactionCounts,
                unreadReactionMsgIds = unreadReactionMsgIds,
                contactsCursor = contactsCursor,
                peer = peer
            )
        }
    }
}
