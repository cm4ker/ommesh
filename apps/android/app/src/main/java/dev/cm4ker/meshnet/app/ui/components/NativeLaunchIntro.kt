package dev.cm4ker.meshnet.app.ui.components

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

private const val BUBBLE_SVG_PATH =
    "M23 15h18a10 10 0 0 1 10 10v11a10 10 0 0 1-10 10H27L15 52V42a10 10 0 0 1-2-6V25a10 10 0 0 1 10-10Z"

// Timeline markers in seconds for the "Mesh Hop Ignition" sequence.
private const val T_LEFT_START = 0.12f
private const val T_LEFT_END = 0.42f
private const val T_SEG1_START = 0.36f
private const val T_SEG1_END = 0.72f
private const val T_APEX_START = 0.68f
private const val T_APEX_END = 0.98f
private const val T_SEG2_START = 0.80f
private const val T_SEG2_END = 1.14f
private const val T_RIGHT_START = 1.08f
private const val T_RIGHT_END = 1.38f
private const val T_BUBBLE_START = 1.12f
private const val T_BUBBLE_END = 1.82f
private const val T_CARD_START = 1.52f
private const val T_CARD_END = 2.04f
private const val T_TEXT_START = 1.68f
private const val T_TEXT_END = 2.24f
private const val T_MIN_HOLD_END = 2.98f
private const val T_POST_MIGRATION_HOLD = 0.72f
private const val T_DISMISS_DURATION = 0.42f
private const val T_SKIP_DISMISS_DURATION = 0.24f
private const val T_SKIP_ALLOW_AFTER = 0.65f

private val ICON_CARD_COLOR = Color(0xFF3B414D)
private val ICON_BLUE_COLOR = Color(0xFF74ADE8)
private val ICON_GREEN_COLOR = Color(0xFFA1C181)

private fun clamp01(value: Float): Float = value.coerceIn(0f, 1f)

private fun rangeProgress(t: Float, start: Float, end: Float): Float =
    clamp01((t - start) / (end - start))

private fun easeOutCubic(x: Float): Float = 1f - (1f - x).pow(3)

private fun easeInOutCubic(x: Float): Float =
    if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f

private fun easeOutBack(x: Float): Float {
    val c1 = 1.70158f
    val c3 = c1 + 1f
    return 1f + c3 * (x - 1f).pow(3) + c1 * (x - 1f).pow(2)
}

private fun springPop(x: Float): Float {
    if (x <= 0f) return 0f
    if (x >= 1f) return 1f
    return (1.0 - exp(-6.5 * x) * cos(10.5 * x)).toFloat()
}

/**
 * First-launch and Capacitor-to-Native upgrade intro ("Mesh Hop Ignition").
 *
 * A LoRa packet hops from the left node to the green repeater apex and onward to the right node,
 * tracing Ommesh's speech-bubble emblem around them. While [migrating] is true the completed mark
 * gently breathes until Capacitor history import finishes, then shows confirmation and fades out
 * directly into the already-mounted workspace or connect screen underneath.
 */
@Composable
fun NativeLaunchIntro(
    migrating: Boolean,
    isUpgrade: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val view = LocalView.current

    val currentMigrating by rememberUpdatedState(migrating)
    val currentOnFinished by rememberUpdatedState(onFinished)

    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }

    var elapsedSec by remember { mutableFloatStateOf(0f) }
    var dismissStartSec by remember { mutableFloatStateOf(-1f) }
    var dismissDurationSec by remember { mutableFloatStateOf(T_DISMISS_DURATION) }
    var migrationDoneAtSec by remember { mutableFloatStateOf(-1f) }
    var userRequestedSkip by remember { mutableStateOf(false) }

    // Respect system "Remove animations": skip immediately when idle, or dismiss as soon as migration completes.
    if (reduceMotion) {
        LaunchedEffect(migrating) {
            if (!migrating) {
                currentOnFinished()
            }
        }
        if (migrating) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .background(c.bg)
                    .statusBarsPadding(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    OmmeshAppIcon(size = 96.dp)
                    Text(
                        text = "Ommesh",
                        color = c.text,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                    IntroStatusPill(
                        label = OmmeshI18n.tr("Переносим чаты и настройки…", "Moving chats and settings…"),
                        done = false,
                        pulsePhase = 0.5f
                    )
                }
            }
        }
        return
    }

    // Track single-shot haptic beats aligned to the three mesh nodes and migration completion.
    LaunchedEffect(Unit) {
        var firedLeft = false
        var firedApex = false
        var firedRight = false
        var firedDone = false
        var startNanos = -1L

        while (true) {
            val frameNanos = withFrameNanos { it }
            if (startNanos < 0L) startNanos = frameNanos
            val t = ((frameNanos - startNanos) / 1_000_000_000.0).toFloat()
            elapsedSec = t

            if (!firedLeft && t >= T_LEFT_START) {
                firedLeft = true
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            if (!firedApex && t >= T_APEX_START) {
                firedApex = true
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    HapticFeedbackConstants.CONTEXT_CLICK
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                view.performHapticFeedback(code)
            }
            if (!firedRight && t >= T_RIGHT_START) {
                firedRight = true
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }

            if (isUpgrade && !currentMigrating && migrationDoneAtSec < 0f) {
                migrationDoneAtSec = t
            }
            if (isUpgrade && !firedDone && migrationDoneAtSec >= 0f && t >= maxOf(migrationDoneAtSec, T_TEXT_START + 0.15f)) {
                firedDone = true
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                view.performHapticFeedback(code)
            }

            // Decide when to begin smooth fade-out into the live app underneath.
            if (dismissStartSec < 0f && !currentMigrating) {
                if (userRequestedSkip && t >= T_SKIP_ALLOW_AFTER) {
                    dismissStartSec = t
                    dismissDurationSec = T_SKIP_DISMISS_DURATION
                } else if (!isUpgrade && t >= T_MIN_HOLD_END) {
                    dismissStartSec = t
                    dismissDurationSec = T_DISMISS_DURATION
                } else if (isUpgrade && migrationDoneAtSec >= 0f) {
                    val readyAt = maxOf(T_MIN_HOLD_END, migrationDoneAtSec + T_POST_MIGRATION_HOLD)
                    if (t >= readyAt) {
                        dismissStartSec = t
                        dismissDurationSec = T_DISMISS_DURATION
                    }
                }
            }

            if (dismissStartSec >= 0f && t >= dismissStartSec + dismissDurationSec) {
                currentOnFinished()
                break
            }
        }
    }

    val t = elapsedSec
    val dismissProgress = if (dismissStartSec >= 0f) {
        easeOutCubic(clamp01((t - dismissStartSec) / dismissDurationSec))
    } else {
        0f
    }
    val overlayAlpha = 1f - dismissProgress
    val overlayScale = 1f + 0.04f * dismissProgress

    val isLcd = c.look == ThemeLook.LCD
    val cardColor = if (isLcd) c.accent else ICON_CARD_COLOR
    val strokeColor = if (isLcd) c.bg else ICON_BLUE_COLOR
    val apexColor = if (isLcd) c.bg else ICON_GREEN_COLOR
    val rippleBlue = if (isLcd) c.accent else c.accent
    val rippleGreen = if (isLcd) c.accent else c.success

    val baseBubblePath = remember { PathParser().parsePathString(BUBBLE_SVG_PATH).toPath() }
    val scaledBubblePath = remember { Path() }
    val trimmedBubblePath = remember { Path() }
    val scaleMatrix = remember { Matrix() }
    val pathMeasure = remember { PathMeasure() }

    val textReveal = easeOutCubic(rangeProgress(t, T_TEXT_START, T_TEXT_END))
    val migrationDone = !migrating
    val pillDone = migrationDone && t >= T_TEXT_START + 0.1f
    val pillLabel = if (migrating) {
        OmmeshI18n.tr("Переносим чаты и настройки…", "Moving chats and settings…")
    } else {
        OmmeshI18n.tr("Чаты и настройки перенесены", "Chats and settings moved")
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = overlayAlpha
                scaleX = overlayScale
                scaleY = overlayScale
            }
            .background(c.bg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !migrating && t >= T_SKIP_ALLOW_AFTER
            ) {
                userRequestedSkip = true
            }
    ) {
        val compactHeight = maxHeight < 520.dp
        val iconDp = if (compactHeight) 88.dp else 114.dp
        val centerYFraction = if (compactHeight) 0.38f else 0.45f
        val textTopDp = (maxHeight * centerYFraction) + (iconDp / 2f) + if (compactHeight) 20.dp else 28.dp

        // Full-bleed Canvas: ambient radio grid, RF hop ripples, packet spark, and animated Ommesh emblem.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h * centerYFraction
            val iconPx = iconDp.toPx()
            val s = iconPx / 64f

            // 1. Subtle ambient RF coordinate grid.
            val gridFade = easeOutCubic(rangeProgress(t, 0f, 0.6f)) *
                (1f - 0.35f * rangeProgress(t, 2.2f, 3.0f))
            if (gridFade > 0.01f) {
                val step = 32.dp.toPx()
                val gridColor = c.accent.copy(alpha = (if (isLcd) 0.09f else 0.055f) * gridFade)
                var x = (w % step) / 2f
                while (x < w) {
                    drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                    x += step
                }
                var y = (h % step) / 2f
                while (y < h) {
                    drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                    y += step
                }
            }

            // Screen positions of the three mesh nodes from the 64x64 viewBox.
            val leftPt = Offset(cx + (23f - 32f) * s, cy + (34f - 32f) * s)
            val apexPt = Offset(cx + (32f - 32f) * s, cy + (25f - 32f) * s)
            val rightPt = Offset(cx + (41f - 32f) * s, cy + (34f - 32f) * s)

            // 2. Soft ambient glow behind the completed icon.
            val glowAlpha = easeOutCubic(rangeProgress(t, T_CARD_START + 0.03f, 2.2f))
            if (glowAlpha > 0.01f && !isLcd) {
                val glowRadius = iconPx * 1.25f
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to c.accent.copy(alpha = 0.22f * glowAlpha),
                            0.55f to c.success.copy(alpha = 0.09f * glowAlpha),
                            1f to Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = glowRadius
                    ),
                    radius = glowRadius,
                    center = Offset(cx, cy)
                )
            }

            // 3. Expanding RF ripples from each node as the packet arrives.
            val leftRip = rangeProgress(t, 0.14f, 0.95f)
            if (leftRip > 0f && leftRip < 1f) {
                drawCircle(
                    color = rippleBlue.copy(alpha = 0.50f * (1f - leftRip)),
                    radius = (6f + 48f * easeOutCubic(leftRip)).dp.toPx(),
                    center = leftPt,
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }

            // Dual sonar ripples from the green repeater apex!
            for (i in 0..1) {
                val rip = rangeProgress(t, 0.70f + i * 0.16f, 1.75f + i * 0.18f)
                if (rip > 0f && rip < 1f) {
                    drawCircle(
                        color = rippleGreen.copy(alpha = (0.55f - i * 0.18f) * (1f - rip)),
                        radius = (8f + 135f * easeOutCubic(rip)).dp.toPx(),
                        center = apexPt,
                        style = Stroke(width = (2.0f - i * 0.6f).dp.toPx())
                    )
                }
            }

            val rightRip = rangeProgress(t, 1.10f, 1.85f)
            if (rightRip > 0f && rightRip < 1f) {
                drawCircle(
                    color = rippleBlue.copy(alpha = 0.45f * (1f - rightRip)),
                    radius = (6f + 54f * easeOutCubic(rightRip)).dp.toPx(),
                    center = rightPt,
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }

            // Gentle periodic breathing sonar if migration takes longer than the base sequence.
            if (migrating && t > 2.2f) {
                val cycle = ((t - 2.2f) % 1.4f) / 1.4f
                drawCircle(
                    color = rippleGreen.copy(alpha = 0.32f * (1f - cycle)),
                    radius = (12f + 92f * easeOutCubic(cycle)).dp.toPx(),
                    center = apexPt,
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }

            // 4. Rounded-square emblem card fading and springing in behind the bubble.
            val cardAlpha = easeOutCubic(rangeProgress(t, T_CARD_START, T_CARD_END))
            if (cardAlpha > 0.01f) {
                val cardScale = 0.86f + 0.14f * easeOutBack(rangeProgress(t, T_CARD_START, T_CARD_END + 0.06f))
                val cardSide = iconPx * cardScale
                val cornerPx = if (c.isSquareLook) 0f else 14f * s * cardScale
                val topLeft = Offset(cx - cardSide / 2f, cy - cardSide / 2f)
                drawRoundRect(
                    color = cardColor.copy(alpha = cardAlpha),
                    topLeft = topLeft,
                    size = Size(cardSide, cardSide),
                    cornerRadius = CornerRadius(cornerPx, cornerPx)
                )
                drawRoundRect(
                    color = strokeColor.copy(alpha = 0.16f * cardAlpha),
                    topLeft = topLeft,
                    size = Size(cardSide, cardSide),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = Stroke(width = 1.dp.toPx())
                )
            }

            // 5. Speech bubble contour tracing around all three nodes.
            val bubbleProgress = easeInOutCubic(rangeProgress(t, T_BUBBLE_START, T_BUBBLE_END))
            if (bubbleProgress > 0.005f) {
                scaledBubblePath.reset()
                scaledBubblePath.addPath(baseBubblePath)
                scaleMatrix.reset()
                scaleMatrix.translate(cx - 32f * s, cy - 32f * s)
                scaleMatrix.scale(s, s)
                scaledBubblePath.transform(scaleMatrix)

                val strokeStyle = Stroke(
                    width = 3.5f * s,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
                if (bubbleProgress >= 0.999f) {
                    drawPath(path = scaledBubblePath, color = strokeColor, style = strokeStyle)
                } else {
                    pathMeasure.setPath(scaledBubblePath, forceClosed = false)
                    trimmedBubblePath.reset()
                    pathMeasure.getSegment(
                        startDistance = 0f,
                        stopDistance = pathMeasure.length * bubbleProgress,
                        destination = trimmedBubblePath,
                        startWithMoveTo = true
                    )
                    drawPath(path = trimmedBubblePath, color = strokeColor, style = strokeStyle)
                }
            }

            // 6. Hop links: left -> apex -> right.
            val seg1 = easeInOutCubic(rangeProgress(t, T_SEG1_START, T_SEG1_END))
            if (seg1 > 0.005f) {
                drawLine(
                    color = strokeColor,
                    start = leftPt,
                    end = Offset(
                        leftPt.x + (apexPt.x - leftPt.x) * seg1,
                        leftPt.y + (apexPt.y - leftPt.y) * seg1
                    ),
                    strokeWidth = 2.5f * s,
                    cap = StrokeCap.Round
                )
            }

            val seg2 = easeInOutCubic(rangeProgress(t, T_SEG2_START, T_SEG2_END))
            if (seg2 > 0.005f) {
                drawLine(
                    color = strokeColor,
                    start = apexPt,
                    end = Offset(
                        apexPt.x + (rightPt.x - apexPt.x) * seg2,
                        apexPt.y + (rightPt.y - apexPt.y) * seg2
                    ),
                    strokeWidth = 2.5f * s,
                    cap = StrokeCap.Round
                )
            }

            // 7. Three nodes with spring bloom + apex highlight pulse.
            val leftScale = springPop(rangeProgress(t, T_LEFT_START, T_LEFT_END))
            if (leftScale > 0.01f) {
                drawCircle(color = strokeColor, radius = 3.5f * s * leftScale, center = leftPt)
            }

            val rightScale = springPop(rangeProgress(t, T_RIGHT_START, T_RIGHT_END))
            if (rightScale > 0.01f) {
                drawCircle(color = strokeColor, radius = 3.5f * s * rightScale, center = rightPt)
            }

            val apexScale = springPop(rangeProgress(t, T_APEX_START, T_APEX_END))
            if (apexScale > 0.01f) {
                val apexPulse = rangeProgress(t, 0.70f, 1.25f)
                if (apexPulse > 0.01f && apexPulse < 1f && !isLcd) {
                    drawCircle(
                        color = apexColor.copy(alpha = 0.36f * (1f - apexPulse)),
                        radius = (3.5f + 10f * apexPulse) * s,
                        center = apexPt
                    )
                }
                drawCircle(color = apexColor, radius = 3.5f * s * apexScale, center = apexPt)
            }

            // 8. Traveling LoRa packet spark along active hop segments.
            if (seg1 > 0.03f && seg1 < 0.97f) {
                val spark = Offset(
                    leftPt.x + (apexPt.x - leftPt.x) * seg1,
                    leftPt.y + (apexPt.y - leftPt.y) * seg1
                )
                drawCircle(color = apexColor.copy(alpha = 0.92f), radius = 3.2f * s, center = spark)
            }
            if (seg2 > 0.03f && seg2 < 0.97f) {
                val spark = Offset(
                    apexPt.x + (rightPt.x - apexPt.x) * seg2,
                    apexPt.y + (rightPt.y - apexPt.y) * seg2
                )
                drawCircle(color = strokeColor.copy(alpha = 0.95f), radius = 3.2f * s, center = spark)
            }
        }

        // Brand typography and native/migration status pill positioned cleanly below the emblem.
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = textTopDp, start = 28.dp, end = 28.dp)
                .graphicsLayer {
                    alpha = textReveal
                    translationY = (1f - textReveal) * 18.dp.toPx()
                },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Ommesh",
                color = c.text,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                textAlign = TextAlign.Center
            )
            if (isUpgrade) {
                Spacer(modifier = Modifier.height(18.dp))
                val pulsePhase = ((sin(t * 2.0 * PI / 1.1) + 1.0) * 0.5).toFloat()
                IntroStatusPill(
                    label = pillLabel,
                    done = pillDone,
                    pulsePhase = pulsePhase
                )
            }
        }
    }
}

@Composable
private fun IntroStatusPill(
    label: String,
    done: Boolean,
    pulsePhase: Float
) {
    val c = LocalOmmeshColors.current
    val isLcd = c.look == ThemeLook.LCD
    val pillShape = c.shape(999.dp)

    val bgTarget = if (done) c.success.copy(alpha = if (isLcd) 0.20f else 0.14f) else c.panel
    val borderTarget = if (done) c.success.copy(alpha = 0.52f) else c.border
    val textTarget = if (done) (if (isLcd) c.text else c.success) else c.text

    val bgColor by animateColorAsState(bgTarget, animationSpec = tween(260), label = "pillBg")
    val borderColor by animateColorAsState(borderTarget, animationSpec = tween(260), label = "pillBorder")
    val textColor by animateColorAsState(textTarget, animationSpec = tween(260), label = "pillText")

    Row(
        modifier = Modifier
            .clip(pillShape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = pillShape)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Canvas(modifier = Modifier.size(12.dp)) {
            val mid = Offset(size.width / 2f, size.height / 2f)
            if (done) {
                val check = Path().apply {
                    moveTo(size.width * 0.14f, size.height * 0.52f)
                    lineTo(size.width * 0.42f, size.height * 0.78f)
                    lineTo(size.width * 0.88f, size.height * 0.24f)
                }
                drawPath(
                    path = check,
                    color = if (isLcd) c.text else c.success,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            } else {
                drawCircle(
                    color = c.accent.copy(alpha = 0.45f + 0.55f * pulsePhase),
                    radius = (3.2f + 1.2f * pulsePhase).dp.toPx(),
                    center = mid
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}
