package dev.cm4ker.meshnet.app.ui.components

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.location.ElevationProfile
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.LineOfSightResult
import dev.cm4ker.meshnet.app.location.LinkRadio
import dev.cm4ker.meshnet.app.location.LosEngine
import dev.cm4ker.meshnet.app.location.LosVerdict
import dev.cm4ker.meshnet.app.location.toLinkRadio
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.routing.MeasuredLeg
import dev.cm4ker.meshnet.app.routing.MeshRoutingTool
import dev.cm4ker.meshnet.app.routing.NeighbourFilter
import dev.cm4ker.meshnet.app.routing.NeighbourRow
import dev.cm4ker.meshnet.app.routing.NeighbourSort
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.routing.SignalQuality
import dev.cm4ker.meshnet.app.routing.contactLosEnd
import dev.cm4ker.meshnet.app.routing.formatRoundDistance
import dev.cm4ker.meshnet.app.routing.heardInList
import dev.cm4ker.meshnet.app.routing.kmTicks
import dev.cm4ker.meshnet.app.routing.kmToPlace
import dev.cm4ker.meshnet.app.routing.nameOfHash
import dev.cm4ker.meshnet.app.routing.passesNeighbourFilter
import dev.cm4ker.meshnet.app.routing.placeToKm
import dev.cm4ker.meshnet.app.routing.scaleKm
import dev.cm4ker.meshnet.app.routing.snrQuality
import dev.cm4ker.meshnet.app.routing.withinNeighbourDistance
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.screens.NodeSignInSheet
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Repeater-to-Repeater Span Trace Sheet (`apps/web/src/components/tools/SpanSheet.tsx`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpanSheetPanel(
    tool: MeshRoutingTool.Span,
    snapshot: SessionSnapshot,
    routingEngine: RoutingEngine,
    onOpenLos: (LosEnd, LosEnd, MeasuredLeg?) -> Unit,
    onClose: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val routingState by routingEngine.state.collectAsState()
    val a = snapshot.contacts.find { it.publicKey.equals(tool.from, ignoreCase = true) }
    val b = tool.to?.let { t -> snapshot.contacts.find { it.publicKey.equals(t, ignoreCase = true) } }
    val nameA = a?.name?.ifBlank { tool.from.take(8) } ?: "?"
    val online = snapshot.status == SessionStatus.READY

    if (b == null) {
        val repeaters = remember(snapshot.contacts, tool.from) {
            snapshot.contacts
                .filter { it.type == 2 && !it.publicKey.equals(tool.from, ignoreCase = true) }
                .sortedByDescending { it.heardAtSecs }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ToolSheetHeader(
                title = i18n("tools.span.title", "name" to nameA),
                subtitle = i18n("tools.span.tap"),
                onBack = onClose
            )
            Text(
                text = i18n("tools.span.explain", "name" to nameA),
                color = c.textMuted,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            if (repeaters.isNotEmpty()) {
                OmmeshGroup(
                    title = i18n("tools.survey.repeaters"),
                    modifier = Modifier.padding(horizontal = 16.dp),
                    horizontalPadding = 0.dp
                ) {
                    repeaters.take(12).forEachIndexed { idx, rep ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshLinkRow(
                            label = rep.name.ifBlank { rep.publicKey.take(8) },
                            hint = if (rep.heardAtSecs > 0) {
                                OmmeshI18n.t("tools.nb.heard", "time" to formatAgo(rep.heardAtSecs), lang = lang)
                            } else null,
                            onClick = { routingEngine.openSpan(tool.from, rep.publicKey) }
                        )
                    }
                }
            }
        }
        return
    }

    val key = RoutingEngine.spanKey(tool.from, tool.to)
    val p = routingState.pings[key]
    val nameB = b.name.ifBlank { tool.to.take(8) }
    val running = p?.running == true
    val gaveUp = !running && p?.search?.done == true && p.search.found.not()
    fun nameForHash(h: String): String = nameOfHash(h, snapshot.contacts) ?: h
    val chain = p?.chain?.takeIf { it.isNotEmpty() }
    val approach = if (chain != null && p.from > 0) chain.take(p.from) else emptyList()
    val between = if (chain != null) chain.drop(max(0, p.from)) else emptyList()
    val names = if (chain != null) listOf(OmmeshI18n.t("tools.you", lang = lang)) + chain.map(::nameForHash) else emptyList()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ToolSheetHeader(
            title = "$nameA → $nameB",
            subtitle = i18n("tools.span.measured"),
            onBack = onClose
        )
        if (between.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                between.forEachIndexed { i, h ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (i > 0) Text("›", color = c.textFaint, fontSize = 13.5.sp)
                        Text(
                            text = nameForHash(h),
                            color = c.text,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
        if (approach.isNotEmpty()) {
            Text(
                text = i18n("tools.span.reached", "path" to approach.joinToString(" › ", transform = ::nameForHash)),
                color = c.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
        if (p != null) {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                CheckResultCard(
                    p = p,
                    names = names,
                    reach = null,
                    placed = true,
                    contacts = snapshot.contacts,
                    onLeg = { idx ->
                        val ends = chainLosEnds(p.chain, snapshot)
                        val x = ends.getOrNull(idx)
                        val y = ends.getOrNull(idx + 1)
                        if (x != null && y != null) {
                            onOpenLos(x, y, RoutingEngine.measuredLegs(p).getOrNull(idx))
                        }
                    }
                )
            }
        }
        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
            OmmeshButton(
                onClick = {
                    when {
                        running -> routingEngine.stopPing(key)
                        gaveUp -> routingEngine.keepLooking(key)
                        else -> routingEngine.ping(key)
                    }
                },
                variant = if (running) OmmeshButtonVariant.DEFAULT else OmmeshButtonVariant.PRIMARY,
                size = OmmeshButtonSize.LG,
                enabled = online,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = when {
                        running -> i18n("tools.stop")
                        gaveUp -> i18n("tools.keepLooking")
                        else -> i18n("tools.check")
                    },
                    color = if (running) c.text else c.accentContrast,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        if (p == null) {
            Text(
                text = i18n("tools.span.tapAnother"),
                color = c.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }
}

private const val KEPT_NEIGHBOURS_MAX = 50
private const val SNR_LOW = -20.0
private const val SNR_HIGH = 15.0

private fun snrPlace(snr: Double): Float =
    ((snr.coerceIn(SNR_LOW, SNR_HIGH) - SNR_LOW) / (SNR_HIGH - SNR_LOW)).toFloat()

/** Half-dB steps matching `NeighboursSheet.tsx#snrAt`. */
private fun snrAt(place: Float): Double =
    ((SNR_LOW + place * (SNR_HIGH - SNR_LOW)) * 2.0).roundToInt() / 2.0

private fun signedSnr(snr: Double): String {
    val mag = abs(snr)
    val digits = if (mag == mag.toLong().toDouble()) mag.toLong().toString() else mag.toString()
    return when {
        snr > 0.0 -> "+$digits"
        snr < 0.0 -> "−$digits"
        else -> digits
    }
}

private fun dbText(snr: Double, lang: String): String =
    OmmeshI18n.t("tools.unit.db", "value" to signedSnr(snr), lang = lang)

private fun Double.toSliderTone(): OmmeshSliderTone = when (snrQuality(this)) {
    SignalQuality.GOOD -> OmmeshSliderTone.GOOD
    SignalQuality.FAIR -> OmmeshSliderTone.FAIR
    SignalQuality.WEAK -> OmmeshSliderTone.WEAK
}

/**
 * Repeater Neighbours Sheet & Link Card over the live Mesh map.
 * 1-to-1 with `apps/web/src/components/tools/NeighboursSheet.tsx`.
 */
@Composable
fun NeighboursSheetPanel(
    tool: MeshRoutingTool.Neighbours,
    snapshot: SessionSnapshot,
    routingEngine: RoutingEngine,
    onOpenProfile: (String) -> Unit,
    onOpenLos: (LosEnd, LosEnd, MeasuredLeg?) -> Unit,
    onFitNeighbours: () -> Unit = {},
    onCloseAll: () -> Unit = { routingEngine.closeAllTools() },
    onClose: () -> Unit,
    onSendLogin: ((publicKey: String, password: String) -> Unit)? = null,
    onRelearnReturnPath: ((publicKey: String, password: String) -> Unit)? = null,
    onToast: ((String) -> Unit)? = null
) {
    if (tool.link != null) {
        NeighbourLinkCard(
            tool = tool,
            linkKey = tool.link,
            snapshot = snapshot,
            routingEngine = routingEngine,
            onOpenProfile = onOpenProfile,
            onOpenLos = onOpenLos,
            onBackToList = { routingEngine.setNeighbourLink(null) },
            onCloseAll = onCloseAll,
            onSendLogin = onSendLogin,
            onRelearnReturnPath = onRelearnReturnPath,
            onToast = onToast
        )
    } else {
        NeighbourListView(
            tool = tool,
            snapshot = snapshot,
            routingEngine = routingEngine,
            onFitNeighbours = onFitNeighbours,
            onClose = onClose
        )
    }
}

private fun heardWhen(heardS: Double, nowMs: Long, lang: String): String {
    val heardMs = nowMs - (heardS.coerceAtLeast(0.0) * 1000.0).toLong()
    return OmmeshI18n.t("tools.nb.heard", "time" to formatAgoPhrase(heardMs, nowMs), lang = lang)
}

private fun reachText(f: NeighbourFilter, lang: String): String = when {
    f.fromKm > 0.0 && f.toKm != null -> OmmeshI18n.t(
        "tools.nb.kmSpan",
        "from" to formatRoundDistance(f.fromKm, lang = lang),
        "to" to formatRoundDistance(f.toKm, lang = lang),
        lang = lang
    )
    f.fromKm > 0.0 -> OmmeshI18n.t(
        "tools.nb.kmFrom",
        "from" to formatRoundDistance(f.fromKm, lang = lang),
        lang = lang
    )
    f.toKm != null -> OmmeshI18n.t(
        "tools.nb.kmTo",
        "to" to formatRoundDistance(f.toKm, lang = lang),
        lang = lang
    )
    else -> OmmeshI18n.t("tools.nb.anyDistance", lang = lang)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NeighbourListView(
    tool: MeshRoutingTool.Neighbours,
    snapshot: SessionSnapshot,
    routingEngine: RoutingEngine,
    onFitNeighbours: () -> Unit,
    onClose: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val routingState by routingEngine.state.collectAsState()
    val fetch = routingState.neighbourFetches[tool.key]
    val sort = routingState.neighbourSort
    var offOpen by remember { mutableStateOf(false) }
    var sifting by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val hub = snapshot.contacts.find { it.publicKey.equals(tool.key, ignoreCase = true) }
    val hubName = hub?.name?.ifBlank { tool.key.take(8) } ?: OmmeshI18n.t("tools.nb.theRepeater", lang = lang)
    val rawList = snapshot.nodeNeighbours[tool.key]
    val meta = snapshot.nodeNeighboursMeta[tool.key]
    var all by remember(tool.key) { mutableStateOf<List<NeighbourRow>>(emptyList()) }
    LaunchedEffect(routingEngine, tool.key, rawList, meta, snapshot.contacts, sort, nowMs) {
        all = withContext(Dispatchers.Default) {
            routingEngine.neighbourRows(tool.key, sort, snapshot.contacts, nowMs)
        }
    }
    val filter = tool.filter
    val filtering = filter.active
    val rows = remember(all, filter) { all.filter { passesNeighbourFilter(it, filter) } }
    val placed = remember(rows) { rows.filter { it.placed } }
    val off = remember(rows) { rows.filter { !it.placed } }

    val online = snapshot.status == SessionStatus.READY
    val running = fetch?.running == true
    val total = meta?.total ?: rawList?.size ?: 0
    val loadedCount = rawList?.size ?: 0
    val complete = meta != null && loadedCount >= total

    val goodCount = placed.count { snrQuality(it.snr) == SignalQuality.GOOD }
    val fairCount = placed.count { snrQuality(it.snr) == SignalQuality.FAIR }
    val weakCount = placed.count { snrQuality(it.snr) == SignalQuality.WEAK }

    val subtitle = when {
        rawList == null -> if (running) {
            OmmeshI18n.t("tools.nb.asking", "name" to hubName, lang = lang)
        } else {
            OmmeshI18n.t("tools.nb.notAsked", lang = lang)
        }
        complete -> {
            val ago = if (meta.atMs > 0L) formatAgoPhrase(meta.atMs, nowMs) else ""
            if (filtering) {
                OmmeshI18n.t(
                    "tools.nb.subFiltered",
                    "total" to total,
                    "shown" to placed.size,
                    "placed" to all.count { it.placed },
                    "time" to ago,
                    lang = lang
                )
            } else {
                OmmeshI18n.t(
                    "tools.nb.subComplete",
                    "total" to total,
                    "placed" to placed.size,
                    "time" to ago,
                    lang = lang
                )
            }
        }
        else -> OmmeshI18n.t("tools.nb.soFar", "count" to loadedCount, "total" to total, lang = lang)
    }
    val missing = (total - loadedCount).coerceAtLeast(0)
    val pages = max(1, ceil(max(total, RoutingEngine.NEIGHBOURS_PAGE) / RoutingEngine.NEIGHBOURS_PAGE.toDouble()).toInt())

    fun clearFilterAndFit() {
        routingEngine.setNeighbourFilter(NeighbourFilter())
        onFitNeighbours()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ToolSheetHeader(
            title = i18n("tools.nb.title", "name" to hubName),
            subtitle = subtitle,
            onBack = onClose,
            trailing = {
                if (all.isNotEmpty()) {
                    Box {
                        OmmeshIconButton(
                            onClick = { sifting = !sifting },
                            active = sifting
                        ) {
                            OmmeshIcon(
                                OmmeshIcons.Filter,
                                tint = if (sifting) c.accent else c.textMuted,
                                size = 18.dp
                            )
                        }
                        if (filtering && !sifting) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = (-5).dp, y = 5.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(c.accent)
                                    .border(1.5.dp, c.bg, CircleShape)
                            )
                        }
                    }
                }
            }
        )

        if (sifting) {
            NeighbourFilterPanel(
                hubName = hubName,
                rows = all,
                filter = filter,
                onChange = { routingEngine.setNeighbourFilter(it) },
                onClear = ::clearFilterAndFit,
                onFitNeighbours = onFitNeighbours,
                onDone = { sifting = false }
            )
        } else if (filtering) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FlowRow(
                    modifier = Modifier
                        .weight(1f)
                        .clip(c.shape(8.dp))
                        .clickable { sifting = true }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (filter.minSnr != null) {
                        FilterTagPill(
                            OmmeshI18n.t("tools.nb.noWorse", "value" to dbText(filter.minSnr, lang), lang = lang)
                        )
                    }
                    if (filter.fromKm > 0.0 || filter.toKm != null) {
                        FilterTagPill(reachText(filter, lang))
                    }
                    if (filter.recent) {
                        FilterTagPill(i18n("tools.nb.recentOnly"))
                    }
                }
                OmmeshIconButton(onClick = ::clearFilterAndFit) {
                    OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
                }
            }
        }

        if (filtering && all.isNotEmpty() && rows.isEmpty()) {
            Text(
                text = i18n("tools.nb.nobody"),
                color = c.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        // Summary + Sort bar (`.nb-summary` + `.sort-btn.nb-sort`)
        if (placed.isNotEmpty() || rows.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = if (rows.size > 1) 10.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (placed.isNotEmpty()) {
                        DotStat(c.success, OmmeshI18n.t("tools.nb.good", count = goodCount, lang = lang))
                        DotStat(c.warning, OmmeshI18n.t("tools.nb.fair", count = fairCount, lang = lang))
                        DotStat(c.danger, OmmeshI18n.t("tools.nb.weak", count = weakCount, lang = lang))
                        if (off.isNotEmpty()) {
                            Text(
                                "· ${OmmeshI18n.t("tools.nb.offMap", "count" to off.size, lang = lang)}",
                                color = c.textMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                if (rows.size > 1) {
                    val sortChanged = sort != NeighbourSort.SIGNAL
                    val sortTint = if (sortChanged) c.accent else c.textMuted
                    Row(
                        modifier = Modifier
                            .clip(c.shape(4.dp))
                            .clickable { sortMenuOpen = true }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OmmeshIcon(OmmeshIcons.Sort, tint = sortTint, size = 14.dp)
                        Text(
                            text = sort.short,
                            color = sortTint,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        OmmeshIcon(OmmeshIcons.ChevronDown, tint = sortTint, size = 12.dp)
                    }
                }
            }
        }

        // Progress / error / resume banners (`.nb-progress`)
        if (running && rawList != null && !complete) {
            val frac = (loadedCount.toFloat() / max(1, total).toFloat()).coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(c.shape(8.dp))
                    .background(c.panel)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        i18n("tools.nb.gettingRest", "count" to loadedCount, "total" to total),
                        color = c.text,
                        fontSize = 12.5.sp
                    )
                    OmmeshSpinner(size = 14.dp, color = c.textMuted)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(c.shape(2.dp))
                        .background(c.borderStrong)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(4.dp)
                            .background(c.accent)
                    )
                }
            }
        } else if (!running && fetch?.error != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(c.shape(8.dp))
                    .background(c.dangerSubtle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (fetch.silent) {
                        if (missing > 0) {
                            OmmeshI18n.t("tools.nb.noAnswerMissing", "name" to hubName, "missing" to missing, lang = lang)
                        } else {
                            OmmeshI18n.t("tools.nb.noAnswer", "name" to hubName, lang = lang)
                        }
                    } else fetch.error,
                    color = c.text,
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f)
                )
                OmmeshButton(
                    onClick = { routingEngine.fetchAllNeighbours(tool.key, force = false) },
                    enabled = online,
                    size = OmmeshButtonSize.SM
                ) {
                    OmmeshIcon(OmmeshIcons.Refresh, tint = c.text, size = 13.dp)
                    Text(i18n("common.tryAgain"), color = c.text, fontSize = 12.sp)
                }
            }
        } else if (!running && rawList != null && !complete && missing > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(c.shape(8.dp))
                    .background(c.panel)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (online) {
                        OmmeshI18n.t("tools.nb.moreToFetch", "count" to missing, lang = lang)
                    } else {
                        OmmeshI18n.t("tools.nb.moreOffline", "count" to missing, lang = lang)
                    },
                    color = c.text,
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f)
                )
                if (online) {
                    OmmeshButton(
                        onClick = { routingEngine.fetchAllNeighbours(tool.key, force = false) },
                        size = OmmeshButtonSize.SM
                    ) {
                        Text(i18n("tools.nb.getRest"), color = c.text, fontSize = 12.sp)
                    }
                }
            }
        }

        if (rawList != null && total == 0) {
            Text(
                text = i18n("tools.nb.none"),
                color = c.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        // Full-bleed edge-to-edge placed neighbours list (`.list-rows.nb-rows`)
        if (placed.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                placed.forEach { r ->
                    val nb = r.contact!!
                    val heardStr = heardWhen(r.heardS, nowMs, lang)
                    val sub = if (r.stale) {
                        OmmeshI18n.t("tools.nb.mayBeGone", "heard" to heardStr, lang = lang)
                    } else {
                        listOfNotNull(heardStr, r.km?.let { formatDistanceRu(it) }).joinToString(" · ")
                    }
                    NeighbourListItemRow(
                        name = nb.name.ifBlank { nb.publicKey.take(8) },
                        nodeType = nb.type,
                        subtitle = sub,
                        stale = r.stale,
                        snr = r.snr,
                        clickable = true,
                        onClick = { routingEngine.setNeighbourLink(nb.publicKey) }
                    )
                }
            }
        }

        // Off-map neighbours collapsible section (`.nb-off-toggle` + `.list-rows.nb-rows`)
        if (off.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    color = c.border,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .clickable { offOpen = !offOpen }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = i18n("tools.nb.notOnMap", "count" to off.size),
                        color = c.textMuted,
                        fontSize = 12.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    OmmeshIcon(
                        if (offOpen) OmmeshIcons.ChevronDown else OmmeshIcons.ChevronRight,
                        tint = c.textMuted,
                        size = 14.dp
                    )
                }
                if (offOpen) {
                    off.forEach { r ->
                        val nb = r.contact
                        val heardStr = heardWhen(r.heardS, nowMs, lang)
                        NeighbourListItemRow(
                            name = nb?.name?.ifBlank { nb.publicKey.take(8) } ?: r.prefix,
                            nodeType = nb?.type ?: 2,
                            subtitle = if (nb != null) {
                                OmmeshI18n.t("tools.nb.noPosition", "heard" to heardStr, lang = lang)
                            } else {
                                OmmeshI18n.t("tools.nb.notContact", "heard" to heardStr, lang = lang)
                            },
                            stale = false,
                            snr = r.snr,
                            clickable = nb != null,
                            monoName = nb == null,
                            onClick = { nb?.let { routingEngine.setNeighbourLink(it.publicKey) } }
                        )
                    }
                }
            }
        }

        // Refresh button + centered air cost note (`.check-cost`)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OmmeshButton(
                onClick = { routingEngine.fetchAllNeighbours(tool.key, force = true) },
                enabled = online,
                busy = running,
                size = OmmeshButtonSize.LG,
                modifier = Modifier.fillMaxWidth()
            ) {
                OmmeshIcon(OmmeshIcons.Refresh, tint = c.text, size = 16.dp)
                Text(
                    text = if (running) i18n("tools.nb.askingButton") else i18n("tools.askAgain"),
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                OmmeshIcon(OmmeshIcons.Air, tint = c.warning, size = 13.dp)
                Text(
                    text = OmmeshI18n.t(
                        "tools.nb.cost",
                        count = pages,
                        params = arrayOf("name" to hubName, "max" to KEPT_NEIGHBOURS_MAX),
                        lang = lang
                    ),
                    color = c.textFaint,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
    }

    if (sortMenuOpen) {
        ModalBottomSheet(
            onDismissRequest = { sortMenuOpen = false },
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
                    text = i18n("tools.nb.sortTitle"),
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    NeighbourSort.entries.forEachIndexed { idx, s ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = s.label,
                            checked = s == sort,
                            onSelect = {
                                routingEngine.setNeighbourSort(s)
                                sortMenuOpen = false
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NeighbourFilterPanel(
    hubName: String,
    rows: List<NeighbourRow>,
    filter: NeighbourFilter,
    onChange: (NeighbourFilter) -> Unit,
    onClear: () -> Unit,
    onFitNeighbours: () -> Unit,
    onDone: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val placed = remember(rows) { rows.filter { it.km != null } }
    val maxKm = remember(placed) { scaleKm(placed) }
    val staleCount = remember(rows) { rows.count { it.stale } }

    val snrMarks = remember(rows, filter.minSnr) {
        rows.map { r ->
            OmmeshSliderMark(
                at = snrPlace(r.snr),
                tone = r.snr.toSliderTone(),
                out = filter.minSnr != null && r.snr < filter.minSnr
            )
        }
    }
    val snrTicks = remember { listOf(snrPlace(-5.0), snrPlace(0.0)) }
    val snrScale = remember(lang) {
        listOf(SNR_LOW, -5.0, 0.0, SNR_HIGH).map { v ->
            OmmeshSliderScaleTick(
                at = snrPlace(v),
                text = if (v == SNR_HIGH) dbText(v, lang) else signedSnr(v)
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(c.shape(8.dp))
            .background(c.panel)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(i18n("tools.nb.minSnr"), color = c.textMuted, fontSize = 12.sp)
            Text(
                text = if (filter.minSnr == null) i18n("tools.nb.anySignal") else dbText(filter.minSnr, lang),
                color = c.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
        OmmeshMarkedSlider(
            values = listOf(snrPlace(filter.minSnr ?: SNR_LOW)),
            thumbLabels = listOf(i18n("tools.nb.minSnr")),
            thumbDescriptions = listOf(if (filter.minSnr == null) i18n("tools.nb.anySignal") else dbText(filter.minSnr, lang)),
            onValueChange = { vals ->
                val snr = snrAt(vals[0])
                onChange(filter.copy(minSnr = if (snr <= SNR_LOW) null else snr))
            },
            marks = snrMarks,
            ticks = snrTicks,
            scale = snrScale,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        if (placed.isNotEmpty()) {
            val distMarks = remember(placed, filter.fromKm, filter.toKm, maxKm) {
                placed.map { r ->
                    OmmeshSliderMark(
                        at = kmToPlace(r.km!!, maxKm),
                        tone = r.snr.toSliderTone(),
                        out = !withinNeighbourDistance(r, filter)
                    )
                }
            }
            val distScale = remember(maxKm, lang) {
                kmTicks(maxKm).map { k ->
                    OmmeshSliderScaleTick(
                        at = kmToPlace(k, maxKm),
                        text = if (k == maxKm) formatRoundDistance(k, lang = lang) else k.toInt().toString()
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(i18n("tools.nb.distance", "name" to hubName), color = c.textMuted, fontSize = 12.sp)
                Text(
                    text = reachText(filter, lang),
                    color = c.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
            OmmeshMarkedSlider(
                thumbLabels = listOf(OmmeshI18n.tr("Минимальное расстояние", "Minimum distance", lang),
                    OmmeshI18n.tr("Максимальное расстояние", "Maximum distance", lang)),
                thumbDescriptions = listOf(formatRoundDistance(filter.fromKm, lang = lang),
                    filter.toKm?.let { formatRoundDistance(it, lang = lang) } ?: OmmeshI18n.tr("Без ограничения", "Unlimited", lang)),
                values = listOf(
                    kmToPlace(filter.fromKm, maxKm),
                    if (filter.toKm == null) 1f else kmToPlace(filter.toKm, maxKm)
                ),
                onValueChange = { vals ->
                    val a = vals[0]
                    val b = vals[1]
                    val fromKm = if (a <= 0f) 0.0 else placeToKm(a, maxKm)
                    val toKm = if (b >= 1f) null else max(0.1, placeToKm(b, maxKm))
                    if (toKm == null || fromKm < toKm) {
                        onChange(filter.copy(fromKm = fromKm, toKm = toKm))
                    }
                },
                onDone = onFitNeighbours,
                marks = distMarks,
                scale = distScale,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        if (staleCount > 0 || filter.recent) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .toggleable(filter.recent, role = Role.Switch) { onChange(filter.copy(recent = it)) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = c.text)) { append("${i18n("tools.nb.hideStale")} ") }
                        withStyle(SpanStyle(color = c.textMuted)) { append("· $staleCount") }
                    },
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f)
                )
                OmmeshSwitch(checked = filter.recent, onCheckedChange = null)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OmmeshButton(
                onClick = onClear,
                enabled = filter.active,
                size = OmmeshButtonSize.SM
            ) {
                Text(i18n("tools.nb.reset"), color = c.text, fontSize = 12.sp)
            }
            OmmeshButton(
                onClick = onDone,
                variant = OmmeshButtonVariant.PRIMARY,
                size = OmmeshButtonSize.SM
            ) {
                Text(i18n("common.done"), color = c.accentContrast, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun NeighbourLinkCard(
    tool: MeshRoutingTool.Neighbours,
    linkKey: String,
    snapshot: SessionSnapshot,
    routingEngine: RoutingEngine,
    onOpenProfile: (String) -> Unit,
    onOpenLos: (LosEnd, LosEnd, MeasuredLeg?) -> Unit,
    onBackToList: () -> Unit,
    onCloseAll: () -> Unit,
    onSendLogin: ((publicKey: String, password: String) -> Unit)? = null,
    onRelearnReturnPath: ((publicKey: String, password: String) -> Unit)? = null,
    onToast: ((String) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val routingState by routingEngine.state.collectAsState()
    var signing by remember(linkKey) { mutableStateOf(false) }

    val hub = snapshot.contacts.find { it.publicKey.equals(tool.key, ignoreCase = true) }
    val nb = snapshot.contacts.find { it.publicKey.equals(linkKey, ignoreCase = true) }
    if (hub == null || nb == null) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            ToolSheetHeader(title = i18n("tools.link.title"), subtitle = i18n("tools.link.gone"), onBack = onBackToList)
        }
        return
    }
    val key = RoutingEngine.spanKey(tool.key, linkKey)
    val p = routingState.pings[key]
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val hubName = hub.name.ifBlank { tool.key.take(8) }
    val nbName = nb.name.ifBlank { linkKey.take(8) }
    val online = snapshot.status == SessionStatus.READY

    var rowState by remember(tool.key, linkKey) { mutableStateOf<NeighbourRow?>(null) }
    LaunchedEffect(routingEngine, snapshot.nodeNeighbours, snapshot.contacts, tool.key, linkKey, nowMs) {
        rowState = withContext(Dispatchers.Default) {
            routingEngine.neighbourRows(tool.key, NeighbourSort.SIGNAL, snapshot.contacts, nowMs)
                .find { it.contact?.publicKey.equals(linkKey, ignoreCase = true) }
        }
    }
    val row = rowState
    val reverse = remember(snapshot.nodeNeighbours, linkKey, tool.key, nowMs) {
        heardInList(snapshot, linkKey, tool.key, nowMs)
    }
    val running = p?.running == true
    val legs = RoutingEngine.measuredLegs(p)
    val directLeg = if (p != null && p.from >= 0 && p.chain.size == p.from + 2) legs.getOrNull(p.from + 1) else null
    val checkedHint = if (directLeg != null && p != null) {
        OmmeshI18n.t("tools.link.checked", "time" to formatAgoPhrase(p.at, nowMs), lang = lang)
    } else null

    val aEnd = contactLosEnd(hub)
    val bEnd = contactLosEnd(nb)
    val where = if (aEnd != null && bEnd != null) {
        val d = distanceKm(aEnd.lat, aEnd.lon, bEnd.lat, bEnd.lon)
        val dir = bearingCompassRu(aEnd.lat, aEnd.lon, bEnd.lat, bEnd.lon)
        OmmeshI18n.t(
            "tools.link.where",
            "distance" to formatDistanceRu(d),
            "direction" to dir,
            "name" to hubName,
            lang = lang
        )
    } else {
        OmmeshI18n.t("tools.link.noPosition", "name" to nbName, lang = lang)
    }

    val hubHears = when {
        directLeg?.backSnr != null -> directLeg.backSnr to checkedHint!!
        row != null -> row.snr to OmmeshI18n.t(
            "tools.link.fromList",
            "heard" to heardWhen(row.heardS, nowMs, lang),
            "name" to hubName,
            lang = lang
        )
        else -> null
    }
    val nbHears = when {
        directLeg != null -> directLeg.outSnr to checkedHint!!
        reverse != null -> reverse.first to OmmeshI18n.t(
            "tools.link.fromList",
            "heard" to heardWhen(reverse.second, nowMs, lang),
            "name" to nbName,
            lang = lang
        )
        else -> null
    }
    val signedInNb = snapshot.logins[linkKey.lowercase()]?.ok == true
    val nbListMeta = snapshot.nodeNeighboursMeta[linkKey.lowercase()]
    val linkRadio = remember(snapshot.selfInfo) { snapshot.selfInfo?.toLinkRadio() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ToolSheetHeader(
            title = "$hubName — $nbName",
            subtitle = where,
            onBack = onBackToList,
            trailing = {
                OmmeshIconButton(onClick = onCloseAll) {
                    OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                }
            }
        )

        OmmeshGroup(
            modifier = Modifier.padding(horizontal = 16.dp),
            horizontalPadding = 0.dp
        ) {
            LinkSignalRow(
                label = i18n("tools.link.hears", "a" to hubName, "b" to nbName),
                hint = hubHears?.second ?: i18n("tools.link.notInList"),
                snr = hubHears?.first
            )
            OmmeshRowDivider()
            LinkSignalRow(
                label = i18n("tools.link.hears", "a" to nbName, "b" to hubName),
                hint = nbHears?.second ?: i18n("tools.link.notKnown"),
                snr = nbHears?.first
            )
        }

        if (row?.stale == true && directLeg == null) {
            val staleTime = formatAgoPhrase(nowMs - (row.heardS * 1000.0).toLong(), nowMs)
            Text(
                text = i18n("tools.link.stale", "hub" to hubName, "nb" to nbName, "time" to staleTime),
                color = c.danger,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        if (p != null) {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                CheckResultCard(
                    p = p,
                    names = listOf(OmmeshI18n.t("tools.you", lang = lang)) + p.chain.map { nameOfHash(it, snapshot.contacts) ?: it },
                    reach = null,
                    placed = true,
                    contacts = snapshot.contacts,
                    onLeg = { idx ->
                        val ends = chainLosEnds(p.chain, snapshot)
                        val x = ends.getOrNull(idx)
                        val y = ends.getOrNull(idx + 1)
                        if (x != null && y != null) onOpenLos(x, y, legs.getOrNull(idx))
                    }
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OmmeshButton(
                onClick = { if (running) routingEngine.stopPing(key) else routingEngine.ping(key) },
                variant = if (running) OmmeshButtonVariant.DEFAULT else OmmeshButtonVariant.PRIMARY,
                size = OmmeshButtonSize.LG,
                enabled = online,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (!running) {
                    OmmeshIcon(OmmeshIcons.Air, tint = c.accentContrast, size = 16.dp)
                }
                Text(
                    text = when {
                        running -> i18n("tools.stop")
                        p != null -> i18n("tools.link.checkAgain")
                        else -> i18n("tools.link.checkBoth")
                    },
                    color = if (running) c.text else c.accentContrast,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                OmmeshIcon(OmmeshIcons.Air, tint = c.warning, size = 13.dp)
                Text(
                    text = OmmeshI18n.t(
                        "tools.link.cost",
                        count = RoutingEngine.ROUNDS,
                        params = arrayOf("name" to hubName),
                        lang = lang
                    ),
                    color = c.textFaint,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }

        if (aEnd != null && bEnd != null) {
            NeighbourMiniTerrainCard(
                a = aEnd,
                b = bEnd,
                radio = linkRadio,
                onClick = { onOpenLos(aEnd, bEnd, directLeg) }
            )
        }

        OmmeshGroup(
            modifier = Modifier.padding(horizontal = 16.dp),
            horizontalPadding = 0.dp
        ) {
            OmmeshLinkRow(
                leading = { OmmeshAvatar(name = nbName, size = 26.dp, nodeType = nb.type) },
                label = nbName,
                hint = i18n("tools.link.profile"),
                onClick = { onOpenProfile(nb.publicKey) }
            )
            OmmeshRowDivider()
            OmmeshLinkRow(
                label = i18n("tools.link.neighbours", "name" to nbName),
                hint = when {
                    !signedInNb -> i18n("tools.link.signInToSee", "name" to nbName)
                    nbListMeta != null && nbListMeta.atMs > 0L -> OmmeshI18n.t(
                        "tools.link.neighboursHint",
                        "total" to nbListMeta.total,
                        "time" to formatAgoPhrase(nbListMeta.atMs, nowMs),
                        lang = lang
                    )
                    else -> i18n("tools.nb.notAsked")
                },
                disabled = !signedInNb && !online,
                trailing = if (!signedInNb) {
                    { OmmeshIcon(OmmeshIcons.Lock, tint = c.textFaint, size = 14.dp) }
                } else null,
                onClick = {
                    if (signedInNb) {
                        routingEngine.openNeighbours(nb.publicKey)
                    } else if (onSendLogin != null) {
                        signing = true
                    } else {
                        onOpenProfile(nb.publicKey)
                    }
                }
            )
        }
    }

    if (signing && onSendLogin != null) {
        NodeSignInSheet(
            contact = nb,
            login = snapshot.logins[linkKey.lowercase()],
            online = online,
            remoteActive = snapshot.remoteActive,
            onSendLogin = { pwd -> onSendLogin(nb.publicKey, pwd) },
            onRelearnReturnPath = onRelearnReturnPath?.let { fn -> { pwd -> fn(nb.publicKey, pwd) } },
            onSignedIn = {
                signing = false
                onToast?.invoke(OmmeshI18n.t("tools.signedIn", "name" to nbName, lang = lang))
                routingEngine.openNeighbours(nb.publicKey)
            },
            onDismiss = { signing = false }
        )
    }
}

/**
 * Inline terrain verdict + 56dp elevation profile mini-chart matching
 * `Terrain` & `MiniProfile` in `apps/web/src/components/tools/NeighboursSheet.tsx:464-518`.
 */
@Composable
private fun NeighbourMiniTerrainCard(
    a: LosEnd,
    b: LosEnd,
    radio: LinkRadio?,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    val ha = remember(a.key, a.defaultHeightM) {
        a.key?.let { k -> if (prefs.contains("ant_h_$k")) prefs.getFloat("ant_h_$k", a.defaultHeightM.toFloat()).toDouble() else null }
            ?: a.defaultHeightM
    }
    val hb = remember(b.key, b.defaultHeightM) {
        b.key?.let { k -> if (prefs.contains("ant_h_$k")) prefs.getFloat("ant_h_$k", b.defaultHeightM.toFloat()).toDouble() else null }
            ?: b.defaultHeightM
    }
    var profile by remember(a.lat, a.lon, b.lat, b.lon) { mutableStateOf<ElevationProfile?>(null) }
    var failed by remember(a.lat, a.lon, b.lat, b.lon) { mutableStateOf(false) }

    LaunchedEffect(a.lat, a.lon, b.lat, b.lon) {
        profile = null
        failed = false
        val res = LosEngine.fetchProfile(context, LatLon(a.lat, a.lon), LatLon(b.lat, b.lon))
        res.onSuccess { profile = it }.onFailure { failed = true }
    }

    val los = remember(profile, ha, hb, radio) {
        val p = profile
        val r = radio
        if (p != null && r != null) LosEngine.compute(p, ha, hb, r) else null
    }
    val verdictLabel = when (los?.verdict) {
        LosVerdict.CLEAR -> i18n("tools.verdict.clear")
        LosVerdict.GRAZED -> i18n("tools.verdict.grazed")
        LosVerdict.BLOCKED -> i18n("tools.verdict.blocked")
        null -> if (failed) i18n("tools.los.title") else i18n("tools.los.reading")
    }
    val verdictColor = when (los?.verdict) {
        LosVerdict.CLEAR -> c.success
        LosVerdict.GRAZED -> c.warning
        LosVerdict.BLOCKED -> c.danger
        null -> c.text
    }
    fun fmtH(h: Double): String = if (h == h.toLong().toDouble()) h.toLong().toString() else h.toString()

    OmmeshGroup(
        modifier = Modifier.padding(horizontal = 16.dp),
        horizontalPadding = 0.dp
    ) {
        OmmeshLinkRow(
            label = verdictLabel,
            labelColorOverride = verdictColor,
            hint = i18n("tools.link.losHint", "a" to fmtH(ha), "b" to fmtH(hb)),
            onClick = onClick
        )
        if (los != null) {
            MiniTerrainProfileCanvas(
                los = los,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .height(56.dp)
            )
        }
    }
}

@Composable
private fun MiniTerrainProfileCanvas(
    los: LineOfSightResult,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val pts = los.points
    if (pts.size < 2) return
    val zoneColor = c.accent.copy(alpha = 0.14f)
    val lineColor = c.accent
    val groundColor = c.textMuted.copy(alpha = 0.35f)

    Canvas(modifier = modifier.clipToBounds()) {
        val w = size.width
        val h = size.height
        val totalD = pts.last().d.coerceAtLeast(1.0)
        val lo = pts.minOf { it.ground } - 4.0
        val hi = pts.maxOf { max(it.ground, it.line + it.fresnel) } + 4.0
        val span = (hi - lo).coerceAtLeast(1.0)
        fun xOf(d: Double): Float = ((d / totalD) * w).toFloat()
        fun yOf(elev: Double): Float = (h - ((elev - lo) / span) * h).toFloat()

        // 1st Fresnel zone polygon
        val zonePath = Path().apply {
            moveTo(xOf(pts.first().d), yOf(pts.first().line + pts.first().fresnel))
            for (i in 1 until pts.size) {
                lineTo(xOf(pts[i].d), yOf(pts[i].line + pts[i].fresnel))
            }
            for (i in pts.lastIndex downTo 0) {
                lineTo(xOf(pts[i].d), yOf(pts[i].line - pts[i].fresnel))
            }
            close()
        }
        drawPath(zonePath, color = zoneColor, style = Fill)

        // Ground profile polygon
        val groundPath = Path().apply {
            moveTo(0f, h)
            for (p in pts) {
                lineTo(xOf(p.d), yOf(p.ground))
            }
            lineTo(w, h)
            close()
        }
        drawPath(groundPath, color = groundColor, style = Fill)

        // Direct line of sight
        drawLine(
            color = lineColor,
            start = Offset(0f, yOf(pts.first().line)),
            end = Offset(w, yOf(pts.last().line)),
            strokeWidth = 1.8.dp.toPx()
        )
    }
}

@Composable
private fun LinkSignalRow(label: String, hint: String, snr: Double?) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, color = c.text, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
            Text(hint, color = c.textFaint, fontSize = 12.sp, lineHeight = 16.sp)
        }
        if (snr != null) QualityChip(snr) else Text("—", color = c.textMuted, fontSize = 13.sp)
    }
}

@Composable
private fun NeighbourListItemRow(
    name: String,
    nodeType: Int,
    subtitle: String,
    stale: Boolean,
    snr: Double,
    clickable: Boolean,
    monoName: Boolean = false,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .let { m -> if (clickable) m.clickable(onClick = onClick) else m }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OmmeshAvatar(name = name, size = 32.dp, nodeType = nodeType)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = name,
                color = c.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = if (monoName) FontFamily.Monospace else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = if (stale) c.danger else c.textMuted,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        QualityChip(snr)
        if (clickable) {
            OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
        }
    }
}

@Composable
private fun DotStat(color: Color, label: String) {
    val c = LocalOmmeshColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, color = c.textMuted, fontSize = 12.sp)
    }
}

@Composable
private fun FilterTagPill(label: String) {
    val c = LocalOmmeshColors.current
    Box(
        modifier = Modifier
            .heightIn(min = 24.dp)
            .clip(c.shape(999.dp))
            .background(c.accentSubtle)
            .padding(horizontal = 10.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = c.accent,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
