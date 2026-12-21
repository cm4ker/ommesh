package dev.cm4ker.meshnet.app.ui.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.NeighbourRecord
import dev.cm4ker.meshnet.app.model.NodeSettingRecord
import dev.cm4ker.meshnet.app.model.RemoteJobRecord
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SensorSeriesChannel
import dev.cm4ker.meshnet.app.model.SensorThreshold
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.ui.components.NodeReadingsMath
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshChoiceRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshPillTone
import dev.cm4ker.meshnet.app.ui.components.OmmeshQueuePill
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshScreenHead
import dev.cm4ker.meshnet.app.ui.components.OmmeshSegmentedControl
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectOption
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshSparkline
import dev.cm4ker.meshnet.app.ui.components.OmmeshSpinner
import dev.cm4ker.meshnet.app.ui.components.OmmeshStatusPill
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitch
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitchRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshTextInput
import dev.cm4ker.meshnet.app.ui.components.PlacePickerScreen
import dev.cm4ker.meshnet.app.ui.components.SegmentedTab
import dev.cm4ker.meshnet.app.ui.components.SensorPushCatalog
import dev.cm4ker.meshnet.app.ui.components.SensorUnitMath
import dev.cm4ker.meshnet.app.ui.components.formatAgoMs
import dev.cm4ker.meshnet.app.ui.components.formatNumberRu
import dev.cm4ker.meshnet.app.ui.components.hasSavedNodePassword
import dev.cm4ker.meshnet.app.ui.components.hasValidPosition
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.components.writeSavedNodePassword
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicSunken
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

private const val MAX_NODE_PASSWORD_BYTES = 15
private const val RADIO_TRIAL_MINUTES = 10
private const val NEIGHBOUR_SNR_LOW = -20.0
private const val NEIGHBOUR_SNR_HIGH = 15.0
private const val DEFAULT_CLI_TIMEOUT_MS = 18_000L

/** Result of awaiting an actual CLI reply on `snapshot.consoles[key]`. */
internal data class CliCommandOutcome(
    val ok: Boolean,
    val reply: String? = null,
    val error: String? = null,
    val timedOut: Boolean = false
)

/**
 * Pure protocol/math helpers shared by remote node administration screens & JVM tests.
 * Ported 1-to-1 from `packages/meshcore/src/session.ts` (`isCliError`),
 * `crates/meshcore-protocol/src/airtime.rs` (`lora_airtime_ms`, `neighbour_search_ms`),
 * and `apps/web/src/components/node/History.tsx` (`powerSummary`).
 */
object NodeAdminHelpers {
    private val CLI_ERR_START = Regex("^\\s*(err\\b|error|unknown|\\?\\?)", RegexOption.IGNORE_CASE)
    private val CLI_ERR_END = Regex("\\bnot supported\\s*$", RegexOption.IGNORE_CASE)
    private val CLI_UNKNOWN = Regex("^\\s*unknown\\b", RegexOption.IGNORE_CASE)
    private val CLOCK_AHEAD = Regex("cannot go backwards", RegexOption.IGNORE_CASE)

    fun isCliError(reply: String?): Boolean {
        if (reply.isNullOrBlank()) return false
        val t = reply.trim()
        return CLI_ERR_START.containsMatchIn(t) || CLI_ERR_END.containsMatchIn(t)
    }

    fun isUnknownCommandReply(reply: String?): Boolean =
        !reply.isNullOrBlank() && CLI_UNKNOWN.containsMatchIn(reply.trim())

    fun isClockAheadReply(reply: String?): Boolean =
        !reply.isNullOrBlank() && CLOCK_AHEAD.containsMatchIn(reply)

    /** Exact port of `crates/meshcore-protocol/src/airtime.rs::lora_airtime_ms`. */
    fun loraAirtimeMs(
        bytes: Int,
        bandwidthHz: Long,
        spreadingFactor: Int,
        codingRate: Int
    ): Double {
        if (bandwidthHz <= 0L || spreadingFactor !in 5..12) return 0.0
        val sf = spreadingFactor.toDouble()
        val bw = bandwidthHz.toDouble()
        val cr = codingRate.coerceIn(5, 8).toDouble()
        val symbolMs = (2.0.pow(sf) / bw) * 1000.0
        val preamble = if (spreadingFactor <= 8) 32.0 else 16.0
        val lowRate = if (symbolMs >= 16.0) 1.0 else 0.0
        val bits = 8.0 * bytes.toDouble() - 4.0 * sf + 28.0 + 16.0
        val payload = 8.0 + max(ceil(bits / (4.0 * (sf - 2.0 * lowRate))) * cr, 0.0)
        return (preamble + 4.25 + payload) * symbolMs
    }

    /** Exact port of `crates/meshcore-protocol/src/airtime.rs::neighbour_search_ms`. */
    fun neighbourSearchWaitMs(self: SelfInfo?): Long {
        if (self == null || self.bandwidthHz <= 0L || self.spreadingFactor !in 5..12) {
            return 12_000L
        }
        val airtime = loraAirtimeMs(40, self.bandwidthHz, self.spreadingFactor, self.codingRate)
        if (airtime <= 0.0) return 12_000L
        return min(60_000.0, 1500.0 + 20.0 * airtime).roundToLong()
    }

    data class NeighbourSearchOutcome(
        val answered: Set<String>,
        /** Prefixes that answered and were not in the prior list, or `null` when that cannot be told. */
        val fresh: Set<String>?,
        val heard: Int,
        /** After a reset, how many previously listed neighbours did not answer, or `null` when that cannot be told. */
        val gone: Int?
    )

    /**
     * Evaluates which neighbours answered `discover.neighbors` (exact port of
     * `packages/meshcore/src/session.ts::searchNeighbours` and `resetNeighbours`).
     */
    fun evaluateNeighbourSearch(
        reset: Boolean,
        priorRows: List<NeighbourRecord>?,
        priorTotal: Int,
        afterRows: List<NeighbourRecord>,
        afterTotal: Int,
        elapsedSinceCallMs: Long
    ): NeighbourSearchOutcome {
        val priorKnown = priorRows?.map { it.prefixHex.lowercase() }?.toSet()
        if (reset) {
            val answered = afterRows.map { it.prefixHex.lowercase() }.toSet()
            val beforeWhole = priorRows != null && priorRows.size >= priorTotal
            val afterWhole = afterRows.size >= afterTotal
            val fresh = if (beforeWhole) answered - priorKnown.orEmpty() else null
            val gone = if (beforeWhole && afterWhole) priorKnown.orEmpty().count { it !in answered } else null
            return NeighbourSearchOutcome(
                answered = answered,
                fresh = fresh,
                heard = afterTotal,
                gone = gone
            )
        }
        // The repeater says how long ago it heard each, by its own clock. It called them a
        // moment before its reply reached us, however long that reply took on the way back.
        val sinceSecs = ceil(elapsedSinceCallMs.coerceAtLeast(0L) / 1000.0).toLong() + 3L
        val answered = afterRows
            .filter { it.heardSecsAgo <= sinceSecs }
            .map { it.prefixHex.lowercase() }
            .toSet()
        val outside = if (priorKnown != null) answered - priorKnown else emptySet()
        val whole = priorRows != null && priorRows.size >= priorTotal
        val fresh = if (priorRows != null && (whole || outside.size <= afterTotal - priorTotal)) outside else null
        return NeighbourSearchOutcome(
            answered = answered,
            fresh = fresh,
            heard = answered.size,
            gone = null
        )
    }

    /**
     * Formats how long ago a neighbour was heard: exact seconds under a minute
     * so fresh `discover.neighbors` answers stand out from older entries.
     */
    fun formatNeighbourHeardAgo(
        heardAtMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        lang: String = OmmeshI18n.currentLang
    ): String {
        val deltaMs = (nowMs - heardAtMs).coerceAtLeast(0L)
        if (deltaMs < 1_000L) return OmmeshI18n.t("common.justNow", lang = lang)
        if (deltaMs < 60_000L) return OmmeshI18n.t("common.seconds", "count" to (deltaMs / 1000L).toInt(), lang = lang)
        return formatAgoMs(heardAtMs, nowMs)
    }

    data class SeriesSummary(
        val min: Double,
        val avg: Double,
        val max: Double,
        val unitKey: String?,
        val digits: Int,
        val points: List<Double>
    )

    /** Bound sub-watt power from the same channel when only whole-watt summaries are available. */
    fun powerSummary(ch: SensorSeriesChannel, series: List<SensorSeriesChannel>): SensorSeriesChannel {
        if (SensorUnitMath.lppTypeName(ch.lppType) != "power" || ch.points.isNotEmpty()) return ch
        fun onChannel(kind: String) = series.firstOrNull {
            it.channel == ch.channel && SensorUnitMath.lppTypeName(it.lppType) == kind
        }
        val volts = onChannel("voltage") ?: return ch
        val amps = onChannel("current") ?: return ch
        // Both voltage endpoints matter for negative current and for changes in direction.
        val bounds = doubleArrayOf(volts.min * amps.min, volts.min * amps.max, volts.max * amps.min, volts.max * amps.max)
        fun norm(v: Double) = if (v == 0.0) 0.0 else v
        return ch.copy(min = norm(bounds.min()), max = norm(bounds.max()), avg = norm(volts.avg * amps.avg))
    }

    fun summarizeSeries(
        ch: SensorSeriesChannel,
        unitTemp: String,
        unitPressure: String
    ): SeriesSummary {
        val typeName = SensorUnitMath.lppTypeName(ch.lppType)
        val rawPts = ch.points.map { it.value }
        return when (typeName) {
            "temperature" -> SeriesSummary(
                min = SensorUnitMath.temperatureIn(ch.min, unitTemp),
                avg = SensorUnitMath.temperatureIn(ch.avg, unitTemp),
                max = SensorUnitMath.temperatureIn(ch.max, unitTemp),
                unitKey = SensorUnitMath.temperatureUnitKey(unitTemp),
                digits = 1,
                points = rawPts.map { SensorUnitMath.temperatureIn(it, unitTemp) }
            )
            "barometer" -> SeriesSummary(
                min = SensorUnitMath.pressureIn(ch.min, unitPressure),
                avg = SensorUnitMath.pressureIn(ch.avg, unitPressure),
                max = SensorUnitMath.pressureIn(ch.max, unitPressure),
                unitKey = SensorUnitMath.pressureUnitKey(unitPressure),
                digits = if (unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) 0 else 1,
                points = rawPts.map { SensorUnitMath.pressureIn(it, unitPressure) }
            )
            "humidity", "percentage" -> SeriesSummary(
                min = ch.min,
                avg = ch.avg,
                max = ch.max,
                unitKey = "node.unit.percent",
                digits = 1,
                points = rawPts
            )
            "voltage" -> SeriesSummary(
                min = ch.min,
                avg = ch.avg,
                max = ch.max,
                unitKey = "node.unit.volt",
                digits = 2,
                points = rawPts
            )
            "current" -> {
                val milli = max(abs(ch.min), abs(ch.max)) < 1.0
                val scale = if (milli) 1000.0 else 1.0
                SeriesSummary(
                    min = ch.min * scale,
                    avg = ch.avg * scale,
                    max = ch.max * scale,
                    unitKey = if (milli) "node.unit.milliampere" else "node.unit.ampere",
                    digits = if (milli) 0 else 2,
                    points = rawPts.map { it * scale }
                )
            }
            "power" -> {
                val milli = max(abs(ch.min), abs(ch.max)) < 1.0
                val scale = if (milli) 1000.0 else 1.0
                SeriesSummary(
                    min = ch.min * scale,
                    avg = ch.avg * scale,
                    max = ch.max * scale,
                    unitKey = if (milli) "node.unit.milliwatt" else "node.unit.watt",
                    digits = if (milli) 0 else 2,
                    points = rawPts.map { it * scale }
                )
            }
            "luminosity" -> SeriesSummary(
                min = ch.min,
                avg = ch.avg,
                max = ch.max,
                unitKey = "node.unit.lux",
                digits = 0,
                points = rawPts
            )
            else -> SeriesSummary(
                min = ch.min,
                avg = ch.avg,
                max = ch.max,
                unitKey = null,
                digits = 2,
                points = rawPts
            )
        }
    }
}

/**
 * Sends a CLI command and awaits the actual console entry completion on `snapshot.consoles[key]`,
 * eliminating blind fire-and-forget delays across Settings, Neighbours, Access, and Clock.
 */
internal suspend fun awaitCliReply(
    getSnapshot: () -> SessionSnapshot,
    nodeKey: String,
    command: String,
    onSendCli: (String) -> Unit,
    timeoutMs: Long = DEFAULT_CLI_TIMEOUT_MS
): CliCommandOutcome {
    val key = nodeKey.lowercase()
    val beforeIds = getSnapshot().consoles[key].orEmpty().map { it.id }.toSet()
    val trimmed = command.trim()
    onSendCli(command)
    val deadline = System.currentTimeMillis() + timeoutMs
    var trackedId: String? = null
    while (System.currentTimeMillis() < deadline) {
        val list = getSnapshot().consoles[key].orEmpty()
        val entry = if (trackedId != null) {
            list.lastOrNull { it.id == trackedId }
        } else {
            val found = list.lastOrNull { it.id !in beforeIds && it.command.trim() == trimmed }
                ?: list.lastOrNull { it.id !in beforeIds }
            if (found != null) trackedId = found.id
            found
        }
        if (entry != null && entry.status != "queued" && entry.status != "waiting" && entry.status != "sent") {
            return when (entry.status) {
                "done" -> {
                    val reply = entry.reply.orEmpty()
                    if (NodeAdminHelpers.isCliError(reply)) {
                        CliCommandOutcome(ok = false, reply = reply, error = reply.trim(), timedOut = false)
                    } else {
                        CliCommandOutcome(ok = true, reply = reply, error = null, timedOut = false)
                    }
                }
                "timeout" -> CliCommandOutcome(ok = false, reply = null, error = null, timedOut = true)
                else -> CliCommandOutcome(
                    ok = false,
                    reply = entry.reply,
                    error = entry.error ?: entry.reply,
                    timedOut = false
                )
            }
        }
        delay(120)
    }
    return CliCommandOutcome(ok = false, reply = null, error = null, timedOut = true)
}

@Composable
private fun NodeErrorBanner(
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(c.shape(8.dp))
            .background(c.dangerSubtle)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OmmeshIcon(OmmeshIcons.Alert, tint = c.danger, size = 15.dp)
        Text(
            text = text,
            color = c.text,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            OmmeshButton(
                onClick = onAction,
                size = OmmeshButtonSize.SM
            ) {
                Text(actionLabel, color = c.text, fontSize = 12.sp)
            }
        }
    }
}

/** Shared top bar for Node sub-pages matching `apps/web/src/components/node/NodePage.tsx`. */
@Composable
private fun NodeSubPageHead(
    pageTitle: String,
    contact: ContactRecord,
    remoteActive: RemoteJobRecord?,
    contacts: List<ContactRecord>,
    onBack: () -> Unit
) {
    val name = contact.name.ifBlank { contact.publicKey.take(12) }
    OmmeshScreenHead(
        title = pageTitle,
        subtitle = name,
        onBack = onBack,
        leading = {
            OmmeshAvatar(name = name, size = 28.dp, nodeType = contact.type)
        },
        actions = {
            OmmeshQueuePill(
                remoteActive = remoteActive,
                nodeKey = contact.publicKey,
                contacts = contacts
            )
        }
    )
}

// =================================================================================================
// 1. NodeNeighboursScreen (exact port of `apps/web/src/components/node/Neighbours.tsx`)
// =================================================================================================

private fun neighbourOrderTabs(lang: String): List<SegmentedTab> = listOf(
    SegmentedTab("0", OmmeshI18n.t("node.neighbours.newest", lang = lang)),
    SegmentedTab("2", OmmeshI18n.t("node.neighbours.strongest", lang = lang)),
    SegmentedTab("3", OmmeshI18n.t("node.neighbours.weakest", lang = lang)),
    SegmentedTab("1", OmmeshI18n.t("node.neighbours.oldest", lang = lang))
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NodeNeighboursScreen(
    contact: ContactRecord,
    snapshot: SessionSnapshot,
    onRequestNeighbours: (count: Int, offset: Int, order: Int) -> Unit,
    onSendCli: (String) -> Unit,
    onOpenOnMap: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onBack: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val hasBottomBar = workspaceHasBottomBar()
    val scope = rememberCoroutineScope()
    val key = contact.publicKey.lowercase()
    val displayName = contact.name.ifBlank { contact.publicKey.take(12) }
    val online = snapshot.status == SessionStatus.READY
    val login = snapshot.logins[key]
    val admin = login?.isAdmin == true
    val rows = snapshot.nodeNeighbours[key].orEmpty()
    val meta = snapshot.nodeNeighboursMeta[key]

    val latestSnapshot by rememberUpdatedState(snapshot)
    var order by remember(key) { mutableIntStateOf(meta?.order ?: 0) }
    var askReset by remember(key) { mutableStateOf(false) }
    var searchRunning by remember(key) { mutableStateOf(false) }
    var searchWasReset by remember(key) { mutableStateOf(false) }
    var searchEndsAtMs by remember(key) { mutableLongStateOf(0L) }
    var searchNowMs by remember(key) { mutableLongStateOf(0L) }
    var searchDoneHeard by remember(key) { mutableStateOf<Int?>(null) }
    var searchAnsweredPrefixes by remember(key) { mutableStateOf<Set<String>>(emptySet()) }
    var searchFreshPrefixes by remember(key) { mutableStateOf<Set<String>?>(null) }
    var searchGoneCount by remember(key) { mutableStateOf<Int?>(null) }
    var searchOutcomeAtMs by remember(key) { mutableLongStateOf(0L) }
    var keepOutcomeOnNextLoad by remember(key) { mutableStateOf(false) }
    var searchCalled by remember(key) { mutableStateOf(true) }
    var searchError by remember(key) { mutableStateOf<String?>(null) }

    val waitMs = remember(snapshot.selfInfo) { NodeAdminHelpers.neighbourSearchWaitMs(snapshot.selfInfo) }
    val waitSecs = max(1L, (waitMs + 500L) / 1000L)
    val isBusyForNode = snapshot.remoteActive?.key.equals(key, ignoreCase = true)
    val pageBusy = isBusyForNode && snapshot.remoteActive?.label == "neighbours"
    val moreBusy = isBusyForNode && snapshot.remoteActive?.label == "more neighbours"

    LaunchedEffect(meta?.atMs) {
        val at = meta?.atMs ?: 0L
        if (keepOutcomeOnNextLoad && at > searchOutcomeAtMs) {
            searchOutcomeAtMs = at
            keepOutcomeOnNextLoad = false
        }
    }

    LaunchedEffect(searchRunning, searchEndsAtMs) {
        if (!searchRunning) return@LaunchedEffect
        while (searchRunning) {
            searchNowMs = System.currentTimeMillis()
            if (searchEndsAtMs > 0L && searchNowMs >= searchEndsAtMs) break
            delay(250)
        }
    }

    fun startSearch(reset: Boolean) {
        if (!online || searchRunning || pageBusy || moreBusy) return
        order = 0
        searchWasReset = reset
        fun currentPage(): NeighbourPageSnapshot = latestSnapshot.let {
            NeighbourPageSnapshot(it.nodeNeighbours[key].orEmpty(), it.nodeNeighboursMeta[key])
        }
        val prior = currentPage()
        searchDoneHeard = null
        searchAnsweredPrefixes = emptySet()
        searchFreshPrefixes = null
        searchGoneCount = null
        searchOutcomeAtMs = 0L
        keepOutcomeOnNextLoad = false
        searchCalled = true
        searchError = null
        searchRunning = true
        searchEndsAtMs = 0L
        scope.launch {
            try {
                suspend fun readPage(offset: Int): NeighbourPageSnapshot? {
                    val beforeMetaAt = currentPage().meta?.atMs ?: 0L
                    onRequestNeighbours(10, offset, 0)
                    val readDeadline = System.currentTimeMillis() + 12_000L
                    while (System.currentTimeMillis() < readDeadline) {
                        val page = currentPage()
                        if (page.meta != null && page.meta.atMs > beforeMetaAt && page.meta.order == 0) {
                            return page
                        }
                        delay(150)
                    }
                    return null
                }
                if (reset) {
                    val resetOutcome = awaitCliReply(
                        getSnapshot = { latestSnapshot },
                        nodeKey = key,
                        command = "neighbor.remove ",
                        onSendCli = onSendCli
                    )
                    if (!resetOutcome.ok) {
                        searchError = when {
                            resetOutcome.timedOut -> OmmeshI18n.t("node.neighbours.noReply", "seconds" to (DEFAULT_CLI_TIMEOUT_MS / 1000L), lang = lang)
                            NodeAdminHelpers.isUnknownCommandReply(resetOutcome.reply) -> OmmeshI18n.t("node.reset.oldFirmware", lang = lang)
                            else -> OmmeshI18n.t("node.search.refused", "reply" to (resetOutcome.error ?: resetOutcome.reply.orEmpty()), lang = lang)
                        }
                        return@launch
                    }
                }
                val discoverOutcome = awaitCliReply(
                    getSnapshot = { latestSnapshot },
                    nodeKey = key,
                    command = "discover.neighbors",
                    onSendCli = onSendCli
                )
                if (!discoverOutcome.ok) {
                    if (reset && NodeAdminHelpers.isUnknownCommandReply(discoverOutcome.reply)) {
                        searchCalled = false
                        val beforeMetaAt = latestSnapshot.nodeNeighboursMeta[key]?.atMs ?: 0L
                        onRequestNeighbours(10, 0, 0)
                        val readDeadline = System.currentTimeMillis() + 12_000L
                        while (System.currentTimeMillis() < readDeadline) {
                            if ((latestSnapshot.nodeNeighboursMeta[key]?.atMs ?: 0L) > beforeMetaAt) break
                            delay(150)
                        }
                        val afterMeta = latestSnapshot.nodeNeighboursMeta[key]
                        searchDoneHeard = 0
                        searchOutcomeAtMs = afterMeta?.atMs ?: System.currentTimeMillis()
                        return@launch
                    }
                    searchError = when {
                        discoverOutcome.timedOut -> OmmeshI18n.t("node.neighbours.noReply", "seconds" to (DEFAULT_CLI_TIMEOUT_MS / 1000L), lang = lang)
                        NodeAdminHelpers.isUnknownCommandReply(discoverOutcome.reply) -> OmmeshI18n.t("node.search.oldFirmware", lang = lang)
                        else -> OmmeshI18n.t("node.search.refused", "reply" to (discoverOutcome.error ?: discoverOutcome.reply.orEmpty()), lang = lang)
                    }
                    return@launch
                }
                val calledAtMs = System.currentTimeMillis()
                searchEndsAtMs = calledAtMs + waitMs
                delay(waitMs)
                val result = fetchNeighbourSearchOutcome(
                    prior = prior,
                    calledAtMs = calledAtMs,
                    reset = reset,
                    request = ::readPage
                )
                if (result == null) {
                    searchError = OmmeshI18n.t("node.neighbours.noReply", "seconds" to 12L, lang = lang)
                    return@launch
                }
                searchDoneHeard = result.outcome.heard
                searchAnsweredPrefixes = result.outcome.answered
                searchFreshPrefixes = result.outcome.fresh
                searchGoneCount = result.outcome.gone
                searchOutcomeAtMs = result.atMs
            } finally {
                searchRunning = false
            }
        }
    }

    val outcomeActive = !searchRunning && searchDoneHeard != null && (meta?.atMs ?: 0L) <= searchOutcomeAtMs
    val activeAnswered = if (outcomeActive && !searchWasReset) searchAnsweredPrefixes else emptySet()
    val activeFresh = if (outcomeActive) searchFreshPrefixes.orEmpty() else emptySet()

    fun snrFraction(snr: Double): Float =
        (((snr.coerceIn(NEIGHBOUR_SNR_LOW, NEIGHBOUR_SNR_HIGH) - NEIGHBOUR_SNR_LOW) /
            (NEIGHBOUR_SNR_HIGH - NEIGHBOUR_SNR_LOW))).toFloat()

    val zeroFrac = snrFraction(0.0)
    val more = if (meta != null) (meta.total - rows.size).coerceAtLeast(0) else 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        NodeSubPageHead(
            pageTitle = i18n("node.page.neighbours"),
            contact = contact,
            remoteActive = snapshot.remoteActive,
            contacts = snapshot.contacts,
            onBack = onBack
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .let { m -> if (!hasBottomBar) m.navigationBarsPadding() else m }
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Segmented order selector
            OmmeshSegmentedControl(
                tabs = remember(lang) { neighbourOrderTabs(lang) },
                selectedId = order.toString(),
                onSelect = { id ->
                    if (!online || pageBusy || moreBusy || searchRunning) return@OmmeshSegmentedControl
                    val nextOrder = id.toIntOrNull() ?: 0
                    order = nextOrder
                    keepOutcomeOnNextLoad = false
                    searchDoneHeard = null
                    searchError = null
                    onRequestNeighbours(10, 0, nextOrder)
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Summary + Refresh + On Map toolbar (wrapping FlowRow so summary never squishes)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (meta != null) {
                        i18n(
                            "node.neighbours.summary",
                            "total" to meta.total,
                            "shown" to rows.size,
                            "time" to formatAgoMs(meta.atMs)
                        )
                    } else {
                        i18n("node.notAskedYet")
                    },
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    OmmeshButton(
                        onClick = {
                            keepOutcomeOnNextLoad = false
                            searchDoneHeard = null
                            searchError = null
                            onRequestNeighbours(10, 0, order)
                        },
                        size = OmmeshButtonSize.SM,
                        busy = pageBusy,
                        enabled = online && !pageBusy && !moreBusy && !searchRunning
                    ) {
                        OmmeshIcon(OmmeshIcons.Refresh, tint = c.text, size = 13.dp)
                        Text(if (meta != null) i18n("node.refresh") else i18n("node.neighbours.ask"), color = c.text, fontSize = 12.sp)
                    }
                    OmmeshButton(
                        onClick = onOpenOnMap,
                        size = OmmeshButtonSize.SM,
                        enabled = online || rows.isNotEmpty()
                    ) {
                        OmmeshIcon(OmmeshIcons.Map, tint = c.text, size = 13.dp)
                        Text(i18n("node.neighbours.onMap"), color = c.text, fontSize = 12.sp)
                    }
                }
            }

            if (!admin && !searchError.isNullOrBlank()) {
                NodeErrorBanner(text = searchError!!)
            }

            // Admin search strip (`neighbours.css:34-120`)
            if (admin) {
                val stripShape = c.shape(8.dp)
                if (!searchRunning && !outcomeActive && searchError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(stripShape)
                            .background(c.elevated)
                            .border(1.dp, c.borderStrong, stripShape)
                            .clickable(enabled = online && !pageBusy && !moreBusy) { startSearch(false) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OmmeshIcon(OmmeshIcons.Air, tint = c.warning, size = 16.dp)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(i18n("node.search.button"), color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                i18n("node.search.hint", "seconds" to waitSecs),
                                color = c.textFaint,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                } else if (searchRunning) {
                    val leftMs = if (searchEndsAtMs > 0L) (searchEndsAtMs - searchNowMs).coerceAtLeast(0L) else -1L
                    val statusText = when {
                        leftMs < 0L -> if (searchWasReset) i18n("node.reset.sending") else i18n("node.search.sending")
                        leftMs > 0L -> i18n("node.search.waiting", "seconds" to ceil(leftMs / 1000.0).toInt())
                        else -> i18n("node.search.reading")
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(stripShape)
                            .background(c.panel)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(statusText, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            OmmeshSpinner(size = 13.dp, color = c.accent)
                        }
                        if (leftMs > 0L) {
                            val progress = (1f - leftMs.toFloat() / waitMs.toFloat()).coerceIn(0f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(c.shape(2.dp))
                                    .background(c.borderStrong)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progress)
                                        .fillMaxHeight()
                                        .background(c.accent)
                                )
                            }
                        }
                    }
                } else if (!searchError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(stripShape)
                            .background(c.dangerSubtle)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(searchError!!, color = c.text, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                        OmmeshButton(
                            onClick = { startSearch(false) },
                            size = OmmeshButtonSize.SM,
                            enabled = online && !pageBusy && !moreBusy
                        ) {
                            Text(i18n("node.search.again"), color = c.text, fontSize = 12.sp)
                        }
                    }
                } else {
                    val heard = searchDoneHeard ?: 0
                    val isGood = heard > 0 && !(searchWasReset && !searchCalled)
                    val stripBg = if (isGood) c.successSubtle else c.warningSubtle
                    val freshSet = searchFreshPrefixes
                    val summaryLine = when {
                        searchWasReset && !searchCalled -> i18n("node.reset.done")
                        heard == 0 && searchWasReset -> i18n("node.reset.nobody", "seconds" to waitSecs)
                        heard == 0 -> i18n("node.search.nobody", "seconds" to waitSecs)
                        searchWasReset -> i18n("node.reset.answered", count = heard)
                        else -> {
                            val base = i18n("node.search.answered", count = heard)
                            val freshTxt = when {
                                freshSet == null -> null
                                freshSet.isNotEmpty() -> i18n("node.search.fresh", count = freshSet.size)
                                else -> i18n("node.search.noneNew")
                            }
                            if (freshTxt != null) "$base · $freshTxt" else base
                        }
                    }
                    val gone = searchGoneCount ?: 0
                    val detailLine = when {
                        searchWasReset && !searchCalled -> i18n("node.reset.notCalled")
                        searchWasReset && gone > 0 -> i18n("node.reset.gone", count = gone)
                        heard == 0 -> i18n("node.search.nobodyWhy")
                        else -> null
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(stripShape)
                            .background(stripBg)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isGood) {
                                OmmeshIcon(OmmeshIcons.Check, tint = c.success, size = 14.dp)
                            }
                            Text(summaryLine, color = c.text, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                            if (!(searchWasReset && !searchCalled)) {
                                OmmeshButton(
                                    onClick = { startSearch(false) },
                                    size = OmmeshButtonSize.SM,
                                    enabled = online && !pageBusy && !moreBusy
                                ) {
                                    Text(i18n("node.search.again"), color = c.text, fontSize = 12.sp)
                                }
                            }
                        }
                        if (!detailLine.isNullOrBlank()) {
                            Text(
                                text = detailLine,
                                color = c.textFaint,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }

            // Neighbours list or intro/empty state
            if (meta == null) {
                Text(
                    text = i18n("node.neighbours.intro"),
                    color = c.textMuted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            } else if (rows.isEmpty() && !searchRunning) {
                Text(
                    text = i18n("node.neighbours.none"),
                    color = c.textMuted,
                    fontSize = 13.sp
                )
            } else if (rows.isNotEmpty()) {
                val cardShape = c.shape(10.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(c.panel)
                        .border(1.dp, c.border, cardShape)
                ) {
                    rows.forEachIndexed { idx, r ->
                        if (idx > 0) OmmeshRowDivider()
                        val pref = r.prefixHex.lowercase()
                        val known = snapshot.contacts.firstOrNull {
                            it.publicKey.lowercase().startsWith(pref)
                        }
                        val isFresh = pref in activeFresh
                        val isReplied = !isFresh && pref in activeAnswered
                        val snrColor = when {
                            r.snr >= 0.0 -> c.success
                            r.snr >= -6.0 -> c.warning
                            else -> c.danger
                        }
                        val snrSign = if (r.snr > 0) "+" else ""
                        val listAtMs = meta?.atMs?.takeIf { it > 0L } ?: System.currentTimeMillis()
                        val heardAgoMs = listAtMs - r.heardSecsAgo * 1000L

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .let { m -> if (known != null) m.clickable { onOpenProfile(known.publicKey) } else m }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OmmeshAvatar(
                                name = known?.name?.ifBlank { pref } ?: pref,
                                size = 32.dp,
                                nodeType = known?.type ?: 2
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = known?.name?.ifBlank { pref } ?: pref,
                                        color = c.text,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFamily = if (known == null) FontFamily.Monospace else null,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isFresh) {
                                        Text(
                                            text = i18n("node.search.new"),
                                            color = c.accentContrast,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(c.shape(4.dp))
                                                .background(c.accent)
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    } else if (isReplied) {
                                        Text(
                                            text = i18n("node.search.replied"),
                                            color = c.success,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(c.shape(4.dp))
                                                .background(c.successSubtle)
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${if (known != null) pref else i18n("node.notInContacts")} · ${NodeAdminHelpers.formatNeighbourHeardAgo(heardAgoMs, lang = lang)}",
                                    color = c.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.width(88.dp)
                            ) {
                                Text(
                                    text = i18n("node.unit.decibels", "value" to "$snrSign${formatNumberRu(r.snr, 2)}"),
                                    color = c.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1
                                )
                                // Unclipped 12dp outer host so 0 dB tick protrudes 3dp above & below 6dp track (`nodes.css:276-303`)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(12.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(c.shape(3.dp))
                                            .background(c.border)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(snrFraction(r.snr))
                                                .fillMaxHeight()
                                                .background(snrColor)
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(zeroFrac)
                                            .fillMaxHeight()
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.CenterEnd)
                                                .width(1.dp)
                                                .fillMaxHeight()
                                                .background(c.textFaint)
                                        )
                                    }
                                }
                            }
                            if (known != null) {
                                OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
                            } else {
                                Spacer(modifier = Modifier.width(14.dp))
                            }
                        }
                    }
                }
            }

            // Load more + Reset footer (wrapping FlowRow so buttons never overflow 360dp)
            if (more > 0 || admin) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    if (more > 0) {
                        OmmeshButton(
                            onClick = {
                                if (outcomeActive) keepOutcomeOnNextLoad = true
                                onRequestNeighbours(10, rows.size, meta?.order ?: order)
                            },
                            size = OmmeshButtonSize.SM,
                            busy = moreBusy,
                            enabled = online && !pageBusy && !moreBusy && !searchRunning
                        ) {
                            OmmeshIcon(OmmeshIcons.Down, tint = c.text, size = 13.dp)
                            Text(i18n("node.neighbours.loadMore", "count" to minOf(more, 10)), color = c.text, fontSize = 12.sp)
                        }
                    }
                    if (admin) {
                        OmmeshButton(
                            onClick = { askReset = true },
                            size = OmmeshButtonSize.SM,
                            enabled = online && !pageBusy && !moreBusy && !searchRunning
                        ) {
                            OmmeshIcon(OmmeshIcons.Trash, tint = c.text, size = 13.dp)
                            Text(i18n("node.reset.button"), color = c.text, fontSize = 12.sp)
                        }
                    }
                }
            }

            Text(
                text = i18n(
                    "node.neighbours.hint",
                    "low" to NEIGHBOUR_SNR_LOW.toInt(),
                    "high" to NEIGHBOUR_SNR_HIGH.toInt()
                ),
                color = c.textFaint,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }

    if (askReset) {
        OmmeshConfirmDialog(
            title = i18n("node.reset.title"),
            body = i18n("node.reset.body", "name" to displayName, "seconds" to waitSecs),
            confirmLabel = i18n("node.reset.confirm"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                askReset = false
                startSearch(true)
            },
            onDismiss = { askReset = false }
        )
    }
}

// =================================================================================================
// 2. NodeSettingsScreen (exact port of `apps/web/src/components/node/Settings.tsx` + `lib/nodes.ts`)
// =================================================================================================

private enum class NodeFieldKind { TEXT, NUMBER, SELECT, TOGGLE, TEXTAREA }

private data class NodeSettingField(
    val name: String,
    val label: String,
    val kind: NodeFieldKind,
    val hint: String? = null,
    val options: List<String> = emptyList(),
    val min: Int? = null,
    val max: Int? = null,
    val allowZero: Boolean = false
)

private data class NodeSettingGroupSpec(
    val id: String,
    val title: String,
    val fields: List<NodeSettingField>
)

private fun radioSubFields(lang: String): List<NodeSettingField> = listOf(
    NodeSettingField("freq", OmmeshI18n.t("mesh.settings.freq", lang = lang), NodeFieldKind.TEXT),
    NodeSettingField("bw", OmmeshI18n.t("mesh.settings.bw", lang = lang), NodeFieldKind.SELECT, options = listOf("7.8", "10.4", "15.6", "20.8", "31.25", "41.7", "62.5", "125", "250", "500")),
    NodeSettingField("sf", OmmeshI18n.t("mesh.settings.sf", lang = lang), NodeFieldKind.SELECT, options = listOf("5", "6", "7", "8", "9", "10", "11", "12")),
    NodeSettingField("cr", OmmeshI18n.t("mesh.settings.cr", lang = lang), NodeFieldKind.SELECT, options = listOf("5", "6", "7", "8"))
)

private fun nodeSettingGroupsFor(type: Int, lang: String): List<NodeSettingGroupSpec> {
    val identity = NodeSettingGroupSpec(
        id = "identity",
        title = OmmeshI18n.t("mesh.settings.identity", lang = lang),
        fields = listOf(
            NodeSettingField("name", OmmeshI18n.t("mesh.settings.name", lang = lang), NodeFieldKind.TEXT),
            NodeSettingField("lat", OmmeshI18n.t("mesh.settings.lat", lang = lang), NodeFieldKind.TEXT),
            NodeSettingField("lon", OmmeshI18n.t("mesh.settings.lon", lang = lang), NodeFieldKind.TEXT),
            NodeSettingField("owner.info", OmmeshI18n.t("mesh.settings.ownerInfo", lang = lang), NodeFieldKind.TEXTAREA, hint = OmmeshI18n.t("mesh.settings.ownerInfoHint", lang = lang))
        )
    )
    val radio = NodeSettingGroupSpec(
        id = "radio",
        title = OmmeshI18n.t("mesh.settings.radio", lang = lang),
        fields = listOf(
            NodeSettingField("tx", OmmeshI18n.t("mesh.settings.tx", lang = lang), NodeFieldKind.NUMBER, min = -9, max = 30)
        )
    )
    val repeating = NodeSettingGroupSpec(
        id = "repeating",
        title = OmmeshI18n.t("mesh.settings.repeating", lang = lang),
        fields = listOf(
            NodeSettingField("repeat", OmmeshI18n.t("mesh.settings.repeat", lang = lang), NodeFieldKind.TOGGLE, hint = OmmeshI18n.t("mesh.settings.repeatHint", lang = lang)),
            NodeSettingField("flood.max", OmmeshI18n.t("mesh.settings.floodMax", lang = lang), NodeFieldKind.NUMBER, min = 0, max = 64),
            NodeSettingField("advert.interval", OmmeshI18n.t("mesh.settings.advertInterval", lang = lang), NodeFieldKind.NUMBER, min = 60, max = 240, allowZero = true, hint = OmmeshI18n.t("mesh.settings.advertIntervalHint", lang = lang)),
            NodeSettingField("flood.advert.interval", OmmeshI18n.t("mesh.settings.floodAdvertInterval", lang = lang), NodeFieldKind.NUMBER, min = 3, max = 168, allowZero = true, hint = OmmeshI18n.t("mesh.settings.floodAdvertIntervalHint", lang = lang)),
            NodeSettingField("txdelay", OmmeshI18n.t("mesh.settings.txdelay", lang = lang), NodeFieldKind.TEXT),
            NodeSettingField("direct.txdelay", OmmeshI18n.t("mesh.settings.directTxdelay", lang = lang), NodeFieldKind.TEXT),
            NodeSettingField("rxdelay", OmmeshI18n.t("mesh.settings.rxdelay", lang = lang), NodeFieldKind.TEXT),
            NodeSettingField("af", OmmeshI18n.t("mesh.settings.af", lang = lang), NodeFieldKind.TEXT)
        )
    )
    val access = NodeSettingGroupSpec(
        id = "access",
        title = OmmeshI18n.t("mesh.settings.guests", lang = lang),
        fields = listOf(
            NodeSettingField("guest.password", OmmeshI18n.t("mesh.settings.guestPassword", lang = lang), NodeFieldKind.TEXT, hint = OmmeshI18n.t("mesh.settings.guestPasswordHint", lang = lang)),
            NodeSettingField("allow.read.only", OmmeshI18n.t("mesh.settings.allowReadOnly", lang = lang), NodeFieldKind.TOGGLE, hint = OmmeshI18n.t("mesh.settings.allowReadOnlyHint", lang = lang))
        )
    )
    val power = NodeSettingGroupSpec(
        id = "power",
        title = OmmeshI18n.t("mesh.settings.power", lang = lang),
        fields = listOf(
            NodeSettingField("powersaving", OmmeshI18n.t("mesh.settings.powersaving", lang = lang), NodeFieldKind.TOGGLE, hint = OmmeshI18n.t("mesh.settings.powersavingHint", lang = lang))
        )
    )
    return when (type) {
        2 -> listOf(identity, radio, repeating, access, power)
        3 -> listOf(identity, radio, access, power)
        else -> listOf(identity, radio, power)
    }
}

private data class ParsedRadio(val freq: String, val bw: String, val sf: String, val cr: String)

private fun parseNodeRadio(raw: String?): ParsedRadio? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split(",").map { it.trim() }
    if (parts.size != 4) return null
    fun trimNum(s: String): String {
        val d = s.toDoubleOrNull() ?: return s
        return String.format(java.util.Locale.US, "%.3f", d).trimEnd('0').trimEnd('.')
    }
    return ParsedRadio(trimNum(parts[0]), trimNum(parts[1]), parts[2], parts[3])
}

private fun settingReadCmd(name: String): String =
    if (name == "powersaving") "powersaving" else "get $name"

private fun settingWriteCmd(name: String, value: String): String = when (name) {
    "powersaving" -> "powersaving $value"
    "owner.info" -> "set owner.info ${value.replace("\r\n", "|").replace("\n", "|")}"
    else -> "set $name $value"
}

private fun validateNodeField(field: NodeSettingField, value: String): String? {
    if (field.kind == NodeFieldKind.NUMBER) {
        val trimmed = value.trim()
        if (!Regex("^-?\\d+$").matches(trimmed)) return OmmeshI18n.t("mesh.settings.wholeNumber")
        val n = trimmed.toIntOrNull() ?: return OmmeshI18n.t("mesh.settings.wholeNumber")
        if (!(field.allowZero && n == 0)) {
            if (field.min != null && n < field.min) return OmmeshI18n.t("mesh.settings.atLeast", "min" to field.min)
            if (field.max != null && n > field.max) return OmmeshI18n.t("mesh.settings.atMost", "max" to field.max)
        }
    }
    if ((field.name == "lat" || field.name == "lon") && value.trim().toDoubleOrNull() == null) {
        return OmmeshI18n.t("mesh.settings.degrees")
    }
    if (field.name == "name" && value.trim().isEmpty()) return OmmeshI18n.t("mesh.settings.nameNeeded")
    if (field.name == "guest.password" && value.toByteArray(Charsets.UTF_8).size > MAX_NODE_PASSWORD_BYTES) {
        return OmmeshI18n.t("common.error.passwordTooLong", "max" to MAX_NODE_PASSWORD_BYTES)
    }
    if (settingWriteCmd(field.name, value).toByteArray(Charsets.UTF_8).size > 150) {
        return OmmeshI18n.t("mesh.settings.tooLong")
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NodeSettingsScreen(
    contact: ContactRecord,
    snapshot: SessionSnapshot,
    onSendCli: (String) -> Unit,
    onPlaceContact: (lat: Double, lon: Double) -> Unit,
    onBack: () -> Unit,
    onPickOnMap: ((initialLat: Double?, initialLon: Double?) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val hasBottomBar = workspaceHasBottomBar()
    val density = LocalDensity.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val keyboardLift = (imeBottomDp - 52.dp).coerceAtLeast(0.dp)
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val latestSnapshot by rememberUpdatedState(snapshot)
    val key = contact.publicKey.lowercase()
    val displayName = contact.name.ifBlank { contact.publicKey.take(12) }
    val online = snapshot.status == SessionStatus.READY
    val stored: Map<String, NodeSettingRecord> = snapshot.nodeSettings[key].orEmpty()
    val radioSubFieldsList = remember(lang) { radioSubFields(lang) }
    val groups = remember(contact.type, lang) { nodeSettingGroupsFor(contact.type, lang) }

    var dirty by remember(key) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var readingGroupId by remember(key) { mutableStateOf<String?>(null) }
    var readingDone by remember(key) { mutableIntStateOf(0) }
    var applying by remember(key) { mutableStateOf(false) }
    var changingPassword by remember(key) { mutableStateOf(false) }
    var showCommands by remember(key) { mutableStateOf(false) }
    var note by remember(key) { mutableStateOf<String?>(null) }
    var errorText by remember(key) { mutableStateOf<String?>(null) }
    var askDialog by remember(key) { mutableStateOf<String?>(null) } // "radio" | "password"
    var newAdminPwd by remember(key) { mutableStateOf("") }
    var showAdminPwd by remember(key) { mutableStateOf(false) }
    var selectSheetField by remember(key) { mutableStateOf<NodeSettingField?>(null) }
    var pickingOnMap by remember(key) { mutableStateOf(false) }

    val parsedRadio = remember(stored["radio"]?.value) { parseNodeRadio(stored["radio"]?.value) }

    fun currentVal(name: String): String {
        if (name == "freq") return parsedRadio?.freq ?: ""
        if (name == "bw") return parsedRadio?.bw ?: ""
        if (name == "sf") return parsedRadio?.sf ?: ""
        if (name == "cr") return parsedRadio?.cr ?: ""
        val raw = stored[name]?.value ?: return ""
        return if (name == "owner.info") raw.replace("|", "\n") else raw
    }

    fun shownVal(name: String): String = dirty[name] ?: currentVal(name)

    fun setFieldVal(name: String, value: String) {
        val next = dirty.toMutableMap()
        if (value == currentVal(name)) next.remove(name) else next[name] = value
        dirty = next
    }

    fun formatCliError(outcome: CliCommandOutcome): String = when {
        outcome.timedOut -> OmmeshI18n.t("common.error.noReply", "seconds" to (DEFAULT_CLI_TIMEOUT_MS / 1000L), lang = lang)
        !outcome.error.isNullOrBlank() -> OmmeshI18n.t("node.nodeSaid", "reply" to outcome.error, lang = lang)
        else -> OmmeshI18n.t("common.error.timedOut", lang = lang)
    }

    if (pickingOnMap) {
        val curLat = shownVal("lat").toDoubleOrNull()?.takeIf { it != 0.0 }
            ?: contact.lat.takeIf { hasValidPosition(it, contact.lon) }
        val curLon = shownVal("lon").toDoubleOrNull()?.takeIf { it != 0.0 }
            ?: contact.lon.takeIf { hasValidPosition(contact.lat, it) }
        val self = snapshot.selfInfo
        val meLatLon = if (self != null && hasValidPosition(self.lat, self.lon)) LatLon(self.lat, self.lon) else null
        val center = when {
            curLat != null && curLon != null -> LatLon(curLat, curLon)
            meLatLon != null -> meLatLon
            else -> LatLon(55.7558, 37.6173)
        }
        PlacePickerScreen(
            initialCenter = center,
            initialZoom = if (curLat != null && curLon != null) 14.0 else 11.0,
            me = meLatLon,
            contacts = snapshot.contacts,
            onDone = { picked ->
                setFieldVal("lat", String.format(Locale.US, "%.6f", picked.lat))
                setFieldVal("lon", String.format(Locale.US, "%.6f", picked.lon))
                pickingOnMap = false
            },
            onBack = { pickingOnMap = false }
        )
        return
    }

    val pendingRegular = remember(dirty, groups) {
        buildList {
            for (g in groups) {
                for (f in g.fields) {
                    val v = dirty[f.name] ?: continue
                    add(Triple(f, v, settingWriteCmd(f.name, v)))
                }
            }
        }
    }
    val problems = remember(dirty, groups, parsedRadio) {
        val map = LinkedHashMap<String, String>()
        for (g in groups) {
            for (f in g.fields) {
                val v = dirty[f.name] ?: continue
                validateNodeField(f, v)?.let { map[f.name] = it }
            }
        }
        if (parsedRadio != null && radioSubFieldsList.any { it.name in dirty }) {
            val freq = shownVal("freq").toDoubleOrNull()
            if (freq == null || freq !in 150.0..2500.0) {
                map["freq"] = OmmeshI18n.t("mesh.settings.frequencyRange")
            }
        }
        map
    }
    val radioComposite: String? = remember(dirty, parsedRadio) {
        if (parsedRadio != null && radioSubFieldsList.any { it.name in dirty }) {
            "${shownVal("freq")},${shownVal("bw")},${shownVal("sf")},${shownVal("cr")}"
        } else null
    }
    val totalChanges = pendingRegular.size + (if (radioComposite != null) 1 else 0)
    val invalid = problems.isNotEmpty()
    val pwdTooLong = newAdminPwd.toByteArray(Charsets.UTF_8).size > MAX_NODE_PASSWORD_BYTES

    fun readGroup(group: NodeSettingGroupSpec) {
        if (!online || readingGroupId != null || applying || changingPassword) return
        val names = if (group.id == "radio") listOf("radio") + group.fields.map { it.name } else group.fields.map { it.name }
        readingGroupId = group.id
        readingDone = 0
        note = null
        errorText = null
        scope.launch {
            val unknown = mutableListOf<String>()
            try {
                for (n in names) {
                    val outcome = awaitCliReply(
                        getSnapshot = { latestSnapshot },
                        nodeKey = key,
                        command = settingReadCmd(n),
                        onSendCli = onSendCli
                    )
                    if (!outcome.ok) {
                        if (NodeAdminHelpers.isUnknownCommandReply(outcome.reply) ||
                            (outcome.reply?.contains("not supported", ignoreCase = true) == true)
                        ) {
                            unknown.add(n)
                        } else {
                            errorText = formatCliError(outcome)
                            return@launch
                        }
                    }
                    readingDone += 1
                }
                if (unknown.isNotEmpty()) {
                    note = OmmeshI18n.t("node.settings.unknown", "names" to unknown.joinToString(", "), lang = lang)
                }
            } finally {
                readingGroupId = null
            }
        }
    }

    fun applyChanges(radioMode: String?) {
        if (!online || invalid || applying || changingPassword) return
        val items = pendingRegular.toList()
        val radioStr = radioComposite
        val moved = items.any { it.first.name == "lat" || it.first.name == "lon" }
        val nextLat = shownVal("lat").toDoubleOrNull()
        val nextLon = shownVal("lon").toDoubleOrNull()
        applying = true
        note = null
        errorText = null
        scope.launch {
            var savedCount = 0
            var movedSaved = false
            try {
                for ((f, _, cmd) in items) {
                    val outcome = awaitCliReply(
                        getSnapshot = { latestSnapshot },
                        nodeKey = key,
                        command = cmd,
                        onSendCli = onSendCli
                    )
                    if (!outcome.ok) {
                        errorText = formatCliError(outcome)
                        return@launch
                    }
                    dirty = dirty - f.name
                    savedCount += 1
                    if (f.name == "lat" || f.name == "lon") movedSaved = true
                }
                if (moved && movedSaved && nextLat != null && nextLon != null) {
                    onPlaceContact(nextLat, nextLon)
                }
                if (radioStr != null && radioMode == "trial") {
                    val outcome = awaitCliReply(
                        getSnapshot = { latestSnapshot },
                        nodeKey = key,
                        command = "tempradio $radioStr,$RADIO_TRIAL_MINUTES",
                        onSendCli = onSendCli
                    )
                    if (!outcome.ok) {
                        errorText = formatCliError(outcome)
                        return@launch
                    }
                    dirty = dirty - radioSubFieldsList.map { it.name }.toSet()
                    note = OmmeshI18n.t("node.settings.onTrial", "name" to displayName, count = RADIO_TRIAL_MINUTES, lang = lang)
                } else if (radioStr != null && radioMode == "save") {
                    val outcome = awaitCliReply(
                        getSnapshot = { latestSnapshot },
                        nodeKey = key,
                        command = "set radio $radioStr",
                        onSendCli = onSendCli
                    )
                    if (!outcome.ok) {
                        errorText = formatCliError(outcome)
                        return@launch
                    }
                    dirty = dirty - radioSubFieldsList.map { it.name }.toSet()
                    note = OmmeshI18n.t("node.settings.keeps", "name" to displayName, lang = lang)
                } else if (savedCount > 0) {
                    val base = OmmeshI18n.t("node.settings.saved", "name" to displayName, count = savedCount, lang = lang)
                    note = if (movedSaved) "$base ${OmmeshI18n.t("node.settings.placeAdvert", lang = lang)}" else base
                }
            } finally {
                applying = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        NodeSubPageHead(
            pageTitle = i18n("node.page.settings"),
            contact = contact,
            remoteActive = snapshot.remoteActive,
            contacts = snapshot.contacts,
            onBack = onBack
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .let { m -> if (!hasBottomBar && totalChanges == 0) m.navigationBarsPadding() else m }
                .padding(top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!errorText.isNullOrBlank()) {
                NodeErrorBanner(
                    text = errorText!!,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
            if (!note.isNullOrBlank()) {
                Text(
                    text = note!!,
                    color = c.textMuted,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            for (group in groups) {
                val readNames = if (group.id == "radio") listOf("radio") + group.fields.map { it.name } else group.fields.map { it.name }
                val knownNames = readNames.filter { it in stored }
                val busyThis = readingGroupId == group.id
                val lastAt = knownNames.mapNotNull { stored[it]?.atMs }.maxOrNull()
                val shape = c.shape(10.dp)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(shape)
                        .background(c.panel)
                        .border(1.dp, c.border, shape)
                ) {
                    // Integrated `.section-head` with stacked title + status so Russian text never crowds 1 line
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 42.dp)
                            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = group.title.uppercase(),
                                color = c.textMuted,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.6.sp
                            )
                            Text(
                                text = when {
                                    busyThis -> i18n("node.settings.reading", "done" to readingDone, "total" to readNames.size)
                                    lastAt != null -> i18n("node.settings.readAgo", "time" to formatAgoMs(lastAt))
                                    else -> i18n("node.settings.notRead")
                                },
                                color = c.textFaint,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            )
                        }
                        if (knownNames.isNotEmpty()) {
                            OmmeshButton(
                                onClick = { readGroup(group) },
                                size = OmmeshButtonSize.SM,
                                busy = busyThis,
                                enabled = online && readingGroupId == null && !applying && !changingPassword
                            ) {
                                Text(i18n("node.settings.readAgain"), color = c.text, fontSize = 12.sp)
                            }
                        }
                    }
                    OmmeshRowDivider()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (knownNames.isEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                itemVerticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = i18n("node.settings.notReadYet", count = readNames.size),
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                                OmmeshButton(
                                    onClick = { readGroup(group) },
                                    size = OmmeshButtonSize.SM,
                                    busy = busyThis,
                                    enabled = online && readingGroupId == null && !applying && !changingPassword
                                ) {
                                    Text(
                                        i18n("node.settings.readValues", count = readNames.size),
                                        color = c.text,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        } else {
                            // 2-column `.form-grid` for paired radio fields (`freq`/`bw`, `sf`/`cr`)
                            if (group.id == "radio" && parsedRadio != null) {
                                val fFreq = radioSubFieldsList.getOrNull(0)
                                val fBw = radioSubFieldsList.getOrNull(1)
                                val fSf = radioSubFieldsList.getOrNull(2)
                                val fCr = radioSubFieldsList.getOrNull(3)
                                if (fFreq != null && fBw != null) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        SettingFieldEditor(
                                            field = fFreq,
                                            value = shownVal(fFreq.name),
                                            isDirty = fFreq.name in dirty,
                                            showKey = false,
                                            problem = problems[fFreq.name],
                                            onChange = { setFieldVal(fFreq.name, it) },
                                            onOpenSelect = { selectSheetField = fFreq },
                                            modifier = Modifier.weight(1f)
                                        )
                                        SettingFieldEditor(
                                            field = fBw,
                                            value = shownVal(fBw.name),
                                            isDirty = fBw.name in dirty,
                                            showKey = false,
                                            problem = problems[fBw.name],
                                            onChange = { setFieldVal(fBw.name, it) },
                                            onOpenSelect = { selectSheetField = fBw },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                if (fSf != null && fCr != null) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        SettingFieldEditor(
                                            field = fSf,
                                            value = shownVal(fSf.name),
                                            isDirty = fSf.name in dirty,
                                            showKey = false,
                                            problem = problems[fSf.name],
                                            onChange = { setFieldVal(fSf.name, it) },
                                            onOpenSelect = { selectSheetField = fSf },
                                            modifier = Modifier.weight(1f)
                                        )
                                        SettingFieldEditor(
                                            field = fCr,
                                            value = shownVal(fCr.name),
                                            isDirty = fCr.name in dirty,
                                            showKey = false,
                                            problem = problems[fCr.name],
                                            onChange = { setFieldVal(fCr.name, it) },
                                            onOpenSelect = { selectSheetField = fCr },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                            val storedFields = group.fields.filter { it.name in stored }
                            var idx = 0
                            while (idx < storedFields.size) {
                                val f = storedFields[idx]
                                val next = storedFields.getOrNull(idx + 1)
                                // 2-column `.form-grid` for paired `lat`/`lon`
                                if (group.id == "identity" && f.name == "lat" && next?.name == "lon") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        SettingFieldEditor(
                                            field = f,
                                            value = shownVal(f.name),
                                            isDirty = f.name in dirty,
                                            showKey = true,
                                            problem = problems[f.name],
                                            onChange = { setFieldVal(f.name, it) },
                                            onOpenSelect = { selectSheetField = f },
                                            modifier = Modifier.weight(1f)
                                        )
                                        SettingFieldEditor(
                                            field = next,
                                            value = shownVal(next.name),
                                            isDirty = next.name in dirty,
                                            showKey = true,
                                            problem = problems[next.name],
                                            onChange = { setFieldVal(next.name, it) },
                                            onOpenSelect = { selectSheetField = next },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    OmmeshButton(
                                        onClick = {
                                            if (onPickOnMap != null) {
                                                onPickOnMap(shownVal("lat").toDoubleOrNull(), shownVal("lon").toDoubleOrNull())
                                            } else {
                                                pickingOnMap = true
                                            }
                                        },
                                        size = OmmeshButtonSize.SM,
                                        enabled = !applying
                                    ) {
                                        OmmeshIcon(OmmeshIcons.Location, tint = c.text, size = 14.dp)
                                        Text(i18n("node.settings.pickOnMap"), color = c.text, fontSize = 12.sp)
                                    }
                                    idx += 2
                                    continue
                                }
                                SettingFieldEditor(
                                    field = f,
                                    value = shownVal(f.name),
                                    isDirty = f.name in dirty,
                                    showKey = true,
                                    problem = problems[f.name],
                                    onChange = { setFieldVal(f.name, it) },
                                    onOpenSelect = { selectSheetField = f }
                                )
                                idx += 1
                            }
                            if (group.id == "radio") {
                                // Lean borderless `.inline-warn` (`node-pages.css:35-46`)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 14.dp, modifier = Modifier.padding(top = 2.dp))
                                    Text(
                                        text = if (radioComposite != null) {
                                            i18n("node.settings.radioMoves")
                                        } else {
                                            i18n("node.settings.radioMatch")
                                        },
                                        color = c.textMuted,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Admin password section (bordered `.section` matching Web `Settings.tsx:296-311`)
            val pwdCardShape = c.shape(10.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .clip(pwdCardShape)
                    .background(c.panel)
                    .border(1.dp, c.border, pwdCardShape)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = i18n("node.settings.adminPassword").uppercase(),
                        color = c.textMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                }
                OmmeshRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(i18n("node.settings.newPassword"), color = c.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    OmmeshTextInput(
                        value = newAdminPwd,
                        onValueChange = { newAdminPwd = it },
                        placeholder = "",
                        isError = pwdTooLong,
                        visualTransformation = if (showAdminPwd) VisualTransformation.None else PasswordVisualTransformation(),
                        trailing = {
                            OmmeshIconButton(onClick = { showAdminPwd = !showAdminPwd }, size = 32.dp) {
                                OmmeshIcon(
                                    if (showAdminPwd) OmmeshIcons.EyeOff else OmmeshIcons.Eye,
                                    tint = if (showAdminPwd) c.accent else c.textFaint,
                                    size = 18.dp
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = if (pwdTooLong) {
                            i18n("node.settings.passwordTooLong", "max" to MAX_NODE_PASSWORD_BYTES)
                        } else {
                            i18n("node.settings.writeOnly")
                        },
                        color = if (pwdTooLong) c.danger else c.textFaint,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                    OmmeshButton(
                        onClick = { askDialog = "password" },
                        busy = changingPassword,
                        enabled = online && newAdminPwd.isNotEmpty() && !pwdTooLong && !applying && !changingPassword
                    ) {
                        Text(i18n("node.settings.changePassword"), color = c.text, fontSize = 13.sp)
                    }
                }
            }
        }

        // Sticky bottom Apply Bar (`node-pages.css:48-82`)
        if (totalChanges > 0) {
            val commands = buildList {
                pendingRegular.forEach { add(it.third) }
                if (radioComposite != null) {
                    add(
                        OmmeshI18n.t(
                            "node.settings.trialOrSave",
                            "trial" to "tempradio $radioComposite,$RADIO_TRIAL_MINUTES",
                            "save" to "set radio $radioComposite",
                            lang = lang
                        )
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.panel)
                    .then(
                        if (hasBottomBar) Modifier.padding(bottom = keyboardLift)
                        else Modifier.navigationBarsPadding().imePadding()
                    )
            ) {
                HorizontalDivider(color = c.border)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (showCommands) {
                        val cmdShape = c.shape(4.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 120.dp)
                                .clip(cmdShape)
                                .background(c.bg)
                                .border(1.dp, c.border, cmdShape)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            commands.forEach { cmd ->
                                Text(
                                    text = buildAnnotatedString {
                                        withStyle(SpanStyle(color = c.textFaint)) { append("› ") }
                                        withStyle(SpanStyle(color = c.text)) { append(cmd) }
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                    if (radioComposite != null) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 14.dp, modifier = Modifier.padding(top = 2.dp))
                            Text(
                                text = i18n(
                                    "node.settings.trialWarn",
                                    "button" to i18n("node.settings.tryFor", "minutes" to RADIO_TRIAL_MINUTES),
                                    "command" to "tempradio"
                                ),
                                color = c.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = i18n("node.settings.changes", "total" to totalChanges, count = totalChanges),
                                color = c.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text("·", color = c.textFaint, fontSize = 13.sp)
                            Text(
                                text = if (showCommands) i18n("node.settings.hideCommands") else i18n("node.settings.showCommands"),
                                color = c.accent,
                                fontSize = 13.sp,
                                modifier = Modifier.clickable { showCommands = !showCommands }
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            OmmeshButton(
                                onClick = { dirty = emptyMap() },
                                variant = OmmeshButtonVariant.GHOST,
                                size = OmmeshButtonSize.SM,
                                enabled = !applying
                            ) {
                                Text(i18n("node.settings.discard"), color = c.textMuted, fontSize = 12.sp)
                            }
                            if (radioComposite != null) {
                                OmmeshButton(
                                    onClick = { askDialog = "radio" },
                                    variant = OmmeshButtonVariant.DANGER,
                                    size = OmmeshButtonSize.SM,
                                    enabled = online && !invalid && !applying
                                ) {
                                    Text(i18n("node.settings.applyForGood"), color = c.danger, fontSize = 12.sp)
                                }
                                OmmeshButton(
                                    onClick = { applyChanges("trial") },
                                    variant = OmmeshButtonVariant.PRIMARY,
                                    size = OmmeshButtonSize.SM,
                                    busy = applying,
                                    enabled = online && !invalid
                                ) {
                                    Text(i18n("node.settings.tryFor", "minutes" to RADIO_TRIAL_MINUTES), color = c.accentContrast, fontSize = 12.sp)
                                }
                            } else {
                                OmmeshButton(
                                    onClick = { applyChanges(null) },
                                    variant = OmmeshButtonVariant.PRIMARY,
                                    size = OmmeshButtonSize.SM,
                                    busy = applying,
                                    enabled = online && !invalid
                                ) {
                                    Text(
                                        i18n("node.settings.apply", count = totalChanges),
                                        color = c.accentContrast,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectSheetField?.let { field ->
        val cur = shownVal(field.name)
        val options = if (cur.isNotEmpty() && cur !in field.options) listOf(cur) + field.options else field.options
        ModalBottomSheet(
            onDismissRequest = { selectSheetField = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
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
                    text = field.label,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    options.forEachIndexed { idx, opt ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = opt,
                            checked = opt == cur,
                            onSelect = {
                                setFieldVal(field.name, opt)
                                selectSheetField = null
                            }
                        )
                    }
                }
            }
        }
    }

    if (askDialog == "radio") {
        OmmeshConfirmDialog(
            title = i18n("node.settings.moveTitle"),
            body = i18n("node.settings.moveBody", "name" to displayName, "minutes" to RADIO_TRIAL_MINUTES),
            confirmLabel = i18n("node.settings.applyForGood"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                askDialog = null
                applyChanges("save")
            },
            onDismiss = { askDialog = null }
        )
    }

    if (askDialog == "password") {
        val hadSaved = hasSavedNodePassword(prefs, key)
        OmmeshConfirmDialog(
            title = i18n("node.settings.passwordTitle"),
            body = if (hadSaved) {
                i18n("node.settings.passwordBodySaved", "name" to displayName)
            } else {
                i18n("node.settings.passwordBodyUnsaved", "name" to displayName)
            },
            confirmLabel = i18n("node.settings.changePassword"),
            confirmVariant = OmmeshButtonVariant.PRIMARY,
            onConfirm = {
                askDialog = null
                val pwd = newAdminPwd
                changingPassword = true
                note = null
                errorText = null
                scope.launch {
                    try {
                        val outcome = awaitCliReply(
                            getSnapshot = { latestSnapshot },
                            nodeKey = key,
                            command = "password $pwd",
                            onSendCli = onSendCli
                        )
                        if (!outcome.ok) {
                            errorText = formatCliError(outcome)
                            return@launch
                        }
                        if (hadSaved) writeSavedNodePassword(prefs, key, pwd)
                        newAdminPwd = ""
                        note = OmmeshI18n.t(
                            if (hadSaved) "node.settings.passwordChangedSaved" else "node.settings.passwordChanged",
                            lang = lang
                        )
                    } finally {
                        changingPassword = false
                    }
                }
            },
            onDismiss = { askDialog = null }
        )
    }
}

@Composable
private fun SettingFieldEditor(
    field: NodeSettingField,
    value: String,
    isDirty: Boolean,
    showKey: Boolean,
    problem: String?,
    onChange: (String) -> Unit,
    onOpenSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    if (field.kind == NodeFieldKind.TOGGLE) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .toggleable(value == "on", role = Role.Switch) { onChange(if (it) "on" else "off") },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = field.label,
                        color = if (isDirty) c.accent else c.text,
                        fontSize = 14.sp,
                        fontWeight = if (isDirty) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (showKey) {
                        Text(field.name, color = c.textFaint, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                if (!field.hint.isNullOrBlank()) {
                    Text(field.hint, color = c.textFaint, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            OmmeshSwitch(checked = value == "on", onCheckedChange = null)
        }
        return
    }

    val shape = c.shape(4.dp)
    val borderColor = when {
        problem != null -> c.danger
        isDirty -> c.accent
        else -> c.borderStrong
    }
    val fillBg = when {
        isDirty -> c.accentSubtle
        isClassic -> c.elevated
        else -> c.bg
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = field.label,
                color = if (isDirty) c.accent else c.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (showKey) {
                Text(
                    text = field.name,
                    color = c.textFaint,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
        }
        if (field.kind == NodeFieldKind.SELECT) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 32.dp)
                    .clip(shape)
                    .background(fillBg)
                    .let { m ->
                        if (isClassic && !isDirty && problem == null) m.ommeshClassicSunken(c)
                        else m.border(1.dp, borderColor, shape)
                    }
                    .clickable(onClick = onOpenSelect)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(value.ifBlank { "—" }, color = c.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                OmmeshIcon(OmmeshIcons.ChevronDown, tint = c.textMuted, size = 14.dp)
            }
        } else {
            val kbType = when {
                field.kind == NodeFieldKind.NUMBER -> KeyboardType.Number
                field.name in setOf("lat", "lon", "freq", "txdelay", "direct.txdelay", "rxdelay", "af") -> KeyboardType.Decimal
                else -> KeyboardType.Text
            }
            val multiline = field.kind == NodeFieldKind.TEXTAREA
            if (!isDirty) {
                OmmeshTextInput(
                    value = value,
                    onValueChange = onChange,
                    placeholder = "",
                    singleLine = !multiline,
                    minLines = if (multiline) 2 else 1,
                    isError = problem != null,
                    keyboardOptions = KeyboardOptions(keyboardType = kbType),
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                // Dirty field matches `OmmeshTextInput` geometry (32dp / 4dp radius) with `.input.dirty` `c.accentSubtle` fill
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (multiline) 56.dp else 32.dp)
                        .clip(shape)
                        .background(c.accentSubtle)
                        .border(1.dp, borderColor, shape)
                        .padding(horizontal = 10.dp, vertical = if (multiline) 8.dp else 5.dp),
                    contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = onChange,
                        singleLine = !multiline,
                        minLines = if (multiline) 2 else 1,
                        keyboardOptions = KeyboardOptions(keyboardType = kbType),
                        textStyle = LocalTextStyle.current.copy(
                            color = c.text,
                            fontSize = 13.sp,
                            lineHeight = if (multiline) 19.sp else androidx.compose.ui.unit.TextUnit.Unspecified
                        ),
                        cursorBrush = SolidColor(if (problem != null) c.danger else c.accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        if (problem != null) {
            Text(problem, color = c.danger, fontSize = 12.sp, lineHeight = 16.sp)
        } else if (!field.hint.isNullOrBlank()) {
            Text(field.hint, color = c.textFaint, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

// =================================================================================================
// 3. NodeAccessScreen (exact port of `apps/web/src/components/node/Access.tsx`)
// =================================================================================================

private fun aclRoles(lang: String): List<Pair<Int, String>> = listOf(
    3 to OmmeshI18n.t("node.role.admin", lang = lang),
    2 to OmmeshI18n.t("node.role.readWrite", lang = lang),
    1 to OmmeshI18n.t("node.role.readOnly", lang = lang)
)

private fun aclRoleLabelLower(role: Int, lang: String = OmmeshI18n.currentLang): String = when (role and 3) {
    3 -> OmmeshI18n.t("node.role.admin", lang = lang)
    2 -> OmmeshI18n.t("node.role.readWrite", lang = lang)
    1 -> OmmeshI18n.t("node.role.readOnly", lang = lang)
    else -> OmmeshI18n.t("node.role.guest", lang = lang)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeAccessScreen(
    contact: ContactRecord,
    snapshot: SessionSnapshot,
    onRequestAccessList: () -> Unit,
    onSendCli: (String) -> Unit,
    onBack: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val hasBottomBar = workspaceHasBottomBar()
    val rolesList = remember(lang) { aclRoles(lang) }
    val scope = rememberCoroutineScope()
    val key = contact.publicKey.lowercase()
    val displayName = contact.name.ifBlank { contact.publicKey.take(12) }
    val online = snapshot.status == SessionStatus.READY
    val list = snapshot.accessLists[key]
    val selfPrefix = snapshot.selfInfo?.publicKey?.lowercase()?.take(12).orEmpty()
    val isRoom = contact.type == 3

    val latestSnapshot by rememberUpdatedState(snapshot)
    var note by remember(key) { mutableStateOf<String?>(null) }
    var errorText by remember(key) { mutableStateOf<String?>(null) }
    var busyKey by remember(key) { mutableStateOf<String?>(null) }
    var removingPrefix by remember(key) { mutableStateOf<String?>(null) }
    var roleSheetEntry by remember(key) { mutableStateOf<Triple<String, String, Int>?>(null) } // fullKey, name, perms
    var grantKey by remember(key) { mutableStateOf("") }
    var grantRole by remember(key) { mutableIntStateOf(2) }

    val listBusy = snapshot.remoteActive?.key.equals(key, ignoreCase = true) &&
        snapshot.remoteActive?.label == "access list"

    val people = remember(snapshot.contacts, list) {
        val existingPrefixes = list?.entries?.map { it.prefix.lowercase() }.orEmpty().toSet()
        snapshot.contacts
            .filter { it.type == 1 && it.publicKey.lowercase().take(12) !in existingPrefixes }
            .sortedBy { it.name.lowercase() }
    }

    fun runSetperm(tag: String, target: String, permissions: Int, doneNote: String, onSuccess: (() -> Unit)? = null) {
        if (!online || busyKey != null) return
        busyKey = tag
        note = null
        errorText = null
        scope.launch {
            try {
                val outcome = awaitCliReply(
                    getSnapshot = { latestSnapshot },
                    nodeKey = key,
                    command = "setperm $target $permissions",
                    onSendCli = onSendCli
                )
                if (!outcome.ok) {
                    errorText = when {
                        outcome.timedOut -> OmmeshI18n.t("common.error.noReply", "seconds" to (DEFAULT_CLI_TIMEOUT_MS / 1000L), lang = lang)
                        !outcome.error.isNullOrBlank() -> OmmeshI18n.t("node.nodeSaid", "reply" to outcome.error, lang = lang)
                        else -> OmmeshI18n.t("common.error.timedOut", lang = lang)
                    }
                    return@launch
                }
                onSuccess?.invoke()
                val beforeAt = latestSnapshot.accessLists[key]?.atMs ?: 0L
                onRequestAccessList()
                val refreshDeadline = System.currentTimeMillis() + 12_000L
                while (System.currentTimeMillis() < refreshDeadline) {
                    if ((latestSnapshot.accessLists[key]?.atMs ?: 0L) > beforeAt) break
                    delay(150)
                }
                note = doneNote
            } finally {
                busyKey = null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        NodeSubPageHead(
            pageTitle = i18n("node.page.access"),
            contact = contact,
            remoteActive = snapshot.remoteActive,
            contacts = snapshot.contacts,
            onBack = onBack
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .let { m -> if (!hasBottomBar) m.navigationBarsPadding() else m }
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Toolbar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val summaryText = if (list != null) {
                    i18n(
                        if (isRoom) "node.access.admins" else "node.access.clients",
                        "time" to formatAgoMs(list.atMs),
                        count = list.entries.size
                    )
                } else {
                    i18n("node.notAskedYet")
                }
                Text(summaryText, color = c.textMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                OmmeshButton(
                    onClick = {
                        errorText = null
                        onRequestAccessList()
                    },
                    size = OmmeshButtonSize.SM,
                    busy = listBusy,
                    enabled = online && busyKey == null
                ) {
                    OmmeshIcon(OmmeshIcons.Refresh, tint = c.text, size = 13.dp)
                    Text(if (list != null) i18n("node.refresh") else i18n("node.access.askNode"), color = c.text, fontSize = 12.sp)
                }
            }

            if (!errorText.isNullOrBlank()) {
                NodeErrorBanner(text = errorText!!)
            }

            if (!note.isNullOrBlank()) {
                Text(note!!, color = c.textMuted, fontSize = 12.5.sp)
            }

            if (list == null) {
                Text(
                    text = i18n("node.access.intro"),
                    color = c.textMuted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            } else {
                // Who can sign in (`horizontalPadding = 0.dp` avoids double 24dp margins inside 12dp Column)
                OmmeshGroup(title = i18n("node.access.whoCanSignIn"), horizontalPadding = 0.dp) {
                    if (list.entries.isEmpty()) {
                        Text(
                            text = i18n("node.access.onlyGuests"),
                            color = c.textMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    } else {
                        val isClassic = c.look == ThemeLook.CLASSIC
                        val selectShape = c.shape(4.dp)
                        list.entries.forEachIndexed { idx, entry ->
                            if (idx > 0) OmmeshRowDivider()
                            val pref = entry.prefix.lowercase()
                            val me = pref == selfPrefix
                            val known = snapshot.contacts.firstOrNull { it.publicKey.lowercase().startsWith(pref) }
                            val entryName = if (me) snapshot.selfInfo?.name else known?.name
                            val role = entry.permissions and 3
                            val canEditRole = online && !me && busyKey == null && known != null

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OmmeshAvatar(name = entryName?.ifBlank { pref } ?: pref, size = 30.dp, nodeType = 1)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = entryName?.ifBlank { pref } ?: pref,
                                                color = c.text,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                fontFamily = if (entryName.isNullOrBlank()) FontFamily.Monospace else null,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (me) {
                                                OmmeshStatusPill(text = i18n("node.access.you"))
                                            }
                                        }
                                        Text(
                                            text = if (!entryName.isNullOrBlank()) pref else i18n("node.notInContacts"),
                                            color = c.textMuted,
                                            fontSize = 12.sp,
                                            fontFamily = if (!entryName.isNullOrBlank()) FontFamily.Monospace else null
                                        )
                                    }
                                }

                                // 40dp left indent aligns role + Remove directly under the person's name (`node-pages.css:113-117`)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 40.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 32.dp)
                                            .clip(selectShape)
                                            .background(if (isClassic) c.elevated else c.bg)
                                            .let { m ->
                                                if (isClassic) m.ommeshClassicSunken(c)
                                                else m.border(1.dp, if (canEditRole) c.borderStrong else c.border, selectShape)
                                            }
                                            .let { m ->
                                                if (canEditRole) {
                                                    m.clickable {
                                                        roleSheetEntry = Triple(known!!.publicKey, entryName ?: pref, entry.permissions)
                                                    }
                                                } else m
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = aclRoleLabelLower(role, lang),
                                            color = if (canEditRole) c.text else c.textMuted,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (canEditRole) {
                                            OmmeshIcon(OmmeshIcons.ChevronDown, tint = c.textMuted, size = 14.dp)
                                        }
                                    }
                                    OmmeshButton(
                                        onClick = { removingPrefix = pref },
                                        variant = OmmeshButtonVariant.GHOST,
                                        size = OmmeshButtonSize.SM,
                                        busy = busyKey == pref,
                                        enabled = online && !me && busyKey == null
                                    ) {
                                        Text(i18n("common.remove"), color = if (me) c.textFaint else c.danger, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // Grant role section using `OmmeshSelectRow` (`horizontalPadding = 0.dp`)
                val chosenContact = snapshot.contacts.firstOrNull { it.publicKey.equals(grantKey, ignoreCase = true) }
                val contactOptions = remember(people, lang) {
                    buildList {
                        add(OmmeshSelectOption("", OmmeshI18n.t("node.access.choose", lang = lang)))
                        for (p in people) {
                            add(OmmeshSelectOption(p.publicKey, p.name.ifBlank { p.publicKey.take(12) }))
                        }
                    }
                }
                val roleOptions = remember(rolesList) {
                    rolesList.map { (rVal, rLabel) -> OmmeshSelectOption(rVal, rLabel) }
                }
                OmmeshGroup(
                    title = i18n("node.access.giveRole"),
                    note = i18n("node.access.hint", "command" to "setperm"),
                    horizontalPadding = 0.dp
                ) {
                    OmmeshSelectRow(
                        label = i18n("node.access.contact"),
                        hint = if (people.isEmpty()) i18n("radio.trusted.nobodyYet") else null,
                        value = if (chosenContact != null) chosenContact.publicKey else "",
                        options = contactOptions,
                        disabled = people.isEmpty() || busyKey != null,
                        onSelect = { grantKey = it }
                    )
                    OmmeshRowDivider()
                    OmmeshSelectRow(
                        label = i18n("node.access.role"),
                        value = grantRole,
                        options = roleOptions,
                        disabled = busyKey != null,
                        onSelect = { grantRole = it }
                    )
                    OmmeshRowDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    ) {
                        OmmeshButton(
                            onClick = {
                                val who = chosenContact ?: return@OmmeshButton
                                val roleStr = aclRoleLabelLower(grantRole, lang)
                                val doneTxt = if (who.name.isNotBlank()) {
                                    OmmeshI18n.t("node.access.granted", "name" to who.name, "role" to roleStr, lang = lang)
                                } else {
                                    OmmeshI18n.t("node.access.grantedUnnamed", "role" to roleStr, lang = lang)
                                }
                                runSetperm("grant", who.publicKey, grantRole, doneTxt) {
                                    grantKey = ""
                                }
                            },
                            busy = busyKey == "grant",
                            enabled = online && grantKey.isNotEmpty() && busyKey == null
                        ) {
                            Text(i18n("node.access.give"), color = c.text, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }

    roleSheetEntry?.let { (targetKey, targetName, currentPerms) ->
        ModalBottomSheet(
            onDismissRequest = { roleSheetEntry = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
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
                    text = i18n("node.access.roleOf", "name" to targetName),
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    rolesList.forEachIndexed { idx, (rVal, rLabel) ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = rLabel,
                            checked = (currentPerms and 3) == rVal,
                            onSelect = {
                                roleSheetEntry = null
                                val nextPerms = (currentPerms and 3.inv()) or rVal
                                runSetperm(
                                    targetKey.take(12),
                                    targetKey,
                                    nextPerms,
                                    OmmeshI18n.t("node.access.nowRole", "name" to targetName, "role" to rLabel, lang = lang)
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    removingPrefix?.let { pref ->
        OmmeshConfirmDialog(
            title = i18n("node.access.removeTitle"),
            body = i18n("node.access.removeBody", "name" to displayName),
            confirmLabel = i18n("common.remove"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                removingPrefix = null
                runSetperm(pref, pref, 0, OmmeshI18n.t("node.access.removed", lang = lang))
            },
            onDismiss = { removingPrefix = null }
        )
    }
}


// =================================================================================================
// 4. NodeHistoryScreen (exact port of `apps/web/src/components/node/History.tsx`)
// =================================================================================================

private fun historyWindowTabs(lang: String): List<SegmentedTab> {
    val h1 = OmmeshI18n.t("node.history.lastHour", lang = lang)
    val h24 = OmmeshI18n.t("node.history.day", lang = lang)
    val d7 = OmmeshI18n.t("node.history.week", lang = lang)
    val d30 = OmmeshI18n.t("common.days", count = 30, lang = lang)
    return listOf(
        SegmentedTab("3600", if (h1.length > 8) OmmeshI18n.t("common.hours", count = 1, lang = lang) else h1),
        SegmentedTab("86400", if (h24.length > 8) OmmeshI18n.t("common.hours", count = 24, lang = lang) else h24),
        SegmentedTab("604800", if (d7.length > 8) OmmeshI18n.t("common.days", count = 7, lang = lang) else d7),
        SegmentedTab("2592000", d30)
    )
}

/** Physical default scale `[lo, hi]` per LPP sensor kind matching `History.tsx:30-49`. */
private fun historyScaleRange(
    typeName: String,
    unitTemp: String,
    unitPressure: String,
    summary: NodeAdminHelpers.SeriesSummary
): Pair<Double, Double> = when (typeName) {
    "temperature" -> if (unitTemp == OmmeshAppPrefs.UNIT_TEMP_F) -4.0 to 104.0 else -20.0 to 40.0
    "humidity", "percentage" -> 0.0 to 100.0
    "barometer" -> if (unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) 710.0 to 790.0 else 950.0 to 1050.0
    "voltage" -> 3.0 to 4.3
    "current" -> if (summary.unitKey == "node.unit.milliampere") 0.0 to 1000.0 else 0.0 to 5.0
    "power" -> if (summary.unitKey == "node.unit.milliwatt") 0.0 to 5000.0 else 0.0 to 50.0
    "luminosity" -> 0.0 to 1000.0
    else -> summary.min to summary.max
}

@Composable
fun NodeHistoryScreen(
    contact: ContactRecord,
    snapshot: SessionSnapshot,
    onRequestSensorSeries: (windowSecs: Int) -> Unit,
    onBack: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val hasBottomBar = workspaceHasBottomBar()
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val scope = rememberCoroutineScope()
    val latestSnapshot by rememberUpdatedState(snapshot)
    val key = contact.publicKey.lowercase()
    val online = snapshot.status == SessionStatus.READY
    val data = snapshot.sensorSeries[key]

    var windowSecs by remember(key) { mutableIntStateOf(data?.windowSecs ?: 86_400) }
    var requesting by remember(key) { mutableStateOf(false) }
    var errorText by remember(key) { mutableStateOf<String?>(null) }

    val jobBusy = snapshot.remoteActive?.key.equals(key, ignoreCase = true) &&
        (snapshot.remoteActive?.label == "min/max/avg" || snapshot.remoteActive?.label == "series")
    val busy = requesting || jobBusy

    fun requestWindow(secs: Int) {
        if (!online || busy) return
        windowSecs = secs
        errorText = null
        requesting = true
        val beforeAt = latestSnapshot.sensorSeries[key]?.atMs ?: 0L
        onRequestSensorSeries(secs)
        scope.launch {
            try {
                val timeoutMs = 15_000L
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val cur = latestSnapshot.sensorSeries[key]
                    if (cur != null && cur.atMs > beforeAt) {
                        return@launch
                    }
                    delay(150)
                }
                val finalData = latestSnapshot.sensorSeries[key]
                if (finalData == null || finalData.atMs <= beforeAt) {
                    errorText = OmmeshI18n.t("node.history.noReply", "seconds" to (timeoutMs / 1000L), lang = lang)
                }
            } finally {
                requesting = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        NodeSubPageHead(
            pageTitle = i18n("node.page.history"),
            contact = contact,
            remoteActive = snapshot.remoteActive,
            contacts = snapshot.contacts,
            onBack = onBack
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .let { m -> if (!hasBottomBar) m.navigationBarsPadding() else m }
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OmmeshSegmentedControl(
                tabs = remember(lang) { historyWindowTabs(lang) },
                selectedId = windowSecs.toString(),
                onSelect = { id ->
                    val next = id.toIntOrNull() ?: 86_400
                    windowSecs = next
                    if (online && !busy) requestWindow(next)
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (data != null && data.atMs > 0L) {
                        i18n("node.history.answered", "time" to formatAgoMs(data.atMs))
                    } else {
                        i18n("node.notAskedYet")
                    },
                    color = c.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                OmmeshButton(
                    onClick = { requestWindow(windowSecs) },
                    size = OmmeshButtonSize.SM,
                    busy = busy,
                    enabled = online
                ) {
                    OmmeshIcon(OmmeshIcons.Refresh, tint = c.text, size = 13.dp)
                    Text(
                        text = if (data != null) i18n("node.refresh") else i18n("node.history.ask"),
                        color = c.text,
                        fontSize = 12.sp
                    )
                }
            }

            if (!errorText.isNullOrBlank()) {
                NodeErrorBanner(text = errorText!!)
            }

            when {
                data == null -> {
                    Text(
                        text = i18n("node.history.intro"),
                        color = c.textMuted,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
                data.series.isEmpty() -> {
                    Text(
                        text = i18n("node.history.nothing"),
                        color = c.textMuted,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
                else -> {
                    OmmeshGroup(
                        title = i18n("node.history.ranges"),
                        note = i18n("node.history.hint"),
                        horizontalPadding = 0.dp
                    ) {
                        val isSquare = c.look == ThemeLook.LCD || c.look == ThemeLook.CLASSIC
                        val bandBg = lerp(c.panel, c.accent, 0.45f)
                        val groupBg = if (c.look == ThemeLook.CLASSIC) c.elevated else c.panel

                        data.series.forEachIndexed { idx, ch ->
                            if (idx > 0) OmmeshRowDivider()
                            val shown = NodeAdminHelpers.powerSummary(ch, data.series)
                            val summary = remember(shown, appPrefs.unitTemp, appPrefs.unitPressure) {
                                NodeAdminHelpers.summarizeSeries(shown, appPrefs.unitTemp, appPrefs.unitPressure)
                            }
                            val typeName = SensorUnitMath.lppTypeName(ch.lppType)
                            val title = if (typeName != "unknown") {
                                (if (shown !== ch) "≈ " else "") + i18n("node.history.kind.$typeName")
                            } else {
                                i18n("node.history.unknownType", "type" to ch.lppType)
                            }
                            val unitStr = summary.unitKey?.let { i18n(it) }
                            val channelLabel = if (!unitStr.isNullOrBlank()) {
                                i18n("node.history.channelUnit", "channel" to ch.channel, "unit" to unitStr)
                            } else {
                                i18n("node.history.channel", "channel" to ch.channel)
                            }
                            val minText = formatNumberRu(summary.min, summary.digits, 0)
                            val avgText = formatNumberRu(summary.avg, summary.digits, 0)
                            val maxText = formatNumberRu(summary.max, summary.digits, 0)

                            // True physical scale `[lo..hi]` matching Web `History.tsx:144-185` & `nodes.css:331-368`
                            val (baseLo, baseHi) = remember(typeName, appPrefs.unitTemp, appPrefs.unitPressure, summary) {
                                historyScaleRange(typeName, appPrefs.unitTemp, appPrefs.unitPressure, summary)
                            }
                            var lo = min(baseLo, summary.min)
                            var hi = max(baseHi, summary.max)
                            if (hi - lo < 1e-9) {
                                lo -= 1.0
                                hi += 1.0
                            }
                            val scaleSpan = hi - lo
                            val minFrac = ((summary.min - lo) / scaleSpan).toFloat().coerceIn(0f, 1f)
                            val maxFrac = ((summary.max - lo) / scaleSpan).toFloat().coerceIn(0f, 1f)
                            val avgFrac = ((summary.avg - lo) / scaleSpan).toFloat().coerceIn(0f, 1f)
                            val loLabel = formatNumberRu(lo, summary.digits, 0)
                            val hiLabel = formatNumberRu(hi, summary.digits, 0)

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Header row: name/channel on left, avg mean + min–max on right (exact `History.tsx:162-184`)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = title,
                                            color = c.text,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = channelLabel,
                                            color = c.textFaint,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Column(
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = buildAnnotatedString {
                                                withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold)) {
                                                    append(avgText)
                                                }
                                                append(' ')
                                                withStyle(SpanStyle(color = c.textMuted, fontSize = 12.sp)) {
                                                    append(i18n("node.history.mean"))
                                                }
                                            },
                                            fontSize = 14.sp,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "$minText – $maxText",
                                            color = c.textMuted,
                                            fontSize = 12.sp,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                            maxLines = 1
                                        )
                                    }
                                }

                                // Physical `[min..max]` band plotted on `[lo..hi]` scale with mean tick + scale labels
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Canvas(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(14.dp)
                                    ) {
                                        val w = size.width
                                        val cy = size.height / 2f
                                        val railH = 2.dp.toPx()
                                        val railR = if (isSquare) 0f else railH / 2f
                                        // Full scale rail (`range-track::before`)
                                        drawRoundRect(
                                            color = c.borderStrong,
                                            topLeft = Offset(0f, cy - railH / 2f),
                                            size = Size(w, railH),
                                            cornerRadius = CornerRadius(railR, railR)
                                        )
                                        // `[min..max]` band (`range-band`)
                                        val bandH = 8.dp.toPx()
                                        val bandR = if (isSquare) 0f else bandH / 2f
                                        val minBandW = 4.dp.toPx()
                                        val bx = (minFrac * w).coerceIn(0f, (w - minBandW).coerceAtLeast(0f))
                                        val bw = ((maxFrac - minFrac) * w).coerceAtLeast(minBandW).coerceAtMost(w - bx)
                                        drawRoundRect(
                                            color = bandBg,
                                            topLeft = Offset(bx, cy - bandH / 2f),
                                            size = Size(bw, bandH),
                                            cornerRadius = CornerRadius(bandR, bandR)
                                        )
                                        // Mean tick with group-bg halo (`range-avg`)
                                        val tickW = 3.dp.toPx()
                                        val halo = 2.dp.toPx()
                                        val tickR = if (isSquare) 0f else 1.5.dp.toPx()
                                        val ax = (avgFrac * w).coerceIn(tickW / 2f, (w - tickW / 2f).coerceAtLeast(tickW / 2f))
                                        drawRoundRect(
                                            color = groupBg,
                                            topLeft = Offset(ax - tickW / 2f - halo, 0f),
                                            size = Size(tickW + halo * 2f, size.height),
                                            cornerRadius = CornerRadius(tickR, tickR)
                                        )
                                        drawRoundRect(
                                            color = c.accent,
                                            topLeft = Offset(ax - tickW / 2f, 0f),
                                            size = Size(tickW, size.height),
                                            cornerRadius = CornerRadius(tickR, tickR)
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = loLabel,
                                            color = c.textFaint,
                                            fontSize = 10.sp,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                        )
                                        Text(
                                            text = hiLabel,
                                            color = c.textFaint,
                                            fontSize = 10.sp,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                        )
                                    }
                                }

                                if (summary.points.size > 1) {
                                    OmmeshSparkline(
                                        values = summary.points,
                                        times = ch.points.map { it.atMs },
                                        unit = unitStr.orEmpty(),
                                        digits = summary.digits,
                                        day = data.windowSecs <= 86_400,
                                        dotBgColor = groupBg
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =================================================================================================
// 5. NodeSensorPushScreen (exact port of `apps/web/src/components/node/SensorPush.tsx`)
// =================================================================================================

@Composable
fun NodeSensorPushScreen(
    contact: ContactRecord,
    snapshot: SessionSnapshot,
    onWatchSensor: (thresholdsJson: String) -> Unit,
    onUnwatchSensor: () -> Unit,
    onRequestTelemetry: (() -> Unit)? = null,
    onOpenConsole: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val hasBottomBar = workspaceHasBottomBar()
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val scope = rememberCoroutineScope()
    val latestSnapshot by rememberUpdatedState(snapshot)
    val key = contact.publicKey.lowercase()
    val online = snapshot.status == SessionStatus.READY
    val watch = snapshot.sensorWatches[key]
    val telemetry = snapshot.telemetry[key]
    val admin = snapshot.logins[key]?.isAdmin == true
    val unitTemp = appPrefs.unitTemp
    val unitPressure = appPrefs.unitPressure

    var busy by remember(key) { mutableStateOf(false) }
    var errorText by remember(key) { mutableStateOf<String?>(null) }

    val thresholds = watch?.thresholds.orEmpty()
    val targets = remember(telemetry?.readings, thresholds) {
        val fromReadings = SensorPushCatalog.pushTargets(telemetry?.readings.orEmpty())
        val extra = thresholds
            .map { SensorPushCatalog.PushTarget(it.channel, it.type) }
            .filter { t -> fromReadings.none { it.channel == t.channel && it.type == t.type } }
        fromReadings + extra
    }
    val pushOn = watch?.state == "on" || watch?.state == "asking"

    fun sendThresholds(next: List<SensorThreshold>) {
        if (!online || busy) return
        busy = true
        errorText = null
        scope.launch {
            try {
                if (next.isEmpty()) {
                    onUnwatchSensor()
                    delay(400)
                    return@launch
                }
                val startedAt = System.currentTimeMillis()
                onWatchSensor(SensorThreshold.listToJson(next))
                val deadline = startedAt + 12_000L
                while (System.currentTimeMillis() < deadline) {
                    val w = latestSnapshot.sensorWatches[key]
                    if (w != null && w.askedAtMs >= startedAt - 1000L) {
                        if (w.state == "on") return@launch
                        if (w.state == "refused") {
                            errorText = "${OmmeshI18n.t("node.push.refused", lang = lang)} ${OmmeshI18n.t("node.push.refusedDetail", lang = lang)}"
                            return@launch
                        }
                    }
                    delay(150)
                }
                val finalWatch = latestSnapshot.sensorWatches[key]
                if (finalWatch?.state != "on") {
                    errorText = "${OmmeshI18n.t("node.push.silent", lang = lang)} ${OmmeshI18n.t("node.push.silentDetail", lang = lang)}"
                }
            } finally {
                busy = false
            }
        }
    }

    fun toggleWatch(enabled: Boolean) {
        if (!online || busy) return
        if (!enabled) {
            sendThresholds(emptyList())
            return
        }
        busy = true
        errorText = null
        scope.launch {
            try {
                var readings = latestSnapshot.telemetry[key]?.readings
                if (readings == null && onRequestTelemetry != null) {
                    val beforeAt = latestSnapshot.telemetry[key]?.atMs ?: 0L
                    onRequestTelemetry()
                    val deadline = System.currentTimeMillis() + 12_000L
                    while (System.currentTimeMillis() < deadline) {
                        val cur = latestSnapshot.telemetry[key]
                        if (cur != null && cur.atMs > beforeAt) {
                            readings = cur.readings
                            break
                        }
                        delay(150)
                    }
                    readings = readings ?: latestSnapshot.telemetry[key]?.readings
                }
                val existing = latestSnapshot.sensorWatches[key]?.thresholds.orEmpty()
                val next = if (existing.isNotEmpty()) {
                    existing
                } else {
                    SensorPushCatalog.defaultThresholds(readings.orEmpty(), unitTemp, unitPressure)
                }
                if (next.isEmpty()) {
                    errorText = OmmeshI18n.t("node.push.nothing", lang = lang)
                    return@launch
                }
                val startedAt = System.currentTimeMillis()
                onWatchSensor(SensorThreshold.listToJson(next))
                val deadline = startedAt + 12_000L
                while (System.currentTimeMillis() < deadline) {
                    val w = latestSnapshot.sensorWatches[key]
                    if (w != null && w.askedAtMs >= startedAt - 1000L) {
                        if (w.state == "on") return@launch
                        if (w.state == "refused") {
                            errorText = "${OmmeshI18n.t("node.push.refused", lang = lang)} ${OmmeshI18n.t("node.push.refusedDetail", lang = lang)}"
                            return@launch
                        }
                    }
                    delay(150)
                }
                val finalWatch = latestSnapshot.sensorWatches[key]
                if (finalWatch?.state != "on") {
                    errorText = "${OmmeshI18n.t("node.push.silent", lang = lang)} ${OmmeshI18n.t("node.push.silentDetail", lang = lang)}"
                }
            } finally {
                busy = false
            }
        }
    }

    val statusHint = when (watch?.state) {
        "asking" -> i18n("node.console.waiting")
        "on" -> {
            val untilStr = watch.untilMs?.takeIf { it > 0L }?.let { ms ->
                val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
                i18n("node.push.until", "time" to hhmm)
            }
            listOfNotNull(untilStr, watch.region?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { null }
        }
        else -> null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        NodeSubPageHead(
            pageTitle = i18n("node.page.push"),
            contact = contact,
            remoteActive = snapshot.remoteActive,
            contacts = snapshot.contacts,
            onBack = onBack
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .let { m -> if (!hasBottomBar) m.navigationBarsPadding() else m }
                .padding(top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Watch toggle & live state (omit redundant `"refused"` pill — error banner below explains it)
            OmmeshGroup {
                OmmeshSwitchRow(
                    label = i18n("node.push.switch"),
                    hint = statusHint,
                    checked = pushOn,
                    disabled = !online || busy,
                    onCheckedChange = { toggleWatch(it) }
                )
                if (watch != null && (watch.state == "asking" || watch.state == "on")) {
                    OmmeshRowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (watch.state) {
                            "asking" -> {
                                OmmeshSpinner(size = 14.dp, color = c.accent)
                                Text(i18n("node.console.waiting"), color = c.textMuted, fontSize = 13.sp)
                            }
                            "on" -> {
                                OmmeshStatusPill(
                                    text = i18n("common.on"),
                                    tone = OmmeshPillTone.OK
                                )
                                Text(
                                    text = i18n("node.push.count", count = thresholds.size),
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!watch.region.isNullOrBlank()) {
                                    OmmeshStatusPill(text = watch.region, tone = OmmeshPillTone.DEFAULT)
                                }
                            }
                        }
                    }
                }
            }

            if (watch?.state == "refused") {
                NodeErrorBanner(
                    text = "${i18n("node.push.refused")} ${i18n("node.push.refusedDetail")}",
                    modifier = Modifier.padding(horizontal = 12.dp),
                    actionLabel = if (admin && onOpenConsole != null) i18n("node.push.console") else null,
                    onAction = if (admin) onOpenConsole else null
                )
            } else if (!errorText.isNullOrBlank()) {
                NodeErrorBanner(
                    text = errorText!!,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }

            if (targets.isEmpty()) {
                OmmeshGroup {
                    Text(
                        text = i18n("node.push.nothing"),
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                    if (onRequestTelemetry != null) {
                        OmmeshRowDivider()
                        OmmeshActionRow(
                            label = i18n("node.readings.ask"),
                            air = true,
                            disabled = !online || busy,
                            onClick = onRequestTelemetry
                        )
                    }
                }
            } else {
                val repeatedTypes = remember(targets) {
                    targets.groupBy { it.type }.filterValues { it.size > 1 }.keys
                }
                val anyFull = remember(targets, thresholds) {
                    targets.any { t ->
                        thresholds.none { it.channel == t.channel && it.type == t.type } &&
                            !SensorPushCatalog.fits(thresholds, t)
                    }
                }
                OmmeshGroup(
                    title = i18n("node.push.whenTitle"),
                    note = if (anyFull) i18n("node.push.full") else null
                ) {
                    targets.forEachIndexed { idx, target ->
                        if (idx > 0) OmmeshRowDivider()
                        val active = thresholds.firstOrNull { it.channel == target.channel && it.type == target.type }
                        val canFit = active != null || SensorPushCatalog.fits(thresholds, target)
                        val isSelfBattery = target.channel == SensorPushCatalog.SELF_CHANNEL && target.type == "voltage"
                        val baseName = if (isSelfBattery) {
                            i18n("node.readings.battery")
                        } else {
                            NodeReadingsMath.lppLabelRu(target.type)
                        }
                        val rowLabel = if (target.type in repeatedTypes && target.channel != SensorPushCatalog.SELF_CHANNEL) {
                            "$baseName · ${i18n("node.push.channel", "channel" to target.channel)}"
                        } else {
                            baseName
                        }
                        val steps = remember(target, active, unitTemp, unitPressure) {
                            SensorPushCatalog.stepsWith(
                                SensorPushCatalog.thresholdSteps(target.type, unitTemp, unitPressure),
                                active?.delta
                            )
                        }
                        val matchedStep = active?.let { a -> steps.firstOrNull { abs(it - a.delta) < 1e-6 } }
                        val selectedValue = matchedStep?.toString() ?: "off"
                        val options = remember(steps, target.type, unitTemp, unitPressure, lang) {
                            buildList {
                                add(OmmeshSelectOption("off", OmmeshI18n.t("node.push.off", lang = lang)))
                                for (step in steps) {
                                    add(
                                        OmmeshSelectOption(
                                            step.toString(),
                                            SensorPushCatalog.deltaLabel(target.type, step, unitTemp, unitPressure, lang)
                                        )
                                    )
                                }
                            }
                        }
                        OmmeshSelectRow(
                            label = rowLabel,
                            hint = if (!canFit) i18n("node.push.full") else null,
                            value = selectedValue,
                            options = options,
                            sheetTitle = "$baseName · ${i18n("node.push.whenTitle")}",
                            disabled = !online || busy || !canFit,
                            onSelect = { picked ->
                                val delta = if (picked == "off") null else picked.toDoubleOrNull()
                                sendThresholds(SensorPushCatalog.withThreshold(thresholds, target, delta))
                            }
                        )
                    }
                }
            }
        }
    }
}
