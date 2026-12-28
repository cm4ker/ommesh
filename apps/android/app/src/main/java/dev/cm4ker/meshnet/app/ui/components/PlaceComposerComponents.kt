package dev.cm4ker.meshnet.app.ui.components

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.attachments.AttachErrorCode
import dev.cm4ker.meshnet.app.attachments.AttachKind
import dev.cm4ker.meshnet.app.attachments.AttachmentsEngine
import dev.cm4ker.meshnet.app.attachments.PickedAttachment
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.LocateProblem
import dev.cm4ker.meshnet.app.location.PlaceDraft
import dev.cm4ker.meshnet.app.location.PlaceFormat
import dev.cm4ker.meshnet.app.location.PlaceSource
import dev.cm4ker.meshnet.app.location.ROUGH_M
import dev.cm4ker.meshnet.app.location.hasValidCoords
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.TelemetryRecord
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.TextFormat
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

private const val HOLD_MS = 480L
private const val EARTH_RADIUS_KM = 6371.0088

/**
 * Resolved radio GPS state matching `apps/web/src/lib/followPhone.ts#radioHasGps`
 * + `apps/web/src/lib/placeDraft.ts#radioPosition`.
 */
data class RadioGpsStatus(
    val hasGps: Boolean,
    val position: LatLon?
)

/**
 * Determines whether the radio has an active GPS receiver (`customVars["gps"] == "1"` or a valid
 * channel-1 LPP GPS telemetry reading) and returns its best known position (preferring live LPP
 * channel-1 GPS fix when GPS is on, else falling back to [SelfInfo]'s configured lat/lon).
 */
fun resolveRadioGpsPosition(
    selfInfo: SelfInfo?,
    customVars: Map<String, String>,
    selfTelemetry: TelemetryRecord?
): RadioGpsStatus {
    val lppGps = selfTelemetry?.readings?.firstOrNull { r ->
        r.type == "gps" && r.channel == 1 &&
            r.lat != null && r.lon != null && hasValidCoords(r.lat, r.lon)
    }
    val hasGps = customVars["gps"] == "1" || lppGps != null
    if (hasGps && lppGps != null && lppGps.lat != null && lppGps.lon != null) {
        return RadioGpsStatus(hasGps = true, position = LatLon(lppGps.lat, lppGps.lon))
    }
    val selfPos = if (selfInfo != null && hasValidCoords(selfInfo.lat, selfInfo.lon)) {
        LatLon(selfInfo.lat, selfInfo.lon)
    } else {
        null
    }
    return RadioGpsStatus(hasGps = hasGps, position = selfPos)
}

/** Great-circle Haversine distance in km (pure Kotlin, matching `geo.ts`). */
fun placeDistanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2.0).pow(2.0) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2.0).pow(2.0)
    val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
    return EARTH_RADIUS_KM * c
}

/** Initial great-circle bearing in degrees clockwise from north `[0, 360)`. */
fun placeBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val phi1 = Math.toRadians(lat1)
    val phi2 = Math.toRadians(lat2)
    val dLon = Math.toRadians(lon2 - lon1)
    val y = sin(dLon) * cos(phi2)
    val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
    return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
}

private val PLACE_SIDE_KEYS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

data class PlaceWords(
    val head: String,
    val side: String,
    val sub: String
)

private fun formatPlaceDistance(km: Double, lang: String): String = when {
    km < 1.0 -> OmmeshI18n.t("common.meters", "value" to (km * 1000.0).roundToInt(), lang = lang)
    km < 100.0 -> {
        val rounded = String.format(if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US, "%.1f", km)
        OmmeshI18n.t("common.kilometers", "value" to rounded, lang = lang)
    }
    else -> OmmeshI18n.t("common.kilometers", "value" to km.roundToInt(), lang = lang)
}

private fun formatRoundPlaceDistance(km: Double, lang: String): String = when {
    km < 1.0 -> OmmeshI18n.t("common.meters", "value" to (km * 1000.0).roundToInt(), lang = lang)
    km < 10.0 -> {
        val rounded = (km * 10.0).roundToInt() / 10.0
        val str = if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US, "%.1f", rounded)
        }
        OmmeshI18n.t("common.kilometers", "value" to str, lang = lang)
    }
    else -> OmmeshI18n.t("common.kilometers", "value" to km.roundToInt(), lang = lang)
}

/**
 * 1-to-1 port of `PlaceCard.tsx#placeWords`:
 * produces distance/near/yours headline, compass word, and accuracy/rough subtitle.
 */
fun formatPlaceWords(
    lat: Double,
    lon: Double,
    rough: Boolean,
    accuracyM: Double?,
    me: LatLon?,
    isOutgoing: Boolean,
    lang: String = OmmeshI18n.currentLang
): PlaceWords {
    val sub = when {
        rough -> OmmeshI18n.t(
            "chats.place.roughWithin",
            "distance" to formatRoundPlaceDistance((accuracyM ?: ROUGH_M.toDouble()) / 1000.0, lang),
            lang = lang
        )
        accuracyM != null && accuracyM > 20.0 -> OmmeshI18n.t(
            "chats.place.accuracy",
            "metres" to accuracyM.roundToInt(),
            lang = lang
        )
        else -> ""
    }
    if (me == null || !hasValidCoords(me.lat, me.lon)) {
        return PlaceWords(
            head = PlaceFormat.coordsText(lat, lon, rough),
            side = "",
            sub = sub
        )
    }
    val km = placeDistanceKm(me.lat, me.lon, lat, lon)
    val nearKm = max(accuracyM ?: 0.0, if (rough) 0.0 else 50.0) / 1000.0
    if (km <= nearKm) {
        return PlaceWords(
            head = OmmeshI18n.t(if (isOutgoing) "chats.place.yours" else "chats.place.near", lang = lang),
            side = "",
            sub = sub
        )
    }
    val deg = placeBearingDeg(me.lat, me.lon, lat, lon)
    val sideKey = PLACE_SIDE_KEYS[((deg + 22.5) / 45.0).toInt() % 8]
    val side = OmmeshI18n.t("chats.place.side.$sideKey", lang = lang)
    val prefix = if (rough) "≈ " else ""
    return PlaceWords(
        head = prefix + formatPlaceDistance(km, lang),
        side = side,
        sub = sub
    )
}

/** Localized phone geolocation error message matching `phonePosition.ts#locateText`. */
fun locateErrorMessage(problem: LocateProblem?, lang: String = OmmeshI18n.currentLang): String = when (problem) {
    LocateProblem.DENIED -> OmmeshI18n.t("radio.locate.denied", lang = lang)
    LocateProblem.OFF -> OmmeshI18n.t("radio.locate.off", lang = lang)
    LocateProblem.TIMEOUT -> OmmeshI18n.t("radio.locate.timeout", lang = lang)
    else -> OmmeshI18n.t("radio.position.none", lang = lang)
}

private val placeTimeFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.US)
}

/**
 * Exact 1-to-1 port of `.compose-send` + `.hold-ring` (`Composer.tsx` + `press.ts` + `places.css`).
 * Holding for 480ms fills a circular accent ring around the button, triggers haptic, and invokes [onHold].
 * Releasing before 480ms invokes [onTap].
 */
@Composable
fun HoldRingButton(
    onTap: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    background: Color = Color.Transparent,
    showHoldRing: Boolean = true,
    buttonSize: Dp = 36.dp,
    content: @Composable (holding: Boolean) -> Unit
) {
    val c = LocalOmmeshColors.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnHold by rememberUpdatedState(onHold)
    val latestShowRing by rememberUpdatedState(showHoldRing)
    var holding by remember { mutableStateOf(false) }
    val ringProgress = remember { Animatable(0f) }

    LaunchedEffect(holding) {
        if (holding) {
            ringProgress.snapTo(0f)
            ringProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = HOLD_MS.toInt(), easing = LinearEasing)
            )
        } else {
            ringProgress.snapTo(0f)
        }
    }

    Box(
        modifier = modifier
            .size(buttonSize)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val slopPx = 10.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    var firedHold = false
                    var cancelled = false
                    holding = true
                    val timerJob = scope.launch {
                        delay(HOLD_MS)
                        if (!cancelled) {
                            firedHold = true
                            holding = false
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestOnHold()
                        }
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                break
                            }
                            // Second finger or dragging off cancels the hold
                            if (event.changes.count { it.pressed } > 1 ||
                                hypot(change.position.x - startPos.x, change.position.y - startPos.y) > slopPx
                            ) {
                                cancelled = true
                                break
                            }
                        }
                    } finally {
                        timerJob.cancel()
                        holding = false
                    }
                    if (!firedHold && !cancelled) {
                        latestOnTap()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (holding && latestShowRing) {
            Canvas(modifier = Modifier.size(42.dp)) {
                val strokeW = 2.5.dp.toPx()
                val inset = strokeW / 2f
                drawArc(
                    color = c.accent,
                    startAngle = -90f,
                    sweepAngle = 360f * ringProgress.value,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokeW, size.height - strokeW),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(c.shape(999.dp))
                .background(background),
            contentAlignment = Alignment.Center
        ) {
            content(holding)
        }
    }
}

/* ---------- OSM Tile Snapshot + PlacePin + Rough Circle ---------- */

private fun DrawScope.drawPlacePin(cx: Float, tipY: Float, pinW: Float, pinH: Float, accent: Color, bg: Color) {
    // Matches SVG viewBox="-12 -31 24 31"
    val sx = pinW / 24f
    val sy = pinH / 31f
    val path = Path().apply {
        moveTo(cx, tipY)
        cubicTo(cx - 8f * sx, tipY - 10f * sy, cx - 12f * sx, tipY - 15f * sy, cx - 12f * sx, tipY - 21f * sy)
        cubicTo(cx - 12f * sx, tipY - 27.6f * sy, cx - 6.6f * sx, tipY - 31f * sy, cx, tipY - 31f * sy)
        cubicTo(cx + 6.6f * sx, tipY - 31f * sy, cx + 12f * sx, tipY - 27.6f * sy, cx + 12f * sx, tipY - 21f * sy)
        cubicTo(cx + 12f * sx, tipY - 15f * sy, cx + 8f * sx, tipY - 10f * sy, cx, tipY)
        close()
    }
    drawPath(path = path, color = accent, style = Fill)
    drawPath(path = path, color = bg, style = Stroke(width = 2f * sx))
    drawCircle(color = bg, radius = 4.2f * sx, center = Offset(cx, tipY - 21f * sy))
}

@Composable
fun PlaceThumbCanvas(
    place: PlaceDraft,
    height: Dp,
    phoneProblem: LocateProblem?,
    modifier: Modifier = Modifier,
    expectedWidth: Dp = 260.dp,
    forceRough: Boolean? = null,
    showCross: Boolean = true,
    me: LatLon? = null
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    var tileTick by remember { mutableIntStateOf(0) }
    val tilePaint = remember(c.isDark) { OsmTileCache.tilePaint(c.isDark) }

    if (!place.isReady()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(height)
                .background(c.panel),
            contentAlignment = Alignment.Center
        ) {
            if (phoneProblem != null) {
                Canvas(modifier = Modifier.size(20.dp, 26.dp).alpha(0.5f)) {
                    drawPlacePin(size.width / 2f, size.height, size.width, size.height, c.accent, c.bg)
                }
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(if (height > 60.dp) 22.dp else 16.dp),
                    strokeWidth = 2.dp,
                    color = c.textFaint
                )
            }
        }
        return
    }

    val rough = forceRough ?: place.sendsRough()
    val centre = remember(place.lat, place.lon, rough, showCross) {
        if (rough && showCross) PlaceFormat.roughPoint(place.lat, place.lon) else LatLon(place.lat, place.lon)
    }
    val heightPx = with(density) { height.toPx() }
    val zoom = remember(centre.lat, rough, height) {
        if (rough) {
            PlaceFormat.zoomToFit(centre.lat, ROUGH_M.toDouble(), (height.value * 0.4).toDouble())
        } else {
            if (height > 60.dp) 16 else 14
        }
    }
    // Step up 1 OSM zoom level at 128dp/tile on HiDPI screens (2x sharper linear resolution, 4x pixels!)
    val hiDpi = density.density >= 1.5f && zoom < 19
    val tileZoom = if (hiDpi) zoom + 1 else zoom
    val tilePx = (if (hiDpi) 128f else 256f) * density.density
    // Bake thumbnails at exact 2x HiDPI pixel scale (matches 256px OSM tiles at 128dp 1:1 -> 4.5x less GPU memory/bandwidth!)
    val bakeScale = if (hiDpi) 2f else density.density.coerceAtMost(2f)
    val bakeWidthPx = (expectedWidth.value * bakeScale).roundToInt().coerceAtLeast(1)
    val bakeHeightPx = (height.value * bakeScale).roundToInt().coerceAtLeast(1)
    val bakeTilePx = (if (hiDpi) 128f else 256f) * bakeScale

    val metresPerPx = remember(centre.lat, zoom) { PlaceFormat.tileMetresPerPixel(centre.lat, zoom) }
    val circleDp = (ROUGH_M / metresPerPx).toFloat()
    val dxDp = if (rough) (((place.lon - centre.lon) * 111_320.0 * cos(centre.lat * PI / 180.0)) / metresPerPx).toFloat() else 0f
    val dyDp = if (rough) ((-(place.lat - centre.lat) * 110_574.0) / metresPerPx).toFloat() else 0f
    val cxTile = remember(centre.lon, tileZoom) { OsmTileCache.lonToTileX(centre.lon, tileZoom.toDouble()) }
    val cyTile = remember(centre.lat, tileZoom) { OsmTileCache.latToTileY(centre.lat, tileZoom.toDouble()) }
    val dstRect = remember { RectF() }
    val thumbPaint = remember { OsmTileCache.tilePaint(isDark = false) }
    val dashEffect = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) }
    }

    val thumbKey = remember(centre.lat, centre.lon, tileZoom, bakeWidthPx, bakeHeightPx, c.isDark) {
        val lat5 = (centre.lat * 100_000.0).roundToInt()
        val lon5 = (centre.lon * 100_000.0).roundToInt()
        "t2_${lat5}_${lon5}_z${tileZoom}_${bakeWidthPx}x${bakeHeightPx}_${if (c.isDark) "d" else "l"}"
    }
    var bakedThumb by remember(thumbKey) { mutableStateOf(OsmTileCache.peekThumb(thumbKey)) }
    var tilesFailed by remember(thumbKey) { mutableStateOf(false) }

    // 1) Instant RAM hit -> zero LaunchedEffect!
    // 2) Instant persistent disk hit (`filesDir/place_thumbs`) -> ~1ms, zero network!
    // 3) Parallel HiDPI tile load (disk immediate, network debounced 60ms) -> bake opaque RGB_565 once!
    // 4) If offline / all tiles fail to load, show offline compass arrow fallback (`PlaceCard.tsx:69-84`).
    if (bakedThumb == null) {
        LaunchedEffect(thumbKey) {
            OsmTileCache.loadDiskThumb(context, thumbKey)?.let {
                bakedThumb = it
                tilesFailed = false
                return@LaunchedEffect
            }
            val minTx = floor(cxTile - (bakeWidthPx / 2f) / bakeTilePx).toInt()
            val maxTx = floor(cxTile + (bakeWidthPx / 2f) / bakeTilePx).toInt()
            val minTy = floor(cyTile - (bakeHeightPx / 2f) / bakeTilePx).toInt()
            val maxTy = floor(cyTile + (bakeHeightPx / 2f) / bakeTilePx).toInt()

            val coords = ArrayList<Pair<Int, Int>>(9)
            for (ty in minTy..maxTy) {
                for (tx in minTx..maxTx) {
                    coords.add(tx to ty)
                }
            }

            // Load any disk-cached tiles immediately in parallel (no delay!)
            val missingNet = ArrayList<Pair<Int, Int>>()
            var loadedDisk = false
            coroutineScope {
                val results = coords.map { (tx, ty) ->
                    async {
                        val hit = OsmTileCache.peek(tileZoom, tx, ty)
                            ?: OsmTileCache.loadDiskTile(context, tileZoom, tx, ty)
                        Triple(tx, ty, hit != null)
                    }
                }.awaitAll()
                for ((tx, ty, ok) in results) {
                    if (ok) loadedDisk = true else missingNet.add(tx to ty)
                }
            }
            if (loadedDisk) tileTick += 1

            if (missingNet.isNotEmpty()) {
                // Short debounce only for network fetches so fast 120fps flings cancel before opening HTTP sockets
                delay(60)
                val fetchedAny = coroutineScope {
                    missingNet.map { (tx, ty) ->
                        async { OsmTileCache.fetchTile(context, tileZoom, tx, ty) != null }
                    }.awaitAll().any { it }
                }
                if (fetchedAny) tileTick += 1
            }

            // Bake stitched HiDPI map into 1 cached opaque RGB_565 Bitmap + persistent JPEG
            val anyReady = coords.any { (tx, ty) -> OsmTileCache.peek(tileZoom, tx, ty) != null }
            val allReady = coords.all { (tx, ty) -> OsmTileCache.peek(tileZoom, tx, ty) != null }
            if (!anyReady) {
                tilesFailed = true
            } else if (allReady) {
                OsmTileCache.bakeAndCacheThumb(
                    context = context,
                    key = thumbKey,
                    widthPx = bakeWidthPx,
                    heightPx = bakeHeightPx,
                    tileZoom = tileZoom,
                    cxTile = cxTile,
                    cyTile = cyTile,
                    tilePx = bakeTilePx,
                    minTx = minTx,
                    maxTx = maxTx,
                    minTy = minTy,
                    maxTy = maxTy,
                    isDark = c.isDark
                )?.let { bakedThumb = it }
            }
        }
    }

    // Single lightweight Canvas draws cached opaque RGB_565 map + pin/circle, or offline compass arrow fallback
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clipToBounds()
            .background(c.panel)
    ) {
        val w = size.width
        val h = size.height
        val midX = w / 2f
        val midY = h / 2f
        val readyThumb = bakedThumb
        if (readyThumb == null && tilesFailed) {
            // Exact port of `.place-way` offline compass arrow (`PlaceCard.tsx:69-84`)
            if (me != null && hasValidCoords(me.lat, me.lon)) {
                val deg = placeBearingDeg(me.lat, me.lon, place.lat, place.lon).toFloat()
                val dial = minOf(64.dp.toPx(), minOf(w, h) * 0.78f)
                val scale = dial / 56f
                drawCircle(
                    color = c.borderStrong,
                    radius = 22f * scale,
                    center = Offset(midX, midY),
                    style = Stroke(width = 1.5.dp.toPx())
                )
                drawLine(
                    color = c.textMuted,
                    start = Offset(midX, midY - 26f * scale),
                    end = Offset(midX, midY - 20f * scale),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                rotate(degrees = deg, pivot = Offset(midX, midY)) {
                    val arrow = Path().apply {
                        moveTo(midX, midY - 18f * scale)
                        lineTo(midX + 8f * scale, midY + 5f * scale)
                        lineTo(midX, midY - 1f * scale)
                        lineTo(midX - 8f * scale, midY + 5f * scale)
                        close()
                    }
                    drawPath(path = arrow, color = c.accent, style = Fill)
                }
            } else {
                val pinW = if (height > 60.dp) 24.dp.toPx() else 16.dp.toPx()
                val pinH = if (height > 60.dp) 31.dp.toPx() else 21.dp.toPx()
                drawPlacePin(midX, midY + pinH * 0.35f, pinW, pinH, c.accent, c.bg)
            }
            return@Canvas
        }

        if (readyThumb != null) {
            dstRect.set(0f, 0f, w, h)
            drawContext.canvas.nativeCanvas.drawBitmap(readyThumb, null, dstRect, thumbPaint)
        } else {
            val tick = tileTick // subscribe to progressive tile readiness before bake finishes
            if (tick < 0) return@Canvas
            val minTx = floor(cxTile - (w / 2f) / tilePx).toInt()
            val maxTx = floor(cxTile + (w / 2f) / tilePx).toInt()
            val minTy = floor(cyTile - (h / 2f) / tilePx).toInt()
            val maxTy = floor(cyTile + (h / 2f) / tilePx).toInt()

            for (ty in minTy..maxTy) {
                for (tx in minTx..maxTx) {
                    val bmp = OsmTileCache.peek(tileZoom, tx, ty)
                    if (bmp != null) {
                        val left = w / 2f + ((tx - cxTile) * tilePx).toFloat()
                        val top = h / 2f + ((ty - cyTile) * tilePx).toFloat()
                        dstRect.set(left, top, left + tilePx + 0.5f, top + tilePx + 0.5f)
                        drawContext.canvas.nativeCanvas.drawBitmap(bmp, null, dstRect, tilePaint)
                    }
                }
            }
        }

        if (rough) {
            val rPx = circleDp * density.density
            drawCircle(
                color = c.accent.copy(alpha = 0.14f),
                radius = rPx,
                center = Offset(midX, midY)
            )
            drawCircle(
                color = c.accent,
                radius = rPx,
                center = Offset(midX, midY),
                style = Stroke(
                    width = 1.6.dp.toPx(),
                    pathEffect = dashEffect
                )
            )
            if (showCross && heightPx > 60.dp.toPx()) {
                val x = midX + dxDp * density.density
                val y = midY + dyDp * density.density
                val arm = 7.dp.toPx()
                val crossColor = c.text.copy(alpha = 0.65f)
                drawLine(crossColor, Offset(x, y - arm), Offset(x, y + arm), strokeWidth = 2.dp.toPx())
                drawLine(crossColor, Offset(x - arm, y), Offset(x + arm, y), strokeWidth = 2.dp.toPx())
            }
        } else {
            val pinW = if (height > 60.dp) 24.dp.toPx() else 16.dp.toPx()
            val pinH = if (height > 60.dp) 31.dp.toPx() else 21.dp.toPx()
            drawPlacePin(midX, midY, pinW, pinH, c.accent, c.bg)
        }
    }
}

/* ---------- Inline PlacePanel (expanded) & PlaceBar (folded) ---------- */

@Composable
fun PlaceComposerPanel(
    place: PlaceDraft,
    phoneProblem: LocateProblem?,
    radioAt: LatLon?,
    onSelectSource: (PlaceSource) -> Unit,
    onSelectRough: (Boolean) -> Unit,
    onPickPoint: () -> Unit,
    onRemove: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val phoneShut = phoneProblem == LocateProblem.DENIED || phoneProblem == LocateProblem.OFF
    val dropShape = c.shape(999.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .clip(c.shape(12.dp))
                .clickable(onClick = onPickPoint)
        ) {
            PlaceThumbCanvas(
                place = place,
                height = 132.dp,
                phoneProblem = phoneProblem,
                expectedWidth = 340.dp,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .shadow(2.dp, dropShape)
                    .clip(dropShape)
                    .background(c.elevated)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
            }
        }

        // Row 1: Place source (Phone / Radio / Point)
        OmmeshSegmentedRow(
            items = listOf(
                SegmentItem(i18n("chats.place.phone"), selected = place.source == PlaceSource.PHONE, dimmed = phoneShut) {
                    onSelectSource(PlaceSource.PHONE)
                },
                SegmentItem(i18n("chats.place.radio"), selected = place.source == PlaceSource.RADIO, dimmed = radioAt == null) {
                    onSelectSource(PlaceSource.RADIO)
                },
                SegmentItem(i18n("chats.place.point"), selected = place.source == PlaceSource.POINT) {
                    onPickPoint()
                }
            )
        )

        // Row 2: Precision (Exact / Rough) — hidden for POINT
        if (place.source != PlaceSource.POINT) {
            OmmeshSegmentedRow(
                items = listOf(
                    SegmentItem(i18n("chats.place.exact"), selected = !place.rough) { onSelectRough(false) },
                    SegmentItem(i18n("chats.place.rough"), selected = place.rough) { onSelectRough(true) }
                )
            )
        }
    }
    HorizontalDivider(color = c.text.copy(alpha = 0.12f), thickness = 1.dp)
}

@Composable
fun PlaceComposerBar(
    place: PlaceDraft,
    phoneProblem: LocateProblem?,
    onOpen: () -> Unit,
    onRemove: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val rough = place.sendsRough()
    val sub = when {
        rough -> i18n("chats.place.roughShort")
        place.source == PlaceSource.PHONE && place.accuracy != null ->
            i18n("chats.place.exactWithin", "metres" to place.accuracy.roundToInt())
        else -> i18n("chats.place.exactShort")
    }
    val bytes = remember(place) { place.wireLine().toByteArray(Charsets.UTF_8).size }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 6.dp, end = 6.dp, top = 7.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(c.shape(9.dp))
        ) {
            PlaceThumbCanvas(
                place = place,
                height = 40.dp,
                phoneProblem = phoneProblem,
                expectedWidth = 40.dp,
                modifier = Modifier.fillMaxSize()
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = i18n(if (place.source == PlaceSource.POINT) "chats.place.pointed" else "chats.place.yours"),
                color = c.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = sub,
                color = c.textMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = i18n("chats.composer.plusBytes", "bytes" to bytes),
            color = c.textFaint,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )
        OmmeshIconButton(onClick = onRemove, size = 24.dp) {
            OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
        }
    }
    HorizontalDivider(color = c.text.copy(alpha = 0.12f), thickness = 1.dp)
}

private data class SegmentItem(
    val label: String,
    val selected: Boolean,
    val dimmed: Boolean = false,
    val onClick: () -> Unit
)

@Composable
private fun OmmeshSegmentedRow(items: List<SegmentItem>) {
    val c = LocalOmmeshColors.current
    val outerShape = c.shape(9.dp)
    val itemShape = c.shape(7.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(c.panel)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (item in items) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(itemShape)
                    .background(if (item.selected) c.elevated else Color.Transparent)
                    .then(
                        if (item.selected) Modifier.border(1.dp, c.border, itemShape)
                        else Modifier
                    )
                    .clickable(onClick = item.onClick)
                    .alpha(if (item.dimmed && !item.selected) 0.5f else 1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = item.label,
                    color = if (item.selected) c.text else c.textMuted,
                    fontSize = 13.sp,
                    fontWeight = if (item.selected) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/* ---------- Staged Attachment Bar & Attach Menu ---------- */

enum class StagedPhase { UPLOADING, ERROR }

data class StagedAttachment(
    val id: String,
    val kind: AttachKind,
    val picked: PickedAttachment,
    val sizeBytes: Long,
    val thumb: Bitmap?,
    val phase: StagedPhase,
    val progress: Float,
    val errorCode: AttachErrorCode? = null,
    val statusCode: Int = 0
)

@Composable
fun AttachComposerBar(
    staged: StagedAttachment,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val isError = staged.phase == StagedPhase.ERROR
    val pct = (staged.progress * 100f).roundToInt().coerceIn(0, 100)
    val subText = if (isError) {
        when (staged.errorCode) {
            AttachErrorCode.REFUSED -> i18n("chats.attach.refused", "status" to staged.statusCode)
            AttachErrorCode.NETWORK -> i18n("chats.attach.network")
            AttachErrorCode.PHOTO -> i18n("chats.attach.photoFailed")
            else -> i18n("chats.attach.failed")
        }
    } else {
        "${staged.picked.name} · ${AttachmentsEngine.sizeText(staged.sizeBytes)}"
    }
    val thumbShape = c.shape(6.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (staged.thumb != null) {
            Image(
                bitmap = staged.thumb.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(36.dp)
                    .clip(thumbShape)
                    .border(1.dp, c.border, thumbShape)
            )
        } else {
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(38.dp)
                    .clip(thumbShape)
                    .background(c.chrome),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = AttachmentsEngine.extensionBadge(staged.picked.name),
                    color = c.textMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isError) i18n("chats.attach.failed") else i18n("chats.attach.uploading", "share" to pct),
                color = if (isError) c.danger else c.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subText,
                color = c.textFaint,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!isError) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(c.shape(2.dp))
                        .background(c.borderStrong)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(staged.progress.coerceIn(0.02f, 1f))
                            .fillMaxHeight()
                            .background(c.accent)
                    )
                }
            }
        }

        if (isError) {
            Text(
                text = i18n("chats.attach.retry"),
                color = c.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(thumbShape)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }

        OmmeshIconButton(onClick = onCancel, size = 24.dp) {
            OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
        }
    }
    HorizontalDivider(
        color = if (isError) c.danger.copy(alpha = 0.45f) else c.text.copy(alpha = 0.12f),
        thickness = 1.dp
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachMenuSheet(
    onPickPhoto: () -> Unit,
    onPickFile: () -> Unit,
    onPasteClipboard: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.elevated,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(c.shape(2.dp))
                    .background(c.borderStrong)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp)
        ) {
            Text(
                text = i18n("chats.attach.menuTitle"),
                color = c.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            AttachMenuOptionRow(
                icon = OmmeshIcons.Picture,
                label = i18n("chats.attach.photo"),
                hint = i18n("chats.attach.photoHint"),
                onClick = {
                    onDismiss()
                    onPickPhoto()
                }
            )
            AttachMenuOptionRow(
                icon = OmmeshIcons.FileIcon,
                label = i18n("chats.attach.file"),
                hint = i18n("chats.attach.fileHint"),
                onClick = {
                    onDismiss()
                    onPickFile()
                }
            )
            AttachMenuOptionRow(
                icon = OmmeshIcons.Clipboard,
                label = i18n("chats.attach.clipboard"),
                hint = i18n("chats.attach.clipboardHint"),
                onClick = {
                    onDismiss()
                    onPasteClipboard()
                }
            )
        }
    }
}

@Composable
private fun AttachMenuOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    hint: String,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        OmmeshIcon(icon, tint = c.text, size = 18.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = c.text, fontSize = 15.sp, lineHeight = 20.sp)
            Text(hint, color = c.textMuted, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

/* ---------- Full-Screen Interactive PlacePickerScreen (PointPicker from PlaceView.tsx) ---------- */

@Composable
fun PlacePickerScreen(
    initialCenter: LatLon,
    initialZoom: Double,
    me: LatLon?,
    contacts: List<ContactRecord>,
    onDone: (LatLon) -> Unit,
    onBack: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    BackHandler(onBack = onBack)

    val camera = rememberMapCameraState(initialCenter.lat, initialCenter.lon, initialZoom.coerceIn(3.0, 18.0))
    var typed by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val dstRect = remember { RectF() }
    val srcRect = remember { android.graphics.Rect() }

    val nodes = remember(contacts, initialCenter) {
        contacts.filter { hasValidPosition(it.lat, it.lon) }
            .sortedBy {
                val dLat = it.lat - initialCenter.lat
                val dLon = (it.lon - initialCenter.lon) * cos(initialCenter.lat * PI / 180.0)
                dLat * dLat + dLon * dLon
            }
            .take(150)
    }

    val badInput = typed != null && typed!!.trim().isNotEmpty() && PlaceFormat.pointFromText(typed!!) == null
    val fieldShape = c.shape(8.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        // Header with Back button + coordinate/link input
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
                .statusBarsPadding()
                .heightIn(min = 52.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OmmeshIconButton(onClick = onBack) {
                OmmeshIcon(OmmeshIcons.Back, tint = c.textMuted, size = 20.dp)
            }
            val displayText = typed ?: PlaceFormat.coordsText(camera.lat, camera.lon)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(fieldShape)
                    .background(c.panel)
                    .border(
                        1.dp,
                        if (badInput) c.danger else c.borderStrong,
                        fieldShape
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (displayText.isEmpty()) {
                    Text(i18n("chats.place.fieldHint"), color = c.textFaint, fontSize = 13.5.sp)
                }
                BasicTextField(
                    value = displayText,
                    onValueChange = { next ->
                        typed = next
                        PlaceFormat.pointFromText(next)?.let { pt ->
                            camera.cancelAnimation()
                            camera.lat = pt.lat
                            camera.lon = pt.lon
                        }
                    },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = c.text,
                        fontSize = 13.5.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        typed = null
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { st ->
                            if (st.isFocused && typed == null) {
                                typed = PlaceFormat.coordsText(camera.lat, camera.lon)
                            } else if (!st.isFocused) {
                                typed = null
                            }
                        }
                )
            }
        }
        HorizontalDivider(color = c.border, thickness = 1.dp)

        // Interactive OSM Map (clipped strictly to bounds, MapLibre-grade 120Hz pan/pinch/fling)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(if (c.isDark) Color(0xFF14181C) else Color(0xFFE7ECEF))
        ) {
            val latestNodes by rememberUpdatedState(nodes)
            val labelPaint = remember(c.text, c.bg, density) {
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = with(density) { 11.sp.toPx() }
                    color = c.text.toArgb()
                }
            }
            val haloPaint = remember(c.bg, density) {
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = with(density) { 11.sp.toPx() }
                    color = c.bg.copy(alpha = 0.85f).toArgb()
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = with(density) { 3.dp.toPx() }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .mapGestures(
                        camera = camera,
                        density = density.density,
                        scope = scope,
                        onTap = { tap, w, h ->
                            focusManager.clearFocus()
                            val snapPx = 22f * density.density
                            var target: LatLon? = null
                            var best = snapPx
                            for (node in latestNodes) {
                                val np = camera.project(node.lat, node.lon, w, h, density.density)
                                val d = hypot(np.x - tap.x, np.y - tap.y)
                                if (d < best) {
                                    best = d
                                    target = LatLon(node.lat, node.lon)
                                }
                            }
                            if (target == null) {
                                target = camera.unproject(tap.x, tap.y, w, h, density.density)
                            }
                            camera.easeTo(target.lat, target.lon, camera.zoom, w, h, density.density, scope, durationMs = 220)
                        }
                    )
            ) {
                @Suppress("UNUSED_VARIABLE")
                val v = OsmTileCache.tileVersion.intValue
                val w = size.width
                val h = size.height

                OsmTileCache.drawMapTiles(
                    nativeCanvas = drawContext.canvas.nativeCanvas,
                    context = context,
                    w = w,
                    h = h,
                    camLat = camera.lat,
                    camLon = camera.lon,
                    camZoom = camera.zoom,
                    density = density.density,
                    isDark = c.isDark,
                    dst = dstRect,
                    src = srcRect
                )

                // Draw mesh nodes
                for (node in nodes) {
                    val np = camera.project(node.lat, node.lon, w, h, density.density)
                    if (np.x < -40f || np.x > w + 40f || np.y < -40f || np.y > h + 40f) continue
                    val boxSize = 10.dp.toPx()
                    drawRoundRect(
                        color = c.bg,
                        topLeft = Offset(np.x - boxSize / 2f, np.y - boxSize / 2f),
                        size = Size(boxSize, boxSize),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                    drawRoundRect(
                        color = c.accent,
                        topLeft = Offset(np.x - boxSize / 2f, np.y - boxSize / 2f),
                        size = Size(boxSize, boxSize),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                    val name = node.name.ifBlank { node.publicKey.take(6) }
                    drawContext.canvas.nativeCanvas.drawText(name, np.x + 9.dp.toPx(), np.y + 4.dp.toPx(), haloPaint)
                    drawContext.canvas.nativeCanvas.drawText(name, np.x + 9.dp.toPx(), np.y + 4.dp.toPx(), labelPaint)
                }

                // Draw "me" dot
                if (me != null) {
                    val mp = camera.project(me.lat, me.lon, w, h, density.density)
                    drawCircle(color = c.accent.copy(alpha = 0.22f), radius = 14.dp.toPx(), center = mp)
                    drawCircle(color = c.bg, radius = 7.dp.toPx(), center = mp)
                    drawCircle(color = c.accent, radius = 5.dp.toPx(), center = mp)
                }

                // Fixed center pin (`.place-centre`)
                drawPlacePin(w / 2f, h / 2f, 26.dp.toPx(), 34.dp.toPx(), c.accent, c.bg)
            }

            // OSM attribution
            Text(
                text = "© OpenStreetMap",
                color = c.textMuted.copy(alpha = 0.75f),
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            )
        }

        // Bottom Done panel
        val (cornerBottomPad, _) = dev.cm4ker.meshnet.app.ui.screens.rememberBottomCornerClearance()
        HorizontalDivider(color = c.border, thickness = 1.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp + cornerBottomPad)
        ) {
            OmmeshButton(
                onClick = { onDone(LatLon(camera.lat, camera.lon)) },
                modifier = Modifier.fillMaxWidth(),
                variant = OmmeshButtonVariant.PRIMARY,
                size = OmmeshButtonSize.LG
            ) {
                Text(i18n("chats.place.done"))
            }
        }
    }
}

/**
 * Full-screen 1-to-1 port of `apps/web/src/components/PlaceView.tsx`:
 * Interactive OSM map showing a shared place (pin or rough 1km dashed circle), dashed line to `me`,
 * fit button, distance/bearing, formatted caption, coordinates copy, Mesh map link, and external maps intent.
 */
@Composable
fun PlaceViewScreen(
    lat: Double,
    lon: Double,
    approx: Boolean,
    caption: String,
    title: String = "",
    isOutgoing: Boolean = false,
    me: LatLon?,
    onShowOnMeshMap: ((Double, Double) -> Unit)? = null,
    onBack: () -> Unit,
    sender: String? = null,
    timestamp: Long = 0L,
    accuracyM: Double? = null,
    placeLabel: String = ""
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val dstRect = remember { RectF() }
    val srcRect = remember { android.graphics.Rect() }

    BackHandler(onBack = onBack)

    val camera = remember(lat, lon, approx) {
        MapCameraState(lat, lon, if (approx) 13.0 else 15.0)
    }
    var mapSize by remember { mutableStateOf(1080f to 1400f) }
    var copied by remember { mutableStateOf(false) }
    var revealedSpoilers by remember(caption, placeLabel) { mutableStateOf(emptySet<Int>()) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800)
            copied = false
        }
    }

    val resolvedTitle = title.ifBlank { i18n("chats.place.title") }
    val fromPart = sender?.takeIf { it.isNotBlank() } ?: if (isOutgoing) i18n("chats.place.fromYou") else null
    val timePart = if (timestamp > 0L) placeTimeFmt.get()!!.format(Date(timestamp * 1000L)) else null
    val subtitle = listOfNotNull(fromPart, timePart).joinToString(" · ")

    val coordStr = remember(lat, lon, approx) {
        PlaceFormat.coordsText(lat, lon, approx)
    }

    val words = remember(lat, lon, approx, accuracyM, isOutgoing, me, lang) {
        formatPlaceWords(
            lat = lat,
            lon = lon,
            rough = approx,
            accuracyM = accuracyM,
            me = me,
            isOutgoing = isOutgoing,
            lang = lang
        )
    }

    val fullCaption = remember(placeLabel, caption) {
        listOf(placeLabel.trim(), caption.trim()).filter { it.isNotEmpty() }.joinToString("\n")
    }

    val formattedCaption = remember(fullCaption, revealedSpoilers, c.text, c.accent, c.textMuted) {
        if (fullCaption.isEmpty()) null
        else buildAnnotatedString {
            TextFormat.appendFormatted(
                builder = this,
                text = fullCaption,
                textColor = c.text,
                accentColor = c.accent,
                codeBg = c.text.copy(alpha = 0.10f),
                spoilerBg = c.textMuted.copy(alpha = 0.25f),
                spoilerRevealed = false,
                revealedSpoilers = revealedSpoilers,
                onRevealSpoilerIndex = { idx -> revealedSpoilers = revealedSpoilers + idx }
            )
        }
    }

    fun fitMeAndPlace() {
        val m = me ?: return
        camera.fitPoints(
            pts = listOf(m, LatLon(lat, lon)),
            fallbackLat = lat,
            fallbackLon = lon,
            viewW = mapSize.first,
            viewH = mapSize.second,
            density = density.density,
            coverBottomFrac = 0f,
            scope = scope,
            minZoom = 4.0,
            maxZoom = 16.0
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        // Header with title + sender/time subtitle + fit button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = 52.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OmmeshIconButton(onClick = onBack) {
                OmmeshIcon(OmmeshIcons.Back, tint = c.text, size = 20.dp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = resolvedTitle,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (me != null) {
                OmmeshButton(
                    onClick = { fitMeAndPlace() },
                    size = OmmeshButtonSize.SM
                ) {
                    Text(i18n("chats.place.both"), color = c.text, fontSize = 12.sp)
                }
            }
        }
        HorizontalDivider(color = c.border, thickness = 1.dp)

        // Interactive OSM map (strictly clipped to bounds, MapLibre-grade 120Hz pan/pinch/fling!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .background(if (c.isDark) Color(0xFF14181C) else Color(0xFFE7ECEF))
        ) {
            val lineDash = remember(density) {
                with(density) { PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())) }
            }
            val circleDash = remember(density) {
                with(density) { PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) }
            }
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .mapGestures(
                        camera = camera,
                        density = density.density,
                        scope = scope
                    )
            ) {
                @Suppress("UNUSED_VARIABLE")
                val v = OsmTileCache.tileVersion.intValue
                val w = size.width
                val h = size.height
                if (w > 1f && h > 1f && (mapSize.first != w || mapSize.second != h)) {
                    mapSize = w to h
                }

                OsmTileCache.drawMapTiles(
                    nativeCanvas = drawContext.canvas.nativeCanvas,
                    context = context,
                    w = w,
                    h = h,
                    camLat = camera.lat,
                    camLon = camera.lon,
                    camZoom = camera.zoom,
                    density = density.density,
                    isDark = c.isDark,
                    dst = dstRect,
                    src = srcRect
                )

                val p = camera.project(lat, lon, w, h, density.density)

                // Dashed line from me -> place
                if (me != null) {
                    val m = camera.project(me.lat, me.lon, w, h, density.density)
                    drawLine(
                        color = c.accent.copy(alpha = 0.7f),
                        start = m,
                        end = p,
                        strokeWidth = 2.dp.toPx(),
                        pathEffect = lineDash
                    )
                    drawCircle(color = c.accent.copy(alpha = 0.22f), radius = 14.dp.toPx(), center = m)
                    drawCircle(color = c.bg, radius = 7.dp.toPx(), center = m)
                    drawCircle(color = c.accent, radius = 5.dp.toPx(), center = m)
                }

                // Target marker (rough circle or pin)
                if (approx) {
                    val metresPerDp = (156_543.033_92 * cos(lat * PI / 180.0)) / 2.0.pow(camera.zoom)
                    val radiusM = accuracyM ?: ROUGH_M.toDouble()
                    val rPx = (radiusM / metresPerDp).toFloat() * density.density
                    drawCircle(color = c.accent.copy(alpha = 0.16f), radius = rPx, center = p)
                    drawCircle(
                        color = c.accent,
                        radius = rPx,
                        center = p,
                        style = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = circleDash
                        )
                    )
                } else {
                    drawPlacePin(p.x, p.y, 28.dp.toPx(), 36.dp.toPx(), c.accent, c.bg)
                }
            }

            Text(
                text = "© OpenStreetMap",
                color = c.textMuted.copy(alpha = 0.75f),
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            )
        }

        // Bottom info & actions card
        val (cornerBottomPad, _) = dev.cm4ker.meshnet.app.ui.screens.rememberBottomCornerClearance()
        HorizontalDivider(color = c.border, thickness = 1.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + cornerBottomPad),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(words.head, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (words.side.isNotEmpty()) {
                    Text("· ${words.side}", color = c.textMuted, fontSize = 14.sp)
                }
            }
            if (words.sub.isNotEmpty()) {
                Text(words.sub, color = c.textMuted, fontSize = 12.sp)
            }
            if (formattedCaption != null) {
                Text(
                    text = formattedCaption,
                    color = c.text,
                    fontSize = 14.sp,
                    lineHeight = 19.sp
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = coordStr,
                    color = c.textMuted,
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace
                )
                OmmeshButton(
                    onClick = {
                        copyToClipboard(context, "coords", coordStr)
                        copied = true
                    },
                    size = OmmeshButtonSize.SM
                ) {
                    Text(
                        text = i18n(if (copied) "common.copied" else "chats.place.copy"),
                        color = c.text,
                        fontSize = 12.sp
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onShowOnMeshMap != null) {
                    OmmeshButton(
                        onClick = { onShowOnMeshMap(lat, lon) },
                        modifier = Modifier.weight(1f),
                        size = OmmeshButtonSize.DEFAULT
                    ) {
                        Text(
                            text = i18n("chats.place.onMesh"),
                            color = c.text,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                OmmeshButton(
                    onClick = {
                        openExternalMaps(
                            context = context,
                            lat = lat,
                            lon = lon,
                            label = placeLabel.ifBlank { caption.ifBlank { coordStr } }
                        )
                    },
                    modifier = Modifier.weight(1f),
                    variant = OmmeshButtonVariant.PRIMARY,
                    size = OmmeshButtonSize.DEFAULT
                ) {
                    Text(
                        text = i18n("chats.place.elsewhere"),
                        color = c.accentContrast,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
