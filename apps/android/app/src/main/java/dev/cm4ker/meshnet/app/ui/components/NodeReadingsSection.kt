package dev.cm4ker.meshnet.app.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.model.BatterySampleRecord
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.LppReadingRecord
import dev.cm4ker.meshnet.app.model.NodeRawStatusRecord
import dev.cm4ker.meshnet.app.model.NodeStatsData
import dev.cm4ker.meshnet.app.model.NodeStatsRecord
import dev.cm4ker.meshnet.app.model.ReadingSampleRecord
import dev.cm4ker.meshnet.app.model.RemoteJobRecord
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SensorThreshold
import dev.cm4ker.meshnet.app.model.SensorWatchData
import dev.cm4ker.meshnet.app.model.StatusSampleRecord
import dev.cm4ker.meshnet.app.model.TelemetryRecord
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Pure unit conversion & LPP type helpers ported 1-to-1 from:
 * - `apps/web/src/lib/units.ts`
 * - `crates/meshcore-protocol/src/lpp.rs`
 */
object SensorUnitMath {
    const val MMHG_PER_HPA: Double = 100.0 / 133.322387415
    const val F_PER_C: Double = 1.8

    fun temperatureIn(celsius: Double, unitTemp: String): Double =
        if (unitTemp == OmmeshAppPrefs.UNIT_TEMP_F) celsius * F_PER_C + 32.0 else celsius

    fun temperatureUnitKey(unitTemp: String): String =
        if (unitTemp == OmmeshAppPrefs.UNIT_TEMP_F) "node.unit.fahrenheit" else "node.unit.celsius"

    fun pressureIn(hpa: Double, unitPressure: String): Double =
        if (unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) hpa * MMHG_PER_HPA else hpa

    fun pressureUnitKey(unitPressure: String): String =
        if (unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) "node.unit.mmHg" else "node.unit.hectopascal"

    /** Exact port of `crates/meshcore-protocol/src/lpp.rs#lpp_type_name`. */
    fun lppTypeName(code: Int): String = when (code and 0xFF) {
        0x00 -> "digitalIn"
        0x01 -> "digitalOut"
        0x02 -> "analogIn"
        0x03 -> "analogOut"
        0x64 -> "genericSensor"
        0x65 -> "luminosity"
        0x66 -> "presence"
        0x67 -> "temperature"
        0x68 -> "humidity"
        0x71 -> "accelerometer"
        0x73 -> "barometer"
        0x74 -> "voltage"
        0x75 -> "current"
        0x76 -> "frequency"
        0x78 -> "percentage"
        0x79 -> "altitude"
        0x7D -> "concentration"
        0x80 -> "power"
        0x82 -> "distance"
        0x83 -> "energy"
        0x84 -> "direction"
        0x85 -> "unixTime"
        0x86 -> "gyrometer"
        0x87 -> "colour"
        0x88 -> "gps"
        0x8E -> "switch"
        else -> "unknown"
    }
}

/**
 * Pure sensor push threshold helpers ported 1-to-1 from:
 * - `apps/web/src/lib/sensorPush.ts`
 * - `packages/meshcore/src/protocol/push.ts`
 */
object SensorPushCatalog {
    const val PUSH_THRESHOLD_BYTES: Int = 14
    const val SELF_CHANNEL: Int = 1

    data class PushTarget(
        val channel: Int,
        val type: String
    )

    private data class StepSpec(
        val values: List<Double>,
        val unitKey: String?,
        val per: Double = 1.0
    )

    private val THRESHOLD_SIZES: Map<String, Int> = mapOf(
        "temperature" to 4,
        "humidity" to 3,
        "barometer" to 4,
        "voltage" to 4,
        "current" to 4,
        "luminosity" to 4,
        "analogIn" to 4,
        "altitude" to 4,
        "power" to 4,
        "concentration" to 4,
        "percentage" to 3
    )

    private val BASE_STEPS: LinkedHashMap<String, StepSpec> = linkedMapOf(
        "temperature" to StepSpec(listOf(0.2, 0.5, 1.0, 2.0), "node.unit.celsius"),
        "humidity" to StepSpec(listOf(1.0, 2.0, 5.0, 10.0), "node.unit.percent"),
        "barometer" to StepSpec(listOf(0.5, 1.0, 2.0, 5.0), "node.unit.hectopascal"),
        "luminosity" to StepSpec(listOf(10.0, 50.0, 100.0, 500.0), "node.unit.lux"),
        "power" to StepSpec(listOf(1.0, 5.0, 10.0, 50.0), "node.unit.watt"),
        "current" to StepSpec(listOf(0.01, 0.05, 0.1, 0.5), "node.unit.ampere"),
        "voltage" to StepSpec(listOf(0.02, 0.05, 0.1, 0.2), "node.unit.volt"),
        "percentage" to StepSpec(listOf(1.0, 5.0, 10.0, 20.0), "node.unit.percent"),
        "analogIn" to StepSpec(listOf(0.1, 0.5, 1.0, 5.0), null)
    )

    private val ORDER: List<String> = BASE_STEPS.keys.toList()

    fun thresholdBytes(type: String): Int = THRESHOLD_SIZES[type] ?: 4

    fun pushTargets(readings: List<LppReadingRecord>): List<PushTarget> {
        val found = ArrayList<PushTarget>()
        for (r in readings) {
            if (r.type !in BASE_STEPS) continue
            if (r.channel == SELF_CHANNEL && r.type != "voltage") continue
            val target = PushTarget(r.channel, r.type)
            if (found.none { it.channel == target.channel && it.type == target.type }) {
                found.add(target)
            }
        }
        return found.sortedWith(
            compareBy<PushTarget> { p ->
                val ord = ORDER.indexOf(p.type).let { if (it < 0) 50 else it }
                (if (p.channel == SELF_CHANNEL) 100 else 0) + ord
            }.thenBy { it.channel }
        )
    }

    private fun shownSteps(type: String, unitTemp: String, unitPressure: String): StepSpec {
        if (type == "barometer" && unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) {
            return StepSpec(listOf(0.5, 1.0, 2.0, 5.0), "node.unit.mmHg", SensorUnitMath.MMHG_PER_HPA)
        }
        if (type == "temperature" && unitTemp == OmmeshAppPrefs.UNIT_TEMP_F) {
            return StepSpec(listOf(0.5, 1.0, 2.0, 5.0), "node.unit.fahrenheit", SensorUnitMath.F_PER_C)
        }
        return BASE_STEPS[type] ?: StepSpec(emptyList(), null, 1.0)
    }

    fun thresholdSteps(type: String, unitTemp: String, unitPressure: String): List<Double> {
        val spec = shownSteps(type, unitTemp, unitPressure)
        return if (spec.per == 1.0) spec.values else spec.values.map { v -> round((v / spec.per) * 10.0) / 10.0 }
    }

    fun stepsWith(steps: List<Double>, kept: Double?): List<Double> =
        if (kept == null || steps.any { abs(it - kept) < 1e-6 }) steps else (steps + kept).sorted()

    fun deltaLabel(
        type: String,
        value: Double,
        unitTemp: String,
        unitPressure: String,
        lang: String = OmmeshI18n.currentLang
    ): String {
        val spec = shownSteps(type, unitTemp, unitPressure)
        val sensorSteps = thresholdSteps(type, unitTemp, unitPressure)
        val idx = sensorSteps.indexOfFirst { abs(it - value) < 1e-6 }
        val shown = if (idx in spec.values.indices) spec.values[idx] else value * spec.per
        val maxDigits = if (spec.per == 1.0) 2 else 1
        val numStr = formatNumberRu(shown, maxDigits, 0)
        return if (spec.unitKey != null) "$numStr ${OmmeshI18n.t(spec.unitKey, lang = lang)}" else numStr
    }

    fun fits(chosen: List<SensorThreshold>, target: PushTarget): Boolean {
        val used = chosen
            .filterNot { it.channel == target.channel && it.type == target.type }
            .sumOf { thresholdBytes(it.type) }
        return used + thresholdBytes(target.type) <= PUSH_THRESHOLD_BYTES
    }

    fun defaultThresholds(
        readings: List<LppReadingRecord>,
        unitTemp: String,
        unitPressure: String
    ): List<SensorThreshold> {
        val chosen = ArrayList<SensorThreshold>()
        for (target in pushTargets(readings)) {
            if (!fits(chosen, target)) continue
            val steps = thresholdSteps(target.type, unitTemp, unitPressure)
            val delta = steps.getOrNull(1) ?: steps.firstOrNull() ?: continue
            chosen.add(SensorThreshold(channel = target.channel, type = target.type, delta = delta))
        }
        return chosen
    }

    fun withThreshold(
        chosen: List<SensorThreshold>,
        target: PushTarget,
        delta: Double?
    ): List<SensorThreshold> {
        val at = chosen.indexOfFirst { it.channel == target.channel && it.type == target.type }
        if (delta == null) {
            return if (at < 0) chosen else chosen.filterIndexed { i, _ -> i != at }
        }
        if (at >= 0) {
            return chosen.mapIndexed { i, c -> if (i == at) c.copy(delta = delta) else c }
        }
        return chosen + SensorThreshold(channel = target.channel, type = target.type, delta = delta)
    }
}

/**
 * Pure formatting and calculation helpers ported 1-to-1 from:
 * - `apps/web/src/lib/format.ts` (`steadyMv`, `statusBattery`, `lowCharge`, `errorShare`, `powerWatts`)
 * - `apps/web/src/components/NodeReadings.tsx` (`batteryTile`, `duration`, `airTiles`)
 * - `apps/web/src/components/Readings.tsx` (`setTitle`, `tilesOf`, `dayLine`)
 */
object NodeReadingsMath {
    const val STEADY_MS: Long = 30L * 60L * 1000L
    const val DAY_MS: Long = 24L * 3600L * 1000L
    const val FALLING_MV: Int = 50
    const val LOW_CHARGE_PERCENT: Int = 20
    const val SELF_CHANNEL: Int = 1

    data class BatteryChoice(
        val id: String,
        val label: String,
        val hint: String
    )

    fun batteryTypes(lang: String = OmmeshI18n.currentLang): List<BatteryChoice> = listOf(
        BatteryChoice("liion", "Li-ion / LiPo", OmmeshI18n.t("radio.battery.liionHint", lang = lang)),
        BatteryChoice("linear", OmmeshI18n.t("radio.battery.linear", lang = lang), OmmeshI18n.t("radio.battery.linearHint", lang = lang)),
        BatteryChoice("lifepo4", "LiFePO4", OmmeshI18n.t("radio.battery.lifepo4Hint", lang = lang)),
        BatteryChoice("naion", "Na-ion", OmmeshI18n.t("radio.battery.naionHint", lang = lang)),
        BatteryChoice("lto1s", "LTO 1S", OmmeshI18n.t("radio.battery.lto1sHint", lang = lang)),
        BatteryChoice("lto2s", "LTO 2S", OmmeshI18n.t("radio.battery.lto2sHint", lang = lang)),
        BatteryChoice("none", OmmeshI18n.t("radio.battery.none", lang = lang), OmmeshI18n.t("radio.battery.noneHint", lang = lang))
    )

    val BATTERY_TYPES: List<BatteryChoice>
        get() = batteryTypes()

    fun batteryTypeLabel(id: String, lang: String = OmmeshI18n.currentLang): String =
        batteryTypes(lang).firstOrNull { it.id == id }?.label ?: id

    /** Weighted mean voltage over the 30 minutes leading up to the latest sample. */
    fun steadyMv(samples: List<BatterySampleRecord>, latest: Int): Int {
        val lastAt = samples.lastOrNull()?.atMs ?: 0L
        val since = lastAt - STEADY_MS
        var sum = 0L
        var count = 0L
        for (s in samples) {
            if (s.atMs < since || s.mv <= 0) continue
            val w = s.n.coerceAtLeast(1).toLong()
            sum += s.mv.toLong() * w
            count += w
        }
        return if (count > 0L) (sum.toDouble() / count.toDouble()).roundToInt() else latest
    }

    fun statusBattery(history: List<StatusSampleRecord>?): List<BatterySampleRecord> {
        if (history.isNullOrEmpty()) return emptyList()
        return history.mapNotNull { s ->
            val mv = s.batteryMv ?: return@mapNotNull null
            BatterySampleRecord(atMs = s.atMs, mv = mv, n = 1)
        }
    }

    fun lowCharge(mv: Int, type: String = "liion"): Boolean {
        if (mv <= 0 || type == "none") return false
        val pct = DomainHelpers.batteryPercent(type, mv) ?: return false
        return pct <= LOW_CHARGE_PERCENT
    }

    fun errorShare(errors: Long, received: Long): Double? =
        if (errors > 0L && (errors + received) > 0L) {
            (errors.toDouble() / (errors + received).toDouble()) * 100.0
        } else {
            null
        }

    fun powerWatts(channel: Int, rawWatts: Double, readings: List<LppReadingRecord>): Double {
        var volts: Double? = null
        var amps: Double? = null
        for (r in readings) {
            if (r.channel != channel) continue
            when (r.type) {
                "voltage" -> volts = r.value
                "current" -> amps = r.value
            }
        }
        return if (volts != null && amps != null) volts * amps else rawWatts
    }

    fun voltsText(mv: Int): String =
        OmmeshI18n.t("common.volts", "value" to formatNumberRu(mv / 1000.0, 2))

    fun voltsDoubleText(volts: Double): String =
        OmmeshI18n.t("common.volts", "value" to formatNumberRu(volts, 2))

    fun ampsText(amps: Double): String =
        if (abs(amps) < 1.0) {
            "${(amps * 1000.0).roundToInt()} ${OmmeshI18n.t("node.unit.milliampere")}"
        } else {
            "${formatNumberRu(amps, 2)} ${OmmeshI18n.t("node.unit.ampere")}"
        }

    fun durationRu(secs: Long): String {
        val s = secs.coerceAtLeast(0L)
        return when {
            s >= 86_400L -> OmmeshI18n.t("node.duration.days", "days" to (s / 86_400L), "hours" to ((s % 86_400L) / 3600L))
            s >= 3_600L -> OmmeshI18n.t("node.duration.hours", "hours" to (s / 3_600L), "minutes" to ((s % 3_600L) / 60L))
            else -> OmmeshI18n.t("node.duration.minutes", "minutes" to (s / 60L))
        }
    }

    fun batteryWeekRange(history: List<BatterySampleRecord>): String? {
        if (history.size < 2) return null
        val first = history.first()
        val last = history.last()
        val falling = first.mv - last.mv >= FALLING_MV
        val lowest = history.minOf { it.mv }
        val highest = history.maxOf { it.mv }
        return when {
            falling -> "${formatNumberRu(first.mv / 1000.0, 2)} → ${voltsText(last.mv)}"
            highest - lowest < 10 -> voltsText(last.mv)
            else -> "${formatNumberRu(lowest / 1000.0, 2)}–${voltsText(highest)}"
        }
    }

    fun selfVoltsMv(readings: List<LppReadingRecord>?): Int? {
        val r = readings?.firstOrNull { it.channel == SELF_CHANNEL && it.type == "voltage" } ?: return null
        val v = r.value ?: return null
        return (v * 1000.0).roundToInt()
    }

    fun setTitleRu(channel: Int, list: List<LppReadingRecord>): String {
        if (channel == SELF_CHANNEL) return OmmeshI18n.t("radio.readings.device")
        val hasVolt = list.any { it.type == "voltage" }
        val hasCurr = list.any { it.type == "current" }
        if (hasVolt && hasCurr) return OmmeshI18n.t("radio.readings.supply")
        if (list.any { it.type == "temperature" || it.type == "humidity" || it.type == "barometer" }) {
            return OmmeshI18n.t("radio.readings.air")
        }
        return OmmeshI18n.t("radio.readings.sensor")
    }

    fun lppLabelRu(type: String): String {
        val known = setOf(
            "digitalIn", "digitalOut", "analogIn", "analogOut", "genericSensor",
            "luminosity", "presence", "temperature", "humidity", "accelerometer",
            "barometer", "voltage", "current", "frequency", "percentage",
            "altitude", "concentration", "power", "distance", "energy",
            "direction", "unixTime", "gyrometer", "colour", "gps", "switch"
        )
        return if (type in known) OmmeshI18n.t("radio.readings.$type") else OmmeshI18n.t("radio.readings.unknown")
    }

    fun clearedLineToastRu(line: String, chosenBatteryType: String?): String = when {
        line == "battery" -> OmmeshI18n.t(
            if (chosenBatteryType == "none") "node.readings.cleared.voltage" else "node.readings.cleared.battery"
        )
        line == "noise" -> OmmeshI18n.t("node.readings.cleared.noise")
        line.endsWith(":current") -> OmmeshI18n.t("node.readings.cleared.current")
        else -> OmmeshI18n.t("node.readings.cleared.voltage")
    }
}

private data class ReadingSparkData(
    val values: List<Double>,
    val times: List<Long>,
    val unit: String,
    val digits: Int,
    val day: Boolean = false
)

private data class ReadingTileUi(
    val id: String,
    val label: String,
    val value: String,
    val unit: String? = null,
    val sub: String? = null,
    val subActionLabel: String? = null,
    val onSubAction: (() -> Unit)? = null,
    val low: Boolean = false,
    val wide: Boolean = false,
    val line: ReadingSparkData? = null,
    val onClick: (() -> Unit)? = null,
    val clearLineKey: String? = null
)

/**
 * Exact 1-to-1 port of `NodeReadings` (`apps/web/src/components/NodeReadings.tsx` + `Readings.tsx`):
 * - For Repeaters and Rooms: two groups (`БАТАРЕЯ И ДАТЧИКИ` and `СТАТИСТИКА`).
 * - For People and Sensors: single `ПОКАЗАНИЯ` group.
 */
@Composable
fun NodeReadingsSection(
    contact: ContactRecord,
    online: Boolean,
    selfInfo: SelfInfo?,
    nodeStats: NodeStatsRecord?,
    nodeStatsRaw: NodeRawStatusRecord?,
    telemetry: TelemetryRecord?,
    statusHistory: List<StatusSampleRecord>,
    batteryHistory: List<BatterySampleRecord>,
    readingHistory: Map<String, List<ReadingSampleRecord>>,
    remoteActive: RemoteJobRecord?,
    onSheet: Boolean = false,
    onRequestTelemetry: () -> Unit,
    onRequestStatus: () -> Unit,
    onRestartLine: (line: String, toastMessage: String) -> Unit,
    onShowOnMap: (() -> Unit)? = null,
    signedIn: Boolean = false,
    admin: Boolean = false,
    deviceFwCode: Int = 0,
    sensorWatch: SensorWatchData? = null,
    onOpenHistory: (() -> Unit)? = null,
    onOpenSensorPush: (() -> Unit)? = null,
    onWatchSensor: ((thresholdsJson: String) -> Unit)? = null,
    onUnwatchSensor: (() -> Unit)? = null,
    onOpenConsole: (() -> Unit)? = null,
    onShowErrorToast: ((text: String, detail: String?, actionLabel: String?, onAction: (() -> Unit)?) -> Unit)? = null
) {
    val context = LocalContext.current
    val lang = LocalOmmeshLang.current
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val unitTemp = appPrefs.unitTemp
    val unitPressure = appPrefs.unitPressure
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val key = contact.publicKey.lowercase()
    val name = contact.name.ifBlank { contact.publicKey.take(12) }
    val statusNode = contact.type == 2 || contact.type == 3

    val latestTelemetry by rememberUpdatedState(telemetry)
    val latestRemoteActive by rememberUpdatedState(remoteActive)
    val latestSensorWatch by rememberUpdatedState(sensorWatch)

    var chosenBattery by remember(key) { mutableStateOf(readChosenBatteryType(prefs, key)) }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, changedKey ->
            if (changedKey == null || changedKey == "battery_type_$key") {
                chosenBattery = readChosenBatteryType(p, key)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    var showBatterySheet by remember(key) { mutableStateOf(false) }
    var lineSheetTarget by remember(key) { mutableStateOf<Triple<String, ReadingSparkData, String>?>(null) }
    var silentAt by remember(key) { mutableStateOf<Long?>(null) }
    var telemetryWaiting by remember(key) { mutableStateOf(false) }
    var pushBusy by remember(key) { mutableStateOf(false) }

    val statusSamples = remember(statusHistory) { NodeReadingsMath.statusBattery(statusHistory) }
    val history: List<BatterySampleRecord> = if (statusNode) statusSamples else batteryHistory
    val stats = nodeStats?.stats
    val fromStatus = if (nodeStats != null && stats != null && stats.batteryMv > 0) {
        stats.batteryMv to nodeStats.atMs
    } else null
    val telemetryMv = remember(telemetry) { NodeReadingsMath.selfVoltsMv(telemetry?.readings) }
    val fromTelemetry = if (telemetry != null && telemetryMv != null && telemetryMv > 0) {
        telemetryMv to telemetry.atMs
    } else null
    val batteryPair: Pair<Int, Long>? = when {
        fromStatus != null && fromTelemetry != null ->
            if (fromStatus.second >= fromTelemetry.second) fromStatus else fromTelemetry
        else -> fromStatus ?: fromTelemetry
    }
    val mv = remember(batteryPair, fromTelemetry, batteryHistory, statusSamples) {
        val pair = batteryPair ?: return@remember null
        val src = if (pair === fromTelemetry) batteryHistory else statusSamples
        NodeReadingsMath.steadyMv(src, pair.first)
    }

    val batteryTiles: List<ReadingTileUi> = remember(mv, history, chosenBattery, lang) {
        if (mv == null) {
            emptyList()
        } else {
            listOf(
                buildBatteryTile(
                    mv = mv,
                    history = history,
                    chosen = chosenBattery,
                    own = false,
                    onClick = { showBatterySheet = true }
                )
            )
        }
    }

    val isRemoteBusyForNode = remoteActive != null && remoteActive.key.equals(key, ignoreCase = true)
    val telemetryBusy = telemetryWaiting || (isRemoteBusyForNode && remoteActive?.label == "telemetry")
    val statusBusy = isRemoteBusyForNode && remoteActive?.label == "status"
    val telemetryCountdown = rememberRemoteCountdown(remoteActive, key, "telemetry")
    val statusCountdown = rememberRemoteCountdown(remoteActive, key, "status")
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val telemetryValue = if (telemetryBusy) telemetryCountdown else formatClockPastMs(telemetry?.atMs, nowMs, lang)
    val statsAt = nodeStats?.atMs ?: nodeStatsRaw?.atMs
    val statusValue = if (statusBusy) statusCountdown else formatClockPastMs(statsAt, nowMs, lang)

    fun askTelemetryTracked() {
        if (!online || telemetryBusy || statusBusy) return
        val beforeAt = latestTelemetry?.atMs ?: 0L
        val startedAt = System.currentTimeMillis()
        telemetryWaiting = true
        onRequestTelemetry()
        scope.launch {
            var sawBusy = false
            val deadline = startedAt + 15_000L
            while (System.currentTimeMillis() < deadline) {
                val curAt = latestTelemetry?.atMs ?: 0L
                if (curAt > beforeAt) {
                    silentAt = null
                    telemetryWaiting = false
                    return@launch
                }
                val rem = latestRemoteActive
                val activeNow = rem != null && rem.key.equals(key, ignoreCase = true) && rem.label == "telemetry"
                if (activeNow) {
                    sawBusy = true
                } else if (sawBusy && System.currentTimeMillis() - startedAt > 1_200L) {
                    break
                }
                delay(150)
            }
            val finalAt = latestTelemetry?.atMs ?: 0L
            if (finalAt > beforeAt) {
                silentAt = null
            } else if (!statusNode) {
                silentAt = System.currentTimeMillis()
            }
            telemetryWaiting = false
        }
    }

    fun toggleSensorPush(next: Boolean) {
        if (!online || pushBusy) return
        pushBusy = true
        scope.launch {
            try {
                if (!next) {
                    onUnwatchSensor?.invoke()
                    delay(400)
                    return@launch
                }
                var readings = latestTelemetry?.readings
                if (readings == null) {
                    val beforeAt = latestTelemetry?.atMs ?: 0L
                    onRequestTelemetry()
                    val deadline = System.currentTimeMillis() + 12_000L
                    while (System.currentTimeMillis() < deadline) {
                        val cur = latestTelemetry
                        if (cur != null && cur.atMs > beforeAt) {
                            readings = cur.readings
                            break
                        }
                        delay(150)
                    }
                    readings = readings ?: latestTelemetry?.readings
                }
                val existing = latestSensorWatch?.thresholds.orEmpty()
                val thresholds = if (existing.isNotEmpty()) {
                    existing
                } else {
                    SensorPushCatalog.defaultThresholds(readings.orEmpty(), unitTemp, unitPressure)
                }
                if (thresholds.isEmpty()) {
                    onShowErrorToast?.invoke(OmmeshI18n.t("node.push.nothing", lang = lang), null, null, null)
                    return@launch
                }
                val startedAt = System.currentTimeMillis()
                onWatchSensor?.invoke(SensorThreshold.listToJson(thresholds))
                val deadline = startedAt + 12_000L
                while (System.currentTimeMillis() < deadline) {
                    val w = latestSensorWatch
                    if (w != null && w.askedAtMs >= startedAt - 1000L) {
                        if (w.state == "on") return@launch
                        if (w.state == "refused") {
                            onShowErrorToast?.invoke(
                                OmmeshI18n.t("node.push.refused", lang = lang),
                                OmmeshI18n.t("node.push.refusedDetail", lang = lang),
                                if (admin && onOpenConsole != null) OmmeshI18n.t("node.push.console", lang = lang) else null,
                                if (admin) onOpenConsole else null
                            )
                            return@launch
                        }
                    }
                    delay(150)
                }
                val finalWatch = latestSensorWatch
                if (finalWatch?.state != "on") {
                    onShowErrorToast?.invoke(
                        OmmeshI18n.t("node.push.silent", lang = lang),
                        OmmeshI18n.t("node.push.silentDetail", lang = lang),
                        null,
                        null
                    )
                }
            } finally {
                pushBusy = false
            }
        }
    }

    if (!statusNode) {
        val title = if (telemetry != null) {
            OmmeshI18n.t("node.readings.titleAgo", "time" to formatAgoMs(telemetry.atMs, nowMs), lang = lang)
        } else {
            OmmeshI18n.t("node.readings.title", lang = lang)
        }
        val showSilentHint = silentAt != null && (telemetry?.atMs ?: 0L) < silentAt!!
        val note = when {
            showSilentHint -> OmmeshI18n.t("mesh.profile.readingsSilent", lang = lang)
            contact.type == 4 -> {
                if (contact.name.isNotBlank()) {
                    OmmeshI18n.t("node.status.alerts", "name" to contact.name, lang = lang)
                } else {
                    OmmeshI18n.t("node.status.alertsUnnamed", lang = lang)
                }
            }
            else -> null
        }
        val isSignedInSensor = contact.type == 4 && signedIn
        val pushOn = sensorWatch?.state == "on" || sensorWatch?.state == "asking"
        val pushHint = if (pushOn && sensorWatch?.untilMs != null && sensorWatch.untilMs > 0L) {
            val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(sensorWatch.untilMs))
            val base = OmmeshI18n.t("node.push.until", "time" to hhmm, lang = lang)
            if (!sensorWatch.region.isNullOrBlank()) "$base · ${sensorWatch.region}" else base
        } else if (sensorWatch?.state == "refused") {
            OmmeshI18n.t("node.push.refusedDetail", lang = lang)
        } else null

        OmmeshGroup(title = title, note = note, onSheet = onSheet) {
            var hasContentAbove = false
            if (batteryTiles.isNotEmpty()) {
                ReadingTileGrid(
                    tiles = batteryTiles,
                    onSheet = onSheet,
                    onOpenClearSheet = { label, line, lineKey ->
                        lineSheetTarget = Triple(label, line, lineKey)
                    }
                )
                hasContentAbove = true
            }
            if (telemetry != null && hasDisplayableLppReadings(telemetry.readings, skipBattery = true)) {
                LppReadingsBlock(
                    readings = telemetry.readings,
                    history = readingHistory,
                    selfInfo = selfInfo,
                    unitTemp = unitTemp,
                    unitPressure = unitPressure,
                    skipBattery = true,
                    alwaysTitled = true,
                    dividerAbove = hasContentAbove,
                    onSheet = onSheet,
                    onShowOnMap = onShowOnMap,
                    onOpenClearSheet = { label, line, lineKey ->
                        lineSheetTarget = Triple(label, line, lineKey)
                    }
                )
                hasContentAbove = true
            }
            if (isSignedInSensor && onOpenHistory != null) {
                if (hasContentAbove) OmmeshRowDivider()
                OmmeshLinkRow(
                    label = i18n("node.page.history"),
                    value = i18n("node.readings.historyHint"),
                    onClick = onOpenHistory
                )
                hasContentAbove = true
            }
            val canShowPush = isSignedInSensor && (deviceFwCode == 0 || deviceFwCode >= 14 || sensorWatch != null) &&
                (onWatchSensor != null || onOpenSensorPush != null)
            if (canShowPush) {
                if (hasContentAbove) OmmeshRowDivider()
                if (onWatchSensor != null) {
                    OmmeshSwitchRow(
                        label = i18n("node.push.switch"),
                        hint = pushHint,
                        checked = pushOn,
                        disabled = !online || pushBusy,
                        onCheckedChange = { toggleSensorPush(it) }
                    )
                    if (onOpenSensorPush != null) {
                        OmmeshRowDivider()
                    }
                }
                if (onOpenSensorPush != null) {
                    val countValue = if (pushOn) {
                        i18n("node.push.count", count = sensorWatch?.thresholds?.size ?: 0)
                    } else {
                        i18n("node.push.off")
                    }
                    OmmeshLinkRow(
                        label = i18n("node.page.push"),
                        value = countValue,
                        onClick = onOpenSensorPush
                    )
                }
                hasContentAbove = true
            }
            if (hasContentAbove) OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("node.readings.refresh"),
                value = telemetryValue,
                air = true,
                busy = telemetryBusy,
                disabled = !online || telemetryBusy || statusBusy,
                onClick = { askTelemetryTracked() }
            )
        }
    } else {
        // Repeater or Room: two groups (Battery & sensors + Statistics)
        val sensorsAt = telemetry?.atMs ?: batteryPair?.second
        val sensorsTitle = if (sensorsAt != null) {
            OmmeshI18n.t("node.readings.sensorsAgo", "time" to formatAgoMs(sensorsAt, nowMs), lang = lang)
        } else {
            OmmeshI18n.t("node.readings.sensors", lang = lang)
        }
        OmmeshGroup(title = sensorsTitle, onSheet = onSheet) {
            var hasSensorsAbove = false
            if (batteryTiles.isNotEmpty()) {
                ReadingTileGrid(
                    tiles = batteryTiles,
                    onSheet = onSheet,
                    onOpenClearSheet = { label, line, lineKey ->
                        lineSheetTarget = Triple(label, line, lineKey)
                    }
                )
                hasSensorsAbove = true
            }
            if (telemetry != null && hasDisplayableLppReadings(telemetry.readings, skipBattery = true)) {
                LppReadingsBlock(
                    readings = telemetry.readings,
                    history = readingHistory,
                    selfInfo = selfInfo,
                    unitTemp = unitTemp,
                    unitPressure = unitPressure,
                    skipBattery = true,
                    alwaysTitled = true,
                    dividerAbove = hasSensorsAbove,
                    onSheet = onSheet,
                    onShowOnMap = onShowOnMap,
                    onOpenClearSheet = { label, line, lineKey ->
                        lineSheetTarget = Triple(label, line, lineKey)
                    }
                )
                hasSensorsAbove = true
            }
            if (hasSensorsAbove) OmmeshRowDivider()
            OmmeshActionRow(
                label = if (telemetry != null) i18n("node.readings.refresh") else i18n("node.readings.ask"),
                hint = i18n("node.readings.sensorsHint"),
                value = telemetryValue,
                air = true,
                busy = telemetryBusy,
                disabled = !online || telemetryBusy || statusBusy,
                onClick = { askTelemetryTracked() }
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        val statsTitle = if (statsAt != null) {
            OmmeshI18n.t("node.readings.statsAgo", "time" to formatAgoMs(statsAt, nowMs), lang = lang)
        } else {
            OmmeshI18n.t("node.readings.stats", lang = lang)
        }
        val noiseSamples = remember(statusHistory) {
            statusHistory.mapNotNull { s ->
                val nf = s.noiseFloor ?: return@mapNotNull null
                s.atMs to nf.toDouble()
            }
        }
        OmmeshGroup(title = statsTitle, onSheet = onSheet) {
            var hasStatsAbove = false
            if (stats != null) {
                val air = remember(stats, noiseSamples, contact.type, lang) {
                    buildAirTiles(
                        stats = stats,
                        noiseTimes = noiseSamples.map { it.first },
                        noiseValues = noiseSamples.map { it.second },
                        room = contact.type == 3
                    )
                }
                ReadingTileGrid(
                    tiles = air,
                    onSheet = onSheet,
                    onOpenClearSheet = { label, line, lineKey ->
                        lineSheetTarget = Triple(label, line, lineKey)
                    }
                )
                PacketsAndSignalBlock(stats = stats)
                hasStatsAbove = true
            } else if (nodeStatsRaw != null) {
                val labelBytes = OmmeshI18n.t("node.status.unreadBytes", count = nodeStatsRaw.rawLen, lang = lang)
                OmmeshInfoRow(label = i18n("node.readings.answer"), value = labelBytes)
                hasStatsAbove = true
            }
            if (hasStatsAbove) OmmeshRowDivider()
            OmmeshActionRow(
                label = if (nodeStats != null || nodeStatsRaw != null) i18n("node.readings.refresh") else i18n("node.readings.ask"),
                hint = i18n("node.readings.statsHint"),
                value = statusValue,
                air = true,
                busy = statusBusy,
                disabled = !online || telemetryBusy || statusBusy,
                onClick = onRequestStatus
            )
        }
    }

    if (showBatterySheet && batteryPair != null && mv != null) {
        NodeBatterySheet(
            name = name,
            mv = mv,
            latestMv = batteryPair.first,
            chosen = chosenBattery,
            historyCount = history.size,
            onSelect = { nextType ->
                writeBatteryType(prefs, key, nextType)
                chosenBattery = nextType
                showBatterySheet = false
            },
            onClearHistory = {
                showBatterySheet = false
                onRestartLine("battery", NodeReadingsMath.clearedLineToastRu("battery", chosenBattery))
            },
            onDismiss = { showBatterySheet = false }
        )
    }

    lineSheetTarget?.let { (tileLabel, spark, lineKey) ->
        ReadingLineSheet(
            title = "$tileLabel · $name",
            count = spark.values.size,
            day = spark.day,
            onClear = {
                lineSheetTarget = null
                onRestartLine(lineKey, NodeReadingsMath.clearedLineToastRu(lineKey, chosenBattery))
            },
            onDismiss = { lineSheetTarget = null }
        )
    }
}

private fun buildBatteryTile(
    mv: Int,
    history: List<BatterySampleRecord>,
    chosen: String?,
    own: Boolean,
    onClick: () -> Unit
): ReadingTileUi {
    val weekRange = NodeReadingsMath.batteryWeekRange(history)
    val weekText = weekRange?.let { OmmeshI18n.t("node.readings.week", "range" to it) }
    val voltUnit = OmmeshI18n.t("node.unit.volt")
    val line = if (history.size > 1) {
        ReadingSparkData(
            values = history.map { it.mv / 1000.0 },
            times = history.map { it.atMs },
            unit = voltUnit,
            digits = 2,
            day = false
        )
    } else null

    if (chosen == "none") {
        val sub = listOfNotNull(NodeReadingsMath.batteryTypeLabel("none"), weekText).joinToString(" · ")
        return ReadingTileUi(
            id = "battery",
            label = OmmeshI18n.t("radio.readings.voltage"),
            value = formatNumberRu(mv / 1000.0, 2),
            unit = voltUnit,
            sub = sub,
            line = line,
            onClick = onClick
        )
    }

    val type = chosen ?: "liion"
    val pct = DomainHelpers.batteryPercent(type, mv) ?: 0
    val kind = when {
        chosen != null -> NodeReadingsMath.batteryTypeLabel(chosen)
        own -> NodeReadingsMath.batteryTypeLabel("liion")
        else -> OmmeshI18n.t("node.readings.typeUnknown")
    }
    val sub = listOfNotNull(NodeReadingsMath.voltsText(mv), kind, weekText).joinToString(" · ")
    return ReadingTileUi(
        id = "battery",
        label = OmmeshI18n.t("node.readings.battery"),
        value = if (chosen != null || own) pct.toString() else "≈ $pct",
        unit = OmmeshI18n.t("node.unit.percent"),
        sub = sub,
        low = NodeReadingsMath.lowCharge(mv, type),
        line = line,
        onClick = onClick
    )
}

private fun buildAirTiles(
    stats: NodeStatsData,
    noiseTimes: List<Long>,
    noiseValues: List<Double>,
    room: Boolean
): List<ReadingTileUi> {
    val out = ArrayList<ReadingTileUi>(4)
    val dbmUnit = OmmeshI18n.t("node.unit.dbm")
    val noiseLine = if (noiseValues.size > 1) {
        ReadingSparkData(
            values = noiseValues,
            times = noiseTimes,
            unit = dbmUnit,
            digits = 0,
            day = false
        )
    } else null

    out.add(
        ReadingTileUi(
            id = "noise",
            label = OmmeshI18n.t("node.readings.noise"),
            value = stats.noiseFloor.toString(),
            unit = dbmUnit,
            sub = OmmeshI18n.t("node.readings.quieter"),
            line = noiseLine,
            clearLineKey = if (noiseLine != null) "noise" else null
        )
    )

    if (room) {
        val pushesSub = stats.postPushes?.let {
            OmmeshI18n.t("node.status.pushes", count = it)
        }
        out.add(
            ReadingTileUi(
                id = "posts",
                label = OmmeshI18n.t("node.readings.posts"),
                value = stats.posted?.toString() ?: "—",
                unit = OmmeshI18n.t("node.readings.stored"),
                sub = pushesSub
            )
        )
    } else {
        val airPct = if (stats.upTimeSecs > 0L) {
            formatNumberRu((stats.airTimeSecs.toDouble() / stats.upTimeSecs.toDouble()) * 100.0, 1)
        } else "—"
        val sub = if (stats.rxAirTimeSecs != null) {
            OmmeshI18n.t(
                "node.status.txRx",
                "tx" to NodeReadingsMath.durationRu(stats.airTimeSecs),
                "rx" to NodeReadingsMath.durationRu(stats.rxAirTimeSecs)
            )
        } else {
            OmmeshI18n.t("node.status.tx", "time" to NodeReadingsMath.durationRu(stats.airTimeSecs))
        }
        out.add(
            ReadingTileUi(
                id = "air",
                label = OmmeshI18n.t("node.readings.onAir"),
                value = airPct,
                unit = OmmeshI18n.t("node.unit.percent"),
                sub = sub
            )
        )
    }

    out.add(
        ReadingTileUi(
            id = "uptime",
            label = OmmeshI18n.t("node.readings.uptime"),
            value = NodeReadingsMath.durationRu(stats.upTimeSecs)
        )
    )

    val recvErrors = stats.recvErrors
    if (recvErrors != null) {
        val share = NodeReadingsMath.errorShare(recvErrors, stats.packetsRecv)
        val valText = when {
            share == null -> "0"
            share < 0.1 -> "< ${formatNumberRu(0.1, 1)}"
            else -> formatNumberRu(share, 1)
        }
        val errSub = if (recvErrors > 0L) {
            OmmeshI18n.t(
                "node.readings.errorsOf",
                "errors" to formatCountRu(recvErrors),
                "total" to formatCountRu(stats.packetsRecv + recvErrors)
            )
        } else null
        out.add(
            ReadingTileUi(
                id = "errors",
                label = OmmeshI18n.t("node.status.recvErrors"),
                value = valText,
                unit = OmmeshI18n.t("node.unit.percent"),
                sub = errSub
            )
        )
    }
    return out
}

private fun hasDisplayableLppReadings(
    readings: List<LppReadingRecord>,
    skipBattery: Boolean
): Boolean =
    readings.isEmpty() || readings.any { !(skipBattery && it.channel == NodeReadingsMath.SELF_CHANNEL && it.type == "voltage") }

@Composable
private fun LppReadingsBlock(
    readings: List<LppReadingRecord>,
    history: Map<String, List<ReadingSampleRecord>>,
    selfInfo: SelfInfo?,
    unitTemp: String = OmmeshAppPrefs.UNIT_TEMP_C,
    unitPressure: String = OmmeshAppPrefs.UNIT_PRESSURE_HPA,
    skipBattery: Boolean,
    alwaysTitled: Boolean,
    dividerAbove: Boolean = false,
    onSheet: Boolean = false,
    onShowOnMap: (() -> Unit)?,
    onOpenClearSheet: (label: String, line: ReadingSparkData, lineKey: String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    if (readings.isEmpty()) {
        if (dividerAbove) OmmeshRowDivider()
        OmmeshInfoRow(label = i18n("radio.readings.none"), value = "—")
        return
    }
    val byChannel = remember(readings, skipBattery) {
        val map = LinkedHashMap<Int, MutableList<LppReadingRecord>>()
        for (r in readings) {
            if (skipBattery && r.channel == NodeReadingsMath.SELF_CHANNEL && r.type == "voltage") continue
            map.getOrPut(r.channel) { ArrayList() }.add(r)
        }
        map.entries.sortedBy { it.key }
    }
    if (byChannel.isEmpty()) return

    if (dividerAbove) OmmeshRowDivider()
    val titled = alwaysTitled || byChannel.size > 1
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        for ((channel, list) in byChannel) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (titled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = NodeReadingsMath.setTitleRu(channel, list),
                            color = c.text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = i18n("radio.readings.channel", "channel" to channel),
                            color = c.textFaint,
                            fontSize = 11.sp
                        )
                    }
                }
                val tiles = remember(channel, list, history, selfInfo, unitTemp, unitPressure, onShowOnMap, lang) {
                    buildChannelTiles(channel, list, history, selfInfo, unitTemp, unitPressure, onShowOnMap)
                }
                ReadingTileGrid(
                    tiles = tiles,
                    padded = false,
                    onSheet = onSheet,
                    onOpenClearSheet = onOpenClearSheet
                )
            }
        }
    }
}

private fun buildChannelTiles(
    channel: Int,
    list: List<LppReadingRecord>,
    history: Map<String, List<ReadingSampleRecord>>,
    selfInfo: SelfInfo?,
    unitTemp: String,
    unitPressure: String,
    onShowOnMap: (() -> Unit)?
): List<ReadingTileUi> {
    val tiles = ArrayList<ReadingTileUi>(list.size + 1)
    val voltsRec = list.firstOrNull { it.type == "voltage" }
    val ampsRec = list.firstOrNull { it.type == "current" }
    val supply = channel != NodeReadingsMath.SELF_CHANNEL && voltsRec?.value != null && ampsRec?.value != null
    if (supply) {
        val powerRec = list.firstOrNull { it.type == "power" }
        val watts = NodeReadingsMath.powerWatts(channel, powerRec?.value ?: 0.0, list)
        val (pVal, pUnit) = powerPartsRu(watts)
        tiles.add(
            ReadingTileUi(
                id = "supply:$channel",
                label = OmmeshI18n.t("radio.readings.power"),
                value = pVal,
                unit = pUnit,
                sub = "${NodeReadingsMath.voltsDoubleText(voltsRec!!.value!!)} × ${NodeReadingsMath.ampsText(ampsRec!!.value!!)}",
                wide = true
            )
        )
    }

    val nowMs = System.currentTimeMillis()
    list.forEachIndexed { idx, r ->
        val id = "${channel}:${r.type}:$idx"
        if (supply && r.type == "power") return@forEachIndexed
        if (channel == NodeReadingsMath.SELF_CHANNEL && r.type == "temperature" && r.value != null) {
            tiles.add(
                ReadingTileUi(
                    id = id,
                    label = OmmeshI18n.t("radio.readings.board"),
                    value = formatNumberRu(SensorUnitMath.temperatureIn(r.value, unitTemp), 1, 0),
                    unit = OmmeshI18n.t(SensorUnitMath.temperatureUnitKey(unitTemp)),
                    sub = OmmeshI18n.t("radio.readings.boardHint")
                )
            )
            return@forEachIndexed
        }
        if (r.type == "gps") {
            val lat = r.lat ?: 0.0
            val lon = r.lon ?: 0.0
            val alt = r.alt ?: 0.0
            val placed = hasValidPosition(lat, lon)
            val coords = "${formatNumberRu(lat, 4)}, ${formatNumberRu(lon, 4)}"
            val away = if (placed && selfInfo != null && hasValidPosition(selfInfo.lat, selfInfo.lon)) {
                distanceKm(selfInfo.lat, selfInfo.lon, lat, lon)
            } else null
            val displayValue = when {
                !placed -> OmmeshI18n.t("radio.readings.noFix")
                away != null && away > 0.05 ->
                    "${formatDistanceRu(away)} ${bearingCompassRu(selfInfo!!.lat, selfInfo.lon, lat, lon)}"
                else -> coords
            }
            tiles.add(
                ReadingTileUi(
                    id = id,
                    label = OmmeshI18n.t("radio.readings.place"),
                    value = displayValue,
                    sub = if (placed) OmmeshI18n.t("radio.readings.height", "value" to alt.roundToInt()) else null,
                    subActionLabel = if (placed && onShowOnMap != null) OmmeshI18n.t("radio.readings.onMap") else null,
                    onSubAction = if (placed) onShowOnMap else null,
                    wide = true
                )
            )
            return@forEachIndexed
        }

        val isKeptLine = (r.type == "voltage" || r.type == "current") &&
            list.firstOrNull { it.type == r.type } === r
        val lineKey = "$channel:${r.type}"
        val spark = if (isKeptLine) {
            buildDayLine(history[lineKey], r.type, nowMs)
        } else null
        val (valStr, unitStr) = lppValuePartsRu(r, unitTemp, unitPressure)
        tiles.add(
            ReadingTileUi(
                id = id,
                label = NodeReadingsMath.lppLabelRu(r.type),
                value = valStr,
                unit = unitStr,
                wide = r.type == "accelerometer" || r.type == "gyrometer",
                line = spark,
                clearLineKey = if (spark != null) lineKey else null
            )
        )
    }
    return tiles
}

private fun buildDayLine(
    samples: List<ReadingSampleRecord>?,
    type: String,
    nowMs: Long
): ReadingSparkData? {
    val since = nowMs - NodeReadingsMath.DAY_MS
    val day = samples?.filter { it.atMs > since }.orEmpty()
    if (day.size < 2) return null
    val milli = type == "current" && day.all { abs(it.value) < 1.0 }
    return ReadingSparkData(
        values = day.map { if (milli) (it.value * 1000.0).roundToInt().toDouble() else it.value },
        times = day.map { it.atMs },
        unit = if (type == "voltage") OmmeshI18n.t("node.unit.volt") else if (milli) OmmeshI18n.t("node.unit.milliampere") else OmmeshI18n.t("node.unit.ampere"),
        digits = if (milli) 0 else 2,
        day = true
    )
}

private fun powerPartsRu(watts: Double): Pair<String, String> =
    if (abs(watts) < 1.0) {
        (watts * 1000.0).roundToInt().toString() to OmmeshI18n.t("node.unit.milliwatt")
    } else {
        formatNumberRu(watts, 2) to OmmeshI18n.t("node.unit.watt")
    }

private fun lppValuePartsRu(
    r: LppReadingRecord,
    unitTemp: String = OmmeshAppPrefs.UNIT_TEMP_C,
    unitPressure: String = OmmeshAppPrefs.UNIT_PRESSURE_HPA
): Pair<String, String?> {
    val v = r.value
    return when (r.type) {
        "voltage" -> (v?.let { formatNumberRu(it, 2) } ?: "—") to OmmeshI18n.t("node.unit.volt")
        "current" -> if (v == null) "—" to OmmeshI18n.t("node.unit.ampere")
        else if (abs(v) < 1.0) (v * 1000.0).roundToInt().toString() to OmmeshI18n.t("node.unit.milliampere")
        else formatNumberRu(v, 2) to OmmeshI18n.t("node.unit.ampere")
        "power" -> if (v == null) "—" to OmmeshI18n.t("node.unit.watt") else powerPartsRu(v)
        "temperature" -> (v?.let { formatNumberRu(SensorUnitMath.temperatureIn(it, unitTemp), 1, 0) } ?: "—") to
            OmmeshI18n.t(SensorUnitMath.temperatureUnitKey(unitTemp))
        "humidity" -> (v?.let { formatNumberRu(it, 1, 0) } ?: "—") to OmmeshI18n.t("node.unit.percent")
        "barometer" -> (v?.let {
            val converted = SensorUnitMath.pressureIn(it, unitPressure)
            if (unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) formatNumberRu(converted, 0) else formatNumberRu(converted, 1)
        } ?: "—") to OmmeshI18n.t(SensorUnitMath.pressureUnitKey(unitPressure))
        "luminosity" -> (v?.roundToInt()?.toString() ?: "—") to OmmeshI18n.t("node.unit.lux")
        "percentage" -> (v?.roundToInt()?.toString() ?: "—") to OmmeshI18n.t("node.unit.percent")
        "energy" -> (v?.let { OmmeshI18n.t("radio.readings.kwh", "value" to formatNumberRu(it, 3)) } ?: "—") to null
        "altitude" -> (v?.let { OmmeshI18n.t("common.meters", "value" to it.roundToInt()) } ?: "—") to null
        "distance" -> (v?.let { OmmeshI18n.t("common.meters", "value" to formatNumberRu(it, 3)) } ?: "—") to null
        "concentration" -> (v?.roundToInt()?.toString() ?: "—") to "ppm"
        "direction" -> (v?.let { "${it.roundToInt()}°" } ?: "—") to null
        "frequency" -> (v?.let { OmmeshI18n.t("radio.readings.hz", "value" to v.roundToInt()) } ?: "—") to null
        "accelerometer" -> {
            val x = r.x?.let { formatNumberRu(it, 2) } ?: "0"
            val y = r.y?.let { formatNumberRu(it, 2) } ?: "0"
            val z = r.z?.let { formatNumberRu(it, 2) } ?: "0"
            "$x, $y, $z g" to null
        }
        "gyrometer" -> {
            val x = r.x?.let { formatNumberRu(it, 1) } ?: "0"
            val y = r.y?.let { formatNumberRu(it, 1) } ?: "0"
            val z = r.z?.let { formatNumberRu(it, 1) } ?: "0"
            val secUnit = OmmeshI18n.t("common.seconds", "count" to "").trim()
            "$x, $y, $z °/$secUnit" to null
        }
        "colour" -> (r.colourHex ?: "—") to null
        "digitalIn", "digitalOut", "presence", "switch" -> (if ((v ?: 0.0) != 0.0) "1" else "0") to null
        else -> (v?.let { formatNumberRu(it, 2, 0) } ?: "—") to null
    }
}

@Composable
private fun ReadingTileGrid(
    tiles: List<ReadingTileUi>,
    padded: Boolean = true,
    onSheet: Boolean = false,
    onOpenClearSheet: (label: String, line: ReadingSparkData, lineKey: String) -> Unit
) {
    if (tiles.isEmpty()) return
    // Partition into 2-column rows respecting `wide` tiles (grid-column: 1 / -1)
    val rows = remember(tiles) {
        val result = ArrayList<List<ReadingTileUi>>()
        var pending: ReadingTileUi? = null
        for (tile in tiles) {
            if (tile.wide) {
                pending?.let {
                    result.add(listOf(it))
                    pending = null
                }
                result.add(listOf(tile))
            } else if (pending == null) {
                pending = tile
            } else {
                result.add(listOf(pending!!, tile))
                pending = null
            }
        }
        pending?.let { result.add(listOf(it)) }
        result
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (padded) it.padding(horizontal = 12.dp, vertical = 12.dp) else it },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (row in rows) {
            if (row.size == 1 && row[0].wide) {
                ReadingTileCard(
                    tile = row[0],
                    onSheet = onSheet,
                    onOpenClearSheet = onOpenClearSheet,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ReadingTileCard(
                        tile = row[0],
                        onSheet = onSheet,
                        onOpenClearSheet = onOpenClearSheet,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    if (row.size > 1) {
                        ReadingTileCard(
                            tile = row[1],
                            onSheet = onSheet,
                            onOpenClearSheet = onOpenClearSheet,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingTileCard(
    tile: ReadingTileUi,
    onSheet: Boolean,
    onOpenClearSheet: (label: String, line: ReadingSparkData, lineKey: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(8.dp)
    val tileBg = c.text.copy(alpha = 0.05f)
    val groupBg = when {
        c.look == ThemeLook.CLASSIC -> c.elevated
        onSheet -> c.bg
        else -> c.panel
    }
    val sparkDotBg = remember(groupBg, c.text) { lerp(groupBg, c.text, 0.05f) }
    val clickAction: (() -> Unit)? = tile.onClick ?: if (tile.line != null && tile.clearLineKey != null) {
        { onOpenClearSheet(tile.label, tile.line, tile.clearLineKey) }
    } else null

    Column(
        modifier = modifier
            .clip(shape)
            .background(tileBg)
            .let { if (clickAction != null) it.clickable(onClick = clickAction) else it }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(
            text = tile.label,
            color = c.textMuted,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (tile.low) {
                OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 15.dp)
            }
            val valueColor = if (tile.low) c.warning else c.text
            val unitColor = if (tile.low) c.warning else c.textMuted
            val valueAnnotated = remember(tile.value, tile.unit, valueColor, unitColor) {
                buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = valueColor,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    ) {
                        append(tile.value)
                    }
                    if (!tile.unit.isNullOrBlank()) {
                        withStyle(
                            SpanStyle(
                                color = unitColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        ) {
                            append(' ')
                            append(tile.unit)
                        }
                    }
                }
            }
            Text(
                text = valueAnnotated,
                lineHeight = 24.sp,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        if (tile.line != null && tile.line.values.size > 1) {
            OmmeshSparkline(
                values = tile.line.values,
                times = tile.line.times,
                unit = tile.line.unit,
                digits = tile.line.digits,
                day = tile.line.day,
                dotBgColor = sparkDotBg
            )
        }
        if (!tile.sub.isNullOrBlank() || tile.subActionLabel != null) {
            if (tile.subActionLabel != null && tile.onSubAction != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    if (!tile.sub.isNullOrBlank()) {
                        Text(
                            text = tile.sub,
                            color = c.textFaint,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    Text(
                        text = tile.subActionLabel,
                        color = c.accent,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.clickable(onClick = tile.onSubAction)
                    )
                }
            } else if (!tile.sub.isNullOrBlank()) {
                Text(
                    text = tile.sub,
                    color = c.textFaint,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

/**
 * Exact port of `PacketsAndSignal` (`apps/web/src/components/NodeReadings.tsx:408-446`):
 * Collapsible disclosure titled «Пакеты и сигнал».
 */
@Composable
private fun PacketsAndSignalBlock(stats: NodeStatsData) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(c.shape(4.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OmmeshIcon(
                imageVector = OmmeshIcons.ChevronRight,
                tint = c.textMuted,
                size = 13.dp,
                modifier = Modifier.rotate(if (expanded) 90f else 0f)
            )
            Text(
                text = i18n("node.status.packetsAndSignal"),
                color = c.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                fun split(flood: Long, direct: Long) = OmmeshI18n.t(
                    "node.status.floodDirectSplit",
                    "flood" to formatCountRu(flood),
                    "direct" to formatCountRu(direct),
                    lang = lang
                )

                KvStackRow(
                    label = i18n("node.status.received"),
                    value = formatCountRu(stats.packetsRecv),
                    sub = split(stats.recvFlood, stats.recvDirect)
                )
                KvStackRow(
                    label = i18n("node.status.sent"),
                    value = formatCountRu(stats.packetsSent),
                    sub = split(stats.sentFlood, stats.sentDirect)
                )
                KvStackRow(
                    label = i18n("node.status.duplicates"),
                    value = formatCountRu(stats.floodDups.toLong() + stats.directDups.toLong()),
                    sub = split(stats.floodDups.toLong(), stats.directDups.toLong())
                )
                KvStackRow(
                    label = i18n("node.status.lastSignal"),
                    value = i18n(
                        "node.status.signal",
                        "rssi" to stats.lastRssi,
                        "snr" to formatNumberRu(stats.lastSnr, 2)
                    )
                )
                KvStackRow(
                    label = i18n("node.status.sendQueue"),
                    value = if (stats.txQueueLen == 0) {
                        i18n("node.status.empty")
                    } else {
                        i18n("node.status.queuePackets", count = stats.txQueueLen)
                    }
                )
            }
        }
    }
}

@Composable
private fun KvStackRow(
    label: String,
    value: String,
    sub: String? = null
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            color = c.textMuted,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = value,
                color = c.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
            if (!sub.isNullOrBlank()) {
                Text(
                    text = sub,
                    color = c.textFaint,
                    fontSize = 11.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NodeBatterySheet(
    name: String,
    mv: Int,
    latestMv: Int,
    chosen: String?,
    historyCount: Int,
    onSelect: (String) -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val nowText = NodeReadingsMath.voltsText(latestMv)
    val meanText = NodeReadingsMath.voltsText(mv)
    val batteryTypes = remember(lang) { NodeReadingsMath.batteryTypes(lang) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.elevated,
        contentColor = c.text,
        shape = c.sheetShape(),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp)
        ) {
            OmmeshSheetGrab()
            Text(
                text = i18n("node.readings.typeTitle", "name" to name),
                color = c.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
            )
            OmmeshGroup(
                note = i18n("node.readings.typeNote"),
                onSheet = true
            ) {
                OmmeshInfoRow(
                    label = i18n("node.readings.typeNow"),
                    value = nowText,
                    hint = if (meanText != nowText) i18n("node.readings.typeMean", "volts" to meanText) else null
                )
                for (opt in batteryTypes) {
                    OmmeshRowDivider()
                    val valueStr = if (opt.id == "none") {
                        null
                    } else {
                        "${DomainHelpers.batteryPercent(opt.id, mv) ?: 0} %"
                    }
                    OmmeshChoiceRow(
                        label = opt.label,
                        hint = opt.hint,
                        value = valueStr,
                        checked = chosen == opt.id,
                        onSelect = { onSelect(opt.id) }
                    )
                }
            }
            if (historyCount > 1) {
                Spacer(modifier = Modifier.height(16.dp))
                OmmeshGroup(onSheet = true) {
                    OmmeshActionRow(
                        label = i18n("node.readings.clearLine"),
                        hint = i18n("node.readings.clearLineWeek", count = historyCount),
                        icon = OmmeshIcons.Trash,
                        onClick = onClearHistory
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadingLineSheet(
    title: String,
    count: Int,
    day: Boolean,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.elevated,
        contentColor = c.text,
        shape = c.sheetShape(),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 20.dp)
        ) {
            OmmeshSheetGrab()
            Text(
                text = title,
                color = c.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
            )
            OmmeshGroup(onSheet = true) {
                OmmeshActionRow(
                    label = i18n("node.readings.clearLine"),
                    hint = i18n(if (day) "node.readings.clearLineDay" else "node.readings.clearLineWeek", count = count),
                    icon = OmmeshIcons.Trash,
                    onClick = onClear
                )
            }
        }
    }
}
