package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.cm4ker.meshnet.app.BuildConfig
import dev.cm4ker.meshnet.app.model.AirPacketRecord
import dev.cm4ker.meshnet.app.model.RawProtocolFrame
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.routing.nameOfHash
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.DiagnosticReport
import dev.cm4ker.meshnet.app.session.LogEntry
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.ReleaseInfo
import dev.cm4ker.meshnet.app.session.ReportErrorCode
import dev.cm4ker.meshnet.app.session.ReportException
import dev.cm4ker.meshnet.app.session.UpdateChecker
import dev.cm4ker.meshnet.app.text.ComposerEngine
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.text.tr
import dev.cm4ker.meshnet.app.ui.components.NewYearController
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAppIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshField
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshInfoRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowTone
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitchRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshTextInput
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.formatAgoPhrase
import dev.cm4ker.meshnet.app.ui.components.formatNumberRu
import dev.cm4ker.meshnet.app.ui.theme.CaveatThanksFont
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicSunken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// =========================================================================
// 1. AIR SUBPAGE ("On the air" — 3 equal-height stat cards, sparklines, 200 packets)
// =========================================================================

@Composable
internal fun AirSubPage(
    snapshot: SessionSnapshot,
    onRefreshOwnReadings: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    var noiseSamples by remember { mutableStateOf<List<Pair<Long, Double>>>(emptyList()) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var expandedKey by remember { mutableStateOf<String?>(null) }

    // Poll own radio stats every 10s while Air view is open (matching apps/web/src/lib/air.ts)
    LaunchedEffect(online) {
        if (!online) return@LaunchedEffect
        while (true) {
            onRefreshOwnReadings()
            delay(10_000L)
        }
    }

    // Record noise floor points only when StatsRadio updates
    LaunchedEffect(snapshot.ownStats.radioAtMs, snapshot.ownStats.noiseFloor) {
        val nf = snapshot.ownStats.noiseFloor ?: return@LaunchedEffect
        val ts = snapshot.ownStats.radioAtMs.takeIf { it > 0L } ?: return@LaunchedEffect
        if (noiseSamples.lastOrNull()?.first != ts) {
            noiseSamples = (noiseSamples + (ts to nf.toDouble())).takeLast(36)
        }
    }

    // 2s ticker so last-minute rate & busy % stay live
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val packets = remember(snapshot.airPackets) {
        snapshot.airPackets.asReversed().take(200)
    }

    // Last 60s airtime busy % and 12x10s rate buckets
    val minuteAgo = nowMs - 60_000L
    val lastMinute = remember(packets, minuteAgo) {
        packets.filter { it.atMs >= minuteAgo }
    }
    val busyPct = remember(lastMinute, self) {
        if (self == null) null
        else if (lastMinute.isEmpty()) 0.0
        else {
            val totalMs = lastMinute.sumOf { p ->
                ComposerEngine.airtimeMs(p.size, self.spreadingFactor, self.bandwidthHz, self.codingRate) ?: 0.0
            }
            (totalMs / 60_000.0 * 100.0).coerceIn(0.0, 100.0)
        }
    }
    val rateBuckets = remember(packets, nowMs) {
        val buckets = DoubleArray(12)
        val windowStart = nowMs - 120_000L
        for (p in packets) {
            val idx = ((p.atMs - windowStart) / 10_000L).toInt()
            if (idx in 0 until 12) buckets[idx] += 1.0
        }
        buckets.toList()
    }

    // Top 3 separate equal-height live metric cards (matches Web AirView.tsx & air.css)
    val nf = snapshot.ownStats.noiseFloor
    val noiseText = if (online && nf != null) "$nf ${i18n("node.unit.dbm")}" else "—"
    val busyText = if (online && busyPct != null) {
        "${formatNumberRu(busyPct, 1)}%"
    } else "—"
    val heardText = lastMinute.size.toString()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AirStatTile(
            label = i18n("radio.air.noiseFloor"),
            value = noiseText,
            sparkValues = noiseSamples.map { it.second },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        AirStatTile(
            label = i18n("radio.air.channelBusy"),
            value = busyText,
            sparkValues = rateBuckets,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        AirStatTile(
            label = i18n("radio.air.heardMinute"),
            value = heardText,
            sparkValues = rateBuckets,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
    }

    // Air listening note
    Text(
        text = i18n("radio.air.note"),
        color = c.textMuted,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        modifier = Modifier.fillMaxWidth()
    )

    // Bare centered muted empty state (no bordered box)
    if (packets.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = i18n("radio.air.nothing"),
                color = c.textMuted,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    // Flat .air-list rows with fixed 76dp badge column, rotating chevron, and 84dp-indented details
    Column(modifier = Modifier.fillMaxWidth()) {
        packets.forEachIndexed { idx, pkt ->
            if (idx > 0) OmmeshRowDivider()
            val rowKey = "${pkt.atMs}_${idx}_${pkt.rawHex.take(12)}"
            val isOpen = expandedKey == rowKey
            val typeStr = airPacketTypeName(pkt.payloadType)
            val tone = airPacketTone(pkt.payloadType)
            val aboutText = describeAirPacket(pkt, snapshot, lang)
            val snrStr = i18n("radio.air.db", "value" to String.format(Locale.US, "%+.1f", pkt.snr))
            val chevRot by animateFloatAsState(
                targetValue = if (isOpen) 180f else 0f,
                label = "airChev_$idx"
            )
            val badgeShape = c.shape(4.dp)

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedKey = if (isOpen) null else rowKey }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier.width(76.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        val badgeMod = when (tone) {
                            AirTone.MSG -> Modifier
                                .clip(badgeShape)
                                .background(c.accentSubtle)
                            AirTone.ADV -> Modifier
                                .clip(badgeShape)
                                .background(c.panel)
                                .border(1.dp, c.border, badgeShape)
                            AirTone.SVC -> Modifier
                                .clip(badgeShape)
                                .border(1.dp, c.borderStrong, badgeShape)
                        }
                        val badgeTextColor = when (tone) {
                            AirTone.MSG -> c.accent
                            AirTone.ADV -> c.text
                            AirTone.SVC -> c.textMuted
                        }
                        Box(modifier = badgeMod.padding(horizontal = 5.dp, vertical = 1.dp)) {
                            Text(
                                text = typeStr,
                                color = badgeTextColor,
                                fontSize = 10.5.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1
                            )
                        }
                    }
                    Text(
                        text = aboutText,
                        color = c.text,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = snrStr,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                    OmmeshIcon(
                        imageVector = OmmeshIcons.ChevronDown,
                        tint = c.textFaint,
                        size = 14.dp,
                        modifier = Modifier.rotate(chevRot)
                    )
                }

                AnimatedVisibility(visible = isOpen) {
                    val airtime = self?.let {
                        ComposerEngine.airtimeMs(pkt.size, it.spreadingFactor, it.bandwidthHz, it.codingRate)?.roundToInt()
                    }
                    val sizeLine = if (airtime != null) {
                        i18n("radio.air.bytesAirtime", "size" to pkt.size, "ms" to airtime)
                    } else {
                        i18n("radio.air.bytes", "size" to pkt.size)
                    }
                    val routeStr = i18n(if (pkt.flood) "radio.air.flood" else "radio.air.direct")
                    val viaStr = if (pkt.pathHashes.isEmpty()) {
                        i18n("radio.air.nobody")
                    } else {
                        pkt.pathHashes.joinToString(" › ") { h ->
                            nameOfHash(h, snapshot.contacts) ?: h.uppercase(Locale.ROOT)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 84.dp, end = 8.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        AirDetailRow(
                            label = i18n("radio.air.heard"),
                            value = "${timeFmt.format(Date(pkt.atMs))} · $snrStr · ${pkt.rssi} ${i18n("node.unit.dbm")}"
                        )
                        AirDetailRow(i18n("radio.air.route"), routeStr)
                        AirDetailRow(i18n("radio.air.through"), viaStr)
                        AirDetailRow(i18n("radio.air.size"), sizeLine)
                    }
                }
            }
        }
    }
}

@Composable
private fun AirStatTile(
    label: String,
    value: String,
    sparkValues: List<Double>,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(8.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.border, shape)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            color = c.textMuted,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            color = c.text,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.weight(1f))
        AirMiniSpark(
            values = sparkValues,
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
        )
    }
}

@Composable
private fun AirMiniSpark(
    values: List<Double>,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    Canvas(modifier = modifier) {
        if (values.size < 2) return@Canvas
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val lo = (values.minOrNull() ?: 0.0) - 1.0
        val hi = (values.maxOrNull() ?: 0.0) + 1.0
        val span = (hi - lo).coerceAtLeast(1e-6)
        val padTop = 1.dp.toPx()
        val padBottom = 1.dp.toPx()
        val drawH = (h - padTop - padBottom).coerceAtLeast(1f)

        val linePath = Path()
        val areaPath = Path()
        values.forEachIndexed { idx, v ->
            val x = (idx.toFloat() / (values.size - 1).toFloat()) * w
            val y = padTop + ((1.0 - (v - lo) / span) * drawH).toFloat()
            if (idx == 0) {
                linePath.moveTo(x, y)
                areaPath.moveTo(0f, h)
                areaPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                areaPath.lineTo(x, y)
            }
        }
        areaPath.lineTo(w, h)
        areaPath.close()

        drawPath(path = areaPath, color = c.accent.copy(alpha = 0.12f))
        drawPath(
            path = linePath,
            color = c.accent,
            style = Stroke(
                width = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
private fun AirDetailRow(label: String, value: String) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = c.textMuted,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            modifier = Modifier.widthIn(min = 68.dp)
        )
        Text(
            text = value,
            color = c.text,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun describeAirPacket(pkt: AirPacketRecord, snapshot: SessionSnapshot, lang: String): String {
    val self = snapshot.selfInfo
    val origin = pkt.originKey?.lowercase(Locale.ROOT)
    val originLabel = when {
        origin == null -> null
        self != null && self.publicKey.startsWith(origin, ignoreCase = true) ->
            OmmeshI18n.t("radio.air.you", lang = lang)
        else -> snapshot.contacts.find { it.publicKey.startsWith(origin, ignoreCase = true) }?.name
            ?: OmmeshI18n.t("radio.air.newNode", "key" to origin.take(8), lang = lang)
    }
    return when (pkt.payloadType) {
        MeshProtocolConsts.PAYLOAD_ADVERT -> originLabel ?: OmmeshI18n.t("radio.air.newNode", "key" to pkt.rawHex.take(8), lang = lang)
        MeshProtocolConsts.PAYLOAD_GROUP_TEXT,
        MeshProtocolConsts.PAYLOAD_GROUP_DATA -> originLabel ?: OmmeshI18n.t("radio.air.channelMessage", lang = lang)
        MeshProtocolConsts.PAYLOAD_TXT_MSG -> originLabel?.let { OmmeshI18n.t("radio.air.to", "who" to it, lang = lang) }
            ?: OmmeshI18n.t("radio.air.toYou", lang = lang)
        MeshProtocolConsts.PAYLOAD_ACK -> OmmeshI18n.t("radio.air.ack", lang = lang)
        MeshProtocolConsts.PAYLOAD_TRACE -> OmmeshI18n.t("radio.air.someonesPing", lang = lang)
        MeshProtocolConsts.PAYLOAD_CONTROL -> OmmeshI18n.t("radio.air.whoHears", lang = lang)
        else -> originLabel ?: "${pkt.size} B"
    }
}

// =========================================================================
// 2. LOG SUBPAGE (Events card FIRST, Frames card SECOND; matches Web LogView.tsx)
// =========================================================================

private fun formatLogTimestamp(tsMs: Long, lang: String): String {
    val calNow = Calendar.getInstance()
    val calEntry = Calendar.getInstance().apply { timeInMillis = tsMs }
    val sameDay = calNow.get(Calendar.YEAR) == calEntry.get(Calendar.YEAR) &&
        calNow.get(Calendar.DAY_OF_YEAR) == calEntry.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) {
        "HH:mm:ss"
    } else if (lang == "ru") {
        "dd.MM HH:mm"
    } else {
        "dd/MM HH:mm"
    }
    val loc = if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US
    return SimpleDateFormat(pattern, loc).format(Date(tsMs))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LogSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    transportLabel: String?,
    logs: List<LogEntry>,
    onClearLogs: () -> Unit,
    onOpenReport: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val sectionShape = c.shape(10.dp)
    val recording by (controller?.recordingFrames?.collectAsState() ?: remember { mutableStateOf(false) })
    var frames by remember { mutableStateOf<List<RawProtocolFrame>>(emptyList()) }

    // Poll recorded frames off the main thread every 1s while recording is active (#232).
    LaunchedEffect(recording, controller) {
        if (!recording || controller == null) {
            frames = if (controller != null) {
                withContext(Dispatchers.Default) { controller.recentFrames() }
            } else {
                emptyList()
            }
            return@LaunchedEffect
        }
        while (true) {
            frames = withContext(Dispatchers.Default) { controller.recentFrames() }
            delay(1_000L)
        }
    }

    val newestLogs = remember(logs) { logs.asReversed() }

    // Card 1: EVENTS FIRST (bordered .section card matching Web LogView.tsx:28-52)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(sectionShape)
            .background(if (isClassic) c.elevated else c.panel)
            .let { m -> if (isClassic) m.ommeshClassicSunken(c) else m.border(1.dp, c.border, sectionShape) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp)
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = i18n("radio.log.events").uppercase(),
                color = c.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp
            )
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OmmeshButton(
                    variant = OmmeshButtonVariant.DEFAULT,
                    size = OmmeshButtonSize.SM,
                    onClick = {
                        val bundle = DiagnosticReport.buildReport(
                            context = context,
                            snapshot = snapshot,
                            logs = logs,
                            transportKind = transportLabel
                        )
                        copyToClipboard(context, OmmeshI18n.t("radio.titles.log"), bundle)
                        onShowToast(OmmeshI18n.t("common.copied"))
                    }
                ) {
                    OmmeshIcon(OmmeshIcons.Copy, tint = c.text, size = 14.dp)
                    Text(i18n("radio.log.copy"), maxLines = 1)
                }
                OmmeshButton(
                    variant = OmmeshButtonVariant.DEFAULT,
                    size = OmmeshButtonSize.SM,
                    onClick = onOpenReport
                ) {
                    OmmeshIcon(OmmeshIcons.Send, tint = c.text, size = 14.dp)
                    Text(i18n("radio.log.report"), maxLines = 1)
                }
                if (logs.isNotEmpty()) {
                    OmmeshButton(
                        variant = OmmeshButtonVariant.GHOST,
                        size = OmmeshButtonSize.SM,
                        onClick = onClearLogs
                    ) {
                        Text(i18n("common.clear"), color = c.textMuted, maxLines = 1)
                    }
                }
            }
        }
        OmmeshRowDivider()
        if (newestLogs.isEmpty()) {
            Text(
                text = i18n("radio.log.nothing"),
                color = c.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(12.dp)
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                newestLogs.forEach { entry ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        if (entry.timestampMs > 0L) {
                            Text(
                                text = formatLogTimestamp(entry.timestampMs, lang),
                                color = c.textFaint,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text(
                            text = entry.line,
                            color = c.text,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }
        }
    }

    // Card 2: FRAMES SECOND (raw protocol frames toggle + compact hex viewer)
    if (controller != null) {
        val frameTimeFmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
        val shownFrames = remember(frames) { frames.asReversed().take(120) }
        val framesHeader = if (frames.isNotEmpty()) {
            "${i18n("radio.log.frames").uppercase()} · ${frames.size}"
        } else {
            i18n("radio.log.frames").uppercase()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sectionShape)
                .background(if (isClassic) c.elevated else c.panel)
                .let { m -> if (isClassic) m.ommeshClassicSunken(c) else m.border(1.dp, c.border, sectionShape) }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = framesHeader,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp
                )
            }
            OmmeshRowDivider()
            Box(modifier = Modifier.settingFlashTarget("log.record")) {
                OmmeshSwitchRow(
                    label = i18n("radio.log.record"),
                    hint = i18n("radio.log.recordHint"),
                    checked = recording,
                    onCheckedChange = { on -> controller.setRecordFrames(on) }
                )
            }
            if (recording || frames.isNotEmpty()) {
                OmmeshRowDivider()
                if (shownFrames.isEmpty()) {
                    Text(
                        text = i18n("radio.log.nothing"),
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        shownFrames.forEach { f ->
                            val isTx = f.direction.equals("tx", ignoreCase = true) || f.direction == "out"
                            val arrow = if (isTx) "→" else "←"
                            val arrowColor = if (isTx) c.accent else c.success
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = frameTimeFmt.format(Date(f.atMs)),
                                        color = c.textFaint,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Text(
                                        text = if (f.kind.isNotBlank()) "$arrow ${f.kind}" else arrow,
                                        color = arrowColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Text(
                                    text = f.hex.chunked(2).joinToString(" "),
                                    color = c.text,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 3. POWER SUBPAGE (Safe group, Destructive group, This app group; OmmeshConfirmDialog)
// =========================================================================

@Composable
internal fun PowerSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onRebootRadio: () -> Unit,
    onClearLogs: () -> Unit,
    onResetAppSettings: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenBackup: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val sp = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY
    val fw = snapshot.deviceInfo?.firmwareVerCode ?: 0
    val radioName = self?.name?.ifBlank { self.publicKey.take(8) } ?: "Radio"

    var askAction by remember { mutableStateOf<String?>(null) }

    // Group 1: Safe radio power actions (Reboot, non-danger Turn off [fw >= 14])
    OmmeshGroup {
        Box(modifier = Modifier.settingFlashTarget("power.reboot")) {
            OmmeshActionRow(
                label = i18n("radio.power.reboot"),
                disabled = !online,
                onClick = { askAction = "reboot" }
            )
        }
        if (fw >= 14) {
            OmmeshRowDivider()
            Box(modifier = Modifier.settingFlashTarget("power.off")) {
                OmmeshActionRow(
                    label = i18n("radio.power.off"),
                    danger = false,
                    disabled = !online || controller == null,
                    onClick = { askAction = "off" }
                )
            }
        }
    }

    // Group 2: Destructive radio actions (Factory reset, Delete history) with radio.power.note
    OmmeshGroup(note = i18n("radio.power.note")) {
        Box(modifier = Modifier.settingFlashTarget("power.reset")) {
            OmmeshActionRow(
                label = i18n("radio.power.reset"),
                danger = true,
                disabled = !online || controller == null,
                onClick = { askAction = "reset" }
            )
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("power.forget")) {
            OmmeshActionRow(
                label = i18n("radio.power.forget"),
                danger = true,
                disabled = controller == null,
                onClick = { askAction = "forget" }
            )
        }
    }

    // Group 3: This app (proper localized labels)
    OmmeshGroup(title = i18n("radio.home.thisApp")) {
        OmmeshActionRow(
            label = tr("Очистить журнал", "Clear logs"),
            onClick = {
                onClearLogs()
                onShowToast(OmmeshI18n.t("common.done"))
            }
        )
        OmmeshRowDivider()
        OmmeshActionRow(
            label = tr("Сбросить настройки приложения", "Reset app settings"),
            danger = true,
            onClick = { askAction = "resetApp" }
        )
    }

    when (askAction) {
        "reboot" -> OmmeshConfirmDialog(
            title = i18n("radio.power.rebootTitle"),
            body = i18n("radio.power.rebootBody"),
            confirmLabel = i18n("radio.power.rebootConfirm"),
            confirmVariant = OmmeshButtonVariant.PRIMARY,
            onDismiss = { askAction = null },
            onConfirm = {
                askAction = null
                onRebootRadio()
            }
        )
        "off" -> OmmeshConfirmDialog(
            title = i18n("radio.power.offTitle"),
            body = i18n("radio.power.offBody", "name" to radioName),
            confirmLabel = i18n("radio.power.offConfirm"),
            confirmVariant = OmmeshButtonVariant.DEFAULT,
            onDismiss = { askAction = null },
            onConfirm = {
                askAction = null
                controller?.powerOff()
                onShowToast(OmmeshI18n.t("radio.power.offDone"))
                onDisconnect()
            }
        )
        "reset" -> {
            val lastSaved = self?.let { readVerifiedFullBackupAt(context, it.publicKey) }
            val savedNote = if (lastSaved != null) {
                i18n("radio.backup.androidResetVerified", "name" to radioName, "when" to formatAgoPhrase(lastSaved))
            } else {
                i18n("radio.backup.androidResetUnverified", "name" to radioName)
            }
            OmmeshConfirmDialog(
                title = i18n("radio.power.resetTitle"),
                body = i18n("radio.power.resetBody"),
                confirmLabel = i18n("radio.power.resetConfirm"),
                confirmVariant = OmmeshButtonVariant.DANGER,
                onDismiss = { askAction = null },
                onConfirm = {
                    askAction = null
                    controller?.factoryReset()
                },
                bodyContent = if (self != null) {
                    {
                        Text(
                            text = savedNote,
                            color = if (lastSaved != null) c.textFaint else c.warning,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                    }
                } else null,
                extraButton = {
                    OmmeshButton(
                        variant = if (lastSaved != null) OmmeshButtonVariant.DEFAULT else OmmeshButtonVariant.PRIMARY,
                        size = OmmeshButtonSize.DEFAULT,
                        onClick = {
                            askAction = null
                            onOpenBackup()
                        }
                    ) {
                        Text(i18n("radio.backup.saveFirst"))
                    }
                }
            )
        }
        "forget" -> OmmeshConfirmDialog(
            title = i18n("radio.power.forgetTitle"),
            body = i18n("radio.power.forgetBody"),
            confirmLabel = i18n("common.delete"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onDismiss = { askAction = null },
            onConfirm = {
                askAction = null
                controller?.forgetRadio()
                onShowToast(OmmeshI18n.t("radio.power.forgotten"))
            }
        )
        "resetApp" -> OmmeshConfirmDialog(
            title = tr("Сбросить настройки приложения?", "Reset app settings?"),
            body = tr(
                "Тема, фон чата, закреплённые чаты и настройки уведомлений вернутся к значениям по умолчанию.",
                "Theme, chat background, pinned chats and notification preferences will return to their defaults."
            ),
            confirmLabel = tr("Сбросить", "Reset"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onDismiss = { askAction = null },
            onConfirm = {
                askAction = null
                AppSettingsStore.resetAll(sp)
                onResetAppSettings()
                onShowToast(OmmeshI18n.t("common.done"))
            }
        )
    }
}

// =========================================================================
// 4. ABOUT, PEOPLE, NEWS & REPORT SUBPAGES
// =========================================================================

private data class PersonRecord(
    val login: String,
    val picture: String
)

private suspend fun loadPeopleAssets(context: Context): List<PersonRecord> = withContext(Dispatchers.IO) {
    runCatching {
        val raw = context.assets.open("info/people.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val login = o.optString("login", "").trim()
                val pic = o.optString("picture", "").trim()
                if (login.isNotEmpty()) add(PersonRecord(login, pic))
            }
        }
    }.getOrDefault(emptyList())
}

private suspend fun loadBundledNews(context: Context): List<ReleaseInfo> = withContext(Dispatchers.IO) {
    runCatching {
        val idxRaw = context.assets.open("info/news/index.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val files = JSONArray(idxRaw)
        buildList {
            for (i in 0 until files.length()) {
                val name = files.optString(i, "").trim()
                if (name.isEmpty()) continue
                val relRaw = runCatching {
                    context.assets.open("info/news/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
                }.getOrNull() ?: continue
                UpdateChecker.parseRelease(runCatching { JSONObject(relRaw) }.getOrNull())?.let { add(it) }
            }
        }
    }.getOrDefault(emptyList())
}

private fun colorToCssHex(color: Color): String {
    val rgb = color.toArgb() and 0x00FFFFFF
    return String.format(Locale.US, "#%06X", rgb)
}

@Composable
internal fun AboutSubPage(
    onOpenPeople: () -> Unit,
    onOpenNews: () -> Unit,
    onOpenReport: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sp = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val looksForBuilds = remember(context) { UpdateChecker.looksForBuilds(context) }
    val updateState by UpdateChecker.state.collectAsState()
    var privacyDialogOpen by remember { mutableStateOf(false) }
    var brandTapCount by remember { mutableIntStateOf(0) }
    var brandTapAtMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(looksForBuilds) {
        if (looksForBuilds) {
            UpdateChecker.restoreCached(sp, BuildConfig.VERSION_NAME)
        }
    }

    val people by produceState<List<PersonRecord>>(initialValue = emptyList(), context) {
        value = loadPeopleAssets(context)
    }
    val releases by produceState<List<ReleaseInfo>>(initialValue = emptyList(), context) {
        value = loadBundledNews(context)
    }
    val stops = remember(context) { DiagnosticReport.recentStops(context) }

    // Group 1: Ommesh info, What's new, Newest build, Running in, Privacy policy, Report (Web RadioPages.tsx:1410-1417)
    OmmeshGroup(note = i18n("radio.about.note")) {
        OmmeshLinkRow(
            leading = { OmmeshAppIcon(size = 24.dp) },
            label = "Ommesh",
            value = BuildConfig.VERSION_NAME,
            showChevron = false,
            onClick = {
                val now = System.currentTimeMillis()
                brandTapCount = if (now - brandTapAtMs < 1_500L) brandTapCount + 1 else 1
                brandTapAtMs = now
                if (brandTapCount >= 5) {
                    brandTapCount = 0
                    NewYearController.previewFireworks()
                }
            }
        )
        OmmeshRowDivider()
        OmmeshLinkRow(
            label = i18n("radio.titles.news"),
            value = releases.firstOrNull()?.version,
            onClick = onOpenNews
        )
        if (looksForBuilds) {
            OmmeshRowDivider()
            val latest = updateState.latest
            Box(modifier = Modifier.settingFlashTarget("about.updates")) {
                if (latest != null) {
                    OmmeshLinkRow(
                        label = i18n("app.newBuild.newest"),
                        value = latest,
                        tone = OmmeshRowTone.ACCENT,
                        onClick = {
                            openExternalUrl(context, UpdateChecker.newestApkUrl(BuildConfig.VERSION_NAME))
                        }
                    )
                } else {
                    val statusVal = when {
                        updateState.checking -> i18n("app.newBuild.checking")
                        updateState.checkedAtMs > 0L -> i18n("app.newBuild.yours")
                        else -> null
                    }
                    OmmeshLinkRow(
                        label = i18n("app.newBuild.newest"),
                        value = statusVal,
                        disabled = updateState.checking,
                        onClick = {
                            scope.launch {
                                UpdateChecker.checkForBuild(
                                    sp,
                                    BuildConfig.VERSION_NAME,
                                    force = true,
                                    enabled = true
                                )
                            }
                        }
                    )
                }
            }
        }
        OmmeshRowDivider()
        OmmeshInfoRow(
            label = i18n("radio.about.runningIn"),
            value = i18n("radio.about.phone")
        )
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("about.privacy")) {
            OmmeshLinkRow(
                label = i18n("app.privacy.title"),
                onClick = { privacyDialogOpen = true }
            )
        }
        OmmeshRowDivider()
        OmmeshLinkRow(
            label = i18n("radio.about.report"),
            hint = i18n("radio.about.reportHint"),
            tone = OmmeshRowTone.ACCENT,
            onClick = onOpenReport
        )
    }

    // Group 2: PeopleRow ONLY (matches Web RadioPages.tsx:1418-1420)
    OmmeshGroup {
        OmmeshLinkRow(
            icon = OmmeshIcons.Users,
            label = i18n("radio.titles.people"),
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (people.isNotEmpty()) {
                        PeopleStackedAvatars(people.take(3))
                        Text(
                            text = people.size.toString(),
                            color = c.textMuted,
                            fontSize = 14.sp
                        )
                    }
                    OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
                }
            },
            onClick = onOpenPeople
        )
    }

    // Group 3: Stopped lately (date time on LEFT, reason on RIGHT — matching Web RadioPages.tsx:1424-1426)
    if (stops.isNotEmpty()) {
        OmmeshGroup(
            title = i18n("radio.about.stopped"),
            note = i18n("radio.about.stoppedNote")
        ) {
            stops.forEachIndexed { idx, s ->
                if (idx > 0) OmmeshRowDivider()
                val reasonText = if (s.what == "page") {
                    i18n("radio.about.pageStopped", "reason" to s.reason)
                } else {
                    s.reason
                }
                OmmeshInfoRow(
                    label = formatDateTimeShort(s.atMs, lang),
                    hint = s.detail,
                    value = reasonText
                )
            }
        }
    }

    // Dark-safe offline Privacy Policy WebView modal dialog with footer Close button
    if (privacyDialogOpen) {
        val privacyHtml = remember(context, c.bg, c.text, c.accent, c.isDark) {
            runCatching {
                val raw = context.assets.open("info/privacy.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
                val scheme = if (c.isDark) "dark" else "light"
                val css = "<style>:root{color-scheme:$scheme;}html,body{background:${colorToCssHex(c.bg)}!important;color:${colorToCssHex(c.text)}!important;}a{color:${colorToCssHex(c.accent)}!important;}</style>"
                if (raw.contains("</head>", ignoreCase = true)) {
                    raw.replaceFirst("</head>", "$css</head>", ignoreCase = true)
                } else {
                    css + raw
                }
            }.getOrNull()
        }
        Dialog(
            onDismissRequest = { privacyDialogOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.94f)
                    .heightIn(min = 360.dp, max = 640.dp)
                    .clip(c.shape(8.dp)),
                color = c.elevated
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = i18n("app.privacy.title"),
                        color = c.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    )
                    HorizontalDivider(color = c.border, thickness = 1.dp)
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                setBackgroundColor(c.bg.toArgb())
                                settings.allowFileAccess = true
                                if (privacyHtml != null) {
                                    loadDataWithBaseURL(
                                        "file:///android_asset/info/",
                                        privacyHtml,
                                        "text/html",
                                        "utf-8",
                                        null
                                    )
                                } else {
                                    loadUrl("file:///android_asset/info/privacy.html")
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    HorizontalDivider(color = c.border, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        OmmeshButton(
                            variant = OmmeshButtonVariant.DEFAULT,
                            size = OmmeshButtonSize.DEFAULT,
                            onClick = { privacyDialogOpen = false }
                        ) {
                            Text(i18n("common.close"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PeopleStackedAvatars(people: List<PersonRecord>) {
    val c = LocalOmmeshColors.current
    Box(contentAlignment = Alignment.CenterStart) {
        people.forEachIndexed { idx, p ->
            PersonAssetAvatar(
                picturePath = p.picture,
                login = p.login,
                sizeDp = 22,
                ringColor = c.panel,
                modifier = Modifier.padding(start = (idx * 16).dp)
            )
        }
    }
}

@Composable
private fun PersonAssetAvatar(
    picturePath: String,
    login: String,
    sizeDp: Int,
    ringColor: Color?,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val shape = c.shape(999.dp)
    val bmp by produceState<Bitmap?>(initialValue = null, picturePath) {
        value = if (picturePath.isBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("info/$picturePath").use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }
    Box(
        modifier = modifier
            .then(
                if (ringColor != null) {
                    Modifier
                        .size((sizeDp + 4).dp)
                        .clip(shape)
                        .background(ringColor)
                        .padding(2.dp)
                } else {
                    Modifier.size(sizeDp.dp)
                }
            )
            .clip(shape),
        contentAlignment = Alignment.Center
    ) {
        OmmeshAvatar(name = login, size = sizeDp.dp)
        if (bmp != null) {
            Image(
                bitmap = bmp!!.asImageBitmap(),
                contentDescription = login,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
internal fun PeopleSubPage() {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val people by produceState<List<PersonRecord>>(initialValue = emptyList(), context) {
        value = loadPeopleAssets(context)
    }

    if (people.isNotEmpty()) {
        OmmeshGroup(note = i18n("radio.people.note")) {
            people.forEachIndexed { idx, p ->
                if (idx > 0) OmmeshRowDivider()
                OmmeshLinkRow(
                    leading = {
                        PersonAssetAvatar(
                            picturePath = p.picture,
                            login = p.login,
                            sizeDp = 32,
                            ringColor = null
                        )
                    },
                    label = p.login,
                    showChevron = false,
                    onClick = { openExternalUrl(context, "https://github.com/${p.login}") }
                )
            }
        }
    } else {
        Text(
            text = i18n("radio.people.note"),
            color = c.textFaint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    }

    Text(
        text = i18n("radio.people.thanks"),
        color = c.textMuted,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = CaveatThanksFont,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

private fun formatReleaseDay(isoDate: String, lang: String): String {
    val parts = isoDate.split("-")
    if (parts.size != 3) return isoDate
    val y = parts[0].toIntOrNull() ?: return isoDate
    val m = parts[1].toIntOrNull() ?: return isoDate
    val d = parts[2].toIntOrNull() ?: return isoDate
    val cal = Calendar.getInstance()
    val nowYear = cal.get(Calendar.YEAR)
    cal.set(y, m - 1, d, 0, 0, 0)
    val loc = if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US
    val pat = if (y == nowYear) "d MMMM" else "d MMMM yyyy"
    return SimpleDateFormat(pat, loc).format(cal.time)
}

@Composable
internal fun NewsSubPage(
    onOpenSubPage: (SettingsSubPage) -> Unit,
    onOpenSection: ((String) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val looksForBuilds = remember(context) { UpdateChecker.looksForBuilds(context) }
    val updateState by UpdateChecker.state.collectAsState()

    val bundled by produceState<List<ReleaseInfo>>(initialValue = emptyList(), context) {
        value = loadBundledNews(context)
    }
    var promotedEarlier by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedFixes by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(bundled) {
        bundled.firstOrNull()?.version?.let { ver ->
            AppSettingsStore.setSeenNewsVersion(ver)
        }
    }

    val newestVersion = bundled.firstOrNull()?.version
    val openVersions = remember(promotedEarlier, newestVersion) {
        if (newestVersion != null) promotedEarlier + newestVersion else promotedEarlier
    }

    // Upcoming build release notes (actions = false, notInstalled in group note, Download in own group)
    val upcoming = if (looksForBuilds) updateState.news else null
    if (upcoming != null && updateState.latest != null) {
        ReleaseNewsGroup(
            release = upcoming,
            lang = lang,
            actions = false,
            note = i18n("app.news.notInstalled"),
            fixesExpanded = upcoming.version in expandedFixes,
            onToggleFixes = {
                expandedFixes = if (upcoming.version in expandedFixes) expandedFixes - upcoming.version
                else expandedFixes + upcoming.version
            },
            onShowTarget = {}
        )
        OmmeshGroup {
            OmmeshActionRow(
                label = i18n("app.newBuild.downloadVersion", "version" to updateState.latest!!),
                onClick = { openExternalUrl(context, UpdateChecker.newestApkUrl(BuildConfig.VERSION_NAME)) }
            )
        }
    }

    // Open releases (newest by default + any earlier release the user opened)
    bundled.filter { it.version in openVersions }.forEach { rel ->
        ReleaseNewsGroup(
            release = rel,
            lang = lang,
            actions = true,
            note = null,
            fixesExpanded = rel.version in expandedFixes,
            onToggleFixes = {
                expandedFixes = if (rel.version in expandedFixes) expandedFixes - rel.version
                else expandedFixes + rel.version
            },
            onShowTarget = { target -> handleNewsShowTarget(target, onOpenSubPage, onOpenSection) }
        )
    }

    // Earlier releases (tapping promotes into full ReleaseNewsGroup above)
    val closed = bundled.filter { it.version !in openVersions }
    if (closed.isNotEmpty()) {
        OmmeshGroup(title = i18n("app.news.earlier")) {
            closed.forEachIndexed { idx, rel ->
                if (idx > 0) OmmeshRowDivider()
                val newCount = rel.items.count { it.kind == "new" }
                val fixCount = rel.items.count { it.kind == "fix" }
                val summary = listOfNotNull(
                    newCount.takeIf { it > 0 }?.let { i18n("app.news.things", count = it) },
                    fixCount.takeIf { it > 0 }?.let { i18n("app.news.fixes", count = it) }
                ).joinToString(" · ")
                OmmeshLinkRow(
                    label = rel.version,
                    hint = summary.ifBlank { null },
                    value = formatReleaseDay(rel.date, lang),
                    onClick = { promotedEarlier = promotedEarlier + rel.version }
                )
            }
        }
    }

    // Full GitHub CHANGELOG link (accent label, trailing External icon, localized master/CHANGELOG(.ru).md)
    val changelogUrl = if (lang == "ru") {
        "https://github.com/cm4ker/ommesh/blob/master/CHANGELOG.ru.md"
    } else {
        "https://github.com/cm4ker/ommesh/blob/master/CHANGELOG.md"
    }
    OmmeshGroup {
        OmmeshLinkRow(
            label = i18n("app.news.changelog"),
            hint = i18n("app.news.changelogHint"),
            tone = OmmeshRowTone.ACCENT,
            showChevron = false,
            trailing = {
                OmmeshIcon(OmmeshIcons.External, tint = c.textFaint, size = 14.dp)
            },
            onClick = { openExternalUrl(context, changelogUrl) }
        )
    }
}

@Composable
private fun ReleaseNewsGroup(
    release: ReleaseInfo,
    lang: String,
    actions: Boolean,
    note: String?,
    fixesExpanded: Boolean,
    onToggleFixes: () -> Unit,
    onShowTarget: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val newItems = remember(release) { release.items.filter { it.kind == "new" } }
    val fixItems = remember(release) { release.items.filter { it.kind == "fix" } }
    val foldRot by animateFloatAsState(
        targetValue = if (fixesExpanded) 90f else 0f,
        label = "newsFold_${release.version}"
    )

    OmmeshGroup(
        title = "${release.version} · ${formatReleaseDay(release.date, lang)}",
        note = note
    ) {
        var needDivider = false
        newItems.forEach { item ->
            val thing = item.things[lang] ?: item.things["en"] ?: return@forEach
            if (needDivider) OmmeshRowDivider()
            needDivider = true
            val target = if (actions) item.show else null
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (target != null) it.clickable { onShowTarget(target) } else it }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = thing.title,
                    color = c.text,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = thing.text,
                    color = c.textMuted,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp
                )
                if (target != null) {
                    Row(
                        modifier = Modifier.padding(top = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = i18n("app.news.show"),
                            color = c.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        OmmeshIcon(
                            imageVector = OmmeshIcons.ChevronRight,
                            tint = c.accent,
                            size = 12.dp
                        )
                    }
                }
            }
        }

        if (fixItems.isNotEmpty()) {
            if (needDivider) OmmeshRowDivider()
            OmmeshLinkRow(
                label = i18n("app.news.fixed", "count" to fixItems.size),
                showChevron = false,
                trailing = {
                    OmmeshIcon(
                        imageVector = OmmeshIcons.ChevronRight,
                        tint = c.textFaint,
                        size = 14.dp,
                        modifier = Modifier.rotate(foldRot)
                    )
                },
                onClick = onToggleFixes
            )
            if (fixesExpanded) {
                fixItems.forEach { item ->
                    val text = item.fixes[lang] ?: item.fixes["en"] ?: return@forEach
                    OmmeshRowDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = text,
                            color = c.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }
    }
}

private fun handleNewsShowTarget(
    target: String,
    onOpenSubPage: (SettingsSubPage) -> Unit,
    onOpenSection: ((String) -> Unit)?
) {
    val clean = target.trim().lowercase(Locale.ROOT)
    if (clean.startsWith("radio/")) {
        val pageName = clean.removePrefix("radio/")
        val mapped = when (pageName) {
            "name" -> SettingsSubPage.NAME
            "frequency" -> SettingsSubPage.FREQUENCY
            "readings" -> SettingsSubPage.READINGS
            "privacy" -> SettingsSubPage.PRIVACY
            "trusted" -> SettingsSubPage.TRUSTED
            "remote" -> SettingsSubPage.REMOTE
            "contacts" -> SettingsSubPage.CONTACTS
            "removed" -> SettingsSubPage.REMOVED
            "advanced" -> SettingsSubPage.ADVANCED
            "console" -> SettingsSubPage.CONSOLE
            "key" -> SettingsSubPage.KEY
            "pin" -> SettingsSubPage.PIN
            "wifi" -> SettingsSubPage.WIFI
            "notifications" -> SettingsSubPage.NOTIFICATIONS
            "quiet" -> SettingsSubPage.QUIET
            "sound" -> SettingsSubPage.SOUND
            "messages" -> SettingsSubPage.MESSAGES
            "blocked" -> SettingsSubPage.BLOCKED
            "attachments" -> SettingsSubPage.ATTACHMENTS
            "attachments-server", "attachmentsserver" -> SettingsSubPage.ATTACHMENTS_SERVER
            "history" -> SettingsSubPage.HISTORY
            "backup" -> SettingsSubPage.BACKUP
            "restore" -> SettingsSubPage.RESTORE
            "appearance" -> SettingsSubPage.APPEARANCE
            "background" -> SettingsSubPage.BACKGROUND
            "connection" -> SettingsSubPage.CONNECTION
            "air" -> SettingsSubPage.AIR
            "log" -> SettingsSubPage.LOG
            "power" -> SettingsSubPage.POWER
            "about" -> SettingsSubPage.ABOUT
            "people" -> SettingsSubPage.PEOPLE
            "news" -> SettingsSubPage.NEWS
            "report" -> SettingsSubPage.REPORT
            else -> null
        }
        if (mapped != null) onOpenSubPage(mapped)
    } else if (clean == "chats" || clean == "mesh" || clean == "apps") {
        onOpenSection?.invoke(clean)
    }
}

private const val REPORT_DESCRIPTION_MAX = 4000

@Composable
internal fun ReportSubPage(
    snapshot: SessionSnapshot,
    transportLabel: String?,
    logs: List<LogEntry>,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var description by remember { mutableStateOf("") }
    var attachBundle by remember { mutableStateOf(true) }
    var previewOpen by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var sentNumber by remember { mutableStateOf<Int?>(null) }
    var sentUrl by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val reportText = remember(snapshot.status, snapshot.deviceInfo, snapshot.selfInfo, logs.size, transportLabel, attachBundle) {
        if (!attachBundle) ""
        else DiagnosticReport.buildReport(
            context = context,
            snapshot = snapshot,
            logs = logs,
            transportKind = transportLabel
        )
    }

    if (sentNumber != null) {
        OmmeshGroup(note = i18n("radio.report.sentNote")) {
            OmmeshLinkRow(
                label = i18n("radio.report.sent", "number" to sentNumber!!),
                tone = OmmeshRowTone.ACCENT,
                showChevron = false,
                trailing = {
                    OmmeshIcon(OmmeshIcons.External, tint = c.textFaint, size = 14.dp)
                },
                onClick = { sentUrl?.let { openExternalUrl(context, it) } }
            )
        }
        return
    }

    OmmeshGroup(note = i18n("radio.report.note")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OmmeshField(label = i18n("radio.report.what")) {
                OmmeshTextInput(
                    value = description,
                    onValueChange = {
                        description = if (it.length <= REPORT_DESCRIPTION_MAX) it else it.take(REPORT_DESCRIPTION_MAX)
                        errorMsg = null
                    },
                    placeholder = i18n("radio.report.placeholder"),
                    singleLine = false,
                    minLines = 5,
                    enabled = !sending,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        OmmeshRowDivider()
        OmmeshSwitchRow(
            label = i18n("radio.report.attach"),
            hint = i18n("radio.report.attachHint"),
            checked = attachBundle,
            disabled = sending,
            onCheckedChange = { attachBundle = it }
        )
        if (attachBundle) {
            OmmeshRowDivider()
            OmmeshLinkRow(
                label = i18n("radio.report.preview"),
                showChevron = false,
                trailing = {
                    OmmeshIcon(
                        imageVector = if (previewOpen) OmmeshIcons.ChevronUp else OmmeshIcons.ChevronDown,
                        tint = c.textFaint,
                        size = 14.dp
                    )
                },
                onClick = { previewOpen = !previewOpen }
            )
            AnimatedVisibility(visible = previewOpen) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OmmeshRowDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                            .heightIn(max = 260.dp)
                            .clip(c.shape(4.dp))
                            .background(c.bg)
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp)
                    ) {
                        Text(
                            text = reportText,
                            color = c.textMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }
    }

    errorMsg?.let { err ->
        Text(
            text = err,
            color = c.danger,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
    ) {
        OmmeshButton(
            variant = OmmeshButtonVariant.DEFAULT,
            size = OmmeshButtonSize.SM,
            onClick = {
                val combined = buildString {
                    if (description.isNotBlank()) {
                        append(description.trim())
                        append("\n\n")
                    }
                    if (attachBundle) append(reportText)
                }.trim()
                copyToClipboard(context, OmmeshI18n.t("radio.titles.report"), combined)
                onShowToast(OmmeshI18n.t("common.copied"))
            }
        ) {
            OmmeshIcon(OmmeshIcons.Copy, tint = c.text, size = 15.dp)
            Text(i18n("radio.report.copy"))
        }
        OmmeshButton(
            variant = OmmeshButtonVariant.PRIMARY,
            size = OmmeshButtonSize.SM,
            busy = sending,
            enabled = !sending && description.trim().isNotEmpty(),
            onClick = {
                sending = true
                errorMsg = null
                scope.launch {
                    val freshReport = if (attachBundle) {
                        DiagnosticReport.buildReport(
                            context = context,
                            snapshot = snapshot,
                            logs = logs,
                            transportKind = transportLabel
                        )
                    } else {
                        OmmeshI18n.t("radio.report.noLog")
                    }
                    val res = DiagnosticReport.sendReport(
                        description = description.trim(),
                        report = freshReport,
                        app = DiagnosticReport.appLine(
                            installerPkg = UpdateChecker.installerPackage(context)
                        )
                    )
                    sending = false
                    res.onSuccess { ok ->
                        sentNumber = ok.number
                        sentUrl = ok.url
                    }.onFailure { err ->
                        val code = (err as? ReportException)?.code
                        errorMsg = when (code) {
                            ReportErrorCode.TOO_MANY -> OmmeshI18n.t("radio.report.tooMany")
                            ReportErrorCode.NETWORK -> OmmeshI18n.t("radio.report.offline")
                            else -> OmmeshI18n.t("radio.report.refused")
                        }
                    }
                }
            }
        ) {
            OmmeshIcon(OmmeshIcons.Send, tint = c.accentContrast, size = 15.dp)
            Text(i18n("radio.report.send"))
        }
    }

    OmmeshGroup {
        OmmeshLinkRow(
            label = i18n("radio.report.github"),
            hint = i18n("radio.report.githubHint"),
            showChevron = false,
            trailing = {
                OmmeshIcon(OmmeshIcons.External, tint = c.textFaint, size = 14.dp)
            },
            onClick = { openExternalUrl(context, MeshProtocolConsts.GITHUB_NEW_ISSUE_URL) }
        )
    }
}
