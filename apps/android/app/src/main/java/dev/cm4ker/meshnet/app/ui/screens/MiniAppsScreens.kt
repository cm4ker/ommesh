package dev.cm4ker.meshnet.app.ui.screens

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.cm4ker.meshnet.app.miniapps.ForegroundMiniAppHost
import dev.cm4ker.meshnet.app.miniapps.MiniAppActivity
import dev.cm4ker.meshnet.app.miniapps.MiniAppBackgroundRuntime
import dev.cm4ker.meshnet.app.miniapps.MiniAppPackage
import dev.cm4ker.meshnet.app.miniapps.MiniAppsStore
import dev.cm4ker.meshnet.app.miniapps.RateLimiter
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.PeerDataRouteStatus
import dev.cm4ker.meshnet.app.model.PeerDataSendOptions
import dev.cm4ker.meshnet.app.model.PeerDataSendOutcome
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.service.MessageNotifier
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshBadge
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshScreenHead
import androidx.compose.material3.LocalTextStyle
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.OmmeshChromeScale
import dev.cm4ker.meshnet.app.ui.theme.OmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.avatarBgColor
import dev.cm4ker.meshnet.app.ui.theme.avatarFgColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---- Pure-Compose Monochrome SVG Icon Renderer ----

internal data class ParsedSvgShape(
    val path: Path,
    val fill: Boolean,
    val stroke: Boolean,
    val strokeWidth: Float
)

internal data class ParsedSvgIcon(
    val minX: Float,
    val minY: Float,
    val viewWidth: Float,
    val viewHeight: Float,
    val shapes: List<ParsedSvgShape>
)

internal object MiniAppSvgParser {
    private val SVG_TAG_REGEX = Regex("""<svg\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val ELEMENT_REGEX = Regex(
        """<(path|circle|ellipse|rect|line|polyline|polygon)\b([^>]*)/?>""",
        RegexOption.IGNORE_CASE
    )
    private val ATTR_REGEX = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val NUM_SPLIT_REGEX = Regex("""[\s,]+""")

    private fun parseAttrs(raw: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in ATTR_REGEX.findAll(raw)) {
            val k = m.groupValues[1].lowercase(Locale.US)
            val v = m.groupValues[2].ifEmpty { m.groupValues[3] }.trim()
            map[k] = v
        }
        return map
    }

    private fun isPainted(value: String?): Boolean {
        val v = value?.trim()?.lowercase(Locale.US).orEmpty()
        return v.isNotEmpty() && v != "none" && v != "transparent"
    }

    fun parse(svg: String?): ParsedSvgIcon? {
        if (svg.isNullOrBlank()) return null
        val lower = svg.lowercase(Locale.US)
        if (!lower.contains("<svg") || lower.contains("<script")) return null

        val svgAttrs = SVG_TAG_REGEX.find(svg)?.groupValues?.getOrNull(1)?.let(::parseAttrs).orEmpty()
        val vbParts = svgAttrs["viewbox"]
            ?.split(NUM_SPLIT_REGEX)
            ?.mapNotNull { it.toFloatOrNull() }
            .orEmpty()
        val minX = vbParts.getOrElse(0) { 0f }
        val minY = vbParts.getOrElse(1) { 0f }
        val vbW = vbParts.getOrElse(2) { svgAttrs["width"]?.removeSuffix("px")?.toFloatOrNull() ?: 24f }
            .takeIf { it > 0f } ?: 24f
        val vbH = vbParts.getOrElse(3) { svgAttrs["height"]?.removeSuffix("px")?.toFloatOrNull() ?: 24f }
            .takeIf { it > 0f } ?: 24f

        val rootFill = svgAttrs["fill"] ?: "none"
        val rootStroke = svgAttrs["stroke"] ?: "currentColor"
        val rootStrokeWidth = svgAttrs["stroke-width"]?.toFloatOrNull() ?: 1.8f

        val shapes = ArrayList<ParsedSvgShape>()
        for (m in ELEMENT_REGEX.findAll(svg)) {
            val tag = m.groupValues[1].lowercase(Locale.US)
            val attrs = parseAttrs(m.groupValues[2])
            val fillVal = attrs["fill"] ?: rootFill
            val strokeVal = attrs["stroke"] ?: rootStroke
            val sw = attrs["stroke-width"]?.toFloatOrNull() ?: rootStrokeWidth
            val doFill = isPainted(fillVal)
            val doStroke = isPainted(strokeVal) && sw > 0f
            if (!doFill && !doStroke) continue

            val path = buildShapePath(tag, attrs) ?: continue
            shapes.add(ParsedSvgShape(path = path, fill = doFill, stroke = doStroke, strokeWidth = sw))
        }
        if (shapes.isEmpty()) return null
        return ParsedSvgIcon(minX = minX, minY = minY, viewWidth = vbW, viewHeight = vbH, shapes = shapes)
    }

    private fun buildShapePath(tag: String, attrs: Map<String, String>): Path? {
        return when (tag) {
            "path" -> {
                val d = attrs["d"]?.takeIf { it.isNotBlank() } ?: return null
                runCatching { PathParser().parsePathString(d).toPath() }.getOrNull()
            }
            "circle" -> {
                val cx = attrs["cx"]?.toFloatOrNull() ?: 0f
                val cy = attrs["cy"]?.toFloatOrNull() ?: 0f
                val r = attrs["r"]?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
                Path().apply { addOval(Rect(cx - r, cy - r, cx + r, cy + r)) }
            }
            "ellipse" -> {
                val cx = attrs["cx"]?.toFloatOrNull() ?: 0f
                val cy = attrs["cy"]?.toFloatOrNull() ?: 0f
                val rx = attrs["rx"]?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
                val ry = attrs["ry"]?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
                Path().apply { addOval(Rect(cx - rx, cy - ry, cx + rx, cy + ry)) }
            }
            "rect" -> {
                val x = attrs["x"]?.toFloatOrNull() ?: 0f
                val y = attrs["y"]?.toFloatOrNull() ?: 0f
                val w = attrs["width"]?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
                val h = attrs["height"]?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
                val rx = attrs["rx"]?.toFloatOrNull() ?: attrs["ry"]?.toFloatOrNull() ?: 0f
                val ry = attrs["ry"]?.toFloatOrNull() ?: rx
                Path().apply {
                    if (rx > 0f || ry > 0f) {
                        addRoundRect(RoundRect(x, y, x + w, y + h, CornerRadius(rx, ry)))
                    } else {
                        addRect(Rect(x, y, x + w, y + h))
                    }
                }
            }
            "line" -> {
                val x1 = attrs["x1"]?.toFloatOrNull() ?: 0f
                val y1 = attrs["y1"]?.toFloatOrNull() ?: 0f
                val x2 = attrs["x2"]?.toFloatOrNull() ?: 0f
                val y2 = attrs["y2"]?.toFloatOrNull() ?: 0f
                Path().apply {
                    moveTo(x1, y1)
                    lineTo(x2, y2)
                }
            }
            "polyline", "polygon" -> {
                val pts = attrs["points"]
                    ?.split(NUM_SPLIT_REGEX)
                    ?.mapNotNull { it.toFloatOrNull() }
                    .orEmpty()
                if (pts.size < 4) return null
                Path().apply {
                    moveTo(pts[0], pts[1])
                    var i = 2
                    while (i + 1 < pts.size) {
                        lineTo(pts[i], pts[i + 1])
                        i += 2
                    }
                    if (tag == "polygon") close()
                }
            }
            else -> null
        }
    }
}

/** Pure-Compose monochrome SVG icon renderer inheriting [tint] with zero script execution. */
@Composable
fun MiniAppSvgIcon(
    svg: String?,
    tint: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier
) {
    val parsed = remember(svg) { MiniAppSvgParser.parse(svg) }
    if (parsed == null) {
        OmmeshIcon(OmmeshIcons.Apps, tint = tint, size = size, modifier = modifier)
        return
    }
    val scratchPath = remember { Path() }
    val matrix = remember { Matrix() }
    Canvas(modifier = modifier.size(size)) {
        val scale = min(this.size.width / parsed.viewWidth, this.size.height / parsed.viewHeight)
        val dx = (this.size.width - parsed.viewWidth * scale) / 2f - parsed.minX * scale
        val dy = (this.size.height - parsed.viewHeight * scale) / 2f - parsed.minY * scale
        matrix.reset()
        matrix.translate(dx, dy)
        matrix.scale(scale, scale)
        for (shape in parsed.shapes) {
            scratchPath.reset()
            scratchPath.addPath(shape.path)
            scratchPath.transform(matrix)
            if (shape.fill) {
                drawPath(path = scratchPath, color = tint)
            }
            if (shape.stroke) {
                drawPath(
                    path = scratchPath,
                    color = tint,
                    style = Stroke(
                        width = shape.strokeWidth * scale,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }
        }
    }
}

/** Avatar badge rendering a mini-app's monochrome SVG icon with exact Ommesh theming (incl. LCD/Classic). */
@Composable
fun MiniAppAvatar(
    appId: String,
    iconSvg: String?,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val isLcd = c.look == ThemeLook.LCD
    val bg = if (isLcd) Color.Transparent else remember(appId) { avatarBgColor(appId) }
    val fg = if (isLcd) c.text else remember(appId) { avatarFgColor(appId) }
    val shape = c.shape(999.dp)
    Box(
        modifier = modifier
            .size(size)
            .background(bg, shape)
            .let { m -> if (isLcd) m.border(2.dp, c.text, shape) else m },
        contentAlignment = Alignment.Center
    ) {
        MiniAppSvgIcon(svg = iconSvg, tint = fg, size = size * 0.54f)
    }
}

private fun permissionLabelKey(perm: String): String? = when (perm) {
    "peerData" -> "apps.perm.peerData"
    "storage" -> "apps.perm.storage"
    "notifications" -> "apps.perm.notifications"
    else -> null
}

/**
 * 1-to-1 port of `AppsHome.tsx` + `AppsStoreView.tsx`:
 * MCRS v2 warning strip, "Needs your action" activities hub + uninstalled pending invites,
 * installed mini-apps with monochrome SVG icons, offline built-in + remote catalog with SemVer
 * updates, permission chips, `.omapp` sideloading, and uninstall confirmation dialogs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MiniAppsScreen(
    onOpenApp: (String) -> Unit,
    snapshot: SessionSnapshot = SessionSnapshot(),
    onOpenAppActivity: ((appId: String, activityId: String?) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    remember(context) { MiniAppsStore.ensureLoaded(context) }
    val radioKey = snapshot.selfInfo?.publicKey?.lowercase(Locale.US).orEmpty()
    LaunchedEffect(radioKey) {
        if (radioKey.isNotEmpty()) {
            MiniAppsStore.setActiveRadioKey(context, radioKey)
        }
    }

    val state by MiniAppsStore.state.collectAsState()
    var filter by rememberSaveable { mutableStateOf("all") }
    var busyId by remember { mutableStateOf<String?>(null) }
    var busyPendingAppId by remember { mutableStateOf<Int?>(null) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var removingTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(Unit) {
        MiniAppsStore.refreshCatalog(context)
    }

    fun openAppWithActivity(appId: String, activityId: String? = null) {
        if (onOpenAppActivity != null) {
            onOpenAppActivity(appId, activityId)
        } else {
            MiniAppsStore.setPendingOpenActivity(appId, activityId)
            onOpenApp(appId)
        }
    }

    fun installStatus(pkg: MiniAppPackage): String {
        val installed = OmmeshI18n.t("apps.sideloadDone", "name" to pkg.localizedName(lang), lang = lang)
        val pending = MiniAppsStore.pendingPackets(pkg.appId)
        val last = pending.lastOrNull() ?: return installed
        return installed + " · " + OmmeshI18n.t("apps.pendingFrom", "peer" to last.peerName, count = pending.size, lang = lang)
    }

    val openSideloadContract = remember { ActivityResultContracts.OpenDocument() }
    val sideloadLauncher = rememberLauncherForActivityResult(
        contract = openSideloadContract
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    ?: error("unreadable file")
                MiniAppsStore.installSideload(context, raw).getOrThrow()
            }.onSuccess { pkg ->
                statusIsError = false
                statusMsg = installStatus(pkg)
                openAppWithActivity(pkg.id, null)
            }.onFailure { err ->
                statusIsError = true
                statusMsg = OmmeshI18n.t("apps.sideloadFailed", "error" to (err.message ?: ""), lang = lang)
            }
        }
    }

    val installedList = remember(state.installed) {
        state.installed.values.sortedWith(
            compareBy<MiniAppPackage> { it.installedAt }.thenBy { it.id }
        )
    }
    val supportsPeerData = snapshot.status != SessionStatus.READY || snapshot.supportsMiniApps
    val updateCount = state.availableUpdatesCount

    val waitingItems = remember(installedList, state.activities) {
        installedList
            .flatMap { pkg ->
                state.activities[pkg.id].orEmpty()
                    .filter { it.needsAttention }
                    .map { act -> pkg to act }
            }
            .sortedByDescending { it.second.updatedAt }
    }

    val pendingEntries = remember(state.pending, state.catalog) {
        state.pending.entries
            .filter { it.value.isNotEmpty() }
            .map { (appId, pkts) ->
                Triple(appId, pkts, state.catalog.firstOrNull { it.appId == appId })
            }
    }

    val filteredCatalog = remember(state.catalog, filter) {
        state.catalog.filter { item ->
            when (filter) {
                "p2p" -> item.scope != "standalone"
                "standalone" -> item.scope == "standalone"
                else -> true
            }
        }
    }

    val catalogIds = remember(state.catalog) { state.catalog.map { it.id }.toSet() }
    val visibleSideloaded = remember(installedList, catalogIds, filter) {
        installedList.filter { pkg ->
            pkg.id !in catalogIds && when (filter) {
                "p2p" -> pkg.scope != "standalone"
                "standalone" -> pkg.scope == "standalone"
                else -> true
            }
        }
    }

    val isClassic = c.look == ThemeLook.CLASSIC
    val headerBgMod = if (isClassic) {
        Modifier.background(
            Brush.horizontalGradient(
                listOf(c.accent, lerp(c.accentContrast, c.accent, 0.35f))
            )
        )
    } else {
        Modifier.background(c.bg)
    }
    val headerTitleColor = if (isClassic) c.accentContrast else c.text
    val headerIconTint = if (isClassic) c.accentContrast else c.textMuted
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(headerBgMod)
                .statusBarsPadding()
                .heightIn(min = 52.dp)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OmmeshChromeScale {
                    Text(
                        text = i18n("apps.title"),
                        color = headerTitleColor,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp
                    )
                }
            }
            if (updateCount > 0) {
                OmmeshBadge(count = updateCount)
            }
            OmmeshIconButton(
                onClick = { sideloadLauncher.launch(arrayOf("*/*")) }
            ) {
                OmmeshIcon(
                    OmmeshIcons.Plus,
                    tint = headerIconTint,
                    size = 20.dp,
                    contentDescription = i18n("apps.sideloadButton")
                )
            }
            OmmeshIconButton(
                enabled = !state.loadingCatalog,
                onClick = {
                    scope.launch {
                        val res = MiniAppsStore.refreshCatalog(context)
                        statusIsError = false
                        statusMsg = if (res.isSuccess) {
                            OmmeshI18n.t("apps.catalogUpToDate", lang = lang)
                        } else {
                            OmmeshI18n.t("apps.catalogOffline", lang = lang)
                        }
                    }
                }
            ) {
                OmmeshIcon(
                    OmmeshIcons.Refresh,
                    tint = if (state.loadingCatalog) (if (isClassic) c.accentContrast else c.accent) else headerIconTint,
                    size = 18.dp,
                    contentDescription = i18n(if (state.loadingCatalog) "apps.refreshingCatalog" else "apps.refreshCatalog")
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // MCRS v2 missing banner when connected to firmware without MCRS v2 peerData
            if (!supportsPeerData) {
                val stripShape = c.shape(8.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(stripShape)
                        .background(c.warningSubtle)
                        .border(1.dp, lerp(Color.Transparent, c.warning, 0.45f), stripShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 16.dp)
                    Text(
                        text = i18n("apps.mcrsMissing"),
                        color = c.text,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            statusMsg?.let { msg ->
                Text(
                    text = msg,
                    color = if (statusIsError) c.danger else c.accent,
                    fontSize = 12.5.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            // "Needs your action" hub (pending uninstalled invites + installed activities needing attention)
            if (waitingItems.isNotEmpty() || pendingEntries.isNotEmpty()) {
                OmmeshGroup(title = i18n("apps.waiting")) {
                    var rowIdx = 0
                    pendingEntries.forEach { (appId, pkts, catItem) ->
                        if (rowIdx++ > 0) OmmeshRowDivider()
                        val last = pkts.last()
                        val name = catItem?.localizedName(lang) ?: "App 0x${appId.toString(16)}"
                        val isBusy = busyPendingAppId == appId
                        val installed = state.installed.values.firstOrNull { it.appId == appId }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            MiniAppAvatar(
                                appId = catItem?.id ?: appId.toString(),
                                iconSvg = catItem?.iconSvg,
                                size = 36.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    color = c.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = i18n(
                                        "apps.pendingFrom",
                                        "peer" to last.peerName,
                                        count = pkts.size
                                    ),
                                    color = c.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OmmeshButton(
                                onClick = {
                                    if (installed != null) {
                                        busyPendingAppId = appId
                                        scope.launch {
                                            try {
                                                MiniAppsStore.retryPending(context, installed)
                                                val remains = MiniAppsStore.pendingPackets(appId).isNotEmpty()
                                                statusIsError = remains
                                                statusMsg = if (remains) installStatus(installed) else null
                                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                throw cancelled
                                            } catch (failure: Exception) {
                                                statusIsError = true
                                                statusMsg = failure.message
                                            } finally { busyPendingAppId = null }
                                        }
                                        return@OmmeshButton
                                    }
                                    if (catItem == null) {
                                        scope.launch { MiniAppsStore.refreshCatalog(context) }
                                        return@OmmeshButton
                                    }
                                    busyPendingAppId = appId
                                    scope.launch {
                                        val res = MiniAppsStore.installFromCatalog(context, catItem)
                                        busyPendingAppId = null
                                        res.onSuccess { pkg ->
                                            statusIsError = false
                                            statusMsg = installStatus(pkg)
                                            openAppWithActivity(pkg.id, null)
                                        }.onFailure { err ->
                                            statusIsError = true
                                            statusMsg = OmmeshI18n.t(
                                                "apps.sideloadFailed",
                                                "error" to (err.message ?: ""),
                                                lang = lang
                                            )
                                        }
                                    }
                                },
                                variant = OmmeshButtonVariant.PRIMARY,
                                size = OmmeshButtonSize.SM,
                                enabled = !isBusy,
                                busy = isBusy
                            ) {
                                Text(
                                    text = if (installed != null) {
                                        i18n("connect.card.retry")
                                    } else i18n(if (isBusy) "apps.installing" else "apps.installAndOpen"),
                                    color = c.accentContrast,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }

                    waitingItems.forEach { (pkg, activity) ->
                        if (rowIdx++ > 0) OmmeshRowDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { openAppWithActivity(pkg.id, activity.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            MiniAppAvatar(appId = pkg.id, iconSvg = pkg.iconSvg, size = 36.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activity.title.ifBlank { pkg.localizedName(lang) },
                                    color = c.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (activity.subtitle.isNotBlank()) {
                                    Text(
                                        text = activity.subtitle,
                                        color = c.textMuted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(c.shape(999.dp))
                                    .background(c.accent)
                            )
                            OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
                        }
                    }
                }
            }

            // Installed apps ("My apps")
            OmmeshGroup(
                title = i18n("apps.installed"),
                note = if (installedList.isEmpty()) i18n("apps.noApps") else null
            ) {
                if (installedList.isNotEmpty()) {
                    installedList.forEachIndexed { idx, pkg ->
                        if (idx > 0) OmmeshRowDivider()
                        val acts = state.activities[pkg.id].orEmpty()
                        val attnCount = acts.count { it.needsAttention }
                        val pkgName = pkg.localizedName(lang)
                        val subtitle = acts.firstOrNull()?.subtitle?.takeIf { it.isNotBlank() }
                            ?: pkg.localizedDescription(lang).ifBlank { "v${pkg.version}" }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { openAppWithActivity(pkg.id, null) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            MiniAppAvatar(appId = pkg.id, iconSvg = pkg.iconSvg, size = 38.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pkgName,
                                    color = c.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = subtitle,
                                    color = c.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (attnCount > 0) {
                                OmmeshBadge(count = attnCount)
                            }
                            OmmeshIconButton(
                                onClick = { removingTarget = pkg.id to pkgName },
                                size = 32.dp
                            ) {
                                OmmeshIcon(
                                    OmmeshIcons.Trash,
                                    tint = c.textMuted,
                                    size = 16.dp,
                                    contentDescription = i18n("apps.uninstall")
                                )
                            }
                        }
                    }
                }
            }

            // Filter chips for Store catalog
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val chipShape = c.shape(14.dp)
                listOf(
                    "all" to i18n("apps.filterAll"),
                    "p2p" to i18n("apps.peerTag"),
                    "standalone" to i18n("apps.standaloneTag")
                ).forEach { (id, label) ->
                    val active = filter == id
                    Text(
                        text = label,
                        color = if (active) c.accentContrast else c.text,
                        fontSize = 12.5.sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier
                            .clip(chipShape)
                            .background(if (active) c.accent else c.panel)
                            .border(1.dp, if (active) c.accent else c.border, chipShape)
                            .clickable { filter = id }
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    )
                }
            }

            // Store catalog
            OmmeshGroup(
                title = i18n("apps.storeTitle"),
                note = state.catalogError?.let { i18n("apps.catalogOffline") }
            ) {
                if (filteredCatalog.isEmpty()) {
                    Text(
                        text = if (state.loadingCatalog) i18n("apps.refreshingCatalog") else i18n("apps.noApps"),
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                } else {
                    filteredCatalog.forEachIndexed { idx, item ->
                        if (idx > 0) OmmeshRowDivider()
                        val inst = state.installed[item.id]
                        val hasUpdate = MiniAppsStore.hasCatalogUpdate(inst, item)
                        val busy = busyId == item.id
                        val kb = max(1, (item.sizeBytes + 512) / 1024)
                        val itemName = item.localizedName(lang)
                        val itemDesc = item.localizedDescription(lang)
                        val verText = if (inst != null && hasUpdate) {
                            "v${inst.version} → v${item.version}"
                        } else {
                            "v${inst?.version ?: item.version}"
                        }
                        val scopeTag = i18n(if (item.scope == "standalone") "apps.standaloneTag" else "apps.peerTag")

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MiniAppAvatar(appId = item.id, iconSvg = item.iconSvg, size = 40.dp)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = itemName,
                                            color = c.text,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (hasUpdate) {
                                            Text(
                                                text = i18n("apps.updateBadge", "version" to item.version),
                                                color = c.accent,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(c.shape(999.dp))
                                                    .background(c.accentSubtle)
                                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "$verText · $kb KB · $scopeTag",
                                        color = c.textFaint,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OmmeshButton(
                                    onClick = {
                                        if (inst != null && !hasUpdate) {
                                            openAppWithActivity(item.id, null)
                                        } else {
                                            busyId = item.id
                                            scope.launch {
                                                val res = MiniAppsStore.installFromCatalog(context, item)
                                                busyId = null
                                                res.onSuccess { pkg ->
                                                    statusIsError = false
                                                    val pName = pkg.localizedName(lang)
                                                    if (hasUpdate) {
                                                        statusMsg = OmmeshI18n.t(
                                                            "apps.updatedDone",
                                                            "name" to pName,
                                                            "version" to pkg.version,
                                                            lang = lang
                                                        )
                                                    } else {
                                                        statusMsg = installStatus(pkg)
                                                        openAppWithActivity(pkg.id, null)
                                                    }
                                                }.onFailure { err ->
                                                    statusIsError = true
                                                    statusMsg = OmmeshI18n.t(
                                                        "apps.sideloadFailed",
                                                        "error" to (err.message ?: ""),
                                                        lang = lang
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    variant = if (inst == null || hasUpdate) OmmeshButtonVariant.PRIMARY else OmmeshButtonVariant.DEFAULT,
                                    size = OmmeshButtonSize.SM,
                                    enabled = !busy,
                                    busy = busy
                                ) {
                                    Text(
                                        text = when {
                                            hasUpdate -> i18n("apps.update")
                                            inst != null -> i18n("apps.open")
                                            else -> i18n("apps.install")
                                        },
                                        color = if (inst == null || hasUpdate) c.accentContrast else c.text,
                                        fontSize = 12.sp
                                    )
                                }
                            }

                            if (itemDesc.isNotBlank()) {
                                Text(
                                    text = itemDesc,
                                    color = c.textMuted,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp
                                )
                            }

                            // Permissions chips + installed actions footer
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FlowRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (item.permissions.isEmpty()) {
                                        Text(
                                            text = i18n("apps.noPermissions"),
                                            color = c.textFaint,
                                            fontSize = 11.5.sp
                                        )
                                    } else {
                                        val permShape = c.shape(4.dp)
                                        item.permissions.forEach { perm ->
                                            val labelKey = permissionLabelKey(perm)
                                            Text(
                                                text = if (labelKey != null) i18n(labelKey) else perm,
                                                color = c.textMuted,
                                                fontSize = 11.sp,
                                                modifier = Modifier
                                                    .clip(permShape)
                                                    .background(c.bg)
                                                    .border(1.dp, c.border, permShape)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                if (inst != null) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (hasUpdate) {
                                            Text(
                                                text = i18n("apps.open"),
                                                color = c.accent,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier
                                                    .clip(c.shape(4.dp))
                                                    .clickable { openAppWithActivity(item.id, null) }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                        Text(
                                            text = i18n("apps.uninstall"),
                                            color = c.danger,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(c.shape(4.dp))
                                                .clickable { removingTarget = item.id to itemName }
                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Locally sideloaded apps not in the catalog
            if (visibleSideloaded.isNotEmpty()) {
                OmmeshGroup(title = i18n("apps.sideloadBadge")) {
                    visibleSideloaded.forEachIndexed { idx, pkg ->
                        if (idx > 0) OmmeshRowDivider()
                        val kb = max(1, (pkg.sizeBytes + 512) / 1024)
                        val pkgName = pkg.localizedName(lang)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MiniAppAvatar(appId = pkg.id, iconSvg = pkg.iconSvg, size = 40.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pkgName, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = "v${pkg.version} · $kb KB · ${pkg.author}",
                                        color = c.textFaint,
                                        fontSize = 11.5.sp
                                    )
                                }
                                OmmeshButton(
                                    onClick = { openAppWithActivity(pkg.id, null) },
                                    size = OmmeshButtonSize.SM
                                ) {
                                    Text(i18n("apps.open"), color = c.text, fontSize = 12.sp)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(i18n("apps.sideloadBadge"), color = c.textFaint, fontSize = 11.5.sp)
                                Text(
                                    text = i18n("apps.uninstall"),
                                    color = c.danger,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(c.shape(4.dp))
                                        .clickable { removingTarget = pkg.id to pkgName }
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Sideload `.omapp` action row
            OmmeshGroup {
                OmmeshActionRow(
                    icon = OmmeshIcons.Up,
                    label = i18n("apps.sideloadButton"),
                    onClick = { sideloadLauncher.launch(arrayOf("*/*")) }
                )
            }

            Spacer(Modifier.navigationBarsPadding())
        }
    }

    // Uninstall confirmation dialog (never deletes on single tap)
    removingTarget?.let { (targetId, targetName) ->
        MiniAppConfirmRemoveDialog(
            appName = targetName,
            onDismiss = { removingTarget = null },
            onConfirm = {
                MiniAppsStore.uninstall(context, targetId)
                statusIsError = false
                statusMsg = OmmeshI18n.t("apps.removed", "name" to targetName, lang = lang)
                removingTarget = null
            }
        )
    }
}

@Composable
private fun MiniAppConfirmRemoveDialog(
    appName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val c = LocalOmmeshColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.elevated,
        shape = c.shape(12.dp),
        title = {
            Text(
                text = i18n("apps.removeConfirmTitle", "name" to appName),
                color = c.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Text(
                text = i18n("apps.removeConfirmBody"),
                color = c.textMuted,
                fontSize = 13.5.sp,
                lineHeight = 19.sp
            )
        },
        dismissButton = {
            OmmeshButton(onClick = onDismiss, variant = OmmeshButtonVariant.DEFAULT) {
                Text(i18n("common.cancel"), color = c.text, fontSize = 13.sp)
            }
        },
        confirmButton = {
            OmmeshButton(onClick = onConfirm, variant = OmmeshButtonVariant.DANGER) {
                Text(i18n("apps.uninstall"), color = c.danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MiniAppInfoDialog(
    pkg: MiniAppPackage,
    appName: String,
    appDescription: String,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.elevated,
        shape = c.shape(12.dp),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MiniAppAvatar(appId = pkg.id, iconSvg = pkg.iconSvg, size = 30.dp)
                Text(
                    text = appName,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (appDescription.isNotBlank()) {
                    Text(
                        text = appDescription,
                        color = c.textMuted,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
                InfoMetaRow(label = i18n("apps.versionLabel"), value = pkg.version)
                InfoMetaRow(label = i18n("apps.authorLabel"), value = pkg.author)
                InfoMetaRow(
                    label = i18n("apps.appIdLabel"),
                    value = if (pkg.appId == 0) "—" else "0x${pkg.appId.toString(16).padStart(4, '0')}",
                    mono = true
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = i18n("apps.permissionsLabel"),
                        color = c.textMuted,
                        fontSize = 12.5.sp
                    )
                    if (pkg.permissions.isEmpty()) {
                        Text(
                            text = i18n("apps.noPermissions"),
                            color = c.text,
                            fontSize = 13.sp
                        )
                    } else {
                        val permShape = c.shape(4.dp)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            pkg.permissions.forEach { perm ->
                                val key = permissionLabelKey(perm)
                                Text(
                                    text = if (key != null) i18n(key) else perm,
                                    color = c.textMuted,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier
                                        .clip(permShape)
                                        .background(c.bg)
                                        .border(1.dp, c.border, permShape)
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            OmmeshButton(onClick = onDismiss) {
                Text(i18n("common.close"), color = c.text, fontSize = 13.sp)
            }
        }
    )
}

@Composable
private fun InfoMetaRow(label: String, value: String, mono: Boolean = false) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = c.textMuted,
            fontSize = 13.sp,
            modifier = Modifier.weight(0.45f)
        )
        Text(
            text = value,
            color = c.text,
            fontSize = 13.sp,
            fontFamily = if (mono) FontFamily.Monospace else null,
            modifier = Modifier.weight(0.55f)
        )
    }
}

private fun colorHex(color: Color): String = String.format("#%06X", color.toArgb() and 0xFFFFFF)

private fun colorRgbaCss(color: Color, alpha: Float): String {
    val argb = color.toArgb()
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    return String.format(Locale.US, "rgba(%d, %d, %d, %.3f)", r, g, b, alpha)
}

private fun jsSafeJson(raw: String): String = raw
    .replace("</", "<\\/")
    .replace("\u2028", "\\u2028")
    .replace("\u2029", "\\u2029")

private fun miniAppLook(c: OmmeshColors): String? = when (c.look) {
    ThemeLook.LCD -> "lcd"
    ThemeLook.CLASSIC -> "classic"
    null -> null
}

private fun miniAppThemeTokens(c: OmmeshColors): LinkedHashMap<String, String> = linkedMapOf(
    "bg" to colorHex(c.bg),
    "panel" to colorHex(c.panel),
    "chrome" to colorHex(c.chrome),
    "elevated" to colorHex(c.elevated),
    "hover" to colorHex(c.hover),
    "selected" to colorHex(c.selected),
    "border" to colorHex(c.border),
    "borderStrong" to colorHex(c.borderStrong),
    "text" to colorHex(c.text),
    "textMuted" to colorHex(c.textMuted),
    "textFaint" to colorHex(c.textFaint),
    "accent" to colorHex(c.accent),
    "accentContrast" to colorHex(c.accentContrast),
    "danger" to colorHex(c.danger),
    "warning" to colorHex(c.warning),
    "success" to colorHex(c.success),
    "bubbleOut" to colorHex(c.bubbleOut),
    "bubbleIn" to colorHex(c.bubbleIn),
    "bubbleText" to colorHex(c.bubbleText),
    "bubbleTextMuted" to colorHex(c.bubbleTextMuted)
)

private fun miniAppThemeJson(c: OmmeshColors, textScale: Float): JSONObject {
    val tokensObj = JSONObject()
    miniAppThemeTokens(c).forEach { (k, v) -> tokensObj.put(k, v) }
    return JSONObject().apply {
        put("id", c.id)
        put("appearance", if (c.isDark) "dark" else "light")
        miniAppLook(c)?.let { put("look", it) }
        put("textScale", textScale.toDouble())
        put("tokens", tokensObj)
    }
}

private fun camelToKebab(name: String): String =
    name.replace(Regex("[A-Z]")) { "-${it.value.lowercase(Locale.US)}" }

private data class MiniAppViewportState(
    val width: Int,
    val height: Int,
    val safeBottom: Int,
    val safeLeft: Int,
    val safeRight: Int,
    val keyboardHeight: Int,
    val keyboardOpen: Boolean,
    val mobile: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("width", width)
        put("height", height)
        put("safeBottom", safeBottom)
        put("safeLeft", safeLeft)
        put("safeRight", safeRight)
        put("keyboardHeight", keyboardHeight)
        put("keyboardOpen", keyboardOpen)
        put("mobile", mobile)
    }
}

private fun buildThemeCssVars(c: OmmeshColors, textScale: Float, vp: MiniAppViewportState): String {
    val lines = miniAppThemeTokens(c).entries.joinToString("\n") { (k, v) ->
        "  --${camelToKebab(k)}: $v;"
    }
    return """
        :root {
          color-scheme: ${if (c.isDark) "dark" else "light"};
        $lines
          --lcd-grid: ${colorRgbaCss(c.text, 0.05f)};
          --text-scale: $textScale;
          --safe-bottom: ${max(0, vp.safeBottom)}px;
          --safe-left: ${max(0, vp.safeLeft)}px;
          --safe-right: ${max(0, vp.safeRight)}px;
          --keyboard-height: ${max(0, vp.keyboardHeight)}px;
        }
    """.trimIndent()
}

private fun contactRouteJson(
    contact: ContactRecord?,
    liveRoute: PeerDataRouteStatus? = null
): JSONObject? {
    if (liveRoute != null) {
        return JSONObject().apply {
            put("mode", liveRoute.mode)
            if (liveRoute.hops != null) put("hops", liveRoute.hops) else put("hops", JSONObject.NULL)
            put("manual", liveRoute.manual)
            put("healthy", liveRoute.healthy)
            put("floodCooldownRemainingMs", liveRoute.floodCooldownRemainingMs)
            put("queuedCount", liveRoute.queuedCount)
            put("airtimeWaitMs", liveRoute.airtimeWaitMs)
            put("channelBusy", liveRoute.channelBusy)
        }
    }
    if (contact == null) return null
    val isFlood = contact.outPathLen == 0xFF
    val hops = if (isFlood) null else (contact.outPathLen and 0x3F)
    return JSONObject().apply {
        put("mode", if (isFlood) "flood" else "direct")
        if (hops != null) put("hops", hops) else put("hops", JSONObject.NULL)
        put("manual", false)
        put("healthy", !isFlood && (hops ?: 0) <= 3)
        put("floodCooldownRemainingMs", 0)
        put("queuedCount", 0)
        put("airtimeWaitMs", 0)
        put("channelBusy", false)
    }
}

private fun contactRouteLabel(contact: ContactRecord, lang: String): String {
    if (contact.outPathLen == 0xFF) return OmmeshI18n.t("tools.routeWords.none", lang = lang)
    val hops = contact.outPathLen and 0x3F
    return if (hops == 0) {
        OmmeshI18n.t("tools.routeWords.direct", lang = lang)
    } else {
        OmmeshI18n.t("tools.viaRelays", count = hops, lang = lang)
    }
}

private fun buildPeerJson(
    prefix: String,
    contact: ContactRecord?,
    liveRoute: PeerDataRouteStatus? = null
): JSONObject = JSONObject().apply {
    val cleanPrefix = prefix.lowercase(Locale.US).take(12)
    put("keyPrefix", cleanPrefix)
    put("name", contact?.name?.ifBlank { cleanPrefix.take(8) } ?: cleanPrefix.take(8))
    put("supportsPeerData", JSONObject.NULL)
    contactRouteJson(contact, liveRoute)?.let { put("route", it) }
}

private fun buildGrantedPeersJson(
    context: android.content.Context,
    appSlug: String,
    snapshot: SessionSnapshot,
    routeLookup: (String) -> PeerDataRouteStatus? = { null }
): JSONArray {
    val arr = JSONArray()
    val grants = MiniAppsStore.grantedPeers(context, appSlug)
    for (prefix in grants) {
        val found = snapshot.contacts.find { it.publicKey.lowercase(Locale.US).startsWith(prefix) }
        arr.put(buildPeerJson(prefix, found, routeLookup(prefix)))
    }
    return arr
}

private fun buildRadioJson(snapshot: SessionSnapshot): JSONObject {
    val connected = snapshot.status == SessionStatus.READY
    val supportsPeerData = connected && (snapshot.mcrs?.supportsPeerData == true)
    return JSONObject().apply {
        put("connected", connected)
        put("maxPayloadBytes", 150)
        put("maxFloodPayloadBytes", 64)
        put("supportsPeerData", supportsPeerData)
        snapshot.selfInfo?.let { self ->
            put("sf", self.spreadingFactor)
            put("bwHz", self.bandwidthHz)
            put("cr", self.codingRate)
        }
    }
}

private fun buildSelfJson(snapshot: SessionSnapshot): Any {
    val self = snapshot.selfInfo ?: return JSONObject.NULL
    return JSONObject().apply {
        put("keyPrefix", self.publicKey.take(12).lowercase(Locale.US))
        put("name", self.name)
    }
}

/**
 * Isolated offline WebView host for an installed `.omapp` mini-app:
 * blocks all external network requests (`connect-src 'none'`), injects exact Ommesh theme CSS
 * variables + LCD scanline grid + `data-appearance` / `data-look` attributes, exposes the full
 * `window.ommesh` SDK bridge (radio-scoped 1 MiB KV storage with `"storage"` check, native contact
 * picker `peers.pick()` with `"peerData"` check, granted peers, host-side `RateLimiter` & grant
 * enforcement on `transport.send`/`routeStatus`, live `viewport`/`ui.onViewportChange`,
 * `ui.setActivities`, `ui.onOpenActivity`, and `ui.notify` -> `MessageNotifier.notifyMiniApp`),
 * plus App Info dialog, per-app notification bell cycle, and uninstall confirmation dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MiniAppHostScreen(
    pkg: MiniAppPackage,
    snapshot: SessionSnapshot = SessionSnapshot(),
    textScale: Float = 1f,
    peerDataPackets: Flow<PeerDataPacket> = emptyFlow(),
    peerDataDeliveries: Flow<PeerDataDelivery> = emptyFlow(),
    onSendPeerData: (String, Int, ByteArray, PeerDataSendOptions, (Result<PeerDataSendOutcome>) -> Unit) -> Unit = { _, _, _, _, cb ->
        cb(Result.failure(IllegalStateException("peerData unavailable")))
    },
    onCancelPeerData: (String, Int, String?) -> Unit = { _, _, _ -> },
    onPeerDataRouteStatus: (String) -> PeerDataRouteStatus? = { null },
    onUninstall: () -> Unit,
    onBack: () -> Unit,
    radioKey: String = "",
    initialActivityId: String? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val effectiveRadioKey = radioKey.ifBlank { snapshot.selfInfo?.publicKey?.lowercase(Locale.US).orEmpty() }
    val resolvedInitialActivityId = remember(pkg.id, initialActivityId) {
        initialActivityId ?: MiniAppsStore.consumePendingOpenActivity(pkg.id)
    }

    val appName = pkg.localizedName(lang)
    val appDesc = pkg.localizedDescription(lang)
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val canNotify = pkg.appId != 0 && "notifications" in pkg.permissions
    val effectiveNotice = if (canNotify) {
        appPrefs.effectiveAppNoticeLevel(pkg.appId.toString())
    } else {
        OmmeshAppPrefs.APP_LEVEL_OFF
    }

    val rateLimiter = remember(pkg.id, pkg.version) { RateLimiter(pkg.maxPacketsPerMin) }

    val latestSnapshot by rememberUpdatedState(snapshot)
    val latestRadioKey by rememberUpdatedState(effectiveRadioKey)
    val latestLang by rememberUpdatedState(lang)
    val latestOnSendPeerData by rememberUpdatedState(onSendPeerData)
    val latestOnCancelPeerData by rememberUpdatedState(onCancelPeerData)
    val latestOnRouteStatus by rememberUpdatedState(onPeerDataRouteStatus)
    val latestOnBack by rememberUpdatedState(onBack)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pendingPickReqId by remember { mutableStateOf<Int?>(null) }
    var pickerQuery by remember { mutableStateOf("") }
    var menuExpanded by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    var removeOpen by remember { mutableStateOf(false) }
    var noticeBanner by remember { mutableStateOf<String?>(null) }
    var containerSizePx by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(noticeBanner) {
        if (noticeBanner != null) {
            delay(2200)
            noticeBanner = null
        }
    }

    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val cutoutLeftPx = WindowInsets.displayCutout.getLeft(density, LayoutDirection.Ltr)
    val cutoutRightPx = WindowInsets.displayCutout.getRight(density, LayoutDirection.Ltr)
    val isMobile = config.screenWidthDp < 720
    val viewportState = remember(
        containerSizePx,
        imeBottomPx,
        navBottomPx,
        cutoutLeftPx,
        cutoutRightPx,
        isMobile,
        density.density,
        config.screenWidthDp,
        config.screenHeightDp
    ) {
        val d = density.density.coerceAtLeast(1f)
        val kbHeight = (imeBottomPx / d).roundToInt().coerceAtLeast(0)
        val kbOpen = kbHeight > 0
        val safeBottom = if (kbOpen) 0 else (navBottomPx / d).roundToInt().coerceAtLeast(0)
        val safeLeft = (cutoutLeftPx / d).roundToInt().coerceAtLeast(0)
        val safeRight = (cutoutRightPx / d).roundToInt().coerceAtLeast(0)
        val w = if (containerSizePx.width > 0) (containerSizePx.width / d).roundToInt() else config.screenWidthDp
        val h = if (containerSizePx.height > 0) (containerSizePx.height / d).roundToInt() else config.screenHeightDp
        MiniAppViewportState(
            width = w.coerceAtLeast(1),
            height = h.coerceAtLeast(1),
            safeBottom = safeBottom,
            safeLeft = safeLeft,
            safeRight = safeRight,
            keyboardHeight = kbHeight,
            keyboardOpen = kbOpen,
            mobile = isMobile
        )
    }

    val pageReady = remember(pkg.id, pkg.version, effectiveRadioKey, lang) {
        java.util.concurrent.atomic.AtomicBoolean(false)
    }

    DisposableEffect(pkg.id, pkg.version, effectiveRadioKey, lang) {
        onDispose {
            pageReady.set(false)
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.removeJavascriptInterface("OmmeshNative")
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    fun evalJs(script: String, expectedRadio: String? = null) {
        mainHandler.post {
            if (expectedRadio == null || latestRadioKey == expectedRadio) webViewRef?.evaluateJavascript(script, null)
        }
    }

    fun deliverPacketToWebView(pkt: PeerDataPacket, peerName: String) {
        val prefix = pkt.senderPrefix.lowercase(Locale.US).take(12)
        MiniAppsStore.grantPeer(context, pkg.id, prefix)
        val obj = JSONObject().apply {
            put("peerPrefix", prefix)
            put("peerName", peerName)
            put("payloadB64", Base64.encodeToString(pkt.payload, Base64.NO_WRAP))
            put("timestamp", pkt.timestamp)
            put("snr", pkt.snr)
            if (pkt.hops != null) put("hops", pkt.hops) else put("hops", JSONObject.NULL)
        }
        val pktJson = jsSafeJson(obj.toString())
        mainHandler.post {
            if (latestRadioKey != pkt.radioKey) return@post
            val wv = webViewRef ?: return@post
            val peersJson = jsSafeJson(
                buildGrantedPeersJson(context, pkg.id, latestSnapshot, latestOnRouteStatus).toString()
            )
            wv.evaluateJavascript("window.__ommeshHost && window.__ommeshHost.setPeers($peersJson);", null)
            wv.evaluateJavascript("window.__ommeshHost && window.__ommeshHost.onPacket($pktJson);", null)
        }
    }

    fun deliverUpdateToWebView(upd: PeerDataDelivery) {
        val obj = JSONObject().apply {
            put("packetId", upd.packetId)
            put("peerPrefix", upd.peerPrefix.lowercase(Locale.US).take(12))
            put("status", upd.status)
            put("attempt", upd.attempt)
            upd.flood?.let { put("flood", it) }
            upd.rttMs?.let { put("rttMs", it) }
            upd.retryAfterMs?.let { put("retryAfterMs", it) }
            upd.reason?.let { put("reason", it) }
            upd.error?.let { put("error", it) }
        }
        evalJs("window.__ommeshHost && window.__ommeshHost.onDelivery(${jsSafeJson(obj.toString())});")
    }

    // Register as active foreground mini-app so MiniAppBackgroundRuntime holds off competing
    // background workers while loading and drains queued + live packets once onPageFinished runs.
    val foregroundHost = remember(pkg.id, pkg.appId, pkg.version, effectiveRadioKey, lang) {
        object : ForegroundMiniAppHost {
            override val radioKey = effectiveRadioKey
            override val appSlug: String = pkg.id
            override val appId: Int = pkg.appId
            override val isReady: Boolean get() = pageReady.get() && webViewRef != null
            override fun onIncomingPacket(packet: PeerDataPacket, peerName: String) {
                deliverPacketToWebView(packet, peerName)
            }

            override fun onDeliveryUpdate(delivery: PeerDataDelivery) {
                deliverUpdateToWebView(delivery)
            }
        }
    }
    DisposableEffect(foregroundHost) {
        val unregister = MiniAppBackgroundRuntime.registerActiveHost(foregroundHost)
        onDispose { unregister() }
    }

    fun finishPick(contact: ContactRecord?) {
        val reqId = pendingPickReqId ?: return
        pendingPickReqId = null
        if (contact == null) {
            evalJs("window.__ommeshHost && window.__ommeshHost.resolvePick($reqId, null);")
            return
        }
        val prefix = contact.publicKey.take(12).lowercase(Locale.US)
        MiniAppsStore.grantPeer(context, pkg.id, prefix)
        val peerJson = jsSafeJson(buildPeerJson(prefix, contact, latestOnRouteStatus(prefix)).toString())
        val peersJson = jsSafeJson(
            buildGrantedPeersJson(context, pkg.id, latestSnapshot, latestOnRouteStatus).toString()
        )
        evalJs(
            "window.__ommeshHost && (window.__ommeshHost.setPeers($peersJson), window.__ommeshHost.resolvePick($reqId, $peerJson));"
        )
    }

    // Live theme sync without reloading the mini-app
    LaunchedEffect(c.id, c.isDark, textScale, webViewRef) {
        if (webViewRef != null) {
            val themeJson = jsSafeJson(miniAppThemeJson(c, textScale).toString())
            evalJs("window.__ommeshHost && window.__ommeshHost.setTheme($themeJson);")
        }
    }

    // Live viewport + IME keyboard sync without reloading the mini-app
    LaunchedEffect(viewportState, webViewRef) {
        if (webViewRef != null) {
            val vpJson = jsSafeJson(viewportState.toJson().toString())
            evalJs("window.__ommeshHost && window.__ommeshHost.setViewport($vpJson);")
        }
    }

    // Forward subsequent initialActivityId updates into an already-mounted WebView
    var lastForwardedAct by remember(pkg.id) { mutableStateOf(resolvedInitialActivityId) }
    LaunchedEffect(initialActivityId, webViewRef) {
        if (webViewRef != null && !initialActivityId.isNullOrBlank() && initialActivityId != lastForwardedAct) {
            lastForwardedAct = initialActivityId
            evalJs("window.__ommeshHost && window.__ommeshHost.openActivity(${JSONObject.quote(initialActivityId)});")
        }
    }

    // Live radio/self/peers route sync without reloading the mini-app
    LaunchedEffect(snapshot.status, snapshot.mcrs, snapshot.selfInfo, snapshot.contacts, webViewRef) {
        if (webViewRef != null) {
            val radioJson = jsSafeJson(buildRadioJson(snapshot).toString())
            val selfJson = jsSafeJson(buildSelfJson(snapshot).toString())
            val peersJson = jsSafeJson(
                buildGrantedPeersJson(context, pkg.id, snapshot, latestOnRouteStatus).toString()
            )
            evalJs(
                "window.__ommeshHost && window.__ommeshHost.syncState($selfJson, $radioJson, $peersJson);"
            )
        }
    }

    // The process-owned receiver is the sole packet consumer, including across screen rotation.
    val selfKeyForLoad = effectiveRadioKey
    val sandboxHtml = remember(pkg.id, pkg.version, pkg.html, selfKeyForLoad, lang) {
        val baseStyle = """
            ${buildThemeCssVars(c, textScale, viewportState)}
            * { box-sizing: border-box; }
            html, body {
              margin: 0;
              padding: 0;
              width: 100%;
              height: 100%;
              background: var(--bg);
              color: var(--text);
              font-family: var(--font-ui, "IBM Plex Sans", ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif);
              font-size: calc(14px * var(--text-scale, 1));
              -webkit-font-smoothing: antialiased;
              -webkit-tap-highlight-color: transparent;
              overscroll-behavior: contain;
            }
            :root[data-look] *,
            :root[data-look] *::before,
            :root[data-look] *::after {
              border-radius: 0 !important;
            }
            :root[data-look="lcd"] {
              --font-ui: ui-monospace, "Cascadia Mono", Consolas, monospace;
            }
            :root[data-look="lcd"] body::after {
              content: "";
              position: fixed;
              inset: 0;
              z-index: 2147483647;
              pointer-events: none;
              background:
                linear-gradient(var(--lcd-grid, rgba(29, 38, 16, 0.05)) 1px, transparent 1px) 0 0 / 3px 3px,
                linear-gradient(90deg, var(--lcd-grid, rgba(29, 38, 16, 0.05)) 1px, transparent 1px) 0 0 / 3px 3px;
            }
            :root[data-look="classic"] {
              --font-ui: Tahoma, Verdana, "Segoe UI", sans-serif;
            }
        """.trimIndent()
        val csp = "default-src 'none'; script-src 'unsafe-inline' blob:; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; connect-src 'none'; form-action 'none'; frame-src 'none';"
        val initialCtxJson = jsSafeJson(
            JSONObject().apply {
                put("appId", pkg.appId)
                put("self", buildSelfJson(snapshot))
                put("locale", if (lang.lowercase(Locale.US).startsWith("ru")) "ru" else "en")
                put("theme", miniAppThemeJson(c, textScale))
                put("viewport", viewportState.toJson())
                put("radio", buildRadioJson(snapshot))
                if (resolvedInitialActivityId != null) {
                    put("initialActivityId", resolvedInitialActivityId)
                } else {
                    put("initialActivityId", JSONObject.NULL)
                }
                put("grantedPeers", buildGrantedPeersJson(context, pkg.id, snapshot, latestOnRouteStatus))
            }.toString()
        )
        val sdkShim = """
            <script>
            (function(){
              var ctx = $initialCtxJson;
              if (!ctx.viewport.width) ctx.viewport.width = window.innerWidth || 360;
              if (!ctx.viewport.height) ctx.viewport.height = window.innerHeight || 640;

              var nextReqId = 1;
              var pendingPicks = {};
              var pendingSends = {};
              var earlyDeliveries = new Map();
              var onPkt = new Set(), onDel = new Set(), onTheme = new Set(), onVp = new Set(), onAct = new Set(), onPeers = new Set();
              var pktQueue = [], delQueue = [], actQueue = null;

              function emitDelivery(upd) {
                if (onDel.size === 0) {
                  delQueue.push(upd);
                  if (delQueue.length > 64) delQueue.shift();
                } else {
                  onDel.forEach(function(fn){ try { fn(upd); } catch(e){} });
                }
              }

              function releaseSend(id, result) {
                var p = pendingSends[id];
                delete pendingSends[id];
                earlyDeliveries.forEach(function(batch, packetId) {
                  if (!batch.sends.delete(p)) return;
                  if (!batch.sends.size || (result && result.packetId === packetId)) batch.flush();
                });
              }

              var NON_TEXT_INPUTS = { button: 1, submit: 1, reset: 1, checkbox: 1, radio: 1, range: 1, file: 1, hidden: 1, image: 1, color: 1 };
              function isEditable(el) {
                if (!el || el.nodeType !== 1) return false;
                if (el.isContentEditable) return true;
                var tag = el.tagName;
                if (tag === "TEXTAREA" || tag === "SELECT") return true;
                if (tag === "INPUT") return !NON_TEXT_INPUTS[String(el.type || "text").toLowerCase()];
                return false;
              }
              function scrollFieldIntoView() {
                var el = document.activeElement;
                if (!isEditable(el)) return;
                try { el.scrollIntoView({ block: "nearest", inline: "nearest" }); } catch (e) { try { el.scrollIntoView(); } catch (e2) {} }
              }

              function hexToGridRgba(hex) {
                if (typeof hex !== "string") return null;
                var m = /^#([0-9a-f]{6})$/i.exec(hex.trim());
                if (!m) return null;
                var n = parseInt(m[1], 16);
                return "rgba(" + ((n >> 16) & 255) + ", " + ((n >> 8) & 255) + ", " + (n & 255) + ", 0.05)";
              }

              function applyTheme(theme) {
                if (!theme) return;
                var root = document.documentElement;
                root.dataset.appearance = theme.appearance || "dark";
                if (theme.look) root.dataset.look = theme.look;
                else delete root.dataset.look;
                root.style.colorScheme = theme.appearance || "dark";
                root.style.setProperty("--text-scale", String(theme.textScale || 1));
                if (theme.tokens) {
                  for (var k in theme.tokens) {
                    if (Object.prototype.hasOwnProperty.call(theme.tokens, k)) {
                      var cssName = "--" + k.replace(/[A-Z]/g, function (m) { return "-" + m.toLowerCase(); });
                      root.style.setProperty(cssName, theme.tokens[k]);
                    }
                  }
                  var grid = hexToGridRgba(theme.tokens.text);
                  if (grid) root.style.setProperty("--lcd-grid", grid);
                }
              }

              function applyViewport(vp) {
                if (!vp) return;
                var root = document.documentElement;
                root.style.setProperty("--safe-bottom", Math.max(0, Math.round(vp.safeBottom || 0)) + "px");
                root.style.setProperty("--safe-left", Math.max(0, Math.round(vp.safeLeft || 0)) + "px");
                root.style.setProperty("--safe-right", Math.max(0, Math.round(vp.safeRight || 0)) + "px");
                root.style.setProperty("--keyboard-height", Math.max(0, Math.round(vp.keyboardHeight || 0)) + "px");
                root.dataset.keyboard = vp.keyboardOpen ? "open" : "closed";
                root.dataset.mobile = vp.mobile ? "1" : "0";
              }

              function bytesToB64(arr) {
                var u8 = arr instanceof Uint8Array ? arr : new Uint8Array(arr);
                var s = "";
                for (var i = 0; i < u8.length; i++) s += String.fromCharCode(u8[i]);
                return btoa(s);
              }

              function b64ToBytes(b64) {
                var bin = atob(b64 || "");
                var out = new Uint8Array(bin.length);
                for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
                return out;
              }

              applyTheme(ctx.theme);
              applyViewport(ctx.viewport);

              window.__ommeshHost = {
                setTheme: function(theme) {
                  ctx = Object.assign({}, ctx, { theme: theme });
                  applyTheme(theme);
                  onTheme.forEach(function(fn){ try { fn(theme); } catch(e){} });
                },
                setViewport: function(vp) {
                  if (!vp) return;
                  ctx = Object.assign({}, ctx, { viewport: vp });
                  applyViewport(vp);
                  if (vp.keyboardOpen) {
                    requestAnimationFrame(scrollFieldIntoView);
                    setTimeout(scrollFieldIntoView, 280);
                  }
                  onVp.forEach(function(fn){ try { fn(vp); } catch(e){} });
                },
                openActivity: function(activityId) {
                  if (!activityId) return;
                  if (onAct.size === 0) {
                    actQueue = String(activityId);
                  } else {
                    onAct.forEach(function(fn){ try { fn(String(activityId)); } catch(e){} });
                  }
                },
                syncState: function(selfInfo, radioInfo, peers) {
                  ctx = Object.assign({}, ctx, { self: selfInfo, radio: radioInfo, grantedPeers: peers || [] });
                  onPeers.forEach(function(fn){ try { fn(ctx.grantedPeers); } catch(e){} });
                },
                setPeers: function(peers) {
                  ctx = Object.assign({}, ctx, { grantedPeers: peers || [] });
                  onPeers.forEach(function(fn){ try { fn(ctx.grantedPeers); } catch(e){} });
                },
                resolvePick: function(reqId, peer) {
                  var p = pendingPicks[reqId];
                  if (p) {
                    delete pendingPicks[reqId];
                    p.resolve(peer || null);
                  }
                },
                rejectPick: function(reqId, errMsg) {
                  var p = pendingPicks[reqId];
                  if (p) {
                    delete pendingPicks[reqId];
                    p.reject(new Error(errMsg || "permission denied"));
                  }
                },
                resolveSend: function(reqId, result, errMsg) {
                  var p = pendingSends[reqId];
                  if (!p || p.done) return;
                  p.done = true;
                  if (errMsg) {
                    p.reject(new Error(errMsg));
                    releaseSend(reqId);
                  } else {
                    p.resolve(result);
                    // Let the caller of await send() register its packetId before dispatch.
                    setTimeout(function(){ releaseSend(reqId, result); }, 0);
                  }
                },
                onPacket: function(raw) {
                  if (!raw) return;
                  var pkt = {
                    peerPrefix: raw.peerPrefix,
                    peerName: raw.peerName,
                    payload: b64ToBytes(raw.payloadB64),
                    timestamp: raw.timestamp,
                    snr: raw.snr,
                    hops: raw.hops
                  };
                  if (onPkt.size === 0) {
                    pktQueue.push(pkt);
                    if (pktQueue.length > 64) pktQueue.shift();
                  } else {
                    onPkt.forEach(function(fn){ try { fn(pkt); } catch(e){} });
                  }
                },
                onDelivery: function(upd) {
                  if (!upd) return;
                  var batch = earlyDeliveries.get(upd.packetId);
                  if (!batch && upd.status === "deferred" && !upd.attempt) {
                    // The native session can publish the first deferral before resolveSend.
                    var sends = Object.values(pendingSends).filter(function(p){ return p.peer === upd.peerPrefix; });
                    if (sends.length) {
                      batch = { sends: new Set(sends), events: [] };
                      earlyDeliveries.set(upd.packetId, batch);
                      batch.flush = function(){
                        clearTimeout(batch.timer);
                        earlyDeliveries.delete(upd.packetId);
                        batch.events.forEach(emitDelivery);
                      };
                      // Bound only the status buffer if the native callback never arrives.
                      batch.timer = setTimeout(batch.flush, 1000);
                    }
                  }
                  if (batch) batch.events.push(upd); else emitDelivery(upd);
                }
              };

              var api = {
                get context(){ return ctx; },
                peers: {
                  list: function(){
                    try {
                      var raw = window.OmmeshNative ? window.OmmeshNative.listPeers() : "[]";
                      var list = JSON.parse(raw || "[]");
                      ctx = Object.assign({}, ctx, { grantedPeers: list });
                      return Promise.resolve(list);
                    } catch(e){ return Promise.resolve([]); }
                  },
                  pick: function(options){
                    return new Promise(function(resolve, reject){
                      if (!window.OmmeshNative) { resolve(null); return; }
                      var id = nextReqId++;
                      pendingPicks[id] = { resolve: resolve, reject: reject };
                      try {
                        window.OmmeshNative.pickPeer(id, JSON.stringify(options || {}));
                      } catch(e) {
                        delete pendingPicks[id];
                        reject(e);
                      }
                    });
                  },
                  onChange: function(fn){ onPeers.add(fn); return function(){ onPeers.delete(fn); }; }
                },
                transport: {
                  send: function(peerPrefix, payload, options){
                    return new Promise(function(resolve, reject){
                      if (!window.OmmeshNative) { reject(new Error("peerData unavailable")); return; }
                      var id = nextReqId++;
                      pendingSends[id] = { resolve: resolve, reject: reject };
                      try {
                        var b64 = bytesToB64(payload);
                        var peer = String(peerPrefix || "");
                        pendingSends[id].peer = peer.trim().toLowerCase().slice(0, 12);
                        window.OmmeshNative.sendPeerData(id, peer, b64, JSON.stringify(options || {}));
                      } catch(e) {
                        releaseSend(id);
                        reject(e);
                      }
                    });
                  },
                  routeStatus: function(peerPrefix){
                    try {
                      var raw = window.OmmeshNative ? window.OmmeshNative.routeStatus(String(peerPrefix || "")) : "";
                      if (!raw) return Promise.resolve(null);
                      var parsed = JSON.parse(raw);
                      if (parsed && parsed.error) return Promise.reject(new Error(parsed.error));
                      return Promise.resolve(parsed ? parsed.route : null);
                    } catch(e){ return Promise.reject(e); }
                  },
                  cancel: function(peerPrefix, replaceKey){
                    try {
                      if (window.OmmeshNative) window.OmmeshNative.cancelPeerData(String(peerPrefix || ""), replaceKey ? String(replaceKey) : "");
                    } catch(e){}
                    return Promise.resolve();
                  },
                  onPacket: function(fn){
                    onPkt.add(fn);
                    if (pktQueue.length) {
                      var queued = pktQueue.splice(0, pktQueue.length);
                      Promise.resolve().then(function(){ queued.forEach(function(p){ if (onPkt.has(fn)) fn(p); }); });
                    }
                    return function(){ onPkt.delete(fn); };
                  },
                  onDelivery: function(fn){
                    onDel.add(fn);
                    if (delQueue.length) {
                      var queued = delQueue.splice(0, delQueue.length);
                      Promise.resolve().then(function(){ queued.forEach(function(u){ if (onDel.has(fn)) fn(u); }); });
                    }
                    return function(){ onDel.delete(fn); };
                  }
                },
                storage: {
                  get: function(k){
                    try {
                      if (!window.OmmeshNative) return Promise.resolve(null);
                      var raw = window.OmmeshNative.kvGet(String(k));
                      var res = JSON.parse(raw || "{}");
                      if (res.error) return Promise.reject(new Error(res.error));
                      return Promise.resolve(res.value ? JSON.parse(res.value) : null);
                    } catch(e){ return Promise.reject(e); }
                  },
                  set: function(k, v){
                    try {
                      if (!window.OmmeshNative) return Promise.resolve();
                      var err = window.OmmeshNative.kvSet(String(k), JSON.stringify(v));
                      if (err) return Promise.reject(new Error(err));
                      return Promise.resolve();
                    } catch(e){ return Promise.reject(e); }
                  },
                  delete: function(k){
                    try {
                      if (!window.OmmeshNative) return Promise.resolve();
                      var err = window.OmmeshNative.kvDelete(String(k));
                      if (err) return Promise.reject(new Error(err));
                      return Promise.resolve();
                    } catch(e){ return Promise.reject(e); }
                  },
                  list: function(){
                    try {
                      if (!window.OmmeshNative) return Promise.resolve([]);
                      var raw = window.OmmeshNative.kvList();
                      var res = JSON.parse(raw || "{}");
                      if (res.error) return Promise.reject(new Error(res.error));
                      return Promise.resolve(res.keys || []);
                    } catch(e){ return Promise.reject(e); }
                  }
                },
                ui: {
                  setActivities: function(activities){
                    try {
                      if (window.OmmeshNative) window.OmmeshNative.setActivities(JSON.stringify(Array.isArray(activities) ? activities : []));
                      return Promise.resolve();
                    } catch(e){ return Promise.reject(e); }
                  },
                  notify: function(options){
                    try {
                      if (!window.OmmeshNative) return Promise.resolve();
                      var err = window.OmmeshNative.notify(JSON.stringify(options || {}));
                      if (err) return Promise.reject(new Error(err));
                      return Promise.resolve();
                    } catch(e){ return Promise.reject(e); }
                  },
                  onThemeChange: function(fn){ onTheme.add(fn); return function(){ onTheme.delete(fn); }; },
                  onViewportChange: function(fn){ onVp.add(fn); return function(){ onVp.delete(fn); }; },
                  onOpenActivity: function(fn){
                    onAct.add(fn);
                    if (actQueue !== null) {
                      var actId = actQueue;
                      actQueue = null;
                      Promise.resolve().then(function(){ if (onAct.has(fn)) fn(actId); });
                    }
                    return function(){ onAct.delete(fn); };
                  },
                  close: function(){ try { if (window.OmmeshNative) window.OmmeshNative.close(); } catch(e){} }
                }
              };
              window.ommesh = api;
              window.ommeshReady = Promise.resolve(api);
            })();
            </script>
        """.trimIndent()
        val inject = "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,viewport-fit=cover,interactive-widget=resizes-content\"><meta http-equiv=\"Content-Security-Policy\" content=\"$csp\"><style>$baseStyle</style>$sdkShim"
        val headMatch = Regex("<head([^>]*)>", RegexOption.IGNORE_CASE).find(pkg.html)
        if (headMatch != null) {
            pkg.html.substring(0, headMatch.range.last + 1) + inject + pkg.html.substring(headMatch.range.last + 1)
        } else {
            val lookAttr = miniAppLook(c)?.let { " data-look=\"$it\"" }.orEmpty()
            val mobVal = if (viewportState.mobile) "1" else "0"
            "<!doctype html><html data-appearance=\"${if (c.isDark) "dark" else "light"}\"$lookAttr data-mobile=\"$mobVal\" data-keyboard=\"closed\"><head>$inject</head><body>${pkg.html}</body></html>"
        }
    }

    val isClassic = c.look == ThemeLook.CLASSIC
    val headIconTint = if (isClassic) c.accentContrast else c.textMuted

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        OmmeshScreenHead(
            title = appName,
            onBack = onBack,
            leading = {
                MiniAppAvatar(appId = pkg.id, iconSvg = pkg.iconSvg, size = 28.dp)
            },
            actions = {
                if (canNotify) {
                    OmmeshIconButton(
                        onClick = {
                            val next = when (effectiveNotice) {
                                OmmeshAppPrefs.APP_LEVEL_ALL -> OmmeshAppPrefs.APP_LEVEL_SILENT
                                OmmeshAppPrefs.APP_LEVEL_SILENT -> OmmeshAppPrefs.APP_LEVEL_OFF
                                else -> OmmeshAppPrefs.APP_LEVEL_ALL
                            }
                            AppSettingsStore.setPerAppNoticeLevel(pkg.appId.toString(), next)
                            val key = when (next) {
                                OmmeshAppPrefs.APP_LEVEL_ALL -> "apps.noticeLevel.toastAll"
                                OmmeshAppPrefs.APP_LEVEL_SILENT -> "apps.noticeLevel.toastSilent"
                                else -> "apps.noticeLevel.toastOff"
                            }
                            noticeBanner = OmmeshI18n.t(key, "name" to appName, lang = lang)
                        }
                    ) {
                        val bellIcon = if (effectiveNotice == OmmeshAppPrefs.APP_LEVEL_OFF) {
                            OmmeshIcons.BellOff
                        } else {
                            OmmeshIcons.Bell
                        }
                        val bellTint = when {
                            isClassic -> c.accentContrast
                            effectiveNotice == OmmeshAppPrefs.APP_LEVEL_ALL -> c.textMuted
                            else -> c.textFaint
                        }
                        val descKey = when (effectiveNotice) {
                            OmmeshAppPrefs.APP_LEVEL_ALL -> "apps.noticeLevel.all"
                            OmmeshAppPrefs.APP_LEVEL_SILENT -> "apps.noticeLevel.silent"
                            else -> "apps.noticeLevel.off"
                        }
                        OmmeshIcon(
                            imageVector = bellIcon,
                            tint = bellTint,
                            size = 18.dp,
                            contentDescription = i18n(descKey)
                        )
                    }
                }
                Box {
                    OmmeshIconButton(onClick = { menuExpanded = true }) {
                        OmmeshIcon(
                            imageVector = OmmeshIcons.More,
                            tint = headIconTint,
                            size = 18.dp,
                            contentDescription = i18n("apps.infoTitle")
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = c.elevated
                    ) {
                        DropdownMenuItem(
                            text = { Text(i18n("apps.infoTitle"), color = c.text, fontSize = 14.sp) },
                            leadingIcon = { OmmeshIcon(OmmeshIcons.Info, tint = c.textMuted, size = 16.dp) },
                            onClick = {
                                menuExpanded = false
                                infoOpen = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(i18n("apps.uninstall"), color = c.danger, fontSize = 14.sp) },
                            leadingIcon = { OmmeshIcon(OmmeshIcons.Trash, tint = c.danger, size = 16.dp) },
                            onClick = {
                                menuExpanded = false
                                removeOpen = true
                            }
                        )
                    }
                }
            }
        )

        noticeBanner?.let { msg ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.panel)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = msg,
                    color = c.textMuted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HorizontalDivider(color = c.border)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .navigationBarsPadding()
                .onSizeChanged { containerSizePx = it }
        ) {
            key(pkg.id, pkg.version, selfKeyForLoad, lang) {
                AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        setBackgroundColor(c.bg.toArgb())
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun kvGet(key: String): String {
                                    return runCatching {
                                        val v = MiniAppsStore.kvGet(
                                            context = ctx,
                                            appId = pkg.id,
                                            key = key,
                                            radioKey = latestRadioKey,
                                            permissions = pkg.permissions
                                        )
                                        JSONObject().apply {
                                            put("value", v ?: "")
                                        }.toString()
                                    }.getOrElse { err ->
                                        JSONObject().put("error", err.message ?: "storage error").toString()
                                    }
                                }

                                @JavascriptInterface
                                fun kvSet(key: String, value: String): String {
                                    return runCatching {
                                        MiniAppsStore.kvSet(
                                            context = ctx,
                                            appId = pkg.id,
                                            key = key,
                                            value = value,
                                            radioKey = latestRadioKey,
                                            permissions = pkg.permissions
                                        )
                                        ""
                                    }.getOrElse { err ->
                                        err.message ?: "storage error"
                                    }
                                }

                                @JavascriptInterface
                                fun kvDelete(key: String): String {
                                    return runCatching {
                                        MiniAppsStore.kvDelete(
                                            context = ctx,
                                            appId = pkg.id,
                                            key = key,
                                            radioKey = latestRadioKey,
                                            permissions = pkg.permissions
                                        )
                                        ""
                                    }.getOrElse { err ->
                                        err.message ?: "storage error"
                                    }
                                }

                                @JavascriptInterface
                                fun kvList(): String {
                                    return runCatching {
                                        val arr = JSONArray()
                                        MiniAppsStore.kvList(
                                            context = ctx,
                                            appId = pkg.id,
                                            radioKey = latestRadioKey,
                                            permissions = pkg.permissions
                                        ).forEach { arr.put(it) }
                                        JSONObject().put("keys", arr).toString()
                                    }.getOrElse { err ->
                                        JSONObject().put("error", err.message ?: "storage error").toString()
                                    }
                                }

                                @JavascriptInterface
                                fun listPeers(): String =
                                    buildGrantedPeersJson(ctx, pkg.id, latestSnapshot, latestOnRouteStatus).toString()

                                @JavascriptInterface
                                fun cancelPeerData(peerPrefix: String, replaceKey: String) {
                                    mainHandler.post {
                                        if (!pkg.permissions.contains("peerData") || pkg.appId == 0) return@post
                                        val clean = peerPrefix.trim().lowercase(Locale.US).take(12)
                                        if (!MiniAppsStore.hasPeerGrant(ctx, pkg.id, clean)) return@post
                                        latestOnCancelPeerData(clean, pkg.appId, replaceKey.ifBlank { null })
                                    }
                                }

                                @JavascriptInterface
                                fun routeStatus(peerPrefix: String): String {
                                    if (!pkg.permissions.contains("peerData") || pkg.appId == 0) {
                                        return JSONObject().put("error", "permission denied: peerData").toString()
                                    }
                                    val clean = peerPrefix.trim().lowercase(Locale.US).take(12)
                                    if (!MiniAppsStore.hasPeerGrant(ctx, pkg.id, clean)) {
                                        return JSONObject()
                                            .put("error", "peer not granted to this mini-app; call peers.pick() first")
                                            .toString()
                                    }
                                    val live = latestOnRouteStatus(clean)
                                    val found = latestSnapshot.contacts.find {
                                        it.publicKey.lowercase(Locale.US).startsWith(clean)
                                    }
                                    val route = contactRouteJson(found, live)
                                    return JSONObject().put("route", route ?: JSONObject.NULL).toString()
                                }

                                @JavascriptInterface
                                fun pickPeer(reqId: Int, @Suppress("UNUSED_PARAMETER") optionsJson: String) {
                                    mainHandler.post {
                                        if (!pkg.permissions.contains("peerData")) {
                                            val err = JSONObject.quote("permission denied: peerData")
                                            evalJs("window.__ommeshHost && window.__ommeshHost.rejectPick($reqId, $err);")
                                            return@post
                                        }
                                        // Cancel any superseded pick request cleanly
                                        pendingPickReqId?.let { prev ->
                                            evalJs("window.__ommeshHost && window.__ommeshHost.resolvePick($prev, null);")
                                        }
                                        pickerQuery = ""
                                        pendingPickReqId = reqId
                                    }
                                }

                                @JavascriptInterface
                                fun sendPeerData(
                                    reqId: Int,
                                    peerPrefix: String,
                                    payloadB64: String,
                                    optionsJson: String
                                ) {
                                    mainHandler.post {
                                        if (!pkg.permissions.contains("peerData") || pkg.appId == 0) {
                                            val err = JSONObject.quote("permission denied: peerData")
                                            evalJs("window.__ommeshHost && window.__ommeshHost.resolveSend($reqId, null, $err);")
                                            return@post
                                        }
                                        val clean = peerPrefix.trim().lowercase(Locale.US).take(12)
                                        if (!MiniAppsStore.hasPeerGrant(ctx, pkg.id, clean)) {
                                            val err = JSONObject.quote("peer not granted to this mini-app; call peers.pick() first")
                                            evalJs("window.__ommeshHost && window.__ommeshHost.resolveSend($reqId, null, $err);")
                                            return@post
                                        }
                                        if (!rateLimiter.take()) {
                                            val err = JSONObject.quote("LoRa rate limit exceeded; slow down")
                                            evalJs("window.__ommeshHost && window.__ommeshHost.resolveSend($reqId, null, $err);")
                                            return@post
                                        }
                                        val bytes = runCatching { Base64.decode(payloadB64, Base64.DEFAULT) }
                                            .getOrElse {
                                                val err = JSONObject.quote("invalid payload")
                                                evalJs("window.__ommeshHost && window.__ommeshHost.resolveSend($reqId, null, $err);")
                                                return@post
                                            }
                                        val opts = runCatching { JSONObject(optionsJson.ifBlank { "{}" }) }
                                            .getOrElse { JSONObject() }
                                        val sendOptions = PeerDataSendOptions(
                                            retry = if (opts.has("retry") && !opts.isNull("retry")) {
                                                opts.optBoolean("retry", true)
                                            } else {
                                                true
                                            },
                                            maxAttempts = if (opts.has("maxAttempts") && !opts.isNull("maxAttempts")) {
                                                opts.optInt("maxAttempts").takeIf { it > 0 }
                                            } else {
                                                null
                                            },
                                            replaceKey = if (opts.has("replaceKey") && !opts.isNull("replaceKey")) {
                                                opts.optString("replaceKey").ifBlank { null }
                                            } else {
                                                null
                                            },
                                            directOnly = opts.optBoolean("directOnly", false)
                                        )
                                        latestOnSendPeerData(clean, pkg.appId, bytes, sendOptions) { res ->
                                            res.fold(
                                                onSuccess = { outcome ->
                                                    val resultJson = JSONObject().apply {
                                                        put("packetId", outcome.packetId)
                                                        put("flood", outcome.flood)
                                                        put("estTimeoutMs", outcome.estTimeoutMs)
                                                        put("queued", outcome.queued)
                                                        put("coalesced", outcome.coalesced)
                                                    }.toString()
                                                    evalJs(
                                                        "window.__ommeshHost && window.__ommeshHost.resolveSend($reqId, ${jsSafeJson(resultJson)}, null);"
                                                    )
                                                },
                                                onFailure = { e ->
                                                    val err = JSONObject.quote(e.message ?: "peerData unavailable")
                                                    evalJs(
                                                        "window.__ommeshHost && window.__ommeshHost.resolveSend($reqId, null, $err);"
                                                    )
                                                }
                                            )
                                        }
                                    }
                                }

                                @JavascriptInterface
                                fun setActivities(activitiesJson: String) {
                                    val list: List<MiniAppActivity> = MiniAppsStore.parseActivitiesJson(activitiesJson)
                                    MiniAppsStore.setActivities(
                                        context = ctx,
                                        appId = pkg.id,
                                        list = list,
                                        radioKey = latestRadioKey
                                    )
                                }

                                @JavascriptInterface
                                fun notify(optionsJson: String): String {
                                    if (!pkg.permissions.contains("notifications")) {
                                        return "permission denied: notifications"
                                    }
                                    val o = runCatching { JSONObject(optionsJson.ifBlank { "{}" }) }
                                        .getOrElse { return "invalid notification options" }
                                    val body = o.optString("body", "")
                                    if (body.isBlank()) return ""
                                    val tag = if (o.has("tag") && !o.isNull("tag")) o.optString("tag").ifBlank { null } else null
                                    val peerPrefix = if (o.has("peerPrefix") && !o.isNull("peerPrefix")) {
                                        o.optString("peerPrefix").trim().lowercase(Locale.US).take(12).ifBlank { null }
                                    } else null
                                    val customTitle = if (o.has("title") && !o.isNull("title")) {
                                        o.optString("title").ifBlank { null }
                                    } else null
                                    val localizedTitle = pkg.localizedName(latestLang)
                                    val title = customTitle ?: if (peerPrefix != null) {
                                        val ct = latestSnapshot.contacts.firstOrNull {
                                            it.publicKey.lowercase(Locale.US).startsWith(peerPrefix)
                                        }
                                        val peerName = ct?.name?.ifBlank { peerPrefix.take(8) } ?: peerPrefix.take(8)
                                        "$peerName • $localizedTitle"
                                    } else {
                                        localizedTitle
                                    }
                                    MessageNotifier.notifyMiniApp(
                                        context = ctx,
                                        appId = pkg.appId.toString(),
                                        activityId = tag,
                                        title = title,
                                        body = body
                                    )
                                    return ""
                                }

                                @JavascriptInterface
                                fun close() {
                                    mainHandler.post { latestOnBack() }
                                }
                            },
                            "OmmeshNative"
                        )
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val url = request?.url?.toString().orEmpty()
                                if (url.startsWith("https://miniapp.invalid/")) return null
                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (view === webViewRef && pageReady.compareAndSet(false, true)) {
                                    MiniAppBackgroundRuntime.notifyActiveHostReady(foregroundHost)
                                }
                            }
                        }
                        loadDataWithBaseURL("https://miniapp.invalid/", sandboxHtml, "text/html", "utf-8", null)
                    }
                },
                update = { view ->
                    webViewRef = view
                    view.setBackgroundColor(c.bg.toArgb())
                },
                modifier = Modifier.fillMaxSize()
            )
            }
        }
    }

    // Host-owned Contact Picker Bottom Sheet (`peers.pick()`)
    if (pendingPickReqId != null) {
        val chatContacts = remember(snapshot.contacts, pickerQuery) {
            val q = pickerQuery.trim().lowercase(Locale.US)
            snapshot.contacts
                .filter { it.type == 1 }
                .filter { ct ->
                    q.isEmpty() ||
                        ct.name.lowercase(Locale.US).contains(q) ||
                        ct.publicKey.lowercase(Locale.US).contains(q)
                }
                .sortedWith(
                    compareByDescending<ContactRecord> { (it.flags and 1) != 0 }
                        .thenByDescending { it.heardAtSecs }
                        .thenBy { it.name.ifBlank { it.publicKey }.lowercase(Locale.US) }
                )
        }
        val sheetShape = if (c.isSquareLook) RectangleShape else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        val searchShape = c.shape(10.dp)
        val listShape = c.shape(12.dp)
        ModalBottomSheet(
            onDismissRequest = { finishPick(null) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            shape = sheetShape,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(c.shape(999.dp))
                        .background(c.borderStrong)
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = i18n("apps.pickerTitle"),
                    color = c.text,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = i18n("apps.pickerHint", "app" to appName),
                    color = c.textMuted,
                    fontSize = 13.sp
                )
                // Search field
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(searchShape)
                        .background(c.panel)
                        .border(1.dp, c.border, searchShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OmmeshIcon(OmmeshIcons.Search, tint = c.textFaint, size = 16.dp)
                    Box(modifier = Modifier.weight(1f)) {
                        if (pickerQuery.isEmpty()) {
                            Text(i18n("apps.pickerSearch"), color = c.textFaint, fontSize = 14.sp)
                        }
                        BasicTextField(
                            value = pickerQuery,
                            onValueChange = { pickerQuery = it },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(color = c.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (pickerQuery.isNotEmpty()) {
                        OmmeshIconButton(onClick = { pickerQuery = "" }, size = 24.dp) {
                            OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
                        }
                    }
                }

                if (chatContacts.isEmpty()) {
                    Text(
                        text = if (pickerQuery.isNotBlank()) {
                            i18n("chats.newChat.nobodyNamed")
                        } else {
                            i18n("apps.pickerEmpty")
                        },
                        color = c.textMuted,
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(vertical = 18.dp, horizontal = 4.dp)
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .clip(listShape)
                            .background(c.panel)
                            .border(1.dp, c.border, listShape)
                            .verticalScroll(rememberScrollState())
                    ) {
                        chatContacts.forEachIndexed { idx, ct ->
                            if (idx > 0) HorizontalDivider(color = c.border, thickness = 1.dp)
                            val display = ct.name.ifBlank { ct.publicKey.take(12) }
                            val prefix = ct.publicKey.take(12).lowercase(Locale.US)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { finishPick(ct) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OmmeshAvatar(name = display, size = 36.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = display,
                                        color = c.text,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "${contactRouteLabel(ct, lang)} ·",
                                            color = c.textMuted,
                                            fontSize = 12.sp
                                        )
                                        Text(
                                            text = prefix,
                                            color = c.textMuted,
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace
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

    if (infoOpen) {
        MiniAppInfoDialog(
            pkg = pkg,
            appName = appName,
            appDescription = appDesc,
            onDismiss = { infoOpen = false }
        )
    }

    if (removeOpen) {
        MiniAppConfirmRemoveDialog(
            appName = appName,
            onDismiss = { removeOpen = false },
            onConfirm = {
                removeOpen = false
                onUninstall()
                onBack()
            }
        )
    }
}
