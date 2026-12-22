package dev.cm4ker.meshnet.app.radio

import android.os.Handler
import android.os.Looper
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Abstraction over delayed callbacks so [DemoTransport] runs cleanly on Android and JVM tests. */
interface DemoScheduler {
    fun schedule(delayMs: Long, action: () -> Unit): () -> Unit
    fun cancelAll()
}

private class HandlerDemoScheduler(looper: Looper) : DemoScheduler {
    private val handler = Handler(looper)
    private val active = HashSet<Runnable>()

    override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
        lateinit var runnable: Runnable
        runnable = Runnable {
            synchronized(active) { active.remove(runnable) }
            action()
        }
        synchronized(active) { active.add(runnable) }
        handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
        return {
            synchronized(active) { active.remove(runnable) }
            handler.removeCallbacks(runnable)
        }
    }

    override fun cancelAll() {
        synchronized(active) { active.clear() }
        handler.removeCallbacksAndMessages(null)
    }
}

private class ExecutorDemoScheduler : DemoScheduler {
    private val exec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ommesh-demo-scheduler").apply { isDaemon = true }
    }
    private val active = HashSet<ScheduledFuture<*>>()

    override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
        var holder: ScheduledFuture<*>? = null
        val future = exec.schedule({
            synchronized(active) { holder?.let { active.remove(it) } }
            action()
        }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        holder = future
        synchronized(active) { active.add(future) }
        return {
            synchronized(active) { active.remove(future) }
            future.cancel(false)
        }
    }

    override fun cancelAll() {
        synchronized(active) {
            for (f in active) f.cancel(false)
            active.clear()
        }
        exec.shutdownNow()
    }
}

internal fun defaultDemoScheduler(): DemoScheduler {
    val looper = runCatching { Looper.getMainLooper() }.getOrNull()
    return if (looper != null) HandlerDemoScheduler(looper) else ExecutorDemoScheduler()
}

data class DemoOtherParams(
    val manualAddContacts: Int = 0,
    val telemetryModeBase: Int = 0,
    val telemetryModeLocation: Int = 0,
    val telemetryModeEnvironment: Int = 0,
    val advertLocPolicy: Int = 0,
    val multiAcks: Int = 0
)

data class DemoAutoAddConfig(
    val config: Int = 0,
    val maxHops: Int = 0
)

data class DemoTuningParams(
    val rxDelayBaseMs: Int = 0,
    val airtimeFactorMs: Int = 1000
)

/**
 * In-process MeshCore companion simulator speaking real binary MeshCore v1.18 (protocol 14)
 * protocol frames into the Rust [dev.cm4ker.meshnet.core.Session].
 */
class DemoTransport(
    val throughPhone: Boolean = false,
    private val scheduler: DemoScheduler = defaultDemoScheduler()
) : RadioTransport {
    override val label: String = if (throughPhone) "Ommesh demo" else "MeshCore-demo"

    private var onFrameCb: ((ByteArray) -> Unit)? = null
    private var onClosedCb: ((String?) -> Unit)? = null
    private var closed = false
    private val queue = ArrayDeque<ByteArray>()
    private val peerDataQueue = ArrayDeque<ByteArray>()
    private var ackCounter = 0x4200_0001L
    private val signBuffer = ByteArrayOutputStream()

    // Per-node simulated state (keyed by lowercase 6-byte prefix hex)
    private val nodeClocks = HashMap<String, Long>()
    private val nodeAdmins = HashSet<String>()
    private val nodePrefs = HashMap<String, MutableMap<String, String>>()
    private val nodeSearchedAt = HashMap<String, Long>()
    private val nodeForgotten = HashMap<String, MutableList<Pair<String, Long>>>()
    private val nodeAcl = HashMap<String, MutableList<Pair<ByteArray, Int>>>()
    private val sensorPushCancels = HashMap<String, () -> Unit>()
    private var statusPollCount = 0

    // Built-in MCRS v2 demo mini-app game bots
    private val chessBot = DemoChessBot()
    private val checkersBot = DemoCheckersBot()
    private val battleshipBot = DemoBattleshipBot()

    /**
     * In-process persistent demo radio memory that survives reconnects & reboots
     * until [resetDemoState] is called.
     */
    object DemoRadioMemory {
        private val defaultPrivateKey = hexToBytes(
            "1088b9a5a4103e31b859e71fa9723589219e5651a7bd90a1a04b81a5024cc157" +
                "b8460e03da7d62cf6b03cb648efca994eaf82acf07358dfe9892d2f7e71142fd"
        )
        private val defaultPublicKey = ByteArray(32) { 0x11 }
        internal val defaultPublicChannelSecret = ByteArray(16) { 0x8B.toByte() }
        internal val defaultFriendsChannelSecret = ByteArray(16) { 0x42 }

        @Volatile var name: String = "Demo radio"
        @Volatile var blePin: Int = 123456
        @Volatile var otherParams: DemoOtherParams = DemoOtherParams()
        @Volatile var autoAddConfig: DemoAutoAddConfig = DemoAutoAddConfig()
        @Volatile var tuning: DemoTuningParams = DemoTuningParams()
        @Volatile var wifiEnabled: Boolean = true
        @Volatile var wifiSsid: String = "HomeNet"
        @Volatile var wifiPassword: String = "radio-pass-2026"
        @Volatile var wifiIp: String = "192.168.1.42"
        @Volatile var wifiStartedEnabled: Boolean = true
        @Volatile var wifiStartedSsid: String = "HomeNet"
        @Volatile var tzOffset: Int = 0
        @Volatile var wiped: Boolean = false
        @Volatile var privateKey: ByteArray = defaultPrivateKey.clone()
        @Volatile var publicKey: ByteArray = defaultPublicKey.clone()
        @Volatile var frequencyKhz: Int = 869_525
        @Volatile var bandwidthHz: Int = 250_000
        @Volatile var spreadingFactor: Int = 11
        @Volatile var codingRate: Int = 5
        @Volatile var txPower: Int = 22
        @Volatile var repeatEnabled: Boolean = false
        @Volatile var pathHashMode: Int = 0
        @Volatile var latE6: Int = 55_000_000
        @Volatile var lonE6: Int = 73_368_000
        @Volatile var defaultFloodScope: ByteArray? = null

        val customVars: MutableMap<String, String> = linkedMapOf(
            "gps" to "0",
            "smartui_cli" to "1"
        )
        internal val removedContactKeys: MutableSet<String> = linkedSetOf()
        internal val restoredContacts: MutableMap<String, DemoNodeSpec> = linkedMapOf()
        internal val contactFlags: MutableMap<String, Int> = linkedMapOf()
        internal val channels: MutableMap<Int, Pair<String, ByteArray>> = linkedMapOf(
            0 to ("Public" to defaultPublicChannelSecret.clone()),
            1 to ("Friends" to defaultFriendsChannelSecret.clone())
        )

        @Synchronized
        fun reset() {
            name = "Demo radio"
            blePin = 123456
            otherParams = DemoOtherParams()
            autoAddConfig = DemoAutoAddConfig()
            tuning = DemoTuningParams()
            wifiEnabled = true
            wifiSsid = "HomeNet"
            wifiPassword = "radio-pass-2026"
            wifiIp = "192.168.1.42"
            wifiStartedEnabled = true
            wifiStartedSsid = "HomeNet"
            tzOffset = 0
            wiped = false
            privateKey = defaultPrivateKey.clone()
            publicKey = defaultPublicKey.clone()
            frequencyKhz = 869_525
            bandwidthHz = 250_000
            spreadingFactor = 11
            codingRate = 5
            txPower = 22
            repeatEnabled = false
            pathHashMode = 0
            latE6 = 55_000_000
            lonE6 = 73_368_000
            defaultFloodScope = null
            customVars.clear()
            customVars["gps"] = "0"
            customVars["smartui_cli"] = "1"
            removedContactKeys.clear()
            restoredContacts.clear()
            contactFlags.clear()
            channels.clear()
            channels[0] = "Public" to defaultPublicChannelSecret.clone()
            channels[1] = "Friends" to defaultFriendsChannelSecret.clone()
        }

        @Synchronized
        fun applyFactoryReset() {
            val freshPriv = ByteArray(64).also { SecureRandom().nextBytes(it) }
            freshPriv[0] = (freshPriv[0].toInt() and 0xF8).toByte()
            freshPriv[31] = ((freshPriv[31].toInt() and 0x3F) or 0x40).toByte()
            val freshPub = MessageDigest.getInstance("SHA-256").digest(freshPriv)
            if (freshPub[0] == 0x00.toByte() || freshPub[0] == 0xFF.toByte()) {
                freshPub[0] = 0x42
            }
            wiped = true
            privateKey = freshPriv
            publicKey = freshPub
            name = freshPub.take(4).joinToString("") { "%02X".format(it) }
            blePin = 0
            otherParams = DemoOtherParams()
            autoAddConfig = DemoAutoAddConfig()
            tuning = DemoTuningParams()
            repeatEnabled = false
            pathHashMode = 0
            defaultFloodScope = null
            customVars.clear()
            customVars["gps"] = "0"
            customVars["smartui_cli"] = "1"
            removedContactKeys.clear()
            restoredContacts.clear()
            contactFlags.clear()
            channels.clear()
            channels[0] = "Public" to defaultPublicChannelSecret.clone()
        }
    }

    private fun prefixHexOf(bytes: ByteArray, offset: Int = 0): String =
        buildString(12) {
            for (i in 0 until minOf(6, bytes.size - offset)) {
                append(String.format("%02x", bytes[offset + i].toInt() and 0xFF))
            }
        }

    private fun fullHexOf(bytes: ByteArray): String =
        buildString(bytes.size * 2) {
            for (b in bytes) append(String.format("%02x", b.toInt() and 0xFF))
        }

    private fun findRosterNode(keyOrPrefix: ByteArray): DemoNodeSpec? {
        val len = minOf(6, keyOrPrefix.size)
        if (len < 6) return null
        return activeRoster().firstOrNull { spec ->
            (0 until 6).all { spec.key[it] == keyOrPrefix[it] }
        } ?: buildDemoRoster().firstOrNull { spec ->
            (0 until 6).all { spec.key[it] == keyOrPrefix[it] }
        }
    }

    private fun activeRoster(): List<DemoNodeSpec> {
        synchronized(DemoRadioMemory) {
            if (DemoRadioMemory.wiped) {
                return DemoRadioMemory.restoredContacts.values.toList()
            }
            val base = buildDemoRoster().filter { spec ->
                fullHexOf(spec.key) !in DemoRadioMemory.removedContactKeys
            }.map { spec ->
                val overriddenFlags = DemoRadioMemory.contactFlags[fullHexOf(spec.key)]
                if (overriddenFlags != null) spec.copy(flags = overriddenFlags) else spec
            }
            val baseKeys = base.map { fullHexOf(it.key) }.toHashSet()
            val extras = DemoRadioMemory.restoredContacts.values.filter { fullHexOf(it.key) !in baseKeys }
            return base + extras
        }
    }

    private fun prefsFor(prefixHex: String, node: DemoNodeSpec?): MutableMap<String, String> {
        return nodePrefs.getOrPut(prefixHex) {
            val latStr = if (node != null && node.latE6 != 0) String.format(java.util.Locale.US, "%.6f", node.latE6 / 1e6) else "0.000000"
            val lonStr = if (node != null && node.lonE6 != 0) String.format(java.util.Locale.US, "%.6f", node.lonE6 / 1e6) else "0.000000"
            mutableMapOf(
                "name" to (node?.name ?: "Repeater"),
                "lat" to latStr,
                "lon" to lonStr,
                "owner.info" to "Омск · крыша 12 эт.|tg: @ommesh_omsk",
                "radio" to "869.525,250.0,11,5",
                "tx" to "22",
                "repeat" to "on",
                "advert.interval" to "60",
                "flood.advert.interval" to "12",
                "flood.max" to "64",
                "rxdelay" to "0.0",
                "txdelay" to "0.5",
                "direct.txdelay" to "0.2",
                "af" to "1.0",
                "allow.read.only" to "off",
                "guest.password" to "",
                "adc.multiplier" to "2.0",
                "powersaving" to "off",
                "multi.acks" to "0",
                "sync.since" to "0",
                "auto.add.maxhops" to "0"
            )
        }
    }

    private fun aclFor(prefixHex: String, node: DemoNodeSpec?): MutableList<Pair<ByteArray, Int>> {
        return nodeAcl.getOrPut(prefixHex) {
            val list = mutableListOf(
                DemoRadioMemory.publicKey.copyOf(6) to 3,
                aliceKey.copyOf(6) to 3
            )
            if (node?.type != 3) {
                list.add(bobKey.copyOf(6) to 2)
                list.add(byteArrayOf(0x91.toByte(), 0xC2.toByte(), 0xE0.toByte(), 0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte()) to 1)
            }
            list
        }
    }

    private fun ensureNodeClockSeeded(prefixHex: String) {
        if (prefixHex in nodeClocks) return
        nodeClocks[prefixHex] = when (prefixHex) {
            prefixHexOf(marksaKey) -> 142L // 2m 22s behind (shows amber drift, can sync forward)
            prefixHexOf(rmkKey) -> -95L    // 1m 35s ahead (tests reset-clock flow)
            else -> 0L
        }
    }

    private val aliceKey = ByteArray(32) { 0xAA.toByte() }
    private val bobKey = ByteArray(32) { 0xBB.toByte() }
    private val roomKey = ByteArray(32) { 0xCC.toByte() }
    private val marksaKey = ByteArray(32) { 0xDD.toByte() }
    private val rmkKey = ByteArray(32) { 0xEE.toByte() }
    private val sensorKey = ByteArray(32) { 0x77 }
    // A repeater in direct range whose advert the radio never kept: "Who hears me" finds it,
    // and it can be added by its full key right from the sheet (matching apps/web/src/transports/demo.ts).
    private val strangerRepeaterKey = ByteArray(32) { idx ->
        if (idx == 0) 0x2C else (((idx * 29 + 0x5A) xor (idx shl 2)) and 0xFF).toByte()
    }

    internal data class DemoNodeSpec(
        val name: String,
        val key: ByteArray,
        val type: Int,
        val flags: Int,
        val outPathLen: Int,
        val agoSec: Int,
        val latE6: Int,
        val lonE6: Int,
        val outPath: ByteArray = ByteArray(0)
    )

    private fun demoKey(seed: Int): ByteArray = ByteArray(32) { idx ->
        if (idx == 0) (0x20 + seed).toByte()
        else (((seed * 37 + idx * 17) xor (seed shl 3)) and 0xFF).toByte()
    }

    private fun hopsOf(vararg keys: ByteArray): ByteArray =
        ByteArray(keys.size) { keys[it][0] }

    private fun buildDemoRoster(): List<DemoNodeSpec> {
        val teleKey = demoKey(10)
        val arenaKey = demoKey(13)
        val neftKey = demoKey(14)
        val amurKey = demoKey(15)
        val chkalovKey = demoKey(16)
        val kirovKey = demoKey(18)
        return listOf(
            // Original 6 core nodes (keys preserved for existing demo chats)
            DemoNodeSpec("Alice", aliceKey, type = 1, flags = 1, outPathLen = 0, agoSec = 30, latE6 = 55_011_000, lonE6 = 73_382_000),
            DemoNodeSpec("Bob (bike)", bobKey, type = 1, flags = 0, outPathLen = 1, agoSec = 180, latE6 = 54_988_000, lonE6 = 73_351_000, outPath = hopsOf(teleKey)),
            DemoNodeSpec("Town Room", roomKey, type = 3, flags = 1, outPathLen = 2, agoSec = 45, latE6 = 55_024_000, lonE6 = 73_312_000, outPath = hopsOf(teleKey, arenaKey)),
            DemoNodeSpec("Marksa", marksaKey, type = 2, flags = 1, outPathLen = 0, agoSec = 60, latE6 = 54_935_000, lonE6 = 73_389_000),
            DemoNodeSpec("PMK-3", rmkKey, type = 2, flags = 0, outPathLen = 0, agoSec = 15, latE6 = 54_972_000, lonE6 = 73_415_000),
            DemoNodeSpec("Weather-1", sensorKey, type = 4, flags = 0, outPathLen = 1, agoSec = 90, latE6 = 55_045_000, lonE6 = 73_295_000, outPath = hopsOf(teleKey)),

            // Same-spot cluster on TV tower (< 15m apart -> opens "В одном месте" sheet!)
            DemoNodeSpec("Телецентр", teleKey, type = 2, flags = 1, outPathLen = 0, agoSec = 20, latE6 = 55_025_800, lonE6 = 73_338_500),
            DemoNodeSpec("Башня-Сенсор", demoKey(11), type = 4, flags = 0, outPathLen = 0, agoSec = 75, latE6 = 55_025_840, lonE6 = 73_338_560),
            DemoNodeSpec("Омск-Центр Комната", demoKey(12), type = 3, flags = 0, outPathLen = 0, agoSec = 110, latE6 = 55_025_770, lonE6 = 73_338_460),

            // Repeaters across districts & suburbs (great for clustering, zooming & LOS terrain checks)
            DemoNodeSpec("Арена-Омск", arenaKey, type = 2, flags = 0, outPathLen = 0, agoSec = 40, latE6 = 54_995_400, lonE6 = 73_299_200),
            DemoNodeSpec("Нефтяники-Вышка", neftKey, type = 2, flags = 1, outPathLen = 1, agoSec = 55, latE6 = 55_034_600, lonE6 = 73_274_800, outPath = hopsOf(teleKey)),
            DemoNodeSpec("Амур-Север", amurKey, type = 2, flags = 0, outPathLen = 1, agoSec = 130, latE6 = 55_029_100, lonE6 = 73_432_500, outPath = hopsOf(rmkKey)),
            DemoNodeSpec("Чкаловский-Ретр", chkalovKey, type = 2, flags = 0, outPathLen = 1, agoSec = 240, latE6 = 54_952_300, lonE6 = 73_448_900, outPath = hopsOf(rmkKey)),
            DemoNodeSpec("Московка-2", demoKey(17), type = 2, flags = 0, outPathLen = 2, agoSec = 310, latE6 = 54_912_400, lonE6 = 73_458_200, outPath = hopsOf(rmkKey, chkalovKey)),
            DemoNodeSpec("Старый Кировск", kirovKey, type = 2, flags = 0, outPathLen = 1, agoSec = 190, latE6 = 54_958_800, lonE6 = 73_304_600, outPath = hopsOf(arenaKey)),
            DemoNodeSpec("Порт-Артур", demoKey(19), type = 2, flags = 0, outPathLen = 2, agoSec = 420, latE6 = 54_918_700, lonE6 = 73_368_100, outPath = hopsOf(marksaKey, kirovKey)),
            DemoNodeSpec("Лузино-Мачта", demoKey(20), type = 2, flags = 0, outPathLen = 2, agoSec = 680, latE6 = 54_946_200, lonE6 = 73_038_400, outPath = hopsOf(arenaKey, kirovKey)),
            DemoNodeSpec("Пушкино-Холм", demoKey(21), type = 2, flags = 0, outPathLen = 2, agoSec = 510, latE6 = 55_142_600, lonE6 = 73_512_000, outPath = hopsOf(rmkKey, amurKey)),
            DemoNodeSpec("Ростовка", demoKey(22), type = 2, flags = 0, outPathLen = 3, agoSec = 940, latE6 = 55_014_500, lonE6 = 73_598_300, outPath = hopsOf(rmkKey, chkalovKey, amurKey)),
            DemoNodeSpec("Чернолучье-Лес", demoKey(23), type = 2, flags = 0, outPathLen = 3, agoSec = 1_800, latE6 = 55_288_400, lonE6 = 73_021_500, outPath = hopsOf(teleKey, neftKey, arenaKey)),
            DemoNodeSpec("Дружино-Запад", demoKey(24), type = 2, flags = 0, outPathLen = 2, agoSec = 1_120, latE6 = 55_048_700, lonE6 = 73_178_900, outPath = hopsOf(teleKey, neftKey)),
            DemoNodeSpec("Азово-Башня", demoKey(25), type = 2, flags = 0, outPathLen = 3, agoSec = 3_600, latE6 = 54_704_200, lonE6 = 73_028_700, outPath = hopsOf(marksaKey, kirovKey, arenaKey)),

            // People around the city (dense center + suburbs + silent + unplaced)
            DemoNodeSpec("Elena", demoKey(26), type = 1, flags = 1, outPathLen = 0, agoSec = 50, latE6 = 54_984_200, lonE6 = 73_369_400),
            DemoNodeSpec("Дмитрий (авто)", demoKey(27), type = 1, flags = 0, outPathLen = 0, agoSec = 95, latE6 = 54_992_100, lonE6 = 73_374_800),
            DemoNodeSpec("Иван 55", demoKey(28), type = 1, flags = 0, outPathLen = 1, agoSec = 210, latE6 = 55_008_400, lonE6 = 73_359_200, outPath = hopsOf(teleKey)),
            DemoNodeSpec("Ксения", demoKey(29), type = 1, flags = 0, outPathLen = 0, agoSec = 145, latE6 = 54_978_500, lonE6 = 73_386_300),
            DemoNodeSpec("Макс (Левый)", demoKey(30), type = 1, flags = 0, outPathLen = 1, agoSec = 320, latE6 = 54_991_800, lonE6 = 73_319_600, outPath = hopsOf(arenaKey)),
            DemoNodeSpec("Сергей N0DE", demoKey(31), type = 1, flags = 0, outPathLen = 1, agoSec = 480, latE6 = 55_022_700, lonE6 = 73_287_400, outPath = hopsOf(neftKey)),
            DemoNodeSpec("Олег-Радио", demoKey(32), type = 1, flags = 0, outPathLen = 2, agoSec = 610, latE6 = 54_961_200, lonE6 = 73_429_100, outPath = hopsOf(rmkKey, chkalovKey)),
            DemoNodeSpec("Настя (пешком)", demoKey(33), type = 1, flags = 0, outPathLen = 0, agoSec = 125, latE6 = 54_981_400, lonE6 = 73_372_900),
            DemoNodeSpec("Артём-Вело", demoKey(34), type = 1, flags = 0, outPathLen = 1, agoSec = 790, latE6 = 54_974_100, lonE6 = 73_348_200, outPath = hopsOf(marksaKey)),
            DemoNodeSpec("Виктор (Амур)", demoKey(35), type = 1, flags = 0, outPathLen = 2, agoSec = 1_450, latE6 = 55_019_500, lonE6 = 73_421_800, outPath = hopsOf(rmkKey, amurKey)),
            DemoNodeSpec("Павел (Дача)", demoKey(36), type = 1, flags = 0, outPathLen = 3, agoSec = 5_400, latE6 = 55_098_200, lonE6 = 73_395_100, outPath = hopsOf(teleKey, rmkKey, amurKey)),
            DemoNodeSpec("Андрей (Кр.Яр)", demoKey(37), type = 1, flags = 0, outPathLen = 0xFF, agoSec = 10 * 86_400, latE6 = 55_241_000, lonE6 = 73_112_500),
            DemoNodeSpec("Михаил (тихий)", demoKey(38), type = 1, flags = 0, outPathLen = 0xFF, agoSec = 22 * 86_400, latE6 = 54_938_000, lonE6 = 73_328_000),
            DemoNodeSpec("Скрытый-GPS", demoKey(39), type = 1, flags = 0, outPathLen = 1, agoSec = 260, latE6 = 0, lonE6 = 0, outPath = hopsOf(teleKey)),

            // Rooms
            DemoNodeSpec("Левый Берег", demoKey(40), type = 3, flags = 0, outPathLen = 1, agoSec = 390, latE6 = 54_985_500, lonE6 = 73_308_400, outPath = hopsOf(arenaKey)),
            DemoNodeSpec("Оффроуд 55", demoKey(41), type = 3, flags = 0, outPathLen = 2, agoSec = 1_250, latE6 = 55_068_200, lonE6 = 73_442_100, outPath = hopsOf(rmkKey, amurKey)),
            DemoNodeSpec("Омск-Восток", demoKey(42), type = 3, flags = 0, outPathLen = 1, agoSec = 820, latE6 = 54_968_400, lonE6 = 73_474_600, outPath = hopsOf(rmkKey)),

            // Environmental / telemetry sensors
            DemoNodeSpec("Метео-Иртыш", demoKey(43), type = 4, flags = 0, outPathLen = 0, agoSec = 160, latE6 = 54_976_300, lonE6 = 73_361_800),
            DemoNodeSpec("Птичья-Гавань", demoKey(44), type = 4, flags = 0, outPathLen = 1, agoSec = 290, latE6 = 54_968_900, lonE6 = 73_344_200, outPath = hopsOf(arenaKey)),
            DemoNodeSpec("Аэропорт-Метео", demoKey(45), type = 4, flags = 0, outPathLen = 1, agoSec = 410, latE6 = 54_966_800, lonE6 = 73_311_500, outPath = hopsOf(arenaKey)),
            DemoNodeSpec("Солнечный-Вольт", demoKey(46), type = 4, flags = 0, outPathLen = 2, agoSec = 530, latE6 = 54_998_600, lonE6 = 73_258_900, outPath = hopsOf(teleKey, arenaKey)),
            DemoNodeSpec("Датчик-БезКоорд", demoKey(47), type = 4, flags = 0, outPathLen = 0xFF, agoSec = 9 * 86_400, latE6 = 0, lonE6 = 0)
        )
    }

    override fun start(
        onConnected: () -> Unit,
        onFrame: (ByteArray) -> Unit,
        onClosed: (String?) -> Unit
    ) {
        onFrameCb = onFrame
        onClosedCb = onClosed
        runCatching { dev.cm4ker.meshnet.app.text.LinkPreviewStore.seedStressRichPreviews() }
        if (!DemoRadioMemory.wiped) {
            val nowSec = (System.currentTimeMillis() / 1000L).toInt()
            queue.add(buildChannelMsg(0, 1, 28, nowSec - 900, "Bob (bike): Got the sensor node reporting again"))
            val antennaBody = "Raised the antenna on the mast, now it reaches town"
            val antennaTs = nowSec - 720
            queue.add(buildChannelMsg(0, 1, 24, antennaTs, "Bob (bike): $antennaBody"))
            queue.add(buildChannelReaction(0, 0, 32, antennaBody, antennaTs, "📡", "Alice", antennaTs + 25))
            queue.add(buildChannelMsg(0, 0, 34, nowSec - 480, "Alice: Who hears the Tower today?"))
            queue.add(buildChannelMsg(0, 1, 26, nowSec - 180, "Alice: What LoRa is, for the newcomers: https://en.wikipedia.org/wiki/LoRa"))
            queue.add(buildContactMsg(aliceKey.copyOf(6), 0, 32, nowSec - 120, "Привет! Как слышно на 869.525?"))
            queue.add(buildContactMsg(bobKey.copyOf(6), 1, 22, nowSec - 60, "SNR to the tower is great from here"))
        }
        postDelayed(120L) {
            if (!closed) onConnected()
        }
    }

    override fun writeFrame(frame: ByteArray, onResult: (ok: Boolean, error: String?) -> Unit) {
        if (closed || frame.isEmpty()) {
            onResult(false, OmmeshI18n.t("connect.error.connectionClosed"))
            return
        }
        onResult(true, null)
        val cmd = frame[0].toInt() and 0xFF
        val copy = frame.clone()
        postDelayed(30L) {
            if (closed) return@postDelayed
            handleCommand(cmd, copy)
        }
    }

    override fun close() {
        closed = true
        for (cancel in sensorPushCancels.values) cancel()
        sensorPushCancels.clear()
        scheduler.cancelAll()
    }

    private fun postDelayed(delayMs: Long, action: () -> Unit): () -> Unit =
        scheduler.schedule(delayMs) {
            if (!closed) action()
        }

    private fun emit(frame: ByteArray) {
        if (!closed) onFrameCb?.invoke(frame)
    }

    private fun scheduleRebootDrop() {
        DemoRadioMemory.wifiStartedEnabled = DemoRadioMemory.wifiEnabled
        DemoRadioMemory.wifiStartedSsid = DemoRadioMemory.wifiSsid
        postDelayed(200L) {
            if (closed) return@postDelayed
            closed = true
            for (cancel in sensorPushCancels.values) cancel()
            sensorPushCancels.clear()
            scheduler.cancelAll()
            onClosedCb?.invoke(OmmeshI18n.t("connect.error.linkDropped"))
        }
    }

    private fun handleCommand(cmd: Int, frame: ByteArray) {
        val nowSec = (System.currentTimeMillis() / 1000L).toInt()
        when (cmd) {
            0xF1 -> {
                // PEER relay frame (read marks / settings sync) — absorbed silently, no radio reply.
            }
            0x01 -> {                                           // CMD_APP_START
                emit(buildSelfInfo())
                if (throughPhone) {
                    emit(byteArrayOf(0xF1.toByte(), 0x00, 0x02, 0x01)) // PEER_HELLO (version 2, side=Computer)
                }
            }
            0x16 -> emit(buildDeviceInfo(maxChannels = 8))      // CMD_DEVICE_QUERY
            0x05 -> emit(u8AndU32(0x09, nowSec))                // CMD_GET_DEVICE_TIME -> RESP_CURR_TIME
            0x06 -> emit(byteArrayOf(0x00))                     // CMD_SET_DEVICE_TIME -> RESP_OK
            0x08 -> {                                           // CMD_SET_ADVERT_NAME
                if (frame.size > 1) {
                    val newName = String(frame, 1, frame.size - 1, Charsets.UTF_8).trimEnd('\u0000')
                    if (newName.isNotEmpty()) DemoRadioMemory.name = newName
                }
                emit(byteArrayOf(0x00))
            }
            0x09 -> {                                           // CMD_ADD_UPDATE_CONTACT
                if (frame.size >= 36) {
                    val key = frame.copyOfRange(1, 33)
                    val hex = fullHexOf(key)
                    val type = frame[33].toInt() and 0xFF
                    val flags = frame[34].toInt() and 0xFF
                    val outPathLen = frame[35].toInt() and 0xFF
                    val outPath = if (outPathLen != 0xFF && frame.size >= 36 + (outPathLen and 63)) {
                        frame.copyOfRange(36, 36 + (outPathLen and 63))
                    } else {
                        ByteArray(0)
                    }
                    val contactName = if (frame.size >= 132) {
                        String(frame, 100, 32, Charsets.UTF_8).trimEnd('\u0000')
                    } else {
                        hex.take(8)
                    }
                    val latE6 = if (frame.size >= 144) ByteBuffer.wrap(frame, 136, 4).order(ByteOrder.LITTLE_ENDIAN).int else 0
                    val lonE6 = if (frame.size >= 144) ByteBuffer.wrap(frame, 140, 4).order(ByteOrder.LITTLE_ENDIAN).int else 0
                    synchronized(DemoRadioMemory) {
                        DemoRadioMemory.removedContactKeys.remove(hex)
                        DemoRadioMemory.contactFlags[hex] = flags
                        DemoRadioMemory.restoredContacts[hex] = DemoNodeSpec(
                            name = contactName.ifBlank { hex.take(8) },
                            key = key,
                            type = type,
                            flags = flags,
                            outPathLen = outPathLen,
                            agoSec = 0,
                            latE6 = latE6,
                            lonE6 = lonE6,
                            outPath = outPath
                        )
                    }
                }
                emit(byteArrayOf(0x00))
            }
            0x0B -> {                                           // CMD_SET_RADIO_PARAMS
                if (frame.size >= 11) {
                    val bb = ByteBuffer.wrap(frame, 1, 10).order(ByteOrder.LITTLE_ENDIAN)
                    val freqKhz = bb.int
                    val bwHz = bb.int
                    val sf = bb.get().toInt() and 0xFF
                    val cr = bb.get().toInt() and 0xFF
                    val repeat = frame.size > 11 && frame[11] != 0.toByte()
                    if (repeat && ALLOWED_REPEAT_RANGES_KHZ.none { (lo, hi) -> freqKhz in lo..hi }) {
                        emit(byteArrayOf(0x01, 0x06)) // RESP_ERR, ERR_ILLEGAL_ARG
                        return
                    }
                    DemoRadioMemory.frequencyKhz = freqKhz
                    DemoRadioMemory.bandwidthHz = bwHz
                    DemoRadioMemory.spreadingFactor = sf
                    DemoRadioMemory.codingRate = cr
                    DemoRadioMemory.repeatEnabled = repeat
                    emit(byteArrayOf(0x00))
                } else {
                    emit(byteArrayOf(0x01, 0x06))
                }
            }
            0x0C -> {                                           // CMD_SET_RADIO_TX_POWER
                if (frame.size >= 2) {
                    DemoRadioMemory.txPower = frame[1].toInt()
                }
                emit(byteArrayOf(0x00))
            }
            0x0E -> {                                           // CMD_SET_ADVERT_LAT_LON
                if (frame.size >= 9) {
                    val bb = ByteBuffer.wrap(frame, 1, 8).order(ByteOrder.LITTLE_ENDIAN)
                    DemoRadioMemory.latE6 = bb.int
                    DemoRadioMemory.lonE6 = bb.int
                }
                emit(byteArrayOf(0x00))
            }
            0x0F -> {                                           // CMD_REMOVE_CONTACT
                if (frame.size >= 33) {
                    val hex = fullHexOf(frame.copyOfRange(1, 33))
                    synchronized(DemoRadioMemory) {
                        DemoRadioMemory.removedContactKeys.add(hex)
                        DemoRadioMemory.restoredContacts.remove(hex)
                    }
                    emit(byteArrayOf(0x00))
                } else {
                    emit(byteArrayOf(0x01, 0x02))
                }
            }
            0x1E -> {                                           // CMD_GET_CONTACT_BY_KEY
                if (frame.size >= 33) {
                    val key = frame.copyOfRange(1, 33)
                    val found = activeRoster().firstOrNull { it.key.contentEquals(key) }
                    if (found != null) {
                        emit(
                            buildContact(
                                code = 0x03,
                                name = found.name,
                                key = found.key,
                                type = found.type,
                                flags = found.flags,
                                outPathLen = found.outPathLen,
                                outPath = found.outPath,
                                lastAdvert = nowSec - found.agoSec,
                                latE6 = found.latE6,
                                lonE6 = found.lonE6
                            )
                        )
                    } else {
                        emit(byteArrayOf(0x01, 0x02))
                    }
                } else {
                    emit(byteArrayOf(0x01, 0x02))
                }
            }
            0x04 -> {                                           // CMD_GET_CONTACTS
                val roster = activeRoster()
                emit(u8AndU32(0x02, roster.size)) // RESP_CONTACTS_START
                for (n in roster) {
                    emit(
                        buildContact(
                            code = 0x03,
                            name = n.name,
                            key = n.key,
                            type = n.type,
                            flags = n.flags,
                            outPathLen = n.outPathLen,
                            outPath = n.outPath,
                            lastAdvert = nowSec - n.agoSec,
                            latE6 = n.latE6,
                            lonE6 = n.lonE6
                        )
                    )
                }
                emit(u8AndU32(0x04, nowSec)) // RESP_END_OF_CONTACTS
            }
            0x13 -> {                                           // CMD_REBOOT (19)
                scheduleRebootDrop()
            }
            0x33 -> {                                           // CMD_FACTORY_RESET (51)
                DemoRadioMemory.applyFactoryReset()
                emit(byteArrayOf(0x00))
                scheduleRebootDrop()
            }
            0x17 -> {                                           // CMD_EXPORT_PRIVATE_KEY (23)
                val out = ByteArrayOutputStream(65)
                out.write(0x0E) // RESP_PRIVATE_KEY
                out.write(DemoRadioMemory.privateKey)
                emit(out.toByteArray())
            }
            0x18 -> {                                           // CMD_IMPORT_PRIVATE_KEY (24)
                if (frame.size < 65) {
                    emit(byteArrayOf(0x01, 0x06))
                } else {
                    val key = frame.copyOfRange(1, 65)
                    val first = key[0].toInt() and 0xFF
                    val last = key[31].toInt() and 0xFF
                    val validShape = (first and 0x07) == 0 && (last and 0x80) == 0 && (last and 0x40) != 0
                    if (!validShape) {
                        emit(byteArrayOf(0x01, 0x06)) // ERR_ILLEGAL_ARG
                    } else {
                        DemoRadioMemory.privateKey = key
                        emit(byteArrayOf(0x00))
                    }
                }
            }
            0x25 -> {                                           // CMD_SET_DEVICE_PIN (37)
                if (frame.size < 5) {
                    emit(byteArrayOf(0x01, 0x06))
                } else {
                    val pin = ByteBuffer.wrap(frame, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    if (pin != 0 && pin !in 100_000..999_999) {
                        emit(byteArrayOf(0x01, 0x06))
                    } else {
                        DemoRadioMemory.blePin = pin
                        emit(byteArrayOf(0x00))
                    }
                }
            }
            0x26 -> {                                           // CMD_SET_OTHER_PARAMS (38)
                if (frame.size >= 5) {
                    val manualAdd = frame[1].toInt() and 0xFF
                    val modes = frame[2].toInt() and 0xFF
                    val locPolicy = frame[3].toInt() and 0xFF
                    val multiAcks = frame[4].toInt() and 0xFF
                    DemoRadioMemory.otherParams = DemoOtherParams(
                        manualAddContacts = manualAdd,
                        telemetryModeBase = modes and 0x03,
                        telemetryModeLocation = (modes shr 2) and 0x03,
                        telemetryModeEnvironment = (modes shr 4) and 0x03,
                        advertLocPolicy = locPolicy,
                        multiAcks = multiAcks
                    )
                    emit(byteArrayOf(0x00))
                } else {
                    emit(byteArrayOf(0x01, 0x06))
                }
            }
            0x3B -> {                                           // CMD_GET_AUTO_ADD_CONFIG (59)
                val aa = DemoRadioMemory.autoAddConfig
                emit(byteArrayOf(0x19, (aa.config and 0xFF).toByte(), (aa.maxHops and 0xFF).toByte()))
            }
            0x3A -> {                                           // CMD_SET_AUTO_ADD_CONFIG (58)
                if (frame.size >= 2) {
                    val cfg = frame[1].toInt() and 0xFF
                    val maxHops = frame.getOrNull(2)?.toInt()?.and(0xFF) ?: DemoRadioMemory.autoAddConfig.maxHops
                    DemoRadioMemory.autoAddConfig = DemoAutoAddConfig(cfg, maxHops)
                    emit(byteArrayOf(0x00))
                } else {
                    emit(byteArrayOf(0x01, 0x06))
                }
            }
            0x2B -> {                                           // CMD_GET_TUNING_PARAMS (43)
                val t = DemoRadioMemory.tuning
                val out = ByteArrayOutputStream(9)
                out.write(0x17) // RESP_TUNING_PARAMS
                out.write(leInt(t.rxDelayBaseMs))
                out.write(leInt(t.airtimeFactorMs))
                emit(out.toByteArray())
            }
            0x15 -> {                                           // CMD_SET_TUNING_PARAMS (21)
                if (frame.size >= 9) {
                    val bb = ByteBuffer.wrap(frame, 1, 8).order(ByteOrder.LITTLE_ENDIAN)
                    val rxDelayMs = bb.int
                    val afMs = bb.int
                    DemoRadioMemory.tuning = DemoTuningParams(rxDelayMs, afMs)
                    emit(byteArrayOf(0x00))
                } else {
                    emit(byteArrayOf(0x01, 0x06))
                }
            }
            0x3C -> {                                           // CMD_GET_ALLOWED_REPEAT_FREQ (60)
                val out = ByteArrayOutputStream(1 + ALLOWED_REPEAT_RANGES_KHZ.size * 8)
                out.write(0x1A) // RESP_ALLOWED_REPEAT_FREQ
                for ((lo, hi) in ALLOWED_REPEAT_RANGES_KHZ) {
                    out.write(leInt(lo))
                    out.write(leInt(hi))
                }
                emit(out.toByteArray())
            }
            0x3D -> {                                           // CMD_SET_PATH_HASH_MODE (61)
                if (frame.size >= 3 && frame[1] == 0.toByte() && (frame[2].toInt() and 0xFF) < 3) {
                    DemoRadioMemory.pathHashMode = frame[2].toInt() and 0xFF
                    emit(byteArrayOf(0x00))
                } else {
                    emit(byteArrayOf(0x01, 0x06))
                }
            }
            0x28 -> {                                           // CMD_GET_CUSTOM_VARS (40)
                val csv = synchronized(DemoRadioMemory) {
                    DemoRadioMemory.customVars.entries.joinToString(",") { "${it.key}:${it.value}" }
                }
                val out = ByteArrayOutputStream()
                out.write(0x15) // RESP_CUSTOM_VARS
                if (csv.isNotEmpty()) out.write(csv.toByteArray(Charsets.UTF_8))
                emit(out.toByteArray())
            }
            0x29 -> {                                           // CMD_SET_CUSTOM_VAR (41)
                val text = if (frame.size > 1) String(frame, 1, frame.size - 1, Charsets.UTF_8) else ""
                val sep = text.indexOf(':')
                if (sep <= 0) {
                    emit(byteArrayOf(0x01, 0x06))
                } else {
                    val key = text.substring(0, sep).trim()
                    val value = text.substring(sep + 1)
                    if (key.isEmpty()) {
                        emit(byteArrayOf(0x01, 0x06))
                    } else {
                        synchronized(DemoRadioMemory) {
                            DemoRadioMemory.customVars[key] = value
                        }
                        emit(byteArrayOf(0x00))
                    }
                }
            }
            0x14 -> emit(buildBatt(3980, 28, 512))              // CMD_GET_BATT_AND_STORAGE
            0x36 -> emit(byteArrayOf(0x00))                     // CMD_SET_FLOOD_SCOPE_KEY -> RESP_OK
            0x3F -> {                                           // CMD_SET_DEFAULT_FLOOD_SCOPE
                DemoRadioMemory.defaultFloodScope = if (frame.size >= 48) frame.copyOfRange(1, 48) else null
                emit(byteArrayOf(0x00))
            }
            0x40 -> {                                           // CMD_GET_DEFAULT_FLOOD_SCOPE
                val kept = DemoRadioMemory.defaultFloodScope
                if (kept != null) {
                    val out = ByteArrayOutputStream(1 + kept.size)
                    out.write(0x1C)
                    out.write(kept)
                    emit(out.toByteArray())
                } else {
                    emit(byteArrayOf(0x1C))
                }
            }
            0x37 -> {                                           // CMD_SEND_CONTROL_DATA (55, node discover)
                emit(byteArrayOf(0x00))
                if (frame.size >= 7 && (frame[1].toInt() and 0xF0) == 0x80) {
                    val prefixOnly = (frame[1].toInt() and 0x01) != 0
                    val filter = frame[2].toInt() and 0xFF
                    val tag = ByteBuffer.wrap(frame, 3, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    val nearby = activeRoster().filter {
                        it.outPathLen == 0 && (filter and (1 shl it.type)) != 0
                    }.take(6)
                    val demoSnrPairs = arrayOf(
                        26 to 30,
                        10 to 16,
                        -12 to -6,
                        -25 to -18,
                        -30 to -22,
                        -36 to -28
                    )
                    fun scheduleReply(key: ByteArray, type: Int, heardUsQ: Int, heardThemQ: Int, delayMs: Long) {
                        postDelayed(delayMs) {
                            val out = ByteArrayOutputStream()
                            out.write(0x8E) // PUSH_CONTROL_DATA
                            out.write(heardThemQ.toByte().toInt())
                            out.write((-100 + (heardThemQ / 2)).coerceIn(-127, -40).toByte().toInt())
                            out.write(0)
                            out.write(0x90 or (type and 0x0F))
                            out.write(heardUsQ.toByte().toInt())
                            out.write(leInt(tag))
                            val keyBytes = if (prefixOnly) key.copyOf(8) else key
                            out.write(keyBytes)
                            emit(out.toByteArray())
                        }
                    }
                    nearby.forEachIndexed { idx, n ->
                        val (usQ, themQ) = demoSnrPairs[idx.coerceAtMost(demoSnrPairs.lastIndex)]
                        scheduleReply(n.key, n.type, usQ, themQ, 380L + idx * 560L)
                    }
                    if ((filter and (1 shl 2)) != 0) {
                        scheduleReply(strangerRepeaterKey, 2, -34, -28, 380L + nearby.size * 560L)
                    }
                }
            }
            0x39 -> {                                           // CMD_SEND_ANON_REQ (57)
                val tag = ackCounter++
                emit(buildSent(flood = false, ackTag = tag, estMs = 1500))
                if (frame.size >= 34 && (frame[33].toInt() and 0xFF) == 0x01) { // ANON_REQ_REGIONS
                    val pk = frame.copyOfRange(1, 33)
                    val regionsCsv = when {
                        pk.contentEquals(marksaKey) -> "*,omsk"
                        pk.contentEquals(rmkKey) -> "*,omsk,omsk-east"
                        pk.contentEquals(demoKey(10)) -> "*,omsk"
                        pk.contentEquals(demoKey(13)) -> "*,omsk,omsk-west"
                        pk.contentEquals(strangerRepeaterKey) -> "*,omsk"
                        else -> null
                    }
                    if (regionsCsv != null) {
                        postDelayed(320L) {
                            val out = ByteArrayOutputStream()
                            out.write(0x8C) // PUSH_BINARY_RESPONSE
                            out.write(0)
                            out.write(leInt(tag.toInt()))
                            out.write(leInt((System.currentTimeMillis() / 1000L).toInt()))
                            out.write(regionsCsv.toByteArray(Charsets.UTF_8))
                            emit(out.toByteArray())
                        }
                    }
                }
            }
            0x1F -> {                                           // CMD_GET_CHANNEL
                val idx = frame.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
                val ch = synchronized(DemoRadioMemory) { DemoRadioMemory.channels[idx] }
                if (ch != null) {
                    emit(buildChannelInfo(idx, ch.first, ch.second))
                } else {
                    emit(buildChannelInfo(idx, "", ByteArray(16)))
                }
            }
            0x20 -> {                                           // CMD_SET_CHANNEL
                if (frame.size >= 50) {
                    val idx = frame[1].toInt() and 0xFF
                    val chName = String(frame, 2, 32, Charsets.UTF_8).trimEnd('\u0000')
                    val secret = frame.copyOfRange(34, 50)
                    synchronized(DemoRadioMemory) {
                        if (chName.isEmpty() && secret.all { it == 0.toByte() }) {
                            DemoRadioMemory.channels.remove(idx)
                        } else {
                            DemoRadioMemory.channels[idx] = chName to secret
                        }
                    }
                }
                emit(byteArrayOf(0x00))
            }
            0x0A -> {                                           // CMD_SYNC_NEXT_MESSAGE
                val next = queue.poll()
                emit(next ?: byteArrayOf(0x0A))                 // RESP_NO_MORE_MESSAGES
            }
            0x02 -> {                                           // CMD_SEND_TXT_MSG
                val txtType = frame.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
                val tag = ackCounter++
                emit(buildSent(flood = false, ackTag = tag, estMs = 1200))
                if ((txtType == 1 || txtType == 3) && frame.size > 13) {
                    val prefix = frame.copyOfRange(7, 13)
                    val pHex = prefixHexOf(prefix)
                    val node = findRosterNode(prefix)
                    ensureNodeClockSeeded(pHex)
                    val rawCmd = String(frame, 13, frame.size - 13, Charsets.UTF_8)
                    val nl = rawCmd.indexOf('\n')
                    val looksLikeDirectReaction = nl >= 0 && rawCmd.length - nl - 1 == 8 &&
                        rawCmd.substring(nl + 1).all { it.isLetterOrDigit() }
                    if (!looksLikeDirectReaction) {
                        val reply = simulateCliReply(rawCmd, isOwnRadio = false, prefixHex = pHex, node = node)
                        if (reply != null) {
                            postDelayed(180L) {
                                val drift = nodeClocks[pHex] ?: 0L
                                val ts = (System.currentTimeMillis() / 1000L - drift).toInt()
                                queue.add(buildContactMsg(prefix, 0, 28, ts, reply, txtType = 1))
                                emit(byteArrayOf(0x83.toByte())) // PUSH_MSG_WAITING
                            }
                        }
                    }
                } else {
                    postDelayed(420L) {
                        emit(buildSendConfirmed(tag, 340))
                    }
                    if (frame.size > 13) {
                        val prefix = frame.copyOfRange(7, 13)
                        val sentText = String(frame, 13, frame.size - 13, Charsets.UTF_8)
                        postDelayed(1100L) {
                            val ts = (System.currentTimeMillis() / 1000L).toInt()
                            queue.add(buildContactMsg(prefix, 0, 30, ts, "Принято по LoRa: «$sentText»"))
                            emit(byteArrayOf(0x83.toByte())) // PUSH_MSG_WAITING
                        }
                    }
                }
            }
            0x1A -> {                                           // CMD_SEND_LOGIN
                val tag = ackCounter++
                emit(buildSent(flood = false, ackTag = tag, estMs = 1200))
                if (frame.size >= 33) {
                    val pubKey = frame.copyOfRange(1, 33)
                    val prefix = pubKey.copyOf(6)
                    val pHex = prefixHexOf(prefix)
                    val node = findRosterNode(pubKey)
                    val password = if (frame.size > 33) String(frame, 33, frame.size - 33, Charsets.UTF_8) else ""
                    ensureNodeClockSeeded(pHex)
                    postDelayed(220L) {
                        if (password == "wrong" || (node?.type == 4 && password == "guest")) {
                            val out = ByteArrayOutputStream()
                            out.write(0x86) // PUSH_LOGIN_FAIL
                            out.write(0)
                            out.write(prefix)
                            emit(out.toByteArray())
                        } else {
                            val guest = password == "guest"
                            if (guest) nodeAdmins.remove(pHex) else nodeAdmins.add(pHex)
                            val drift = nodeClocks[pHex] ?: 0L
                            val serverTime = (System.currentTimeMillis() / 1000L - drift).toInt()
                            val perms = if (guest) (if (node?.type == 3) 2 else 0) else 3
                            val fwLevel = if (node?.type == 2) 2 else 1
                            val out = ByteArrayOutputStream()
                            out.write(0x85) // PUSH_LOGIN_SUCCESS
                            out.write(if (guest) 0 else 1)
                            out.write(prefix)
                            out.write(leInt(serverTime))
                            out.write(perms)
                            out.write(fwLevel)
                            emit(out.toByteArray())
                        }
                    }
                }
            }
            0x1B -> {                                           // CMD_SEND_STATUS_REQ (27)
                val tag = ackCounter++
                emit(buildSent(flood = false, ackTag = tag, estMs = 1500))
                if (frame.size >= 33) {
                    val pubKey = frame.copyOfRange(1, 33)
                    val prefix = pubKey.copyOf(6)
                    val node = findRosterNode(pubKey)
                    val isRoom = node?.type == 3
                    val poll = statusPollCount++
                    postDelayed(260L) {
                        val mv = if (isRoom) 4200 else 4070 + ((poll * 13) % 45) - 20
                        val noise = -112 + (poll % 4)
                        val out = ByteArrayOutputStream()
                        out.write(0x87) // PUSH_STATUS_RESPONSE
                        out.write(0)
                        out.write(prefix)
                        out.write(leShort(mv))
                        out.write(leShort(if (poll % 5 == 4) 2 else 0))
                        out.write(leShort(noise))
                        out.write(leShort(-98))
                        out.write(leInt(48_213 + poll * 17))
                        out.write(leInt(21_907 + poll * 9))
                        out.write(leInt(22_080 + poll * 4))
                        out.write(leInt(86_400 * 12 + 4 * 3600 + poll * 60))
                        out.write(leInt(19_204 + poll * 7))
                        out.write(leInt(2_703 + poll * 2))
                        out.write(leInt(41_880 + poll * 14))
                        out.write(leInt(6_333 + poll * 3))
                        out.write(leShort(0))
                        out.write(leShort(25))
                        out.write(leShort(88))
                        out.write(leShort(9_412))
                        if (isRoom) {
                            out.write(leShort(184))
                            out.write(leShort(1_203))
                        } else {
                            out.write(leInt(111_600 + poll * 12))
                            out.write(leInt(1_480))
                        }
                        emit(out.toByteArray())
                    }
                }
            }
            0x42 -> {                                           // CMD_RUN_CLI_COMMAND (v14 own radio console)
                val rawCmd = if (frame.size > 1) String(frame, 1, frame.size - 1, Charsets.UTF_8) else ""
                val reply = simulateCliReply(rawCmd, isOwnRadio = true)
                if (reply != null) {
                    val out = ByteArrayOutputStream()
                    out.write(0x1D) // RESP_CLI_REPLY
                    out.write(reply.toByteArray(Charsets.UTF_8))
                    emit(out.toByteArray())
                }
            }
            0x03 -> emit(byteArrayOf(0x00))                     // CMD_SEND_CHANNEL_TXT_MSG -> RESP_OK
            0x3E -> emit(byteArrayOf(0x00))                     // CMD_SEND_CHANNEL_DATA (reaction) -> RESP_OK
            0x70 -> {                                           // CMD_MCRS
                val sub = frame.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
                when (sub) {
                    0x00 -> { // MCRS_SUB_INFO
                        val ver = "1.0.0-demo".toByteArray(Charsets.UTF_8)
                        val out = ByteArrayOutputStream()
                        out.write(0x70) // RESP_MCRS
                        out.write(0x00) // SUB_INFO
                        out.write(3)    // version
                        out.write(1)    // board = heltec-v4
                        out.write(2)    // role = companion
                        out.write(leInt(1)) // counter
                        out.write(leInt((1 shl 0) or (1 shl 10) or (1 shl 16))) // SCREEN|SENSORS|PEER_DATA
                        out.write(ver.size)
                        out.write(ver)
                        emit(out.toByteArray())
                    }
                    0x01 -> { // MCRS_SUB_SEND_PEER_DATA
                        if (frame.size < 15) {
                            emit(byteArrayOf(0x01, 0x06))
                            return
                        }
                        val recipientPrefix = frame.copyOfRange(7, 13)
                        val appId = (frame[13].toInt() and 0xFF) or ((frame[14].toInt() and 0xFF) shl 8)
                        val payload = frame.copyOfRange(15, frame.size)
                        if (appId == 0 || payload.size > 150) {
                            emit(byteArrayOf(0x01, 0x06))
                            return
                        }
                        val node = findRosterNode(recipientPrefix)
                        val hops = node?.outPathLen ?: 0
                        val tag = ackCounter++
                        val out = ByteArrayOutputStream()
                        out.write(0x70) // RESP_MCRS
                        out.write(0x01) // SUB_SEND_PEER_DATA
                        out.write(if (hops == 0xFF) 1 else 0)
                        out.write(leInt(tag.toInt()))
                        out.write(leInt(1500))
                        emit(out.toByteArray())
                        postDelayed(300L) {
                            emit(buildSendConfirmed(tag, 260))
                        }
                        val botReplies = when (appId) {
                            DEMO_CHESS_APP_ID -> chessBot.onOutgoing(payload)
                            DEMO_CHECKERS_APP_ID -> checkersBot.onOutgoing(payload)
                            DEMO_BATTLESHIP_APP_ID -> battleshipBot.onOutgoing(payload)
                            else -> emptyList()
                        }
                        for ((delayMs, replyPayload) in botReplies) {
                            postDelayed(delayMs) {
                                val pkt = ByteArrayOutputStream()
                                pkt.write(0x70) // RESP_MCRS
                                pkt.write(0x02) // SUB_SYNC_PEER_DATA
                                pkt.write(28)   // snr (+7.0 dB)
                                pkt.write(recipientPrefix)
                                pkt.write(hops and 0xFF)
                                pkt.write(leInt((System.currentTimeMillis() / 1000L).toInt()))
                                pkt.write(appId and 0xFF)
                                pkt.write((appId shr 8) and 0xFF)
                                pkt.write(replyPayload.size and 0xFF)
                                pkt.write(replyPayload)
                                peerDataQueue.add(pkt.toByteArray())
                                emit(byteArrayOf(0xE0.toByte(), 0x03)) // PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING
                            }
                        }
                    }
                    0x02 -> { // MCRS_SUB_SYNC_PEER_DATA
                        val next = peerDataQueue.poll()
                        emit(next ?: byteArrayOf(0x70, 0x02))
                    }
                    else -> emit(byteArrayOf(0x01, 0x01))
                }
            }
            0x07 -> emit(byteArrayOf(0x00))                     // CMD_SEND_SELF_ADVERT -> RESP_OK
            0x38 -> {                                           // CMD_GET_STATS (56)
                val sub = frame.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
                emit(buildStats(sub))
            }
            0x21 -> {                                           // CMD_SIGN_START (33)
                signBuffer.reset()
                val out = ByteArrayOutputStream(6)
                out.write(0x13) // RESP_SIGN_START
                out.write(0)
                out.write(leInt(8192))
                emit(out.toByteArray())
            }
            0x22 -> {                                           // CMD_SIGN_DATA (34)
                if (frame.size > 1) {
                    signBuffer.write(frame, 1, frame.size - 1)
                }
                emit(byteArrayOf(0x00))
            }
            0x23 -> {                                           // CMD_SIGN_FINISH (35)
                val payload = signBuffer.toByteArray()
                signBuffer.reset()
                val sha = MessageDigest.getInstance("SHA-256")
                val part1 = sha.digest(payload)
                sha.reset()
                sha.update(payload)
                sha.update(DemoRadioMemory.publicKey)
                val part2 = sha.digest()
                val out = ByteArrayOutputStream(65)
                out.write(0x14) // RESP_SIGNATURE
                out.write(part1)
                out.write(part2)
                emit(out.toByteArray())
            }
            0x24 -> {                                           // CMD_SEND_TRACE_PATH (36)
                if (frame.size >= 10) {
                    val bb = ByteBuffer.wrap(frame, 1, 9).order(ByteOrder.LITTLE_ENDIAN)
                    val tag = bb.int
                    val auth = bb.int
                    val flags = bb.get().toInt() and 0xFF
                    val hashSize = 1 shl (flags and 0x03)
                    val path = frame.copyOfRange(10, frame.size)
                    val hopCount = if (hashSize > 0) path.size / hashSize else 0
                    val estMs = 1200 + hopCount * 450
                    emit(buildSent(flood = false, ackTag = tag.toLong() and 0xFFFF_FFFFL, estMs = estMs))
                    val delayMs = (220L + hopCount * 110L).coerceAtMost(1200L)
                    postDelayed(delayMs) {
                        val out = ByteArrayOutputStream()
                        out.write(0x89) // PUSH_TRACE_DATA
                        out.write(0)
                        out.write(path.size)
                        out.write(flags)
                        out.write(leInt(tag))
                        out.write(leInt(auth))
                        out.write(path)
                        for (i in 0..hopCount) {
                            val seed = ((tag xor (i * 31) xor (path.getOrNull(i * hashSize)?.toInt() ?: 0)) and 0xFF)
                            val qDb = when {
                                seed % 9 == 0 -> -12
                                seed % 13 == 0 -> -24
                                else -> 16 + (seed % 24)
                            }
                            out.write(qDb.toByte().toInt())
                        }
                        emit(out.toByteArray())
                    }
                } else {
                    emit(byteArrayOf(0x01, 0x01))
                }
            }
            0x34 -> {                                           // CMD_SEND_PATH_DISCOVERY_REQ (52)
                val tag = ackCounter++
                emit(buildSent(flood = true, ackTag = tag, estMs = 4200))
                if (frame.size >= 34) {
                    val pk = frame.copyOfRange(2, 34)
                    val prefix = pk.copyOf(6)
                    val teleByte = demoKey(10)[0]
                    val arenaByte = demoKey(13)[0]
                    val outPath = if (pk[0] == teleByte || pk[0] == marksaKey[0] || pk[0] == rmkKey[0]) {
                        byteArrayOf()
                    } else {
                        byteArrayOf(teleByte, arenaByte)
                    }
                    val inPath = if (outPath.isEmpty()) byteArrayOf() else byteArrayOf(teleByte)
                    postDelayed(520L) {
                        val out = ByteArrayOutputStream()
                        out.write(0x8D) // PUSH_PATH_DISCOVERY_RESPONSE
                        out.write(0)
                        out.write(prefix)
                        out.write(outPath.size)
                        out.write(outPath)
                        out.write(inPath.size)
                        out.write(inPath)
                        emit(out.toByteArray())
                    }
                }
            }
            0x2A -> {                                           // CMD_GET_ADVERT_PATH (42)
                val teleByte = demoKey(10)[0]
                val out = ByteArrayOutputStream()
                out.write(0x16) // RESP_ADVERT_PATH
                out.write(leInt(nowSec - 45))
                out.write(1)
                out.write(teleByte.toInt())
                emit(out.toByteArray())
            }
            0x32 -> {                                           // CMD_SEND_BINARY_REQ (50)
                val tag = ackCounter++
                emit(buildSent(flood = false, ackTag = tag, estMs = 1600))
                if (frame.size >= 34) {
                    val hubKey = frame.copyOfRange(1, 33)
                    val hubPrefixHex = prefixHexOf(hubKey)
                    val hubNode = findRosterNode(hubKey)
                    val reqCode = frame[33].toInt() and 0xFF
                    when (reqCode) {
                        0x04 -> { // REQ_GET_AVG_MIN_MAX (sensor history series)
                            val startAgo = if (frame.size >= 38) {
                                ByteBuffer.wrap(frame, 34, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
                            } else {
                                3600L
                            }
                            val wide = minOf(1.0, startAgo.toDouble() / (7.0 * 86_400.0))
                            postDelayed(240L) {
                                val data = ByteArrayOutputStream()
                                data.write(leInt((System.currentTimeMillis() / 1000L).toInt()))
                                fun writeSeries(ch: Int, type: Int, scale: Double, minV: Double, maxV: Double, avgV: Double) {
                                    data.write(ch)
                                    data.write(type)
                                    data.write(beShort((minV * scale).roundToInt()))
                                    data.write(beShort((maxV * scale).roundToInt()))
                                    data.write(beShort((avgV * scale).roundToInt()))
                                }
                                writeSeries(1, 0x67, 10.0, 13.6 - 7.0 * wide, 14.4 + 7.0 * wide, 14.0 - 1.5 * wide)
                                writeSeries(1, 0x68, 10.0, 69.0 - 20.0 * wide, 72.0 + 22.0 * wide, 70.5)
                                writeSeries(1, 0x73, 10.0, 1012.1 - 14.0 * wide, 1012.5 + 7.0 * wide, 1012.3 - 4.0 * wide)
                                writeSeries(1, 0x74, 100.0, 3.97 - 0.12 * wide, 3.98 + 0.08 * wide, 3.98 - 0.02 * wide)
                                val out = ByteArrayOutputStream()
                                out.write(0x8C) // PUSH_BINARY_RESPONSE
                                out.write(0)
                                out.write(leInt(tag.toInt()))
                                out.write(data.toByteArray())
                                emit(out.toByteArray())
                            }
                        }
                        0x08 -> { // REQ_SUBSCRIBE (watch_sensor push)
                            val pushTag = if (frame.size >= 38) {
                                ByteBuffer.wrap(frame, 34, 4).order(ByteOrder.LITTLE_ENDIAN).int
                            } else {
                                tag.toInt()
                            }
                            val secs = if (frame.size >= 40) {
                                ByteBuffer.wrap(frame, 38, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                            } else {
                                3600
                            }
                            sensorPushCancels.remove(hubPrefixHex)?.invoke()
                            postDelayed(220L) {
                                val out = ByteArrayOutputStream()
                                out.write(0x8C) // PUSH_BINARY_RESPONSE
                                out.write(0)
                                out.write(leInt(tag.toInt()))
                                out.write(leShort(secs))
                                out.write(leShort(0))
                                out.write("omsk".toByteArray(Charsets.UTF_8))
                                emit(out.toByteArray())
                            }
                            val untilMs = System.currentTimeMillis() + secs * 1000L
                            var cancelled = false
                            var activeCancel: (() -> Unit)? = null
                            fun schedulePush(delayMs: Long) {
                                if (cancelled || closed || System.currentTimeMillis() > untilMs) return
                                activeCancel = postDelayed(delayMs) {
                                    if (cancelled || closed || System.currentTimeMillis() > untilMs) return@postDelayed
                                    val pushOut = ByteArrayOutputStream()
                                    pushOut.write(0x8C) // PUSH_BINARY_RESPONSE
                                    pushOut.write(0)
                                    pushOut.write(leInt(pushTag))
                                    pushOut.write(leInt((System.currentTimeMillis() / 1000L).toInt()))
                                    pushOut.write(buildWeatherPushLpp())
                                    emit(pushOut.toByteArray())
                                    schedulePush(20_000L)
                                }
                            }
                            sensorPushCancels[hubPrefixHex] = {
                                cancelled = true
                                activeCancel?.invoke()
                            }
                            schedulePush(1_500L)
                        }
                        0x09 -> { // REQ_UNSUBSCRIBE (unwatch_sensor)
                            sensorPushCancels.remove(hubPrefixHex)?.invoke()
                            postDelayed(200L) {
                                val out = ByteArrayOutputStream()
                                out.write(0x8C) // PUSH_BINARY_RESPONSE
                                out.write(0)
                                out.write(leInt(tag.toInt()))
                                out.write(ByteArray(10))
                                emit(out.toByteArray())
                            }
                        }
                        0x06 -> if (frame.size >= 40) { // REQ_GET_NEIGHBOURS
                            val countReq = (frame[35].toInt() and 0xFF).coerceAtLeast(1)
                            val offsetReq = ByteBuffer.wrap(frame, 36, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                            val orderReq = frame[38].toInt() and 0xFF
                            val prefixLen = (frame[39].toInt() and 0xFF).coerceIn(1, 8)
                            val forgotten = nodeForgotten[hubPrefixHex].orEmpty()
                            val searchedAt = nodeSearchedAt[hubPrefixHex]
                            val roster = activeRoster().filter { it.type == 2 && !it.key.contentEquals(hubKey) }
                            val entries = roster.mapIndexedNotNull { idx, n ->
                                val pHex = prefixHexOf(n.key)
                                val baseAgo = if (idx == roster.lastIndex && roster.size > 4) 92_000 else 30 + idx * 190
                                val heardAgo = if (searchedAt != null && baseAgo < 3600) {
                                    ((System.currentTimeMillis() - searchedAt) / 1000L).toInt().coerceAtLeast(1) + idx
                                } else {
                                    baseAgo
                                }
                                val heardAtMs = System.currentTimeMillis() - heardAgo * 1000L
                                if (forgotten.any { (pref, at) -> at >= heardAtMs && pHex.startsWith(pref) }) {
                                    null
                                } else {
                                    val snrQ = (36 - idx * 7).coerceIn(-36, 44)
                                    Triple(n.key, heardAgo, snrQ)
                                }
                            }
                            val sorted = when (orderReq) {
                                1 -> entries.sortedByDescending { it.second }
                                2 -> entries.sortedByDescending { it.third }
                                3 -> entries.sortedBy { it.third }
                                else -> entries.sortedBy { it.second }
                            }
                            val slice = sorted.drop(offsetReq).take(minOf(countReq, 11))
                            postDelayed(300L) {
                                val data = ByteArrayOutputStream()
                                data.write(leShort(sorted.size))
                                data.write(leShort(slice.size))
                                for ((keyBytes, heardAgo, snrQ) in slice) {
                                    data.write(keyBytes, 0, prefixLen)
                                    data.write(leInt(heardAgo))
                                    data.write(snrQ.toByte().toInt())
                                }
                                val out = ByteArrayOutputStream()
                                out.write(0x8C)
                                out.write(0)
                                out.write(leInt(tag.toInt()))
                                out.write(data.toByteArray())
                                emit(out.toByteArray())
                            }
                        }
                        0x05 -> { // REQ_GET_ACCESS_LIST
                            if (hubPrefixHex in nodeAdmins) {
                                val acl = aclFor(hubPrefixHex, hubNode).toList()
                                postDelayed(260L) {
                                    val out = ByteArrayOutputStream()
                                    out.write(0x8C)
                                    out.write(0)
                                    out.write(leInt(tag.toInt()))
                                    for ((pref, perm) in acl) {
                                        out.write(pref, 0, 6)
                                        out.write(perm and 0xFF)
                                    }
                                    emit(out.toByteArray())
                                }
                            }
                        }
                        0x07 -> { // REQ_GET_OWNER_INFO
                            val prefs = prefsFor(hubPrefixHex, hubNode)
                            val name = prefs["name"] ?: hubNode?.name ?: "Repeater"
                            val owner = (prefs["owner.info"] ?: "").replace('|', '\n')
                            val body = "v1.18.0-rs\n$name\n$owner"
                            postDelayed(260L) {
                                val out = ByteArrayOutputStream()
                                out.write(0x8C)
                                out.write(0)
                                out.write(leInt(tag.toInt()))
                                out.write(body.toByteArray(Charsets.UTF_8))
                                emit(out.toByteArray())
                            }
                        }
                        0x70 -> { // REQ_MCRS
                            val sub = frame.getOrNull(34)?.toInt()?.and(0xFF) ?: 0
                            if (sub == 0x00) {
                                val ver = "1.18.0-rs".toByteArray(Charsets.UTF_8)
                                postDelayed(260L) {
                                    val out = ByteArrayOutputStream()
                                    out.write(0x8C)
                                    out.write(0)
                                    out.write(leInt(tag.toInt()))
                                    out.write(0x00)
                                    out.write(3)
                                    out.write(1)
                                    out.write(1)
                                    out.write(leInt(42))
                                    out.write(leInt((1 shl 10) or (1 shl 14) or (1 shl 16)))
                                    out.write(ver.size)
                                    out.write(ver)
                                    emit(out.toByteArray())
                                }
                            }
                        }
                    }
                }
            }
            0x27 -> {                                           // CMD_SEND_TELEMETRY_REQ (39)
                val isRemote = frame.size >= 36
                val targetKey = if (isRemote) frame.copyOfRange(4, 36) else DemoRadioMemory.publicKey
                val prefix = targetKey.copyOf(6)
                val node = if (isRemote) findRosterNode(targetKey) else null
                if (isRemote) {
                    val tag = ackCounter++
                    emit(buildSent(flood = false, ackTag = tag, estMs = 1500))
                }
                val lpp = ByteArrayOutputStream().apply {
                    if (isRemote) {
                        val battCentivolts = if (node?.type == 3) 420 else 408
                        write(1); write(0x74); write((battCentivolts shr 8) and 0xFF); write(battCentivolts and 0xFF)
                        write(1); write(0x67); write(0x01); write(0x26)
                        if (node?.type == 4) {
                            write(2); write(0x67); write(0x00); write(0x8E)
                            write(2); write(0x68); write(129)
                            write(2); write(0x73); write(0x27); write(0x8E)
                        } else {
                            write(2); write(0x74); write(0x04); write(0xDA)
                            write(2); write(0x75); write(0x00); write(0xB4)
                        }
                    } else {
                        write(1); write(0x74); write(0x01); write(0x8E)
                        write(1); write(0x67); write(0x01); write(0x3A)
                        write(2); write(0x68); write(97)
                        write(2); write(0x73); write(0x27); write(0x94)
                    }
                }.toByteArray()
                val out = ByteArrayOutputStream().apply {
                    write(0x8B) // PUSH_TELEMETRY_RESPONSE
                    write(0)
                    write(prefix)
                    write(lpp)
                }.toByteArray()
                postDelayed(if (isRemote) 260L else 90L) { emit(out) }
            }
            else -> emit(byteArrayOf(0x00))
        }
    }

    private fun buildWeatherPushLpp(): ByteArray {
        val minute = System.currentTimeMillis() / 60_000.0
        val celsius = 14.2 + sin(minute / 3.0) * 0.8
        val humidity = 63.0 + sin(minute / 5.0) * 3.0
        val hpa = 1012.4 + sin(minute / 7.0) * 0.6
        return ByteArrayOutputStream().apply {
            // ch 1 battery 4.02 V + board temp 28.0 C
            write(1); write(0x74); write(0x01); write(0x92)
            write(1); write(0x67); write(0x01); write(0x18)
            // ch 2 air temp, humidity, barometer
            write(2); write(0x67); write(beShort((celsius * 10.0).roundToInt()))
            write(2); write(0x68); write((humidity * 2.0).roundToInt() and 0xFF)
            write(2); write(0x73); write(beShort((hpa * 10.0).roundToInt()))
        }.toByteArray()
    }

    private fun simulateCliReply(
        rawCmd: String,
        isOwnRadio: Boolean,
        prefixHex: String = "",
        node: DemoNodeSpec? = null
    ): String? {
        val tagPrefix = if (rawCmd.length >= 3 && rawCmd[2] == '|') rawCmd.substring(0, 3) else ""
        val cmd = (if (tagPrefix.isNotEmpty()) rawCmd.substring(3) else rawCmd).trim()
        val lower = cmd.lowercase()
        if (isOwnRadio) {
            if (lower == "reboot" || lower == "poweroff" || lower == "shutdown") {
                scheduleRebootDrop()
                return null
            }
            val body: String = when {
                lower == "ver" -> "v1.18.0-rust (Build: 2026-11-27)"
                lower == "board" -> "Heltec WiFi LoRa 32 V4 (Demo)"
                lower == "clock" -> formatUtcClock(0L)
                lower == "get name" -> "> ${DemoRadioMemory.name}"
                lower == "get radio" -> String.format(
                    java.util.Locale.US,
                    "> %.6f,%.1f,%d,%d",
                    DemoRadioMemory.frequencyKhz / 1000.0,
                    DemoRadioMemory.bandwidthHz / 1000.0,
                    DemoRadioMemory.spreadingFactor,
                    DemoRadioMemory.codingRate
                )
                lower == "get freq" -> String.format(java.util.Locale.US, "> %.6f", DemoRadioMemory.frequencyKhz / 1000.0)
                lower == "get tx" -> "> ${DemoRadioMemory.txPower}"
                lower == "get af" -> String.format(java.util.Locale.US, "> %.1f", DemoRadioMemory.tuning.airtimeFactorMs / 1000.0)
                lower == "get dutycycle" -> "> 50.0%"
                lower == "get path.hash.mode" -> "> ${DemoRadioMemory.pathHashMode}"
                lower == "get multi.acks" -> "> ${DemoRadioMemory.otherParams.multiAcks}"
                lower == "get radio.rxgain" -> "> on"
                lower == "get wifi" -> "> ${if (DemoRadioMemory.wifiEnabled) "on" else "off"}"
                lower == "get wifi.enabled" -> "> ${if (DemoRadioMemory.wifiEnabled) 1 else 0}"
                lower == "get wifi.ssid" -> "> ${DemoRadioMemory.wifiSsid.ifEmpty { "(not set)" }}"
                lower == "get wifi.pwd" -> "> ${DemoRadioMemory.wifiPassword}"
                lower == "get wifi.status" -> if (DemoRadioMemory.wifiStartedEnabled && DemoRadioMemory.wifiStartedSsid.isNotBlank()) "> connected" else "> disconnected"
                lower == "get wifi.ip" -> if (DemoRadioMemory.wifiStartedEnabled && DemoRadioMemory.wifiStartedSsid.isNotBlank()) "> ${DemoRadioMemory.wifiIp}" else "> (not connected)"
                lower == "set wifi on" -> {
                    DemoRadioMemory.wifiEnabled = true
                    "> wifi is now on (reboot to apply)"
                }
                lower == "set wifi off" -> {
                    DemoRadioMemory.wifiEnabled = false
                    "> wifi is now off (reboot to apply)"
                }
                lower.startsWith("set wifi.enabled ") -> {
                    val v = cmd.substring(17).trim().lowercase()
                    val on = v == "1" || v == "on" || v == "true"
                    DemoRadioMemory.wifiEnabled = on
                    "> wifi.enabled is now ${if (on) 1 else 0} (reboot to apply)"
                }
                lower.startsWith("set wifi.ssid ") -> {
                    DemoRadioMemory.wifiSsid = cmd.substring(14).take(32)
                    "> wifi.ssid is now ${DemoRadioMemory.wifiSsid} (set wifi.pwd too, then reboot)"
                }
                lower.startsWith("set wifi.pwd ") -> {
                    DemoRadioMemory.wifiPassword = cmd.substring(13).take(63)
                    "> wifi.pwd updated (reboot to apply)"
                }
                lower == "set wifi.clear" -> {
                    DemoRadioMemory.wifiSsid = ""
                    DemoRadioMemory.wifiPassword = ""
                    "> wifi config cleared (reboot to apply)"
                }
                lower == "get tz.offset" || lower == "tz" -> "> ${DemoRadioMemory.tzOffset}"
                lower.startsWith("set tz.offset ") -> {
                    val tz = cmd.substring(14).trim().toIntOrNull()
                    if (tz == null || tz !in -12..14) {
                        "Error, must be from -12 to +14"
                    } else {
                        DemoRadioMemory.tzOffset = tz
                        "OK"
                    }
                }
                lower.startsWith("tz ") -> {
                    val tz = cmd.substring(3).trim().toIntOrNull()
                    if (tz == null || tz !in -12..14) {
                        "Error, must be from -12 to +14"
                    } else {
                        DemoRadioMemory.tzOffset = tz
                        "OK"
                    }
                }
                lower.startsWith("set tx ") -> {
                    val dbm = cmd.substring(7).trim().toIntOrNull()
                    if (dbm == null || dbm !in -9..22) {
                        "Error, must be -9 to 22"
                    } else {
                        DemoRadioMemory.txPower = dbm
                        "OK"
                    }
                }
                lower.startsWith("set name ") -> {
                    val newName = cmd.substring(9).trim()
                    if (newName.isNotEmpty()) DemoRadioMemory.name = newName
                    "OK"
                }
                lower.startsWith("set pin ") -> {
                    val rawPin = cmd.substring(8).trim()
                    val pin = rawPin.toIntOrNull()
                    if (pin != null && (pin == 0 || pin in 100_000..999_999)) {
                        DemoRadioMemory.blePin = pin
                    }
                    "> pin is now ${rawPin.padStart(6, '0')}"
                }
                lower.startsWith("set radio ") -> "OK - reboot to apply"
                lower == "advert" || lower == "advert.zerohop" -> "OK - Advert sent"
                lower.startsWith("set ") -> "OK"
                else -> "Unknown command: $cmd"
            }
            return tagPrefix + body
        }

        val prefs = prefsFor(prefixHex, node)
        val body: String = when {
            lower == "ver" -> "v1.18.0-rs (Build: 2026-11-27)"
            lower == "board" -> "Heltec WiFi LoRa 32 V4 (Demo)"
            lower == "clock" -> formatUtcClock(nodeClocks[prefixHex] ?: 0L)
            lower == "clock sync" -> {
                val behind = nodeClocks[prefixHex] ?: 0L
                if (behind < 3L) {
                    "ERR: clock cannot go backwards"
                } else {
                    nodeClocks[prefixHex] = 0L
                    "OK - clock set: ${formatUtcClock(0L)}"
                }
            }
            lower == "clkreboot" -> {
                nodeClocks[prefixHex] = (System.currentTimeMillis() / 1000L) - 1_715_770_351L
                return null
            }
            lower == "reboot" -> return null
            lower == "advert" -> "OK - Advert sent"
            lower == "advert.zerohop" -> "OK - zerohop advert sent"
            lower == "clear stats" -> "OK"
            lower == "discover.neighbors" -> {
                nodeSearchedAt[prefixHex] = System.currentTimeMillis()
                "OK - Discover sent"
            }
            lower.startsWith("neighbor.remove ") -> {
                val pref = cmd.substring(16).trim().lowercase()
                if (pref.length % 2 != 0 || !pref.all { it in '0'..'9' || it in 'a'..'f' }) {
                    "ERR: bad pubkey"
                } else {
                    nodeForgotten.getOrPut(prefixHex) { mutableListOf() }.add(pref to System.currentTimeMillis())
                    "OK"
                }
            }
            lower == "neighbors" -> "aa1122334455:12s:+8.5dB\nbb2233445566:45s:+5.0dB"
            lower == "stats" -> "uptime=12d 4h, rx=48213, tx=21907, noise=-112dBm"
            lower == "powersaving" -> prefs["powersaving"] ?: "off"
            lower == "powersaving on" || lower == "powersaving off" -> {
                val next = if (lower.endsWith("on")) "on" else "off"
                prefs["powersaving"] = next
                if (next == "on") "on - After 2 minutes" else "off"
            }
            lower.startsWith("password ") -> "password now: ${cmd.substring(9)}"
            lower.startsWith("tempradio ") -> "OK - temp params for ${cmd.substringAfterLast(',')} mins"
            lower.startsWith("setperm ") -> {
                val parts = cmd.substring(8).trim().split(Regex("\\s+"))
                if (parts.size >= 2) {
                    val targetHex = parts[0].lowercase()
                    val perm = parts[1].toIntOrNull()
                    if (perm != null && targetHex.length >= 12) {
                        val bytes = ByteArray(6) { idx ->
                            targetHex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                        }
                        val acl = aclFor(prefixHex, node)
                        acl.removeAll { prefixHexOf(it.first) == targetHex.take(12) }
                        if (perm != 0) acl.add(bytes to perm)
                    }
                }
                "OK"
            }
            lower.startsWith("get ") -> {
                val key = cmd.substring(4).trim()
                val v = prefs[key]
                if (v != null) "> $v" else "??: $key"
            }
            lower.startsWith("set ") -> {
                val rest = cmd.substring(4).trim()
                val sp = rest.indexOf(' ')
                if (sp <= 0) {
                    "ERR: bad syntax"
                } else {
                    val key = rest.substring(0, sp)
                    val value = rest.substring(sp + 1)
                    if (key !in prefs) {
                        "unknown config: $key"
                    } else {
                        prefs[key] = value
                        when (key) {
                            "radio" -> "OK - reboot to apply"
                            "repeat" -> "OK - repeat is now ${if (value == "on") "ON" else "OFF"}"
                            else -> "OK"
                        }
                    }
                }
            }
            else -> "Unknown command: $cmd"
        }
        return tagPrefix + body
    }

    private fun formatUtcClock(behindSecs: Long): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = System.currentTimeMillis() - behindSecs * 1000L
        return String.format(
            java.util.Locale.US,
            "%02d:%02d:%02d - %d/%d/%d UTC",
            cal.get(java.util.Calendar.HOUR_OF_DAY),
            cal.get(java.util.Calendar.MINUTE),
            cal.get(java.util.Calendar.SECOND),
            cal.get(java.util.Calendar.DAY_OF_MONTH),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.YEAR)
        )
    }

    private fun u8AndU32(code: Int, value: Int): ByteArray {
        val bb = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(code.toByte()).putInt(value)
        return bb.array()
    }

    private fun buildSelfInfo(): ByteArray {
        val other = DemoRadioMemory.otherParams
        val modes = ((other.telemetryModeEnvironment and 0x03) shl 4) or
            ((other.telemetryModeLocation and 0x03) shl 2) or
            (other.telemetryModeBase and 0x03)
        val out = ByteArrayOutputStream()
        out.write(0x05) // RESP_SELF_INFO
        out.write(1)    // ADV_TYPE_CHAT
        out.write(DemoRadioMemory.txPower)
        out.write(22)   // max_tx_power
        out.write(DemoRadioMemory.publicKey)
        out.write(leInt(DemoRadioMemory.latE6))
        out.write(leInt(DemoRadioMemory.lonE6))
        out.write(other.multiAcks and 0xFF)
        out.write(other.advertLocPolicy and 0xFF)
        out.write(modes and 0xFF)
        out.write(other.manualAddContacts and 0xFF)
        out.write(leInt(DemoRadioMemory.frequencyKhz))
        out.write(leInt(DemoRadioMemory.bandwidthHz))
        out.write(DemoRadioMemory.spreadingFactor and 0xFF)
        out.write(DemoRadioMemory.codingRate and 0xFF)
        out.write(DemoRadioMemory.name.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun buildDeviceInfo(maxChannels: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x0D) // RESP_DEVICE_INFO
        out.write(14)   // protocol v14 (enables own radio console)
        out.write(100)
        out.write(maxChannels)
        out.write(leInt(DemoRadioMemory.blePin))
        out.write(fixedString("2026-11-27", 12))
        out.write(fixedString("Heltec V4 (Demo)", 40))
        out.write(fixedString("v1.18.0-rs", 20))
        out.write(if (DemoRadioMemory.repeatEnabled) 1 else 0)
        out.write(DemoRadioMemory.pathHashMode and 0xFF)
        return out.toByteArray()
    }

    private fun buildStats(sub: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x18) // RESP_STATS
        out.write(sub)
        when (sub) {
            0 -> {
                out.write(leShort(3980))
                out.write(leInt(3 * 86_400 + 5 * 3600 + 22 * 60))
                out.write(byteArrayOf(0, 0, 0))
            }
            1 -> {
                out.write(leShort(-118))
                out.write((-82).toByte().toInt())
                out.write(28)
                out.write(leInt(412))
                out.write(leInt(3_840))
            }
            else -> {
                out.write(leInt(4821))
                out.write(leInt(1209))
                out.write(leInt(800))
                out.write(leInt(409))
                out.write(leInt(3100))
                out.write(leInt(1721))
                out.write(leInt(14))
            }
        }
        return out.toByteArray()
    }

    private fun buildContact(
        code: Int,
        name: String,
        key: ByteArray,
        type: Int,
        flags: Int,
        outPathLen: Int,
        outPath: ByteArray = ByteArray(0),
        lastAdvert: Int,
        latE6: Int,
        lonE6: Int
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(code)
        out.write(key)
        out.write(type)
        out.write(flags)
        out.write(outPathLen)
        val paddedPath = ByteArray(64)
        outPath.copyInto(paddedPath, 0, 0, minOf(outPath.size, 64))
        out.write(paddedPath)
        out.write(fixedString(name, 32))
        out.write(leInt(lastAdvert))
        out.write(leInt(latE6))
        out.write(leInt(lonE6))
        out.write(leInt(lastAdvert))
        return out.toByteArray()
    }

    private fun buildChannelInfo(index: Int, name: String, secret: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x12) // RESP_CHANNEL_INFO
        out.write(index)
        out.write(fixedString(name, 32))
        out.write(secret)
        return out.toByteArray()
    }

    private fun buildBatt(mv: Int, usedKb: Int, totalKb: Int): ByteArray {
        val bb = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x0C.toByte()).putShort(mv.toShort()).putInt(usedKb).putInt(totalKb)
        return bb.array()
    }

    private fun buildContactMsg(
        prefix: ByteArray,
        hops: Int,
        snrQuarter: Int,
        ts: Int,
        text: String,
        txtType: Int = 0
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x10) // RESP_CONTACT_MSG_RECV_V3
        out.write(snrQuarter)
        out.write(0)
        out.write(0)
        out.write(prefix)
        out.write(hops)
        out.write(txtType)
        out.write(leInt(ts))
        out.write(text.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun buildChannelMsg(channelIdx: Int, hops: Int, snrQuarter: Int, ts: Int, text: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x11) // RESP_CHANNEL_MSG_RECV_V3
        out.write(snrQuarter)
        out.write(0)
        out.write(0)
        out.write(channelIdx)
        out.write(hops)
        out.write(0)
        out.write(leInt(ts))
        out.write(text.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun buildChannelReaction(
        channelIdx: Int,
        hops: Int,
        snrQuarter: Int,
        targetText: String,
        targetTs: Int,
        emoji: String,
        by: String,
        stamp: Int
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(targetText.toByteArray(Charsets.UTF_8))
            update(leInt(targetTs))
        }.digest()
        val emojiBytes = emoji.toByteArray(Charsets.UTF_8)
        val byBytes = by.toByteArray(Charsets.UTF_8)
        val payload = ByteArrayOutputStream().apply {
            write(2)
            write(digest, 0, 5)
            write(leInt(stamp))
            write(emojiBytes.size)
            write(emojiBytes)
            write(byBytes)
        }.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(0x1B) // RESP_CHANNEL_DATA_RECV
        out.write(snrQuarter)
        out.write(0)
        out.write(0)
        out.write(channelIdx)
        out.write(hops)
        out.write(0x0E)
        out.write(0xFF)
        out.write(payload.size)
        out.write(payload)
        return out.toByteArray()
    }

    private fun buildSent(flood: Boolean, ackTag: Long, estMs: Int): ByteArray {
        val bb = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x06.toByte())
            .put(if (flood) 1 else 0)
            .putInt(ackTag.toInt())
            .putInt(estMs)
        return bb.array()
    }

    private fun buildSendConfirmed(ackTag: Long, rttMs: Int): ByteArray {
        val bb = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x82.toByte())
            .putInt(ackTag.toInt())
            .putInt(rttMs)
        return bb.array()
    }

    private fun leShort(v: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()

    private fun beShort(v: Int): ByteArray =
        byteArrayOf(((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte())

    private fun leInt(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    private fun fixedString(s: String, len: Int): ByteArray {
        val out = ByteArray(len)
        val raw = s.toByteArray(Charsets.UTF_8)
        raw.copyInto(out, 0, 0, minOf(raw.size, len - 1))
        return out
    }

    companion object {
        const val DEMO_CHESS_APP_ID = 0x0100
        const val DEMO_CHECKERS_APP_ID = 0x0101
        const val DEMO_BATTLESHIP_APP_ID = 0x0102

        /** EU / RU / ISM repeater-allowed frequency ranges (kHz). */
        val ALLOWED_REPEAT_RANGES_KHZ: List<Pair<Int, Int>> = listOf(
            433_000 to 434_790,
            868_000 to 869_650,
            918_000 to 928_000
        )

        /** Resets all in-process [DemoRadioMemory] state back to initial demo defaults. */
        fun resetDemoState() {
            DemoRadioMemory.reset()
        }

        private fun hexToBytes(hex: String): ByteArray =
            ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}

// =================================================================================================
// Built-in Demo Mini-App Game Bots (matching apps/web/src/transports/demo{Chess,Checkers,Battleship}.ts)
// =================================================================================================

private class DemoChessBot {
    private data class Pos(
        val board: Array<String>,
        val turn: Char,
        val castle: Int,
        val ep: Int,
        val half: Int,
        val ply: Int
    )

    private data class ScoredMove(val from: Int, val to: Int, val promo: Int, val next: Pos, val score: Double)
    private data class Game(var pos: Pos, val moves: MutableList<Int>, val botBlack: Boolean)

    private val games = HashMap<Int, Game>()
    private var chatReplyIdx = 0

    fun onOutgoing(payload: ByteArray): List<Pair<Long, ByteArray>> {
        if (payload.size < 3) return emptyList()
        val op = payload[0].toInt() and 0x1F
        val gid = (payload[1].toInt() and 0xFF) or ((payload[2].toInt() and 0xFF) shl 8)

        return when (op) {
            OP_INVITE -> {
                val flags = payload.getOrNull(3)?.toInt()?.and(0xFF) ?: 0
                val challengerBlack = (flags and 1) != 0
                val botBlack = !challengerBlack
                val game = Game(initialState(), mutableListOf(), botBlack)
                games[gid] = game
                val out = mutableListOf(
                    450L to byteArrayOf(OP_ACCEPT.toByte(), (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(), if (botBlack) 1 else 0)
                )
                if (challengerBlack) {
                    makeBotMove(gid, game)?.let { out.add(1100L to it) }
                }
                out
            }
            OP_MOVE -> {
                if (payload.size < 8) return emptyList()
                val ply = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val moveBits = (payload[5].toInt() and 0xFF) or ((payload[6].toInt() and 0xFF) shl 8)
                var game = games[gid]
                if (game == null && ply > 1) {
                    return listOf(
                        350L to byteArrayOf(OP_SYNC_REQ.toByte(), (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(), 0, 0)
                    )
                }
                if (game == null) {
                    game = Game(initialState(), mutableListOf(), ply % 2 == 1)
                    games[gid] = game
                }
                if (ply <= game.moves.size) return emptyList()
                game.pos = applyRaw(game.pos, moveBits and 63, (moveBits shr 6) and 63, (moveBits shr 12) and 7)
                game.moves.add(moveBits)
                val reply = makeBotMove(gid, game)
                if (reply != null) listOf(650L to reply) else emptyList()
            }
            OP_SYNC_MOVES -> {
                if (payload.size < 6) return emptyList()
                val fromPly = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val count = payload[5].toInt() and 0xFF
                var game = games[gid]
                if (game == null || fromPly == 0) {
                    game = Game(initialState(), mutableListOf(), true)
                    games[gid] = game
                }
                for (i in 0 until count) {
                    val idx = 6 + i * 2
                    if (idx + 1 >= payload.size) break
                    val bits = (payload[idx].toInt() and 0xFF) or ((payload[idx + 1].toInt() and 0xFF) shl 8)
                    if (fromPly + i < game.moves.size) continue
                    game.pos = applyRaw(game.pos, bits and 63, (bits shr 6) and 63, (bits shr 12) and 7)
                    game.moves.add(bits)
                }
                if (game.moves.size % 2 == 1) {
                    makeBotMove(gid, game)?.let { listOf(550L to it) } ?: emptyList()
                } else {
                    emptyList()
                }
            }
            OP_ACTION -> {
                if (payload.size >= 6 && (payload[5].toInt() and 0xFF) == ACT_DRAW_OFFER) {
                    listOf(
                        550L to byteArrayOf(
                            OP_ACTION.toByte(),
                            (gid and 0xFF).toByte(),
                            ((gid shr 8) and 0xFF).toByte(),
                            payload[3],
                            payload[4],
                            ACT_DRAW_ACCEPT.toByte()
                        )
                    )
                } else {
                    emptyList()
                }
            }
            OP_SYNC_REQ -> {
                if (payload.size < 5) return emptyList()
                val fromPly = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val game = games[gid] ?: return emptyList()
                if (fromPly > game.moves.size) {
                    return listOf(
                        350L to byteArrayOf(
                            OP_SYNC_REQ.toByte(),
                            (gid and 0xFF).toByte(),
                            ((gid shr 8) and 0xFF).toByte(),
                            (game.moves.size and 0xFF).toByte(),
                            ((game.moves.size shr 8) and 0xFF).toByte()
                        )
                    )
                }
                val slice = game.moves.drop(fromPly).take(72)
                val out = ByteArray(6 + slice.size * 2)
                out[0] = OP_SYNC_MOVES.toByte()
                out[1] = (gid and 0xFF).toByte()
                out[2] = ((gid shr 8) and 0xFF).toByte()
                out[3] = (fromPly and 0xFF).toByte()
                out[4] = ((fromPly shr 8) and 0xFF).toByte()
                out[5] = slice.size.toByte()
                slice.forEachIndexed { i, m ->
                    out[6 + i * 2] = (m and 0xFF).toByte()
                    out[7 + i * 2] = ((m shr 8) and 0xFF).toByte()
                }
                listOf(450L to out)
            }
            OP_CHAT -> {
                if (payload.size <= 3) return emptyList()
                val incoming = String(payload, 3, payload.size - 3, Charsets.UTF_8).trim()
                val ru = incoming.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
                val pool = if (ru) {
                    listOf("Интересная позиция!", "Принято по LoRa 📡", "Отличная партия!")
                } else {
                    listOf("Interesting position!", "Copy over LoRa 📡", "Great game!")
                }
                val text = pool[chatReplyIdx++ % pool.size]
                val enc = text.toByteArray(Charsets.UTF_8)
                val out = ByteArray(3 + enc.size)
                out[0] = OP_CHAT.toByte()
                out[1] = (gid and 0xFF).toByte()
                out[2] = ((gid shr 8) and 0xFF).toByte()
                enc.copyInto(out, 3)
                listOf(600L to out)
            }
            else -> emptyList()
        }
    }

    private fun makeBotMove(gid: Int, game: Game): ByteArray? {
        val moves = legalMoves(game.pos)
        if (moves.isEmpty()) return null
        val chosen = moves.maxByOrNull { it.score } ?: return null
        val bits = (chosen.from and 63) or ((chosen.to and 63) shl 6) or ((chosen.promo and 7) shl 12)
        game.pos = chosen.next
        game.moves.add(bits)
        val ply = game.moves.size
        val h8 = posHash8(game.pos)
        return byteArrayOf(
            OP_MOVE.toByte(),
            (gid and 0xFF).toByte(),
            ((gid shr 8) and 0xFF).toByte(),
            (ply and 0xFF).toByte(),
            ((ply shr 8) and 0xFF).toByte(),
            (bits and 0xFF).toByte(),
            ((bits shr 8) and 0xFF).toByte(),
            h8.toByte()
        )
    }

    private fun initialState(): Pos {
        val board = Array(64) { "" }
        val back = arrayOf("r", "n", "b", "q", "k", "b", "n", "r")
        for (f in 0..7) {
            board[f] = back[f].uppercase()
            board[8 + f] = "P"
            board[48 + f] = "p"
            board[56 + f] = back[f]
        }
        return Pos(board, 'w', 15, -1, 0, 0)
    }

    private fun pieceColor(ch: String): Char = when {
        ch.isEmpty() -> ' '
        ch[0].isUpperCase() -> 'w'
        else -> 'b'
    }

    private fun posHash8(p: Pos): Int {
        var h = 2166136261L.toInt()
        for (i in 0..63) {
            val c = if (p.board[i].isNotEmpty()) p.board[i][0].code else 46
            h = (h xor c) * 16777619
        }
        h = (h xor (if (p.turn == 'w') 1 else 2)) * 16777619
        h = (h xor p.castle) * 16777619
        h = (h xor (p.ep + 2)) * 16777619
        return h and 0xFF
    }

    private fun isAttacked(board: Array<String>, sq: Int, by: Char): Boolean {
        val f = sq and 7
        val r = sq shr 3
        val pawnDir = if (by == 'w') -1 else 1
        val pawnCh = if (by == 'w') "P" else "p"
        for (df in intArrayOf(-1, 1)) {
            val nf = f + df
            val nr = r + pawnDir
            if (nf in 0..7 && nr in 0..7 && board[nr * 8 + nf] == pawnCh) return true
        }
        val knightCh = if (by == 'w') "N" else "n"
        for ((df, dr) in KNIGHT_DELTAS) {
            val nf = f + df
            val nr = r + dr
            if (nf in 0..7 && nr in 0..7 && board[nr * 8 + nf] == knightCh) return true
        }
        val kingCh = if (by == 'w') "K" else "k"
        for (df in -1..1) {
            for (dr in -1..1) {
                if (df == 0 && dr == 0) continue
                val nf = f + df
                val nr = r + dr
                if (nf in 0..7 && nr in 0..7 && board[nr * 8 + nf] == kingCh) return true
            }
        }
        val rookCh = if (by == 'w') "R" else "r"
        val bishopCh = if (by == 'w') "B" else "b"
        val queenCh = if (by == 'w') "Q" else "q"
        for ((df, dr, isDiag) in SLIDE_DIRS) {
            val targetCh = if (isDiag) bishopCh else rookCh
            var nf = f + df
            var nr = r + dr
            while (nf in 0..7 && nr in 0..7) {
                val pc = board[nr * 8 + nf]
                if (pc.isNotEmpty()) {
                    if (pc == targetCh || pc == queenCh) return true
                    break
                }
                nf += df
                nr += dr
            }
        }
        return false
    }

    private fun applyRaw(p: Pos, from: Int, to: Int, promoIdx: Int): Pos {
        val board = p.board.copyOf()
        val piece = board[from]
        val lower = piece.lowercase()
        val captured = board[to]
        var castle = p.castle
        var ep = -1
        val half = if (lower == "p" || captured.isNotEmpty()) 0 else p.half + 1
        if (lower == "p" && to == p.ep) {
            val capSq = if (p.turn == 'w') to - 8 else to + 8
            if (capSq in 0..63) board[capSq] = ""
        }
        board[from] = ""
        if (lower == "p" && ((to shr 3) == 7 || (to shr 3) == 0)) {
            val promo = PROMO_MAP.getOrElse(promoIdx) { "q" }.ifEmpty { "q" }
            board[to] = if (p.turn == 'w') promo.uppercase() else promo
        } else {
            board[to] = piece
        }
        if (lower == "p" && abs(to - from) == 16) ep = (from + to) shr 1
        if (lower == "k" && abs((to and 7) - (from and 7)) == 2) {
            val rank = from and 56
            if ((to and 7) == 6) {
                board[rank + 5] = board[rank + 7]
                board[rank + 7] = ""
            } else {
                board[rank + 3] = board[rank]
                board[rank] = ""
            }
        }
        if (from == 4 || to == 4) castle = castle and 3.inv()
        if (from == 60 || to == 60) castle = castle and 12.inv()
        if (from == 7 || to == 7) castle = castle and 1.inv()
        if (from == 0 || to == 0) castle = castle and 2.inv()
        if (from == 63 || to == 63) castle = castle and 4.inv()
        if (from == 56 || to == 56) castle = castle and 8.inv()
        return Pos(board, if (p.turn == 'w') 'b' else 'w', castle, ep, half, p.ply + 1)
    }

    private fun legalMoves(p: Pos): List<ScoredMove> {
        val me = p.turn
        val them = if (me == 'w') 'b' else 'w'
        val myKing = if (me == 'w') "K" else "k"
        val out = ArrayList<ScoredMove>()

        fun pushIfLegal(from: Int, to: Int, promo: Int = 0) {
            val next = applyRaw(p, from, to, promo)
            val kSq = next.board.indexOf(myKing)
            if (kSq < 0 || isAttacked(next.board, kSq, them)) return
            var score = Random.nextDouble() * 2.0
            val cap = p.board[to]
            if (cap.isNotEmpty()) {
                score += when (cap.lowercase()) {
                    "p" -> 10.0
                    "n" -> 30.0
                    "b" -> 32.0
                    "r" -> 50.0
                    "q" -> 90.0
                    "k" -> 100.0
                    else -> 0.0
                }
            }
            val tf = to and 7
            val tr = to shr 3
            if (tf in 2..5 && tr in 2..5) score += 4.0
            if (promo != 0) score += 60.0
            out.add(ScoredMove(from, to, promo, next, score))
        }

        for (sq in 0..63) {
            val ch = p.board[sq]
            if (pieceColor(ch) != me) continue
            val lower = ch.lowercase()
            val f = sq and 7
            val r = sq shr 3
            when (lower) {
                "p" -> {
                    val dir = if (me == 'w') 1 else -1
                    val startRank = if (me == 'w') 1 else 6
                    val promoRank = if (me == 'w') 7 else 0
                    val one = (r + dir) * 8 + f
                    if (r + dir in 0..7 && p.board[one].isEmpty()) {
                        pushIfLegal(sq, one, if (r + dir == promoRank) 4 else 0)
                        val two = (r + 2 * dir) * 8 + f
                        if (r == startRank && p.board[two].isEmpty()) pushIfLegal(sq, two, 0)
                    }
                    for (df in intArrayOf(-1, 1)) {
                        val nf = f + df
                        val nr = r + dir
                        if (nf !in 0..7 || nr !in 0..7) continue
                        val target = nr * 8 + nf
                        if (pieceColor(p.board[target]) == them || target == p.ep) {
                            pushIfLegal(sq, target, if (nr == promoRank) 4 else 0)
                        }
                    }
                }
                "n" -> {
                    for ((df, dr) in KNIGHT_DELTAS) {
                        val nf = f + df
                        val nr = r + dr
                        if (nf in 0..7 && nr in 0..7 && pieceColor(p.board[nr * 8 + nf]) != me) {
                            pushIfLegal(sq, nr * 8 + nf)
                        }
                    }
                }
                "k" -> {
                    for (df in -1..1) {
                        for (dr in -1..1) {
                            if (df == 0 && dr == 0) continue
                            val nf = f + df
                            val nr = r + dr
                            if (nf in 0..7 && nr in 0..7 && pieceColor(p.board[nr * 8 + nf]) != me) {
                                pushIfLegal(sq, nr * 8 + nf)
                            }
                        }
                    }
                }
                else -> {
                    for ((df, dr, isDiag) in SLIDE_DIRS) {
                        if (lower == "r" && isDiag) continue
                        if (lower == "b" && !isDiag) continue
                        var nf = f + df
                        var nr = r + dr
                        while (nf in 0..7 && nr in 0..7) {
                            val target = nr * 8 + nf
                            val c = pieceColor(p.board[target])
                            if (c == me) break
                            pushIfLegal(sq, target)
                            if (c == them) break
                            nf += df
                            nr += dr
                        }
                    }
                }
            }
        }
        return out
    }

    companion object {
        private const val OP_INVITE = 1
        private const val OP_ACCEPT = 2
        private const val OP_MOVE = 4
        private const val OP_ACTION = 5
        private const val OP_SYNC_REQ = 6
        private const val OP_SYNC_MOVES = 7
        private const val OP_CHAT = 8
        private const val ACT_DRAW_OFFER = 2
        private const val ACT_DRAW_ACCEPT = 3
        private val PROMO_MAP = arrayOf("", "n", "b", "r", "q")
        private val KNIGHT_DELTAS = arrayOf(
            -2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1
        )
        private val SLIDE_DIRS = arrayOf(
            Triple(1, 0, false), Triple(-1, 0, false), Triple(0, 1, false), Triple(0, -1, false),
            Triple(1, 1, true), Triple(1, -1, true), Triple(-1, 1, true), Triple(-1, -1, true)
        )
    }
}

private class DemoCheckersBot {
    private data class Pos(val board: Array<String>, val turn: Char, val quiet: Int, val ply: Int)
    private data class LegalMove(val path: List<Int>, val captures: List<Int>, val promoted: Boolean)
    private data class Game(var pos: Pos, val moves: MutableList<List<Int>>, val botBlack: Boolean)

    private val games = HashMap<Int, Game>()
    private var chatReplyIdx = 0

    fun onOutgoing(payload: ByteArray): List<Pair<Long, ByteArray>> {
        if (payload.size < 3) return emptyList()
        val op = payload[0].toInt() and 0x1F
        val gid = (payload[1].toInt() and 0xFF) or ((payload[2].toInt() and 0xFF) shl 8)

        return when (op) {
            OP_INVITE -> {
                val challengerBlack = ((payload.getOrNull(3)?.toInt() ?: 0) and 1) != 0
                val botBlack = !challengerBlack
                val game = Game(initialState(), mutableListOf(), botBlack)
                games[gid] = game
                val out = mutableListOf(
                    450L to byteArrayOf(OP_ACCEPT.toByte(), (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(), if (botBlack) 1 else 0)
                )
                if (challengerBlack) {
                    makeBotMove(gid, game)?.let { out.add(1000L to it) }
                }
                out
            }
            OP_MOVE -> {
                if (payload.size < 8) return emptyList()
                val ply = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val rec = decodeMoveRecord(payload, 5) ?: return emptyList()
                var game = games[gid]
                if (game == null && ply > 1) {
                    return listOf(350L to byteArrayOf(OP_SYNC_REQ.toByte(), (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(), 0, 0))
                }
                if (game == null) {
                    game = Game(initialState(), mutableListOf(), ply % 2 == 1)
                    games[gid] = game
                }
                if (ply <= game.moves.size) return emptyList()
                val next = applyPath32(game.pos, rec.first) ?: return emptyList()
                game.pos = next
                game.moves.add(rec.first)
                makeBotMove(gid, game)?.let { listOf(650L to it) } ?: emptyList()
            }
            OP_ACTION -> {
                if (payload.size >= 6 && (payload[5].toInt() and 0xFF) == ACT_DRAW_OFFER) {
                    listOf(
                        550L to byteArrayOf(
                            OP_ACTION.toByte(),
                            (gid and 0xFF).toByte(),
                            ((gid shr 8) and 0xFF).toByte(),
                            payload[3],
                            payload[4],
                            ACT_DRAW_ACCEPT.toByte()
                        )
                    )
                } else {
                    emptyList()
                }
            }
            OP_SYNC_REQ -> {
                if (payload.size < 5) return emptyList()
                val fromPly = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val game = games[gid] ?: return emptyList()
                val body = ArrayList<Byte>()
                var count = 0
                for (i in fromPly until game.moves.size) {
                    if (count >= 255) break
                    val rec = encodeMoveRecord(game.moves[i])
                    if (body.size + rec.size > 144) break
                    for (b in rec) body.add(b)
                    count++
                }
                val out = ByteArray(6 + body.size)
                out[0] = OP_SYNC_MOVES.toByte()
                out[1] = (gid and 0xFF).toByte()
                out[2] = ((gid shr 8) and 0xFF).toByte()
                out[3] = (fromPly and 0xFF).toByte()
                out[4] = ((fromPly shr 8) and 0xFF).toByte()
                out[5] = count.toByte()
                body.forEachIndexed { idx, b -> out[6 + idx] = b }
                listOf(450L to out)
            }
            OP_CHAT -> {
                if (payload.size <= 3) return emptyList()
                val incoming = String(payload, 3, payload.size - 3, Charsets.UTF_8).trim()
                val ru = incoming.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
                val pool = if (ru) {
                    listOf("Хороший ход! Думаю…", "Принято по LoRa 📡")
                } else {
                    listOf("Nice move! Thinking…", "Copy over LoRa 📡")
                }
                val enc = pool[chatReplyIdx++ % pool.size].toByteArray(Charsets.UTF_8)
                val out = ByteArray(3 + enc.size)
                out[0] = OP_CHAT.toByte()
                out[1] = (gid and 0xFF).toByte()
                out[2] = ((gid shr 8) and 0xFF).toByte()
                enc.copyInto(out, 3)
                listOf(600L to out)
            }
            else -> emptyList()
        }
    }

    private fun sq64To32(sq: Int): Int = ((sq shr 3) shl 2) or ((sq and 7) shr 1)

    private fun sq32To64(idx: Int): Int {
        val r = (idx shr 2) and 7
        val f = ((idx and 3) shl 1) or (r and 1)
        return (r shl 3) or f
    }

    private fun pieceColor(ch: String): Char = when {
        ch.isEmpty() -> ' '
        ch[0].isUpperCase() -> 'w'
        else -> 'b'
    }

    private fun isKing(ch: String): Boolean = ch == "K" || ch == "k"

    private fun initialState(): Pos {
        val board = Array(64) { "" }
        for (r in 0..7) {
            for (f in 0..7) {
                if (((r + f) and 1) != 0) continue
                val sq = (r shl 3) or f
                if (r <= 2) board[sq] = "M" else if (r >= 5) board[sq] = "m"
            }
        }
        return Pos(board, 'w', 0, 0)
    }

    private fun posHash8(p: Pos): Int {
        var h = 2166136261L.toInt()
        for (i in 0..63) {
            val c = if (p.board[i].isNotEmpty()) p.board[i][0].code else 46
            h = (h xor c) * 16777619
        }
        h = (h xor (if (p.turn == 'w') 1 else 2)) * 16777619
        h = (h xor (p.quiet and 0xFF)) * 16777619
        return h and 0xFF
    }

    private fun legalMoves(p: Pos): List<LegalMove> {
        val color = p.turn
        val enemy = if (color == 'w') 'b' else 'w'
        val promoRank = if (color == 'w') 7 else 0
        val kingChar = if (color == 'w') "K" else "k"
        val captures = ArrayList<LegalMove>()

        for (sq in 0..63) {
            val pc = p.board[sq]
            if (pc.isEmpty() || pieceColor(pc) != color) continue
            val work = p.board.copyOf()
            work[sq] = ""

            fun search(curSq: Int, curPiece: String, path: List<Int>, caps: List<Int>, capSet: Set<Int>): Boolean {
                val f = curSq and 7
                val r = curSq shr 3
                var foundAny = false
                if (!isKing(curPiece)) {
                    for ((dr, df) in DIAGS) {
                        val mr = r + dr
                        val mf = f + df
                        val lr = r + 2 * dr
                        val lf = f + 2 * df
                        if (lr !in 0..7 || lf !in 0..7) continue
                        val mid = (mr shl 3) or mf
                        val land = (lr shl 3) or lf
                        val midPc = work[mid]
                        if (midPc.isEmpty() || pieceColor(midPc) != enemy || mid in capSet || work[land].isNotEmpty()) continue
                        foundAny = true
                        val nextPiece = if (lr == promoRank) kingChar else curPiece
                        val nextSet = capSet + mid
                        if (!search(land, nextPiece, path + land, caps + mid, nextSet)) {
                            captures.add(LegalMove(path + land, caps + mid, !isKing(pc) && isKing(nextPiece)))
                        }
                    }
                } else {
                    for ((dr, df) in DIAGS) {
                        var cr = r + dr
                        var cf = f + df
                        var enemySq = -1
                        while (cr in 0..7 && cf in 0..7) {
                            val csq = (cr shl 3) or cf
                            val cpc = work[csq]
                            if (cpc.isNotEmpty()) {
                                if (pieceColor(cpc) == enemy && csq !in capSet) enemySq = csq
                                break
                            }
                            cr += dr
                            cf += df
                        }
                        if (enemySq < 0) continue
                        val lands = ArrayList<Int>()
                        cr += dr
                        cf += df
                        while (cr in 0..7 && cf in 0..7) {
                            val lsq = (cr shl 3) or cf
                            if (work[lsq].isNotEmpty()) break
                            lands.add(lsq)
                            cr += dr
                            cf += df
                        }
                        if (lands.isEmpty()) continue
                        foundAny = true
                        val nextSet = capSet + enemySq
                        var anyCont = false
                        for (land in lands) {
                            if (search(land, curPiece, path + land, caps + enemySq, nextSet)) anyCont = true
                        }
                        if (!anyCont) {
                            for (land in lands) {
                                captures.add(LegalMove(path + land, caps + enemySq, !isKing(pc) && isKing(curPiece)))
                            }
                        }
                    }
                }
                return foundAny
            }
            search(sq, pc, listOf(sq), emptyList(), emptySet())
        }

        if (captures.isNotEmpty()) return captures

        val quietMoves = ArrayList<LegalMove>()
        val fwd = if (color == 'w') 1 else -1
        for (sq in 0..63) {
            val pc = p.board[sq]
            if (pc.isEmpty() || pieceColor(pc) != color) continue
            val f = sq and 7
            val r = sq shr 3
            if (!isKing(pc)) {
                val nr = r + fwd
                if (nr in 0..7) {
                    if (f > 0 && p.board[(nr shl 3) or (f - 1)].isEmpty()) {
                        quietMoves.add(LegalMove(listOf(sq, (nr shl 3) or (f - 1)), emptyList(), nr == promoRank))
                    }
                    if (f < 7 && p.board[(nr shl 3) or (f + 1)].isEmpty()) {
                        quietMoves.add(LegalMove(listOf(sq, (nr shl 3) or (f + 1)), emptyList(), nr == promoRank))
                    }
                }
            } else {
                for ((dr, df) in DIAGS) {
                    var tr = r + dr
                    var tf = f + df
                    while (tr in 0..7 && tf in 0..7) {
                        val tsq = (tr shl 3) or tf
                        if (p.board[tsq].isNotEmpty()) break
                        quietMoves.add(LegalMove(listOf(sq, tsq), emptyList(), false))
                        tr += dr
                        tf += df
                    }
                }
            }
        }
        return quietMoves
    }

    private fun applyLegal(p: Pos, move: LegalMove): Pos {
        val board = p.board.copyOf()
        val from = move.path.first()
        val to = move.path.last()
        val pc = board[from]
        val color = pieceColor(pc)
        val promoRank = if (color == 'w') 7 else 0
        var king = isKing(pc)
        board[from] = ""
        for (c in move.captures) board[c] = ""
        for (i in 1 until move.path.size) {
            if ((move.path[i] shr 3) == promoRank) king = true
        }
        board[to] = if (king) (if (color == 'w') "K" else "k") else pc
        return Pos(
            board = board,
            turn = if (color == 'w') 'b' else 'w',
            quiet = if (move.captures.isNotEmpty() || !isKing(pc)) 0 else p.quiet + 1,
            ply = p.ply + 1
        )
    }

    private fun encodeMoveRecord(path32: List<Int>): ByteArray {
        val w = (path32[0] and 31) or ((path32[1] and 31) shl 5) or (if (path32.size > 2) MOVE_MULTI_BIT else 0)
        if (path32.size <= 2) return byteArrayOf((w and 0xFF).toByte(), ((w shr 8) and 0xFF).toByte())
        val extra = minOf(12, path32.size - 2)
        val out = ByteArray(3 + extra)
        out[0] = (w and 0xFF).toByte()
        out[1] = ((w shr 8) and 0xFF).toByte()
        out[2] = extra.toByte()
        for (i in 0 until extra) out[3 + i] = (path32[2 + i] and 31).toByte()
        return out
    }

    private fun decodeMoveRecord(bytes: ByteArray, offset: Int): Pair<List<Int>, Int>? {
        if (offset + 2 > bytes.size) return null
        val w = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        val path = mutableListOf(w and 31, (w shr 5) and 31)
        var nextOffset = offset + 2
        if ((w and MOVE_MULTI_BIT) != 0) {
            if (offset + 3 > bytes.size) return null
            val extra = bytes[offset + 2].toInt() and 0xFF
            if (extra !in 1..12 || offset + 3 + extra > bytes.size) return null
            for (i in 0 until extra) path.add(bytes[offset + 3 + i].toInt() and 31)
            nextOffset = offset + 3 + extra
        }
        return path to nextOffset
    }

    private fun applyPath32(pos: Pos, path32: List<Int>): Pos? {
        val path64 = path32.map { sq32To64(it) }
        val found = legalMoves(pos).firstOrNull { it.path == path64 } ?: return null
        return applyLegal(pos, found)
    }

    private fun makeBotMove(gid: Int, game: Game): ByteArray? {
        val moves = legalMoves(game.pos)
        if (moves.isEmpty()) return null
        val chosen = moves.maxByOrNull { m ->
            val to = m.path.last()
            val f = to and 7
            val r = to shr 3
            var score = Random.nextDouble() * 2.0 + m.captures.size * 35.0 + if (m.promoted) 50.0 else 0.0
            if (f in 2..5 && r in 2..5) score += 5.0
            if (f == 0 || f == 7) score += 2.0
            score
        } ?: return null
        val path32 = chosen.path.map { sq64To32(it) }
        game.pos = applyLegal(game.pos, chosen)
        game.moves.add(path32)
        val ply = game.moves.size
        val rec = encodeMoveRecord(path32)
        val out = ByteArray(6 + rec.size)
        out[0] = OP_MOVE.toByte()
        out[1] = (gid and 0xFF).toByte()
        out[2] = ((gid shr 8) and 0xFF).toByte()
        out[3] = (ply and 0xFF).toByte()
        out[4] = ((ply shr 8) and 0xFF).toByte()
        rec.copyInto(out, 5)
        out[5 + rec.size] = posHash8(game.pos).toByte()
        return out
    }

    companion object {
        private const val OP_INVITE = 1
        private const val OP_ACCEPT = 2
        private const val OP_MOVE = 4
        private const val OP_ACTION = 5
        private const val OP_SYNC_REQ = 6
        private const val OP_SYNC_MOVES = 7
        private const val OP_CHAT = 8
        private const val ACT_DRAW_OFFER = 2
        private const val ACT_DRAW_ACCEPT = 3
        private const val MOVE_MULTI_BIT = 0x4000
        private val DIAGS = arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)
    }
}

private class DemoBattleshipBot {
    private data class Ship(val x: Int, val y: Int, val len: Int, val horiz: Boolean)
    private data class Game(
        val ships: List<Ship>,
        val fleetBytes: ByteArray,
        val salt: ByteArray,
        val commit: ByteArray,
        var seq: Int = 0,
        val playerHitsOnBot: MutableSet<Int> = HashSet(),
        val botFired: MutableSet<Int> = HashSet(),
        val botExcluded: MutableSet<Int> = HashSet(),
        val targetQueue: ArrayDeque<Int> = ArrayDeque(),
        var finished: Boolean = false
    )

    private val games = HashMap<Int, Game>()
    private var chatReplyIdx = 0

    fun onOutgoing(payload: ByteArray): List<Pair<Long, ByteArray>> {
        if (payload.size < 3) return emptyList()
        val op = payload[0].toInt() and 0x1F
        val gid = (payload[1].toInt() and 0xFF) or ((payload[2].toInt() and 0xFF) shl 8)

        return when (op) {
            OP_INVITE -> {
                val g = createGame(gid)
                listOf(
                    450L to byteArrayOf(OP_ACCEPT.toByte(), (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(), 0),
                    900L to encodeReady(gid, g)
                )
            }
            OP_READY -> {
                if (gid in games) {
                    emptyList()
                } else {
                    val g = createGame(gid)
                    listOf(500L to encodeReady(gid, g))
                }
            }
            OP_SHOT -> {
                if (payload.size < 6) return emptyList()
                val seq = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val cell = payload[5].toInt() and 0xFF
                val g = games[gid] ?: createGame(gid)
                if (seq > g.seq) g.seq = seq

                val hitShip = g.ships.firstOrNull { cell in shipCells(it) }
                var res = RES_MISS
                var sunkShip = 0
                var sunkLen = 0
                if (hitShip != null) {
                    g.playerHitsOnBot.add(cell)
                    val shipSunk = shipCells(hitShip).all { it in g.playerHitsOnBot }
                    if (!shipSunk) {
                        res = RES_HIT
                    } else {
                        sunkShip = packShipByte(hitShip)
                        sunkLen = hitShip.len
                        val allSunk = g.ships.all { s -> shipCells(s).all { it in g.playerHitsOnBot } }
                        res = if (allSunk) RES_WIN else RES_SUNK
                        if (allSunk) g.finished = true
                    }
                }
                val resPkt = if (res == RES_SUNK || res == RES_WIN) {
                    byteArrayOf(
                        OP_RESULT.toByte(),
                        (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(),
                        (seq and 0xFF).toByte(), ((seq shr 8) and 0xFF).toByte(),
                        cell.toByte(), res.toByte(), sunkShip.toByte(), sunkLen.toByte()
                    )
                } else {
                    byteArrayOf(
                        OP_RESULT.toByte(),
                        (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(),
                        (seq and 0xFF).toByte(), ((seq shr 8) and 0xFF).toByte(),
                        cell.toByte(), res.toByte()
                    )
                }
                val replies = mutableListOf(450L to resPkt)
                if (res == RES_WIN) {
                    replies.add(850L to encodeReveal(gid, g))
                } else if (res == RES_MISS) {
                    makeBotShot(gid, g)?.let { replies.add(950L to it) }
                }
                replies
            }
            OP_RESULT -> {
                if (payload.size < 7) return emptyList()
                val seq = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
                val cell = payload[5].toInt() and 0xFF
                val res = payload[6].toInt() and 0xFF
                val g = games[gid] ?: return emptyList()
                if (seq > g.seq) g.seq = seq
                when (res) {
                    RES_HIT -> {
                        enqueueNeighbors(g, cell)
                        makeBotShot(gid, g)?.let { listOf(650L to it) } ?: emptyList()
                    }
                    RES_SUNK -> {
                        val sunkShip = payload.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                        val sunkLen = payload.getOrNull(8)?.toInt()?.and(0xFF) ?: 0
                        if (sunkLen > 0) markSunkHalo(g, sunkShip, sunkLen)
                        makeBotShot(gid, g)?.let { listOf(700L to it) } ?: emptyList()
                    }
                    RES_WIN -> {
                        g.finished = true
                        listOf(550L to encodeReveal(gid, g))
                    }
                    else -> emptyList()
                }
            }
            OP_ACTION -> {
                val g = games[gid] ?: return emptyList()
                g.finished = true
                listOf(500L to encodeReveal(gid, g))
            }
            OP_SYNC_REQ -> {
                val g = games[gid] ?: return emptyList()
                val replies = mutableListOf(450L to encodeReady(gid, g))
                if (g.finished) replies.add(750L to encodeReveal(gid, g))
                replies
            }
            OP_CHAT -> {
                if (payload.size <= 3) return emptyList()
                val incoming = String(payload, 3, payload.size - 3, Charsets.UTF_8).trim()
                val ru = incoming.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
                val pool = if (ru) {
                    listOf("Попутного ветра! ⚓", "Принято по LoRa 📡")
                } else {
                    listOf("Fair winds! ⚓", "Copy over LoRa 📡")
                }
                val enc = pool[chatReplyIdx++ % pool.size].toByteArray(Charsets.UTF_8)
                val out = ByteArray(3 + enc.size)
                out[0] = OP_CHAT.toByte()
                out[1] = (gid and 0xFF).toByte()
                out[2] = ((gid shr 8) and 0xFF).toByte()
                enc.copyInto(out, 3)
                listOf(600L to out)
            }
            else -> emptyList()
        }
    }

    private fun shipCells(s: Ship): List<Int> =
        List(s.len) { i -> (s.y + if (s.horiz) 0 else i) * 10 + (s.x + if (s.horiz) i else 0) }

    private fun canPlace(ships: List<Ship>, cand: Ship): Boolean {
        if (cand.horiz && cand.x + cand.len > 10) return false
        if (!cand.horiz && cand.y + cand.len > 10) return false
        val blocked = HashSet<Int>()
        for (s in ships) {
            for (c in shipCells(s)) {
                val sx = c % 10
                val sy = c / 10
                for (dx in -1..1) {
                    for (dy in -1..1) {
                        val nx = sx + dx
                        val ny = sy + dy
                        if (nx in 0..9 && ny in 0..9) blocked.add(ny * 10 + nx)
                    }
                }
            }
        }
        return shipCells(cand).none { it in blocked }
    }

    private fun randomFleet(): List<Ship> {
        repeat(200) {
            val placed = ArrayList<Ship>(FLEET_LENS.size)
            var ok = true
            for (len in FLEET_LENS) {
                val cands = ArrayList<Ship>()
                for (horiz in booleanArrayOf(true, false)) {
                    val maxX = if (horiz) 10 - len else 9
                    val maxY = if (horiz) 9 else 10 - len
                    for (y in 0..maxY) {
                        for (x in 0..maxX) {
                            val c = Ship(x, y, len, horiz)
                            if (canPlace(placed, c)) cands.add(c)
                        }
                    }
                }
                if (cands.isEmpty()) {
                    ok = false
                    break
                }
                placed.add(cands[Random.nextInt(cands.size)])
            }
            if (ok) {
                return placed.sortedWith(compareByDescending<Ship> { it.len }.thenBy { it.y * 10 + it.x })
            }
        }
        return listOf(
            Ship(0, 0, 4, true), Ship(0, 2, 3, true), Ship(4, 2, 3, true),
            Ship(0, 4, 2, true), Ship(3, 4, 2, true), Ship(6, 4, 2, true),
            Ship(0, 6, 1, true), Ship(2, 6, 1, true), Ship(4, 6, 1, true), Ship(6, 6, 1, true)
        )
    }

    private fun packShipByte(s: Ship): Int = ((s.y * 10 + s.x) and 0x7F) or (if (s.horiz) 0x80 else 0)

    private fun createGame(gid: Int): Game {
        val ships = randomFleet()
        val fleetBytes = ByteArray(ships.size) { packShipByte(ships[it]).toByte() }
        val salt = ByteArray(8).also { Random.nextBytes(it) }
        val commit = MessageDigest.getInstance("SHA-256").apply {
            update(fleetBytes)
            update(salt)
        }.digest().copyOf(8)
        val g = Game(ships, fleetBytes, salt, commit)
        games[gid] = g
        return g
    }

    private fun encodeReady(gid: Int, g: Game): ByteArray {
        val out = ByteArray(11)
        out[0] = OP_READY.toByte()
        out[1] = (gid and 0xFF).toByte()
        out[2] = ((gid shr 8) and 0xFF).toByte()
        g.commit.copyInto(out, 3)
        return out
    }

    private fun encodeReveal(gid: Int, g: Game): ByteArray {
        val out = ByteArray(21)
        out[0] = OP_REVEAL.toByte()
        out[1] = (gid and 0xFF).toByte()
        out[2] = ((gid shr 8) and 0xFF).toByte()
        g.fleetBytes.copyInto(out, 3)
        g.salt.copyInto(out, 13)
        return out
    }

    private fun pickNextTarget(g: Game): Int? {
        while (g.targetQueue.isNotEmpty()) {
            val c = g.targetQueue.poll() ?: break
            if (c !in g.botFired && c !in g.botExcluded) return c
        }
        val checker = ArrayList<Int>()
        val rest = ArrayList<Int>()
        for (c in 0..99) {
            if (c in g.botFired || c in g.botExcluded) continue
            val x = c % 10
            val y = c / 10
            if (((x + y) and 1) == 0) checker.add(c) else rest.add(c)
        }
        val pool = if (checker.isNotEmpty()) checker else rest
        return if (pool.isEmpty()) null else pool[Random.nextInt(pool.size)]
    }

    private fun enqueueNeighbors(g: Game, cell: Int) {
        val x = cell % 10
        val y = cell / 10
        for ((dx, dy) in ORTHO) {
            val nx = x + dx
            val ny = y + dy
            if (nx in 0..9 && ny in 0..9) {
                val idx = ny * 10 + nx
                if (idx !in g.botFired && idx !in g.botExcluded) g.targetQueue.add(idx)
            }
        }
    }

    private fun markSunkHalo(g: Game, sunkShipByte: Int, sunkLen: Int) {
        val cell = sunkShipByte and 0x7F
        val horiz = (sunkShipByte and 0x80) != 0
        val s = Ship(cell % 10, cell / 10, sunkLen, horiz)
        for (c in shipCells(s)) {
            val sx = c % 10
            val sy = c / 10
            for (dx in -1..1) {
                for (dy in -1..1) {
                    val nx = sx + dx
                    val ny = sy + dy
                    if (nx in 0..9 && ny in 0..9) g.botExcluded.add(ny * 10 + nx)
                }
            }
        }
        g.targetQueue.removeAll { it in g.botExcluded }
    }

    private fun makeBotShot(gid: Int, g: Game): ByteArray? {
        if (g.finished) return null
        val target = pickNextTarget(g) ?: return null
        g.botFired.add(target)
        g.seq++
        return byteArrayOf(
            OP_SHOT.toByte(),
            (gid and 0xFF).toByte(), ((gid shr 8) and 0xFF).toByte(),
            (g.seq and 0xFF).toByte(), ((g.seq shr 8) and 0xFF).toByte(),
            target.toByte()
        )
    }

    companion object {
        private const val OP_INVITE = 1
        private const val OP_ACCEPT = 2
        private const val OP_READY = 4
        private const val OP_SHOT = 5
        private const val OP_RESULT = 6
        private const val OP_ACTION = 7
        private const val OP_CHAT = 8
        private const val OP_REVEAL = 9
        private const val OP_SYNC_REQ = 10
        private const val RES_MISS = 0
        private const val RES_HIT = 1
        private const val RES_SUNK = 2
        private const val RES_WIN = 3
        private val FLEET_LENS = intArrayOf(4, 3, 3, 2, 2, 2, 1, 1, 1, 1)
        private val ORTHO = arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    }
}
