package dev.cm4ker.meshnet.app.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.disabled
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.location.LosEngine
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.RemoteJobRecord
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.SharedDomainText
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshTextScale
import dev.cm4ker.meshnet.app.ui.theme.OmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.avatarBgColor
import dev.cm4ker.meshnet.app.ui.theme.avatarFgColor
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicRaised
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicSunken
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * True when a top workspace banner (`OfflineReconnectBanner` or `SurveyStrip`) already consumes
 * status bar insets, so headers and strips below it skip `.statusBarsPadding()`.
 */
val LocalTopBannerPresent = compositionLocalOf { false }

/**
 * Top-rounded bottom-sheet shape in standard themes; sharp `RectangleShape` in LCD/Classic looks.
 */
fun OmmeshColors.sheetShape(): Shape =
    if (look == ThemeLook.LCD || look == ThemeLook.CLASSIC) {
        RectangleShape
    } else {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    }

/**
 * Centered bottom-sheet grab handle pill matching `.sheet-grab` in `apps/web/src/styles/sheets.css`.
 */
@Composable
fun OmmeshSheetGrab(modifier: Modifier = Modifier) {
    val c = LocalOmmeshColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(c.shape(999.dp))
                .background(c.borderStrong)
        )
    }
}

/**
 * Styled confirmation/input dialog matching `.dialog` in `apps/web/src/styles/dialogs.css`:
 * sharp corners in LCD/Classic (`c.shape(8.dp)`), `c.elevated` container, 16sp SemiBold title,
 * 13.5sp/19sp body text (or custom [bodyContent]), and `DEFAULT`-sized buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OmmeshConfirmDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    body: String? = null,
    confirmVariant: OmmeshButtonVariant = OmmeshButtonVariant.PRIMARY,
    confirmEnabled: Boolean = true,
    confirmBusy: Boolean = false,
    dismissLabel: String? = OmmeshI18n.t("common.cancel", lang = LocalOmmeshLang.current),
    extraButton: (@Composable () -> Unit)? = null,
    bodyContent: (@Composable () -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = c.shape(8.dp),
        containerColor = c.elevated,
        titleContentColor = c.text,
        textContentColor = c.textMuted,
        title = {
            Text(
                text = title,
                color = c.text,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = if (!body.isNullOrBlank() || bodyContent != null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!body.isNullOrBlank()) {
                        Text(
                            text = body,
                            color = c.textMuted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    }
                    bodyContent?.invoke()
                }
            }
        } else null,
        confirmButton = {
            OmmeshButton(
                onClick = onConfirm,
                variant = confirmVariant,
                size = OmmeshButtonSize.DEFAULT,
                enabled = confirmEnabled,
                busy = confirmBusy
            ) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = if (!dismissLabel.isNullOrBlank() || extraButton != null) {
            {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    extraButton?.invoke()
                    if (!dismissLabel.isNullOrBlank()) {
                        OmmeshButton(
                            onClick = onDismiss,
                            variant = OmmeshButtonVariant.DEFAULT,
                            size = OmmeshButtonSize.DEFAULT
                        ) {
                            Text(text = dismissLabel)
                        }
                    }
                }
            }
        } else null
    )
}

enum class ChannelAccess { PUBLIC, PRIVATE, KEYLESS }

/**
 * Exact Ommesh Avatar matching `apps/web/src/components/Avatar.tsx` & `controls.css`.
 */
@Composable
fun OmmeshAvatar(
    name: String,
    size: Dp = 40.dp,
    nodeType: Int = 1,
    channel: ChannelAccess? = null,
    overrideIcon: ImageVector? = null,
    spooler: Boolean = false,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val isLcd = c.look == ThemeLook.LCD
    val bg = if (isLcd) Color.Transparent else remember(name) { avatarBgColor(name) }
    val fg = if (isLcd) c.text else remember(name) { avatarFgColor(name) }
    val shape = c.shape(999.dp)
    val iconSize = size * 0.55f

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .background(bg, shape)
                .let { m -> if (isLcd) m.border(2.dp, c.text, shape) else m },
            contentAlignment = Alignment.Center
        ) {
            when {
                overrideIcon != null -> OmmeshIcon(overrideIcon, tint = fg, size = iconSize)
                channel == ChannelAccess.PRIVATE -> OmmeshIcon(OmmeshIcons.Lock, tint = fg, size = iconSize)
                channel == ChannelAccess.KEYLESS -> OmmeshIcon(OmmeshIcons.Unlock, tint = fg, size = iconSize)
                channel == ChannelAccess.PUBLIC -> Text(
                    text = "#",
                    color = fg,
                    fontSize = (size.value * 0.42f).sp,
                    fontWeight = FontWeight.SemiBold
                )
                nodeType == 2 -> OmmeshIcon(OmmeshIcons.Repeater, tint = fg, size = iconSize)
                nodeType == 3 -> OmmeshIcon(OmmeshIcons.Room, tint = fg, size = iconSize)
                nodeType == 4 -> OmmeshIcon(OmmeshIcons.Sensor, tint = fg, size = iconSize)
                else -> {
                    val emoji = remember(name) { trailingEmoji(name) }
                    if (emoji != null) {
                        Text(
                            text = emoji,
                            fontSize = (size.value * 0.52f).sp
                        )
                    } else {
                        Text(
                            text = remember(name) { initials(name) },
                            color = fg,
                            fontSize = (size.value * 0.38f).sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.02.sp
                        )
                    }
                }
            }
        }
        if (spooler && nodeType == 2) {
            val badgeSize = (size * 0.40f).coerceAtLeast(14.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(badgeSize)
                    .background(c.accent, CircleShape)
                    .border(1.75.dp, c.bg, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                OmmeshIcon(OmmeshIcons.Down, tint = c.accentContrast, size = badgeSize * 0.62f)
            }
        }
    }
}

/**
 * Exact Ommesh switch matching `.switch` in `apps/web/src/styles/row-parts.css`:
 * 40x24dp pill (square in LCD/Classic), 20dp knob, `--border-strong` off, `--success` on.
 */
@Composable
fun OmmeshSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val c = LocalOmmeshColors.current
    val isLcd = c.look == ThemeLook.LCD
    val trackShape = c.shape(12.dp)
    val knobShape = c.shape(10.dp)
    val knobOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 2.dp,
        animationSpec = tween(150),
        label = "switchKnob"
    )
    Box(
        modifier = modifier
            .size(width = 40.dp, height = 24.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(trackShape)
            .background(if (checked) c.success else c.borderStrong)
            .let { track ->
                if (onCheckedChange == null) track else track.toggleable(
                    value = checked, enabled = enabled, role = Role.Switch,
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onValueChange = onCheckedChange
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .size(20.dp)
                .let { m -> if (isLcd) m else m.shadow(1.dp, knobShape) }
                .clip(knobShape)
                .background(if (isLcd) c.bg else c.onFill)
        )
    }
}

enum class OmmeshSliderTone { GOOD, FAIR, WEAK }

data class OmmeshSliderMark(
    val at: Float,
    val tone: OmmeshSliderTone,
    val out: Boolean = false
)

data class OmmeshSliderScaleTick(
    val at: Float,
    val text: String
)

private const val SLIDER_MIN_GAP = 0.02f

internal fun sliderThumbRange(values: List<Float>, idx: Int): ClosedFloatingPointRange<Float> = when {
    values.size == 1 -> 0f..1f
    idx == 0 -> 0f..(values[1] - SLIDER_MIN_GAP).coerceIn(0f, 1f)
    else -> (values[0] + SLIDER_MIN_GAP).coerceIn(0f, 1f)..1f
}

internal fun SemanticsPropertyReceiver.markedThumb(
    label: String, description: String?, value: Float, bounds: ClosedFloatingPointRange<Float>,
    enabled: Boolean, change: (Float) -> Boolean
) {
    contentDescription = label
    if (description != null) stateDescription = description
    progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(bounds), bounds)
    if (enabled) setProgress { requested -> requested.isFinite() && change(requested.coerceIn(bounds)) }
    else disabled()
}

/**
 * Reusable custom slider with distribution marks matching `apps/web/src/ui/Slider.tsx`
 * (`MarkedSlider`) and `.slider*` in `apps/web/src/styles/neighbours.css`.
 *
 * - Single-thumb mode (`values.size == 1`) highlights from the thumb to the right end ("at least X").
 * - Dual-thumb mode (`values.size == 2`) highlights `[lo, hi]` while keeping thumbs separated by [SLIDER_MIN_GAP].
 * - Distribution dots stagger across 3 rows above the rail and fade to 0.2 alpha when filtered out.
 * - Optional vertical [ticks] cross the rail; [scale] draws edge-clamped monospace labels underneath.
 */
@Composable
fun OmmeshMarkedSlider(
    values: List<Float>,
    onValueChange: (List<Float>) -> Unit,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
    marks: List<OmmeshSliderMark> = emptyList(),
    ticks: List<Float> = emptyList(),
    scale: List<OmmeshSliderScaleTick> = emptyList(),
    enabled: Boolean = true,
    thumbLabels: List<String> = emptyList(),
    thumbDescriptions: List<String> = emptyList()
) {
    if (values.isEmpty()) return
    val c = LocalOmmeshColors.current
    val localDensity = LocalDensity.current
    val density = localDensity.density
    val fontScale = LocalOmmeshTextScale.current
    val pair = values.size >= 2
    val clamped = remember(values) {
        if (pair) {
            val a = values[0].coerceIn(0f, 1f)
            val b = values[1].coerceIn(0f, 1f)
            listOf(minOf(a, b), maxOf(a, b))
        } else {
            listOf(values[0].coerceIn(0f, 1f))
        }
    }
    val latestValues by rememberUpdatedState(clamped)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnDone by rememberUpdatedState(onDone)
    val latestEnabled by rememberUpdatedState(enabled)

    val isSquare = c.look == ThemeLook.LCD || c.look == ThemeLook.CLASSIC
    val isLcd = c.look == ThemeLook.LCD
    val thumbDiameterDp = 22.dp
    val thumbRadiusPx = with(localDensity) { (thumbDiameterDp / 2).toPx() }

    val scalePaint = remember(c.textFaint, density, fontScale) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = c.textFaint.toArgb()
            textSize = 11f * density * fontScale
            typeface = android.graphics.Typeface.MONOSPACE
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
    ) {
        // 1. Staggered coloured distribution marks strip (16dp) — skipped when empty
        if (marks.isNotEmpty()) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
            ) {
                val span = (size.width - thumbRadiusPx * 2f).coerceAtLeast(1f)
                val dotR = 3.dp.toPx()
                val rowStep = 5.dp.toPx()
                marks.forEachIndexed { idx, m ->
                    val x = thumbRadiusPx + span * m.at.coerceIn(0f, 1f)
                    val y = dotR + (idx % 3) * rowStep
                    val base = when (m.tone) {
                        OmmeshSliderTone.GOOD -> c.success
                        OmmeshSliderTone.FAIR -> c.warning
                        OmmeshSliderTone.WEAK -> c.danger
                    }
                    drawCircle(
                        color = base.copy(alpha = if (m.out) 0.20f else 1f),
                        radius = dotR,
                        center = Offset(x, y)
                    )
                }
            }
        }

        // Keep the touch canvas intact. Separate focus/semantics nodes expose each real thumb.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(pair, thumbRadiusPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!latestEnabled) return@awaitEachGesture
                        val span = (size.width - thumbRadiusPx * 2f).coerceAtLeast(1f)
                        fun xToPlace(x: Float): Float = ((x - thumbRadiusPx) / span).coerceIn(0f, 1f)

                        val local = latestValues.toFloatArray()
                        val downPlace = xToPlace(down.position.x)
                        val activeIdx = if (!pair) {
                            0
                        } else {
                            val d0 = kotlin.math.abs(downPlace - local[0])
                            val d1 = kotlin.math.abs(downPlace - local[1])
                            when {
                                d0 < d1 -> 0
                                d1 < d0 -> 1
                                // When overlapped near the right end, let the lower thumb escape leftward.
                                local[0] > 0.9f || downPlace < local[0] -> 0
                                else -> 1
                            }
                        }

                        fun applyMove(rawPlace: Float) {
                            val p = rawPlace.coerceIn(0f, 1f)
                            if (pair) {
                                if (activeIdx == 0) {
                                    local[0] = p.coerceAtMost((local[1] - SLIDER_MIN_GAP).coerceAtLeast(0f))
                                } else {
                                    local[1] = p.coerceAtLeast((local[0] + SLIDER_MIN_GAP).coerceAtMost(1f))
                                }
                                latestOnChange(listOf(local[0], local[1]))
                            } else {
                                local[0] = p
                                latestOnChange(listOf(local[0]))
                            }
                        }

                        down.consume()
                        applyMove(downPlace)

                        val pointerId = down.id
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            applyMove(xToPlace(change.position.x))
                        }
                        latestOnDone?.invoke()
                    }
                }
        ) {
            val span = (size.width - thumbRadiusPx * 2f).coerceAtLeast(1f)
            fun along(place: Float): Float = thumbRadiusPx + span * place.coerceIn(0f, 1f)

            val cy = size.height / 2f
            val trackH = 4.dp.toPx()
            val trackR = if (isSquare) 0f else trackH / 2f
            val trackTop = cy - trackH / 2f

            // Background rail track
            drawRoundRect(
                color = c.borderStrong,
                topLeft = Offset(thumbRadiusPx, trackTop),
                size = Size(span, trackH),
                cornerRadius = CornerRadius(trackR, trackR)
            )

            // Active fill: [lo..1f] for single-thumb ("no worse than"), [lo..hi] for dual-thumb range
            val lo = clamped[0]
            val hi = if (pair) clamped[1] else 1f
            val fillStart = along(lo)
            val fillEnd = along(hi)
            if (fillEnd > fillStart) {
                drawRoundRect(
                    color = c.accent,
                    topLeft = Offset(fillStart, trackTop),
                    size = Size(fillEnd - fillStart, trackH),
                    cornerRadius = CornerRadius(trackR, trackR)
                )
            }

            // Optional vertical boundary ticks across the rail
            val tickH = 10.dp.toPx()
            val tickW = 1.dp.toPx()
            for (t in ticks) {
                val tx = along(t)
                drawLine(
                    color = c.textFaint,
                    start = Offset(tx, cy - tickH / 2f),
                    end = Offset(tx, cy + tickH / 2f),
                    strokeWidth = tickW
                )
            }

            // Custom 22dp thumbs (`--bg` fill + 2dp `--accent` border + subtle drop shadow)
            val strokeW = 2.dp.toPx()
            val ringR = thumbRadiusPx - strokeW / 2f
            val drawOrder = if (pair && clamped[0] > 0.9f) listOf(1, 0) else clamped.indices.toList()
            for (idx in drawOrder) {
                val tx = along(clamped[idx])
                if (isSquare) {
                    val half = thumbRadiusPx
                    if (!isLcd) {
                        drawRect(
                            color = Color.Black.copy(alpha = 0.22f),
                            topLeft = Offset(tx - half, cy - half + 1.dp.toPx()),
                            size = Size(half * 2f, half * 2f)
                        )
                    }
                    drawRect(
                        color = c.bg,
                        topLeft = Offset(tx - ringR, cy - ringR),
                        size = Size(ringR * 2f, ringR * 2f)
                    )
                    drawRect(
                        color = c.accent,
                        topLeft = Offset(tx - ringR, cy - ringR),
                        size = Size(ringR * 2f, ringR * 2f),
                        style = Stroke(width = strokeW)
                    )
                } else {
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.22f),
                        radius = thumbRadiusPx + 0.5.dp.toPx(),
                        center = Offset(tx, cy + 1.dp.toPx())
                    )
                    drawCircle(
                        color = c.bg,
                        radius = ringR,
                        center = Offset(tx, cy)
                    )
                    drawCircle(
                        color = c.accent,
                        radius = ringR,
                        center = Offset(tx, cy),
                        style = Stroke(width = strokeW)
                    )
                }
            }
        }

        val travel = (maxWidth - thumbDiameterDp).coerceAtLeast(0.dp)
        for ((idx, value) in clamped.withIndex()) {
            val bounds = sliderThumbRange(clamped, idx)
            val label = thumbLabels.getOrNull(idx) ?: when {
                !pair -> OmmeshI18n.tr("Значение", "Value")
                idx == 0 -> OmmeshI18n.tr("Минимум", "Minimum")
                else -> OmmeshI18n.tr("Максимум", "Maximum")
            }
            fun change(to: Float): Boolean {
                val next = to.coerceIn(bounds)
                if (!enabled || next == value) return false
                onValueChange(clamped.toMutableList().also { it[idx] = next })
                onDone?.invoke()
                return true
            }
            Box(Modifier
                .offset(x = travel * value)
                .size(width = thumbDiameterDp, height = 28.dp)
                .semantics { markedThumb(label, thumbDescriptions.getOrNull(idx), value, bounds, enabled, ::change) }
                .onKeyEvent { e ->
                    if (!enabled || e.type != KeyEventType.KeyDown) false
                    else when (e.key) {
                        Key.DirectionLeft, Key.DirectionDown -> change(value - 0.05f)
                        Key.DirectionRight, Key.DirectionUp -> change(value + 0.05f)
                        Key.MoveHome -> change(bounds.start)
                        Key.MoveEnd -> change(bounds.endInclusive)
                        else -> false
                    }
                }
                .focusable(enabled))
        }
        }

        // 3. Monospace scale labels underneath (scales with fontScale, ends aligned inside rail edges)
        if (scale.isNotEmpty()) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height((16f * fontScale.coerceAtLeast(1f)).dp)
            ) {
                val span = (size.width - thumbRadiusPx * 2f).coerceAtLeast(1f)
                val fm = scalePaint.fontMetrics
                val baseline = (size.height - fm.ascent - fm.descent) / 2f
                val canvas = drawContext.canvas.nativeCanvas
                scale.forEachIndexed { idx, s ->
                    when {
                        idx == 0 -> {
                            scalePaint.textAlign = android.graphics.Paint.Align.LEFT
                            canvas.drawText(s.text, 0f, baseline, scalePaint)
                        }
                        idx == scale.lastIndex -> {
                            scalePaint.textAlign = android.graphics.Paint.Align.RIGHT
                            canvas.drawText(s.text, size.width, baseline, scalePaint)
                        }
                        else -> {
                            scalePaint.textAlign = android.graphics.Paint.Align.CENTER
                            val x = thumbRadiusPx + span * s.at.coerceIn(0f, 1f)
                            canvas.drawText(s.text, x, baseline, scalePaint)
                        }
                    }
                }
            }
        }
    }
}

/** Exact `.spinner` from `apps/web/src/styles/controls.css`. */
@Composable
fun OmmeshSpinner(
    size: Dp = 14.dp,
    color: Color = LocalOmmeshColors.current.textMuted,
    strokeWidth: Dp = 2.dp,
    modifier: Modifier = Modifier
) {
    CircularProgressIndicator(
        color = color,
        strokeWidth = strokeWidth,
        modifier = modifier.size(size)
    )
}

enum class OmmeshButtonVariant { DEFAULT, PRIMARY, DANGER, GHOST }
enum class OmmeshButtonSize { SM, DEFAULT, LG }

/**
 * Exact Ommesh button matching `.button` in `apps/web/src/styles/controls.css`:
 * 26 / 32 / 40dp min heights, 4dp radius (0dp in LCD/Classic), and `busy` spinner state.
 */
@Composable
fun OmmeshButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: OmmeshButtonVariant = OmmeshButtonVariant.DEFAULT,
    size: OmmeshButtonSize = OmmeshButtonSize.DEFAULT,
    enabled: Boolean = true,
    busy: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val height = when (size) {
        OmmeshButtonSize.SM -> 26.dp
        OmmeshButtonSize.DEFAULT -> 32.dp
        OmmeshButtonSize.LG -> 40.dp
    }
    val hPad = when (size) {
        OmmeshButtonSize.SM -> 8.dp
        OmmeshButtonSize.DEFAULT -> 12.dp
        OmmeshButtonSize.LG -> 12.dp
    }
    val defaultFontSize = when (size) {
        OmmeshButtonSize.SM -> 12.sp
        OmmeshButtonSize.DEFAULT -> 13.5.sp
        OmmeshButtonSize.LG -> 15.sp
    }
    val defaultContentColor = when (variant) {
        OmmeshButtonVariant.PRIMARY -> c.accentContrast
        OmmeshButtonVariant.DANGER -> c.danger
        OmmeshButtonVariant.GHOST -> c.text
        OmmeshButtonVariant.DEFAULT -> c.text
    }
    val bg = when (variant) {
        OmmeshButtonVariant.PRIMARY -> c.accent
        OmmeshButtonVariant.DEFAULT -> if (isClassic) c.panel else c.elevated
        OmmeshButtonVariant.DANGER -> if (isClassic) c.panel else c.elevated
        OmmeshButtonVariant.GHOST -> Color.Transparent
    }
    val border = when {
        isClassic && variant != OmmeshButtonVariant.GHOST -> null
        variant == OmmeshButtonVariant.PRIMARY -> BorderStroke(1.dp, c.accent)
        variant == OmmeshButtonVariant.DEFAULT -> BorderStroke(1.dp, c.borderStrong)
        variant == OmmeshButtonVariant.DANGER -> BorderStroke(1.dp, lerp(c.borderStrong, c.danger, 0.5f))
        else -> null
    }
    val shape = c.shape(4.dp)
    val interactive = enabled && !busy
    Surface(
        color = bg,
        shape = shape,
        border = border,
        modifier = modifier
            .heightIn(min = height)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .let { m -> if (isClassic && variant != OmmeshButtonVariant.GHOST) m.ommeshClassicRaised(c) else m }
            .clickable(enabled = interactive, onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            CompositionLocalProvider(
                LocalContentColor provides defaultContentColor,
                LocalTextStyle provides LocalTextStyle.current.copy(
                    color = defaultContentColor,
                    fontSize = defaultFontSize,
                    lineHeight = TextUnit.Unspecified,
                    fontWeight = if (variant == OmmeshButtonVariant.PRIMARY || c.look == ThemeLook.LCD) {
                        FontWeight.Medium
                    } else {
                        FontWeight.Normal
                    }
                )
            ) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = hPad, vertical = 3.dp)
                        .alpha(if (busy) 0f else 1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
            if (busy) {
                OmmeshSpinner(
                    size = 14.dp,
                    color = if (variant == OmmeshButtonVariant.PRIMARY) c.accentContrast else c.textMuted
                )
            }
        }
    }
}

/**
 * Exact `.icon-button` from `controls.css` (32dp square, 4dp radius, 0.4 alpha when disabled).
 */
@Composable
fun OmmeshIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 32.dp,
    content: @Composable () -> Unit
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(4.dp)
    Box(
        modifier = modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(if (active) c.accentSubtle else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Exact `.search` field from `apps/web/src/styles/screens.css`:
 * 34dp min height, 8dp radius (0dp in LCD/Classic), `--hover` bg, leading SearchIcon, optional trailing note & clear button.
 */
@Composable
fun OmmeshSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    trailingNote: String? = null,
    noteHighlighted: Boolean = false,
    onFocusChange: ((Boolean) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val shape = c.shape(8.dp)
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    Row(
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .background(if (isClassic) c.elevated else c.hover)
            .let { m -> if (isClassic) m.ommeshClassicSunken(c) else m }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                focusRequester.requestFocus()
                keyboardController?.show()
            }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OmmeshIcon(OmmeshIcons.Search, tint = c.textFaint, size = 15.dp)
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = c.textFaint,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(
                    color = c.text,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { st -> onFocusChange?.invoke(st.isFocused) }
            )
        }
        if (!trailingNote.isNullOrBlank()) {
            Text(
                text = trailingNote,
                color = if (noteHighlighted) c.accent else c.textFaint,
                fontSize = 12.sp,
                maxLines = 1
            )
        }
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(c.shape(999.dp))
                    .clickable { onValueChange("") },
                contentAlignment = Alignment.Center
            ) {
                OmmeshIcon(OmmeshIcons.Close, tint = c.textFaint, size = 14.dp)
            }
        }
    }
}

/**
 * Exact `Field` wrapper from `apps/web/src/ui/Field.tsx`: label above, optional hint below.
 */
@Composable
fun OmmeshField(
    label: String,
    hint: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val c = LocalOmmeshColors.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = c.textMuted,
            fontSize = 12.sp,
            lineHeight = 16.sp
        )
        content()
        if (!hint.isNullOrBlank()) {
            Text(
                text = hint,
                color = c.textFaint,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

/**
 * Exact `.input` / `textarea.input` from `apps/web/src/styles/controls.css`:
 * 32dp min height (or auto-growing multiline height), 4dp radius (0dp in LCD/Classic),
 * optional leading prefix (e.g. "#"), trailing slot, monospace mode, and error border.
 */
@Composable
fun OmmeshTextInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    enabled: Boolean = true,
    prefix: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    mono: Boolean = false,
    isError: Boolean = false
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val shape = c.shape(4.dp)
    val effectiveMinLines = if (singleLine) 1 else minLines.coerceAtLeast(1)
    val effectiveMaxLines = if (singleLine) 1 else maxLines.coerceAtLeast(effectiveMinLines)
    val minHeight = if (singleLine) 32.dp else (effectiveMinLines * 20 + 16).dp
    val fontFamily = if (mono) FontFamily.Monospace else null
    val inputLineHeight = if (singleLine) TextUnit.Unspecified else 19.sp
    Row(
        modifier = modifier
            .heightIn(min = minHeight)
            .alpha(if (enabled) 1f else 0.6f)
            .clip(shape)
            .background(if (isClassic) c.elevated else c.bg)
            .let { m ->
                when {
                    isClassic -> m.ommeshClassicSunken(c).let {
                        if (isError) it.border(1.dp, c.danger, shape) else it
                    }
                    else -> m.border(1.dp, if (isError) c.danger else c.borderStrong, shape)
                }
            }
            .padding(start = 10.dp, end = if (trailing != null) 0.dp else 10.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top
    ) {
        if (!prefix.isNullOrEmpty()) {
            Text(
                text = prefix,
                color = c.textFaint,
                fontSize = 13.sp,
                fontFamily = fontFamily,
                modifier = Modifier.padding(end = 2.dp, top = if (singleLine) 0.dp else 8.dp)
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = if (singleLine) 5.dp else 8.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = c.textFaint,
                    fontSize = 13.sp,
                    lineHeight = inputLineHeight,
                    fontFamily = fontFamily,
                    maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                    overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = singleLine,
                minLines = effectiveMinLines,
                maxLines = effectiveMaxLines,
                visualTransformation = visualTransformation,
                textStyle = LocalTextStyle.current.copy(
                    color = c.text,
                    fontSize = 13.sp,
                    lineHeight = inputLineHeight,
                    fontFamily = fontFamily ?: LocalTextStyle.current.fontFamily
                ),
                cursorBrush = SolidColor(if (isError) c.danger else c.accent),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Exact `PasswordInput` from `apps/web/src/ui/Field.tsx`: masked input with an eye button to reveal/hide.
 */
@Composable
fun OmmeshPasswordInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default
) {
    val c = LocalOmmeshColors.current
    var shown by remember { mutableStateOf(false) }
    OmmeshTextInput(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        modifier = modifier,
        enabled = enabled,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        trailing = {
            OmmeshIconButton(
                onClick = { shown = !shown },
                enabled = enabled,
                size = 32.dp
            ) {
                OmmeshIcon(
                    imageVector = if (shown) OmmeshIcons.EyeOff else OmmeshIcons.Eye,
                    tint = if (shown) c.accent else c.textFaint,
                    size = 18.dp
                )
            }
        }
    )
}

data class SegmentedTab(
    val id: String,
    val label: String,
    val icon: ImageVector? = null
)

/**
 * Exact `.segmented` from `apps/web/src/styles/controls.css`: 32dp height, 4dp radius.
 */
@Composable
fun OmmeshSegmentedControl(
    tabs: List<SegmentedTab>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(4.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(shape)
            .border(1.dp, c.borderStrong, shape)
    ) {
        tabs.forEachIndexed { idx, tab ->
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(c.borderStrong)
                )
            }
            val selected = tab.id == selectedId
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (selected) c.selected else Color.Transparent)
                    .clickable { onSelect(tab.id) }
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (tab.icon != null) {
                    OmmeshIcon(
                        imageVector = tab.icon,
                        tint = if (selected) c.text else c.textMuted,
                        size = 15.dp
                    )
                }
                Text(
                    text = tab.label,
                    color = if (selected) c.text else c.textMuted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Exact `.signal-bars` from `apps/web/src/styles/connect-ways.css`.
 * RSSI -> 1..4 bars, or `quiet = true` for empty outlined bars when radio is not heard.
 */
@Composable
fun SignalBars(
    bars: Int,
    large: Boolean = false,
    quiet: Boolean = false,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val totalHeight = if (large) 18.dp else 14.dp
    val barWidth = if (large) 4.dp else 3.dp
    val gap = if (large) 3.dp else 2.dp
    val fractions = floatArrayOf(0.25f, 0.50f, 0.75f, 1.0f)

    Row(
        modifier = modifier.height(totalHeight),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.Bottom
    ) {
        fractions.forEachIndexed { index, frac ->
            val on = !quiet && index < bars
            val barShape = c.shape(1.dp)
            val barMod = Modifier
                .width(barWidth)
                .fillMaxHeight(frac)
                .clip(barShape)
                .let { m ->
                    if (quiet) {
                        m.border(1.dp, c.borderStrong, barShape)
                    } else {
                        m.background(if (on) c.success else c.borderStrong)
                    }
                }
            Box(modifier = barMod)
        }
    }
}

fun rssiToBars(rssi: Int): Int = when {
    rssi >= -60 -> 4
    rssi >= -75 -> 3
    rssi >= -90 -> 2
    else -> 1
}

/**
 * Exact `.group` / `.group-title` / `.group-body` from `apps/web/src/styles/rows.css`.
 */
@Composable
fun OmmeshGroup(
    title: String? = null,
    note: String? = null,
    onSheet: Boolean = false,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val shape = c.shape(10.dp)
    val bodyBg = when {
        isClassic -> c.elevated
        onSheet -> c.bg
        else -> c.panel
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title.uppercase(),
                color = c.textFaint,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.7.sp,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bodyBg)
                .let { m ->
                    when {
                        isClassic -> m.ommeshClassicSunken(c)
                        !onSheet -> m.border(1.dp, c.border, shape)
                        else -> m
                    }
                },
            content = content
        )
        if (!note.isNullOrBlank()) {
            Text(
                text = note,
                color = c.textFaint,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp)
            )
        }
    }
}

@Composable
fun OmmeshRowDivider() {
    val c = LocalOmmeshColors.current
    val dividerColor = if (c.look == ThemeLook.CLASSIC) c.hover else c.border
    HorizontalDivider(color = dividerColor, thickness = 1.dp)
}

/** Exact `AirMark` from `apps/web/src/ui/List.tsx`: marks actions that transmit over LoRa. */
@Composable
fun OmmeshAirMark(modifier: Modifier = Modifier) {
    val c = LocalOmmeshColors.current
    OmmeshIcon(
        imageVector = OmmeshIcons.Air,
        tint = c.warning,
        size = 14.dp,
        modifier = modifier
    )
}

enum class OmmeshRowTone { DEFAULT, ACCENT, WARN, DANGER }

/**
 * Exact `LinkRow` (`.line`) from `apps/web/src/ui/List.tsx` & `rows.css`.
 */
@Composable
fun OmmeshLinkRow(
    icon: ImageVector? = null,
    label: String,
    value: String? = null,
    hint: String? = null,
    danger: Boolean = false,
    showChevron: Boolean = true,
    tone: OmmeshRowTone = if (danger) OmmeshRowTone.DANGER else OmmeshRowTone.DEFAULT,
    labelColorOverride: Color? = null,
    selected: Boolean = false,
    disabled: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val effectiveTone = if (danger) OmmeshRowTone.DANGER else tone
    val labelColor = labelColorOverride ?: when (effectiveTone) {
        OmmeshRowTone.DANGER -> c.danger
        OmmeshRowTone.WARN -> c.warning
        OmmeshRowTone.ACCENT -> c.accent
        OmmeshRowTone.DEFAULT -> c.text
    }
    val iconColor = when (effectiveTone) {
        OmmeshRowTone.DANGER -> c.danger
        OmmeshRowTone.WARN -> c.warning
        OmmeshRowTone.ACCENT -> c.accent
        OmmeshRowTone.DEFAULT -> c.textMuted
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (disabled) 0.45f else 1f)
            .background(if (selected) c.selected else Color.Transparent)
            .let { if (onClick != null && !disabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (leading != null) {
            leading()
        } else if (icon != null) {
            Box(modifier = Modifier.width(20.dp), contentAlignment = Alignment.Center) {
                OmmeshIcon(icon, tint = iconColor, size = 17.dp)
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = labelColor,
                fontSize = 14.sp,
                lineHeight = 18.sp
            )
            if (!hint.isNullOrBlank()) {
                Text(
                    text = hint,
                    color = c.textFaint,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
        if (!value.isNullOrBlank() || trailing != null || showChevron) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!value.isNullOrBlank()) {
                    Text(
                        text = value,
                        color = c.textMuted,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.End,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 195.dp)
                    )
                }
                if (trailing != null) {
                    trailing()
                } else if (showChevron) {
                    OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
                }
            }
        }
    }
}

/** Exact `SwitchRow` from `apps/web/src/ui/List.tsx`. */
@Composable
fun OmmeshSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    hint: String? = null,
    disabled: Boolean = false,
    leading: (@Composable () -> Unit)? = null
) {
    // One labelled switch and one action for the whole row. The thumb is only decoration.
    Box(Modifier.fillMaxWidth().toggleable(checked, enabled = !disabled, role = Role.Switch, onValueChange = onCheckedChange)) {
        OmmeshLinkRow(
            icon = icon, label = label, hint = hint, leading = leading, showChevron = false, disabled = disabled,
            trailing = { OmmeshSwitch(checked = checked, onCheckedChange = null, enabled = !disabled) }
        )
    }
}

/** Exact `ActionRow` from `apps/web/src/ui/List.tsx`: immediate action with optional value, AirMark, or busy spinner. */
@Composable
fun OmmeshActionRow(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    hint: String? = null,
    value: String? = null,
    danger: Boolean = false,
    air: Boolean = false,
    busy: Boolean = false,
    disabled: Boolean = false
) {
    val c = LocalOmmeshColors.current
    val effectiveColor = if (danger) c.danger else c.accent
    if (!busy) {
        OmmeshLinkRow(
            icon = icon,
            label = label,
            hint = hint,
            value = value,
            danger = danger,
            tone = if (danger) OmmeshRowTone.DANGER else OmmeshRowTone.DEFAULT,
            labelColorOverride = effectiveColor,
            showChevron = false,
            disabled = disabled,
            onClick = onClick,
            trailing = if (air) ({ OmmeshAirMark() }) else null
        )
    } else {
        // While waiting on air, keep the countdown and spinner crisp while dimming only the label/icon.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (icon != null) {
                Box(modifier = Modifier.width(20.dp).alpha(0.55f), contentAlignment = Alignment.Center) {
                    OmmeshIcon(icon, tint = if (danger) c.danger else c.textMuted, size = 17.dp)
                }
            }
            Column(modifier = Modifier.weight(1f).alpha(0.55f)) {
                Text(
                    text = label,
                    color = effectiveColor,
                    fontSize = 14.sp,
                    lineHeight = 18.sp
                )
                if (!hint.isNullOrBlank()) {
                    Text(
                        text = hint,
                        color = c.textFaint,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 1.dp)
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!value.isNullOrBlank()) {
                    Text(
                        text = value,
                        color = c.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
                OmmeshSpinner(size = 12.dp, color = c.textMuted)
            }
        }
    }
}

/** Exact `InfoRow` from `apps/web/src/ui/List.tsx`: a read-only label and value, optionally monospace. */
@Composable
fun OmmeshInfoRow(
    label: String,
    value: String,
    icon: ImageVector? = null,
    hint: String? = null,
    mono: Boolean = false,
    maxLines: Int = if (mono) 1 else 2
) {
    val c = LocalOmmeshColors.current
    OmmeshLinkRow(
        icon = icon,
        label = label,
        hint = hint,
        showChevron = false,
        onClick = null,
        trailing = {
            Text(
                text = value,
                color = c.textMuted,
                fontSize = if (mono) 13.sp else 14.sp,
                lineHeight = 18.sp,
                fontFamily = if (mono) FontFamily.Monospace else null,
                textAlign = TextAlign.End,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 185.dp)
            )
        }
    )
}

/** Overload of `OmmeshInfoRow` allowing custom trailing content (e.g., status pill). */
@Composable
fun OmmeshInfoRow(
    label: String,
    icon: ImageVector? = null,
    hint: String? = null,
    trailing: @Composable () -> Unit
) {
    OmmeshLinkRow(
        icon = icon,
        label = label,
        hint = hint,
        showChevron = false,
        onClick = null,
        trailing = trailing
    )
}

/** Exact `ChoiceRow` from `apps/web/src/ui/List.tsx`: radio choice carrying a checkmark when selected. */
@Composable
fun OmmeshChoiceRow(
    label: String,
    checked: Boolean,
    onSelect: () -> Unit,
    icon: ImageVector? = null,
    hint: String? = null,
    value: String? = null,
    disabled: Boolean = false
) {
    val c = LocalOmmeshColors.current
    OmmeshLinkRow(
        icon = icon,
        label = label,
        hint = hint,
        value = value,
        showChevron = false,
        disabled = disabled,
        onClick = onSelect,
        trailing = {
            Box(modifier = Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                if (checked) {
                    OmmeshIcon(OmmeshIcons.Check, tint = c.accent, size = 16.dp)
                }
            }
        }
    )
}

data class OmmeshSelectOption<T>(
    val value: T,
    val label: String,
    val hint: String? = null
)

/**
 * Exact `SelectRow` from `apps/web/src/ui/List.tsx`: a compact settings row displaying the
 * currently chosen value, opening a bottom sheet of `OmmeshChoiceRow` options on tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> OmmeshSelectRow(
    label: String,
    value: T,
    options: List<OmmeshSelectOption<T>>,
    onSelect: (T) -> Unit,
    icon: ImageVector? = null,
    hint: String? = null,
    sheetTitle: String? = null,
    sheetNote: String? = null,
    disabled: Boolean = false
) {
    val c = LocalOmmeshColors.current
    var sheetOpen by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.value == value }?.label ?: value.toString()

    OmmeshLinkRow(
        icon = icon,
        label = label,
        hint = hint,
        value = selectedLabel,
        showChevron = false,
        disabled = disabled,
        onClick = if (!disabled) ({ sheetOpen = true }) else null,
        trailing = null
    )

    if (sheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { sheetOpen = false },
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
                    text = sheetTitle ?: label,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(note = sheetNote, onSheet = true) {
                    options.forEachIndexed { idx, opt ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = opt.label,
                            hint = opt.hint,
                            checked = opt.value == value,
                            onSelect = {
                                sheetOpen = false
                                onSelect(opt.value)
                            }
                        )
                    }
                }
            }
        }
    }
}

/** Exact `StepperRow` from `apps/web/src/ui/List.tsx`: minus/plus buttons with the value between them. */
@Composable
fun OmmeshStepperRow(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    onValueChange: (Int) -> Unit,
    icon: ImageVector? = null,
    hint: String? = null,
    format: ((Int) -> String)? = null,
    disabled: Boolean = false
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(8.dp)
    OmmeshLinkRow(
        icon = icon,
        label = label,
        hint = hint,
        showChevron = false,
        disabled = disabled,
        onClick = null,
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val canDec = !disabled && value > min
                val canInc = !disabled && value < max
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .alpha(if (canDec) 1f else 0.4f)
                        .clip(shape)
                        .background(c.chrome)
                        .clickable(enabled = canDec) { onValueChange(value - 1) },
                    contentAlignment = Alignment.Center
                ) {
                    OmmeshIcon(OmmeshIcons.Minus, tint = c.text, size = 14.dp)
                }
                Text(
                    text = format?.invoke(value) ?: value.toString(),
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.widthIn(min = 44.dp)
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .alpha(if (canInc) 1f else 0.4f)
                        .clip(shape)
                        .background(c.chrome)
                        .clickable(enabled = canInc) { onValueChange(value + 1) },
                    contentAlignment = Alignment.Center
                ) {
                    OmmeshIcon(OmmeshIcons.Plus, tint = c.text, size = 14.dp)
                }
            }
        }
    )
}

/**
 * Exact `.screen-head` from `apps/web/src/styles/screens.css` and Classic Pebble titlebar from `styles/looks.css`.
 */
@Composable
fun OmmeshScreenHead(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val c = LocalOmmeshColors.current
    val topBannerPresent = LocalTopBannerPresent.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val titleColor = if (isClassic) c.accentContrast else c.text
    val subColor = if (isClassic) c.accentContrast.copy(alpha = 0.85f) else c.textMuted
    val headBgModifier = if (isClassic) {
        Modifier.background(
            Brush.horizontalGradient(
                listOf(c.accent, lerp(c.accentContrast, c.accent, 0.35f))
            )
        )
    } else {
        Modifier.background(c.bg)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(headBgModifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .let { m -> if (topBannerPresent) m else m.statusBarsPadding() }
                .heightIn(min = 52.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onBack != null) {
                OmmeshIconButton(onClick = onBack) {
                    OmmeshIcon(OmmeshIcons.Back, tint = if (isClassic) c.accentContrast else c.textMuted, size = 20.dp)
                }
            }
            if (leading != null) {
                leading()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            ) {
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = subColor,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            actions()
        }
        if (!isClassic) {
            HorizontalDivider(color = c.border, thickness = 1.dp)
        }
    }
}

/**
 * Unread count pill badge matching `.badge` in `controls.css`.
 */
@Composable
fun OmmeshBadge(
    count: Int,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val h = if (compact) 16.dp else 18.dp
    val hPad = if (compact) 4.dp else 6.dp
    val fs = if (compact) 10.sp else 11.sp
    Box(
        modifier = modifier
            .height(h)
            .widthIn(min = h)
            .clip(c.shape(999.dp))
            .background(c.accent)
            .padding(horizontal = hPad),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = count.toString(),
            color = c.accentContrast,
            fontSize = fs,
            fontWeight = FontWeight.SemiBold,
            lineHeight = fs
        )
    }
}

/**
 * Unread reaction badge matching `.badge.react` in `controls.css`: 18dp danger circle with filled heart.
 */
@Composable
fun OmmeshReactionBadge(modifier: Modifier = Modifier) {
    val c = LocalOmmeshColors.current
    Box(
        modifier = modifier
            .size(18.dp)
            .clip(c.shape(999.dp))
            .background(c.danger),
        contentAlignment = Alignment.Center
    ) {
        OmmeshIcon(
            imageVector = OmmeshIcons.HeartFilled,
            tint = c.accentContrast,
            size = 10.dp
        )
    }
}

/**
 * Exact `RadioTag` from `apps/web/src/components/RadioTag.tsx` (including AlertIcon on low charge),
 * enhanced as a compact pill switcher with status dot, chevron, and background unread badge when
 * multiple radios are connected simultaneously.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun OmmeshRadioTag(
    name: String,
    batteryPercent: Int?,
    online: Boolean,
    onClick: () -> Unit,
    multiCount: Int = 1,
    backgroundUnread: Int = 0,
    reconnecting: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val isMulti = multiCount >= 2
    val pillShape = if (isMulti) c.shape(999.dp) else c.shape(4.dp)
    val dotColor = when {
        online -> c.success
        reconnecting -> c.warning
        else -> c.danger
    }
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(pillShape)
            .then(
                if (isMulti) {
                    Modifier
                        .background(c.panel)
                        .border(
                            width = 1.dp,
                            color = if (!online) c.danger.copy(alpha = 0.55f) else c.borderStrong,
                            shape = pillShape
                        )
                } else {
                    Modifier
                }
            )
            .then(clickMod)
            .padding(horizontal = if (isMulti) 9.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (!online || isMulti) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(c.shape(999.dp))
                    .background(dotColor)
            )
        }
        Text(
            text = name,
            color = if (online) c.text else c.textMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = if (isMulti) 110.dp else 130.dp)
        )
        if (online && batteryPercent != null) {
            val low = batteryPercent <= 20
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (low) {
                    OmmeshIcon(
                        imageVector = OmmeshIcons.Alert,
                        tint = c.warning,
                        size = 11.dp
                    )
                }
                Text(
                    text = "$batteryPercent%",
                    color = if (low) c.warning else c.textMuted,
                    fontSize = 12.sp
                )
            }
        }
        if (isMulti) {
            OmmeshIcon(
                imageVector = OmmeshIcons.ChevronDown,
                tint = c.textFaint,
                size = 12.dp
            )
            if (backgroundUnread > 0) {
                OmmeshBadge(count = backgroundUnread, compact = true)
            }
        }
    }
}

// ---- Formatting helpers matching `apps/web/src/lib/format.ts` & `geo.ts` ----

private val dayMonthRuFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("d MMM", Locale.forLanguageTag("ru"))
}

private val dayMonthEnFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("d MMM", Locale.US)
}

private fun dayMonthFmt(): SimpleDateFormat =
    if (OmmeshI18n.isRu) dayMonthRuFmt.get()!! else dayMonthEnFmt.get()!!

fun initials(name: String): String {
    var first = '\u0000'
    var second = '\u0000'
    var firstWordSecond = '\u0000'
    var inWord = false
    var wordCount = 0
    for (i in 0 until name.length) {
        val ch = name[i]
        if (ch.isWhitespace()) {
            inWord = false
            continue
        }
        if (!ch.isLetterOrDigit()) continue
        if (!inWord) {
            inWord = true
            wordCount++
            if (wordCount == 1) first = ch
            else if (wordCount == 2) {
                second = ch
                break
            }
        } else if (wordCount == 1 && firstWordSecond == '\u0000') {
            firstWordSecond = ch
        }
    }
    if (first == '\u0000') return "?"
    val c2 = if (second != '\u0000') second else firstWordSecond
    return if (c2 != '\u0000') "${first.uppercaseChar()}${c2.uppercaseChar()}" else first.uppercaseChar().toString()
}

fun trailingEmoji(name: String): String? =
    SharedDomainText.firstEmojiGrapheme(name)

fun formatAgo(unixSeconds: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (unixSeconds <= 0L) return ""
    val ms = unixSeconds * 1000L
    val delta = (nowMs - ms).coerceAtLeast(0L)
    return when {
        delta < 60_000L -> OmmeshI18n.t("common.justNow")
        delta < 3_600_000L -> OmmeshI18n.t("common.minutes", count = (delta / 60_000L).toInt())
        delta < 86_400_000L -> OmmeshI18n.t("common.hours", count = (delta / 3_600_000L).toInt())
        delta < 7 * 86_400_000L -> OmmeshI18n.t("common.days", count = (delta / 86_400_000L).toInt())
        else -> dayMonthFmt().format(Date(ms))
    }
}

/** Exact port of `apps/web/src/lib/format.ts#agoPhrase`: "только что" / "just now", "5 мин назад" / "5 min ago", etc. */
fun formatAgoPhrase(ms: Long?, nowMs: Long = System.currentTimeMillis()): String {
    if (ms == null || ms <= 0L) return OmmeshI18n.t("common.never")
    val delta = (nowMs - ms).coerceAtLeast(0L)
    return when {
        delta < 60_000L -> OmmeshI18n.t("common.justNow")
        delta < 3_600_000L -> OmmeshI18n.t("common.ago", "time" to OmmeshI18n.t("common.minutes", count = (delta / 60_000L).toInt()))
        delta < 86_400_000L -> OmmeshI18n.t("common.ago", "time" to OmmeshI18n.t("common.hours", count = (delta / 3_600_000L).toInt()))
        delta < 7 * 86_400_000L -> OmmeshI18n.t("common.ago", "time" to OmmeshI18n.t("common.days", count = (delta / 86_400_000L).toInt()))
        else -> dayMonthFmt().format(Date(ms))
    }
}

private val dayMonthYearRuFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("ru"))
}

private val dayMonthYearEnFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("d MMM yyyy", Locale.US)
}

private fun dayMonthYearFmt(): SimpleDateFormat =
    if (OmmeshI18n.isRu) dayMonthYearRuFmt.get()!! else dayMonthYearEnFmt.get()!!

fun formatDayLabel(unixSeconds: Long, nowMs: Long = System.currentTimeMillis()): String {
    val calMsg = Calendar.getInstance().apply { timeInMillis = unixSeconds * 1000L }
    val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
    val nowYear = calNow.get(Calendar.YEAR)
    val sameDay = calMsg.get(Calendar.YEAR) == nowYear &&
        calMsg.get(Calendar.DAY_OF_YEAR) == calNow.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return OmmeshI18n.t("common.today")
    calNow.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = calMsg.get(Calendar.YEAR) == calNow.get(Calendar.YEAR) &&
        calMsg.get(Calendar.DAY_OF_YEAR) == calNow.get(Calendar.DAY_OF_YEAR)
    if (yesterday) return OmmeshI18n.t("common.yesterday")
    val fmt = if (calMsg.get(Calendar.YEAR) == nowYear) {
        dayMonthFmt()
    } else {
        dayMonthYearFmt()
    }
    return fmt.format(Date(unixSeconds * 1000L))
}

fun pluralRu(count: Int, one: String, few: String, many: String): String {
    val n = kotlin.math.abs(count) % 100
    val n1 = n % 10
    val word = when {
        n in 11..19 -> many
        n1 == 1 -> one
        n1 in 2..4 -> few
        else -> many
    }
    return "$count $word"
}

fun hasValidPosition(lat: Double, lon: Double): Boolean =
    lat.isFinite() && lon.isFinite() && (lat != 0.0 || lon != 0.0) && lat in -90.0..90.0 && lon in -180.0..180.0

fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
    LosEngine.distanceM(lat1, lon1, lat2, lon2) / 1000.0

fun bearingCompassRu(lat1: Double, lon1: Double, lat2: Double, lon2: Double): String {
    val deg = LosEngine.bearingDeg(lat1, lon1, lat2, lon2)
    val norm = if (deg.isFinite()) ((deg % 360.0) + 360.0) % 360.0 else 0.0
    val keys = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val k = keys[((norm + 22.5) / 45.0).toInt() % 8]
    return OmmeshI18n.t("common.compass.$k")
}

fun formatDistanceRu(km: Double): String = when {
    km < 1.0 -> OmmeshI18n.t("common.meters", "value" to (km * 1000).roundToInt())
    km < 10.0 -> OmmeshI18n.t("common.kilometers", "value" to formatNumberRu(km, 1))
    else -> OmmeshI18n.t("common.kilometers", "value" to km.roundToInt())
}

/** Returns known route hop count (0 = direct, 1..63 = relays), or null when route is unknown/flood (`0xFF`). */
fun routeHopsCount(outPathLen: Int): Int? {
    if (outPathLen == 0xFF || outPathLen < 0) return null
    val hops = outPathLen and 0x3F
    return if (hops in 0..63) hops else null
}

fun routeLabelRu(outPathLen: Int): String? {
    val hops = routeHopsCount(outPathLen) ?: return null
    return when {
        hops == 0 -> OmmeshI18n.t("mesh.hops.direct")
        hops in 1..63 -> OmmeshI18n.t("tools.viaRelays", count = hops)
        else -> null
    }
}

fun nodeKindRu(type: Int): String = when (type) {
    1 -> OmmeshI18n.t("mesh.kind.person")
    2 -> OmmeshI18n.t("mesh.kind.repeater")
    3 -> OmmeshI18n.t("mesh.kind.room")
    4 -> OmmeshI18n.t("mesh.kind.sensor")
    else -> OmmeshI18n.t("mesh.kind.node")
}

fun nodeRoleLabel(
    snapshot: dev.cm4ker.meshnet.app.model.SessionSnapshot?,
    contact: dev.cm4ker.meshnet.app.model.ContactRecord,
    lang: String = OmmeshI18n.currentLang
): String = when {
    contact.type == 2 && dev.cm4ker.meshnet.app.model.SpoolerParsers.isSpoolerOnly(snapshot, contact) ->
        OmmeshI18n.t("mesh.kind.spooler", lang = lang)
    contact.type == 2 && dev.cm4ker.meshnet.app.model.SpoolerParsers.isNodeSpooler(snapshot, contact) ->
        OmmeshI18n.t("mesh.kind.repeaterSpooler", lang = lang)
    else -> nodeKindRu(contact.type)
}

/** Exact port of `apps/web/src/lib/format.ts#ago` ("только что"/"just now", "5 мин"/"5 min", "3 ч"/"3 h", "2 дн."/"2 d", or date). */
fun formatAgoMs(ms: Long?, nowMs: Long = System.currentTimeMillis()): String {
    if (ms == null || ms <= 0L) return OmmeshI18n.t("common.never")
    val delta = (nowMs - ms).coerceAtLeast(0L)
    return when {
        delta < 60_000L -> OmmeshI18n.t("common.justNow")
        delta < 3_600_000L -> OmmeshI18n.t("common.minutes", count = (delta / 60_000L).toInt())
        delta < 86_400_000L -> OmmeshI18n.t("common.hours", count = (delta / 3_600_000L).toInt())
        delta < 7 * 86_400_000L -> OmmeshI18n.t("common.days", count = (delta / 86_400_000L).toInt())
        else -> dayMonthFmt().format(Date(ms))
    }
}

/** Exact port of `apps/web/src/lib/format.ts#clockPast` ("16:34", "Вчера 21:10", "9 дек. 21:10"). */
fun formatClockPastMs(ms: Long?, nowMs: Long = System.currentTimeMillis(), lang: String = OmmeshI18n.currentLang): String? {
    if (ms == null || ms <= 0L) return null
    val cal = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance().apply { timeInMillis = nowMs }
    val sameDay = { a: Calendar, b: Calendar ->
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    }
    val loc = if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US
    val clock = SimpleDateFormat("HH:mm", loc).format(Date(ms))
    if (sameDay(cal, today)) return clock
    val yesterday = Calendar.getInstance().apply { timeInMillis = nowMs - 86_400_000L }
    if (sameDay(cal, yesterday)) return "${OmmeshI18n.t("common.yesterday", lang = lang)} $clock"
    if (cal.get(Calendar.YEAR) == today.get(Calendar.YEAR)) {
        return "${dayMonthFmt().format(Date(ms))} $clock"
    }
    return dayMonthYearFmt().format(Date(ms))
}

/** Remaining seconds until [remoteActive] times out, matching `apps/web/src/lib/remoteWait.ts`. */
fun formatRemoteCountdown(
    remoteActive: RemoteJobRecord?,
    key: String,
    label: String,
    nowMs: Long,
    lang: String = OmmeshI18n.currentLang
): String? {
    if (remoteActive == null) return null
    if (!remoteActive.key.equals(key, ignoreCase = true) || remoteActive.label != label) return null
    val until = remoteActive.untilMs ?: return null
    val secs = ceil((until - nowMs).toDouble() / 1000.0).toInt().coerceAtLeast(1)
    return OmmeshI18n.t("node.unit.seconds", "value" to secs.toString(), lang = lang)
}

/** Live countdown string beside a remote action button; ticks only while that request is on the air. */
@Composable
fun rememberRemoteCountdown(
    remoteActive: RemoteJobRecord?,
    key: String,
    label: String
): String? {
    val lang = LocalOmmeshLang.current
    val active = remoteActive != null &&
        remoteActive.key.equals(key, ignoreCase = true) &&
        remoteActive.label == label &&
        remoteActive.untilMs != null
    var nowMs by remember(remoteActive?.id, remoteActive?.untilMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active, remoteActive?.id, remoteActive?.untilMs) {
        if (!active) return@LaunchedEffect
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(250L)
            nowMs = System.currentTimeMillis()
        }
    }
    return if (active) formatRemoteCountdown(remoteActive, key, label, nowMs, lang) else null
}

/** Exact port of `apps/web/src/lib/format.ts#span` ("40 с"/"40 s", "5 мин"/"5 min", "3 ч"/"3 h", "2 дн."/"2 d"). */
fun formatSpanRu(seconds: Long): String {
    val s = abs(seconds)
    return when {
        s < 60L -> OmmeshI18n.t("common.seconds", count = s.toInt())
        s < 3_600L -> OmmeshI18n.t("common.minutes", count = (s.toDouble() / 60.0).roundToLong().toInt())
        s < 86_400L -> OmmeshI18n.t("common.hours", count = (s.toDouble() / 3_600.0).roundToLong().toInt())
        else -> OmmeshI18n.t("common.days", count = (s.toDouble() / 86_400.0).roundToLong().toInt())
    }
}

/** Exact port of `apps/web/src/lib/format.ts#fullDate` ("15 мая 2024" / "15 May 2024"). */
fun formatFullDateRu(unixSeconds: Long): String =
    dayMonthYearFmt().format(Date(unixSeconds * 1000L))

/** Locale-aware decimal formatting matching Web's `toLocaleString(locale, { useGrouping: false })` (`,` in RU, `.` in EN). */
fun formatNumberRu(value: Double, maxDecimals: Int, minDecimals: Int = maxDecimals): String {
    val ru = OmmeshI18n.isRu
    val symbols = DecimalFormatSymbols(if (ru) Locale.forLanguageTag("ru") else Locale.US).apply {
        decimalSeparator = if (ru) ',' else '.'
    }
    val fmt = DecimalFormat().apply {
        decimalFormatSymbols = symbols
        isGroupingUsed = false
        minimumFractionDigits = minDecimals.coerceAtLeast(0)
        maximumFractionDigits = maxDecimals.coerceAtLeast(minDecimals.coerceAtLeast(0))
    }
    return fmt.format(value)
}

/** Integer with locale thousands grouping matching Web's `n(value)`. */
fun formatCountRu(value: Long): String =
    NumberFormat.getIntegerInstance(OmmeshI18n.currentLocale).format(value)

private val sparkStampRuFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("EEE, HH:mm", Locale.forLanguageTag("ru"))
}

private val sparkStampEnFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("EEE, HH:mm", Locale.US)
}

private fun sparkStampFmt(): SimpleDateFormat =
    if (OmmeshI18n.isRu) sparkStampRuFmt.get()!! else sparkStampEnFmt.get()!!

enum class OmmeshPillTone { DEFAULT, OK, WARN }

/**
 * Exact port of `.pill` / `.pill.ok` / `.pill.warn` from `apps/web/src/styles/nodes.css`.
 */
@Composable
fun OmmeshStatusPill(
    text: String,
    tone: OmmeshPillTone = OmmeshPillTone.DEFAULT,
    icon: ImageVector? = null,
    busy: Boolean = false,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val bg = when (tone) {
        OmmeshPillTone.WARN -> c.warningSubtle
        else -> c.panel
    }
    val borderColor = when (tone) {
        OmmeshPillTone.WARN -> lerp(Color.Transparent, c.warning, 0.40f)
        else -> c.border
    }
    val textColor = when (tone) {
        OmmeshPillTone.WARN -> c.text
        else -> c.textMuted
    }
    val iconColor = when (tone) {
        OmmeshPillTone.WARN -> c.warning
        OmmeshPillTone.OK -> c.success
        OmmeshPillTone.DEFAULT -> c.textMuted
    }
    val shape = c.shape(999.dp)
    Row(
        modifier = modifier
            .heightIn(min = 20.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (busy) {
            OmmeshSpinner(size = 9.dp, strokeWidth = 1.5.dp, color = c.textMuted)
        } else if (icon != null) {
            OmmeshIcon(icon, tint = iconColor, size = 12.dp)
        }
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun remoteJobLabel(raw: String, lang: String): String = when (raw) {
    "sign in" -> OmmeshI18n.t("node.queue.job.signIn", lang = lang)
    "sign in by flood" -> OmmeshI18n.t("node.queue.job.renewWayBack", lang = lang)
    "status" -> OmmeshI18n.t("node.queue.job.status", lang = lang)
    "telemetry" -> OmmeshI18n.t("node.queue.job.telemetry", lang = lang)
    "path discovery" -> OmmeshI18n.t("node.queue.job.pathDiscovery", lang = lang)
    "neighbours" -> OmmeshI18n.t("node.queue.job.neighbours", lang = lang)
    "more neighbours" -> OmmeshI18n.t("node.queue.job.moreNeighbours", lang = lang)
    "discover.neighbors" -> OmmeshI18n.t("node.queue.job.neighbourSearch", lang = lang)
    "neighbor.remove " -> OmmeshI18n.t("node.queue.job.neighbourReset", lang = lang)
    "access list" -> OmmeshI18n.t("node.queue.job.accessList", lang = lang)
    "owner info" -> OmmeshI18n.t("node.queue.job.ownerInfo", lang = lang)
    "meshcore-rs info" -> OmmeshI18n.t("node.queue.job.mcrsInfo", lang = lang)
    "min/max/avg" -> OmmeshI18n.t("node.queue.job.series", lang = lang)
    else -> raw
}

/**
 * Exact port of `QueuePill` (`apps/web/src/components/node/QueuePill.tsx` & `nodes.css`).
 * On mobile/narrow viewports, stays hidden when idle and appears when a remote air job is in flight,
 * showing an interactive `+$queuedCount` badge to drop queued jobs when [queuedCount] > 0.
 */
@Composable
fun OmmeshQueuePill(
    remoteActive: RemoteJobRecord?,
    nodeKey: String,
    contacts: List<ContactRecord>,
    modifier: Modifier = Modifier,
    queuedCount: Int = 0,
    onCancelQueued: (() -> Unit)? = null
) {
    if (remoteActive == null) return
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    var nowMs by remember(remoteActive.id) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(remoteActive.id) {
        while (true) {
            delay(200)
            nowMs = System.currentTimeMillis()
        }
    }
    val prefix = remember(remoteActive.key, nodeKey, contacts) {
        if (remoteActive.key.equals(nodeKey, ignoreCase = true)) {
            ""
        } else {
            val contact = contacts.firstOrNull { it.publicKey.equals(remoteActive.key, ignoreCase = true) }
            "${contact?.name?.ifBlank { remoteActive.key.take(12) } ?: remoteActive.key.take(12)}: "
        }
    }
    val elapsedSec = ((nowMs - remoteActive.startedAtMs).coerceAtLeast(0L) / 1000.0)
    val secsStr = String.format(Locale.US, "%.1f", elapsedSec)
    val secUnit = OmmeshI18n.t("node.unit.seconds", "value" to secsStr, lang = lang)
    val label = "$prefix${remoteJobLabel(remoteActive.label, lang)} · $secUnit"
    val shape = c.shape(999.dp)
    val borderColor = lerp(c.border, c.accent, 0.45f)

    Row(
        modifier = modifier
            .height(26.dp)
            .clip(shape)
            .background(c.accentSubtle)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OmmeshSpinner(size = 11.dp, strokeWidth = 1.6.dp, color = c.textMuted)
        Text(
            text = label,
            color = c.text,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (queuedCount > 0) {
            val dropLabel = OmmeshI18n.t("node.queue.drop", count = queuedCount, lang = lang)
            Text(
                text = "+$queuedCount",
                color = c.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier
                    .clip(c.shape(4.dp))
                    .let { m ->
                        if (onCancelQueued != null) {
                            m.clickable(onClickLabel = dropLabel, onClick = onCancelQueued)
                        } else {
                            m
                        }
                    }
                    .padding(horizontal = 2.dp)
            )
        }
    }
}

/**
 * Exact port of `HeroName` (`apps/web/src/components/HeroName.tsx` & `profile.css`):
 * Name + inline trailing CopyIcon glued to the last grapheme so wrapped lines carry the icon
 * at the end of the final line. Turns into a green CheckIcon for 2s after tapping.
 * When [centered] is true, adds a matching left spacer so single-line names remain visually centered.
 */
@Composable
fun OmmeshHeroName(
    name: String,
    centered: Boolean = true,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    var copied by remember(name) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    val fontSize = if (centered) 22.sp else 17.sp
    val lineHeight = if (centered) 28.sp else 22.sp
    val letterSpacing = if (centered) (-0.22).sp else 0.sp

    val density = LocalDensity.current
    val padWidthSp = with(density) { 22.dp.toSp() }
    val iconHeightSp = with(density) { 16.dp.toSp() }

    val inlineContent = remember(copied, c.textFaint, c.success, padWidthSp, iconHeightSp) {
        mapOf(
            "pad" to InlineTextContent(
                placeholder = Placeholder(
                    width = padWidthSp,
                    height = iconHeightSp,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter
                )
            ) {
                Spacer(modifier = Modifier.width(22.dp))
            },
            "copy" to InlineTextContent(
                placeholder = Placeholder(
                    width = padWidthSp,
                    height = iconHeightSp,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter
                )
            ) {
                Box(
                    modifier = Modifier.padding(start = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    OmmeshIcon(
                        imageVector = if (copied) OmmeshIcons.Check else OmmeshIcons.Copy,
                        tint = if (copied) c.success else c.textFaint,
                        size = 16.dp
                    )
                }
            }
        )
    }

    val annotated = remember(name, centered) {
        buildAnnotatedString {
            if (centered) appendInlineContent("pad", " ")
            append(name)
            // Word joiner keeps the copy icon bound to the final character
            append('\u2060')
            appendInlineContent("copy", "[copy]")
        }
    }

    Box(
        modifier = modifier
            .clip(c.shape(6.dp))
            .clickable {
                copied = true
                onCopy(name)
            }
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart
    ) {
        Text(
            text = annotated,
            inlineContent = inlineContent,
            color = c.text,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = letterSpacing,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start
        )
    }
}

/**
 * Exact port of `Sparkline` (`apps/web/src/components/node/Sparkline.tsx` & `nodes.css`):
 * Area + line + baseline + end dot + touch-drag crosshair scrubbing + range/live caption.
 */
@Composable
fun OmmeshSparkline(
    values: List<Double>,
    times: List<Long>,
    unit: String,
    digits: Int,
    day: Boolean = false,
    modifier: Modifier = Modifier,
    dotBgColor: Color = LocalOmmeshColors.current.panel
) {
    if (values.isEmpty()) return
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    var hoverIndex by remember(values) { mutableIntStateOf(-1) }

    val low = remember(values) { values.minOrNull() ?: 0.0 }
    val high = remember(values) { values.maxOrNull() ?: 0.0 }
    val latestValues by rememberUpdatedState(values)

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp)
                .height(38.dp)
                .pointerInput(values.size) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val count = latestValues.size
                        fun indexForX(px: Float): Int {
                            if (count <= 1) return 0
                            val padX = 4.dp.toPx()
                            val spanW = (size.width - 2 * padX).coerceAtLeast(1f)
                            val frac = ((px - padX) / spanW).coerceIn(0f, 1f)
                            return (frac * (count - 1)).roundToInt().coerceIn(0, count - 1)
                        }
                        hoverIndex = indexForX(down.position.x)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            if (!change.pressed) {
                                hoverIndex = -1
                                break
                            }
                            hoverIndex = indexForX(change.position.x)
                        }
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val px = 4.dp.toPx()
            val py = 5.dp.toPx()

            var minV = low
            var maxV = high
            if (maxV - minV < 1e-6) {
                minV -= 1.0
                maxV += 1.0
            }

            fun xOf(i: Int): Float =
                px + if (values.size == 1) (w - 2 * px) / 2f else (i * (w - 2 * px)) / (values.size - 1)

            fun yOf(v: Double): Float =
                py + ((1.0 - (v - minV) / (maxV - minV)) * (h - 2 * py)).toFloat()

            // Baseline
            drawLine(
                color = c.borderStrong,
                start = Offset(0f, h - 0.5.dp.toPx()),
                end = Offset(w, h - 0.5.dp.toPx()),
                strokeWidth = 1.dp.toPx()
            )

            if (values.size > 1) {
                val linePath = Path()
                val areaPath = Path()
                values.forEachIndexed { idx, v ->
                    val cx = xOf(idx)
                    val cy = yOf(v)
                    if (idx == 0) {
                        linePath.moveTo(cx, cy)
                        areaPath.moveTo(cx, cy)
                    } else {
                        linePath.lineTo(cx, cy)
                        areaPath.lineTo(cx, cy)
                    }
                }
                areaPath.lineTo(xOf(values.lastIndex), h)
                areaPath.lineTo(xOf(0), h)
                areaPath.close()

                drawPath(path = areaPath, color = c.accent.copy(alpha = 0.12f))
                drawPath(
                    path = linePath,
                    color = c.accent,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }

            // End dot
            val lastIdx = values.lastIndex
            val endCenter = Offset(xOf(lastIdx), yOf(values[lastIdx]))
            drawCircle(color = c.accent, radius = 4.dp.toPx(), center = endCenter)
            drawCircle(
                color = dotBgColor,
                radius = 4.dp.toPx(),
                center = endCenter,
                style = Stroke(width = 2.dp.toPx())
            )

            // Interactive scrub crosshair
            if (hoverIndex in values.indices) {
                val hx = xOf(hoverIndex)
                val hy = yOf(values[hoverIndex])
                drawLine(
                    color = c.textFaint,
                    start = Offset(hx, 0f),
                    end = Offset(hx, h),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()), 0f)
                )
                drawCircle(color = dotBgColor, radius = 3.5.dp.toPx(), center = Offset(hx, hy))
                drawCircle(
                    color = c.accent,
                    radius = 3.5.dp.toPx(),
                    center = Offset(hx, hy),
                    style = Stroke(width = 2.dp.toPx())
                )
            }
        }

        val caption = remember(values, times, unit, digits, day, hoverIndex, c.text, c.textFaint, lang) {
            buildAnnotatedString {
                if (hoverIndex in values.indices) {
                    val ts = times.getOrNull(hoverIndex) ?: 0L
                    append(sparkStampFmt().format(Date(ts)))
                    append(" · ")
                    withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.Medium)) {
                        append(formatNumberRu(values[hoverIndex], digits))
                        if (unit.isNotEmpty()) {
                            append(' ')
                            append(unit)
                        }
                    }
                } else if (values.size == 1) {
                    append(OmmeshI18n.t("node.sparkline.one", lang = lang))
                } else {
                    val lowStr = formatNumberRu(low, digits)
                    val highStr = formatNumberRu(high, digits)
                    val full = OmmeshI18n.t(
                        if (day) "node.sparkline.dayRange" else "node.sparkline.range",
                        "low" to lowStr,
                        "high" to highStr,
                        "unit" to unit,
                        count = values.size,
                        lang = lang
                    ).trimEnd()
                    // Highlight low and high numbers in c.text Medium
                    val idxLow = full.indexOf(lowStr)
                    val idxHigh = if (idxLow >= 0) full.indexOf(highStr, idxLow + lowStr.length) else -1
                    if (idxLow >= 0 && idxHigh >= 0) {
                        append(full.substring(0, idxLow))
                        withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.Medium)) {
                            append(lowStr)
                        }
                        append(full.substring(idxLow + lowStr.length, idxHigh))
                        withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.Medium)) {
                            append(highStr)
                        }
                        append(full.substring(idxHigh + highStr.length))
                    } else {
                        append(full)
                    }
                }
            }
        }

        Text(
            text = caption,
            color = c.textFaint,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            modifier = Modifier.heightIn(min = 15.dp)
        )
    }
}
