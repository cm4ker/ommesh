package dev.cm4ker.meshnet.app.ui.components

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.OmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicRaised
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private enum class BurstStyle { PEONY, WILLOW, MESH, CRACKLE }

private const val MAX_TRAIL = 10

private class FireworkRocket(
    val startX: Float,
    val startY: Float,
    val targetX: Float,
    val targetY: Float,
    val arcBend: Float,
    val color: Color,
    val secondary: Color,
    val style: BurstStyle,
    val grand: Boolean,
    val interactive: Boolean,
    val duration: Float
) {
    var x: Float = startX
    var y: Float = startY
    var elapsed: Float = 0f
    val trailX = FloatArray(MAX_TRAIL)
    val trailY = FloatArray(MAX_TRAIL)
    var trailHead: Int = 0
    var trailCount: Int = 0
}

private class FireworkSpark(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val trailCap: Int,
    val color: Color,
    val sizePx: Float,
    val life: Float,
    val drag: Float,
    val gravity: Float,
    val twinkle: Boolean,
    val phase: Float,
    val glitter: Boolean
) {
    var age: Float = 0f
    val trailX = FloatArray(trailCap).also { it[0] = x }
    val trailY = FloatArray(trailCap).also { it[0] = y }
    var trailHead: Int = 1 % trailCap
    var trailCount: Int = 1
}

private class PulseRing(
    val x: Float,
    val y: Float,
    val startRadius: Float,
    val maxRadius: Float,
    val color: Color,
    var age: Float,
    val life: Float,
    val widthPx: Float,
    val meshGlyph: Boolean,
    val accentColor: Color
)

private class FlashHalo(
    val x: Float,
    val y: Float,
    val radius: Float,
    val color: Color,
    val life: Float
) {
    var age: Float = 0f
}

private data class SkyStar(
    val xFrac: Float,
    val yFrac: Float,
    val rDp: Float,
    val phase: Float,
    val speed: Float
)

private const val DEFAULT_DURATION_SEC = 14.0f
private const val FADE_OUT_SEC = 0.7f
private const val REDUCED_DURATION_SEC = 10.5f
private const val MAX_SPARKS = 320

private fun shellPalettes(c: OmmeshColors): List<Pair<Color, Color>> {
    if (c.look == ThemeLook.LCD) {
        return listOf(c.text to c.borderStrong)
    }
    return listOf(
        Color(0xFFFFD166) to Color(0xFFFF9F43),
        Color(0xFFFF6B9D) to Color(0xFFFFD166),
        Color(0xFF64DFDF) to c.accent,
        Color(0xFFC77DFF) to Color(0xFFFF85A1),
        c.accent to c.success,
        Color(0xFFFFBE0B) to Color(0xFFFB5607),
        Color(0xFF80ED99) to Color(0xFF56CFE1)
    )
}

private fun pickSkyTarget(w: Float, h: Float, rng: Random, lane: String? = null): Offset {
    return when (lane) {
        "left" -> Offset(w * (0.14f + rng.nextFloat() * 0.21f), h * (0.15f + rng.nextFloat() * 0.25f))
        "right" -> Offset(w * (0.65f + rng.nextFloat() * 0.21f), h * (0.15f + rng.nextFloat() * 0.25f))
        "center" -> Offset(w * (0.37f + rng.nextFloat() * 0.26f), h * (0.13f + rng.nextFloat() * 0.14f))
        else -> {
            val x = w * (0.13f + rng.nextFloat() * 0.74f)
            val nearCenter = abs(x - w * 0.5f) < minOf(w * 0.28f, 320f)
            val y = if (nearCenter) {
                h * (0.12f + rng.nextFloat() * 0.15f)
            } else {
                h * (0.15f + rng.nextFloat() * 0.34f)
            }
            Offset(x, y)
        }
    }
}

/**
 * Full-screen New Year celebration overlay for native Android:
 * live Jetpack Compose Canvas fireworks with zero-allocation FloatArray comet
 * trails, Ommesh RF mesh-hop starbursts, interactive tap-to-burst rockets, soft
 * procedural sound respecting DND and silent mode, haptics, and a calm
 * reduced-motion fallback.
 */
@Composable
fun NewYearOverlay(
    year: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val view = LocalView.current
    val prefs by AppSettingsStore.prefs.collectAsState()
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }

    var soundOn by remember { mutableStateOf(isFireworkSoundAllowed(context, AppSettingsStore.current)) }
    val currentSoundOn by rememberUpdatedState(soundOn)
    val audio = remember { AndroidFireworksAudio() }
    DisposableEffect(Unit) {
        onDispose { audio.dispose() }
    }

    var closing by remember { mutableStateOf(false) }
    var dismissStartSec by remember { mutableFloatStateOf(-1f) }
    var elapsedSec by remember { mutableFloatStateOf(0f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var frameTick by remember { mutableLongStateOf(0L) }

    val beginClose = remember {
        {
            if (!closing) {
                closing = true
                dismissStartSec = elapsedSec
            }
        }
    }

    BackHandler(onBack = beginClose)

    // Reduced-motion mode: calm glowing backdrop and auto-close without bursts.
    if (reduceMotion) {
        LaunchedEffect(Unit) {
            delay((REDUCED_DURATION_SEC * 1000).toLong())
            currentOnDismiss()
        }
        LaunchedEffect(closing) {
            if (closing) {
                currentOnDismiss()
            }
        }
        val scrimColor = if (c.look == ThemeLook.LCD) {
            c.bg.copy(alpha = 0.78f)
        } else {
            Color.Black.copy(alpha = if (c.isDark) 0.48f else 0.62f)
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(scrimColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = beginClose
                ),
            contentAlignment = Alignment.Center
        ) {
            NewYearGreetingCard(
                year = year,
                reducedMotion = true,
                soundOn = false,
                onToggleSound = {},
                onClose = beginClose
            )
        }
        return
    }

    val palettes = remember(c) { shellPalettes(c) }
    val isLcd = c.look == ThemeLook.LCD
    val rockets = remember { ArrayList<FireworkRocket>(12) }
    val sparks = remember { ArrayList<FireworkSpark>(MAX_SPARKS) }
    val rings = remember { ArrayList<PulseRing>(10) }
    val halos = remember { ArrayList<FlashHalo>(10) }
    val rng = remember { Random(System.nanoTime()) }
    val stars = remember {
        List(30) {
            SkyStar(
                xFrac = rng.nextFloat(),
                yFrac = rng.nextFloat() * 0.80f,
                rDp = 0.8f + rng.nextFloat() * 1.4f,
                phase = rng.nextFloat() * (2f * PI.toFloat()),
                speed = 1.4f + rng.nextFloat() * 2.2f
            )
        }
    }

    val lastHapticMs = remember { mutableLongStateOf(0L) }
    val autoEndAtSec = remember { mutableFloatStateOf(DEFAULT_DURATION_SEC) }
    val pendingTaps = remember { ArrayList<Offset>() }

    fun fireHaptic(strong: Boolean) {
        if (!prefs.notifyVibrate) return
        val now = System.currentTimeMillis()
        if (!strong && now - lastHapticMs.longValue < 380L) return
        lastHapticMs.longValue = now
        val code = if (strong && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            HapticFeedbackConstants.CONTEXT_CLICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(code)
    }

    fun launchRocket(
        w: Float,
        h: Float,
        targetX: Float,
        targetY: Float,
        style: BurstStyle = BurstStyle.entries[rng.nextInt(BurstStyle.entries.size)],
        grand: Boolean = false,
        primary: Color? = null,
        secondary: Color? = null,
        interactive: Boolean = false,
        durationOverride: Float? = null
    ) {
        val pair = if (style == BurstStyle.MESH) c.accent to c.success else palettes[rng.nextInt(palettes.size)]
        val col1 = if (isLcd) c.text else (primary ?: pair.first)
        val col2 = if (isLcd) c.borderStrong else (secondary ?: pair.second)
        val spread = minOf(150f, w * 0.22f)
        val startX = (targetX + (rng.nextFloat() - 0.5f) * spread).coerceIn(w * 0.08f, w * 0.92f)
        val startY = h + 16f
        val dur = durationOverride ?: if (interactive) 0.36f else 0.44f + rng.nextFloat() * 0.16f
        rockets.add(
            FireworkRocket(
                startX = startX,
                startY = startY,
                targetX = targetX,
                targetY = targetY,
                arcBend = (rng.nextFloat() - 0.5f) * 56f,
                color = col1,
                secondary = col2,
                style = style,
                grand = grand,
                interactive = interactive,
                duration = dur
            )
        )
        if (currentSoundOn) audio.playLaunch()
    }

    fun emitBurst(
        w: Float,
        h: Float,
        density: Float,
        x: Float,
        y: Float,
        style: BurstStyle,
        primary: Color,
        secondary: Color,
        grand: Boolean,
        interactive: Boolean
    ) {
        val compact = minOf(w, h) / density < 520f
        val scale = (if (compact) 0.84f else 1.05f) * (if (grand) 1.22f else 1.0f) * density
        val count = when {
            style == BurstStyle.WILLOW -> if (grand) 56 else 42
            style == BurstStyle.MESH -> if (grand) 50 else 38
            grand -> 64
            else -> 48
        }

        if (!isLcd) {
            halos.add(
                FlashHalo(
                    x = x,
                    y = y,
                    radius = (if (grand) 124f else 92f) * scale,
                    color = primary,
                    life = 0.42f
                )
            )
        }

        if (style == BurstStyle.MESH) {
            rings.add(
                PulseRing(
                    x = x,
                    y = y,
                    startRadius = 8f * density,
                    maxRadius = (if (grand) 148f else 112f) * scale,
                    color = c.success,
                    age = 0f,
                    life = 1.00f,
                    widthPx = 2.6f * density,
                    meshGlyph = true,
                    accentColor = c.accent
                )
            )
            rings.add(
                PulseRing(
                    x = x,
                    y = y,
                    startRadius = 5f * density,
                    maxRadius = (if (grand) 108f else 80f) * scale,
                    color = c.accent,
                    age = -0.09f,
                    life = 0.82f,
                    widthPx = 1.8f * density,
                    meshGlyph = false,
                    accentColor = c.accent
                )
            )
        } else if (style == BurstStyle.CRACKLE) {
            rings.add(
                PulseRing(
                    x = x,
                    y = y,
                    startRadius = 6f * density,
                    maxRadius = 68f * scale,
                    color = secondary,
                    age = 0f,
                    life = 0.50f,
                    widthPx = 1.6f * density,
                    meshGlyph = false,
                    accentColor = primary
                )
            )
        }

        if (sparks.size + count > MAX_SPARKS) {
            val trim = (sparks.size + count - MAX_SPARKS).coerceAtMost(sparks.size)
            repeat(trim) { sparks.removeAt(0) }
        }

        val trailCap = if (style == BurstStyle.WILLOW) MAX_TRAIL else 7
        for (i in 0 until count) {
            val ratio = i.toFloat() / count.toFloat()
            val angle = if (style == BurstStyle.MESH) {
                ratio * (2f * PI.toFloat()) + if (i % 2 == 0) 0f else 0.06f
            } else {
                ratio * (2f * PI.toFloat()) + (rng.nextFloat() - 0.5f) * 0.22f
            }
            val band = when {
                style == BurstStyle.CRACKLE && i % 3 == 0 -> 0.56f
                style == BurstStyle.CRACKLE -> 0.92f + rng.nextFloat() * 0.22f
                style == BurstStyle.MESH -> if (i % 2 == 0) 1.06f else 0.68f
                else -> 0.42f + rng.nextFloat() * 0.72f
            }
            val speed = (if (style == BurstStyle.WILLOW) 190f else 255f) * scale * band
            val color = when {
                isLcd -> if (i % 3 == 0) secondary else primary
                i % 4 == 0 -> secondary
                i % 9 == 0 -> Color(0xFFFFF6DC)
                else -> primary
            }
            sparks.add(
                FireworkSpark(
                    x = x,
                    y = y,
                    vx = cos(angle) * speed,
                    vy = sin(angle) * speed,
                    trailCap = trailCap,
                    color = color,
                    sizePx = ((if (style == BurstStyle.WILLOW) 2.4f else 2.7f) + rng.nextFloat() * 1.3f) * density,
                    life = (if (style == BurstStyle.WILLOW) 1.80f else 1.25f) + rng.nextFloat() * 0.55f,
                    drag = if (style == BurstStyle.WILLOW) 0.964f else 0.952f,
                    gravity = (if (style == BurstStyle.WILLOW) 128f else 96f) * density,
                    twinkle = style == BurstStyle.CRACKLE || style == BurstStyle.WILLOW || rng.nextFloat() < 0.48f,
                    phase = rng.nextFloat() * (2f * PI.toFloat()),
                    glitter = style == BurstStyle.CRACKLE && i % 5 == 0
                )
            )
        }

        if (currentSoundOn) {
            val soundKind = when {
                style == BurstStyle.MESH -> FireworkSoundKind.MESH
                grand -> FireworkSoundKind.GRAND
                else -> FireworkSoundKind.NORMAL
            }
            audio.playBurst(soundKind)
        }
        fireHaptic(strong = interactive || grand)
    }

    val density = context.resources.displayMetrics.density

    LaunchedEffect(Unit) {
        var lastNanos = -1L
        var openingStage = 0
        var nextVolleyAt = 1.55f
        var finaleDone = false

        while (true) {
            val now = withFrameNanos { it }
            val dt = if (lastNanos < 0L) 0.016f else ((now - lastNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
            lastNanos = now
            elapsedSec += dt
            val t = elapsedSec

            val w = canvasSize.width.toFloat()
            val h = canvasSize.height.toFloat()

            if (w > 0f && h > 0f) {
                if (pendingTaps.isNotEmpty() && !closing) {
                    val copy = ArrayList(pendingTaps)
                    pendingTaps.clear()
                    for (tap in copy) {
                        val tx = tap.x.coerceIn(24f * density, w - 24f * density)
                        val ty = tap.y.coerceIn(24f * density, h * 0.82f)
                        launchRocket(w, h, tx, ty, grand = rng.nextFloat() < 0.42f, interactive = true)
                        autoEndAtSec.floatValue = maxOf(autoEndAtSec.floatValue, t + 4.8f)
                    }
                }

                if (!closing) {
                    if (openingStage == 0 && t >= 0.02f) {
                        openingStage = 1
                        val p = pickSkyTarget(w, h, rng, "left")
                        launchRocket(w, h, p.x, p.y, BurstStyle.PEONY, grand = true, primary = Color(0xFFFFD166), secondary = Color(0xFFFF6B9D), durationOverride = 0.36f)
                    }
                    if (openingStage == 1 && t >= 0.18f) {
                        openingStage = 2
                        val p = pickSkyTarget(w, h, rng, "right")
                        launchRocket(w, h, p.x, p.y, BurstStyle.WILLOW, grand = true, primary = Color(0xFFFFBE0B), secondary = Color(0xFFFFF2CC), durationOverride = 0.36f)
                    }
                    if (openingStage == 2 && t >= 0.40f) {
                        openingStage = 3
                        val p = pickSkyTarget(w, h, rng, "center")
                        launchRocket(w, h, p.x, p.y, BurstStyle.MESH, grand = true, primary = c.accent, secondary = c.success, durationOverride = 0.36f)
                    }
                    if (t >= nextVolleyAt && t < 7.6f) {
                        nextVolleyAt = t + 0.88f + rng.nextFloat() * 0.44f
                        val p = pickSkyTarget(w, h, rng)
                        launchRocket(w, h, p.x, p.y)
                        if (rng.nextFloat() < 0.40f) {
                            val p2 = pickSkyTarget(w, h, rng, if (p.x < w * 0.5f) "right" else "left")
                            launchRocket(w, h, p2.x, p2.y)
                        }
                    }
                    if (!finaleDone && t >= 8.0f) {
                        finaleDone = true
                        val left = pickSkyTarget(w, h, rng, "left")
                        val center = pickSkyTarget(w, h, rng, "center")
                        val right = pickSkyTarget(w, h, rng, "right")
                        launchRocket(w, h, left.x, left.y, BurstStyle.WILLOW, grand = true, primary = Color(0xFFFFD166), secondary = Color(0xFFFF9F43))
                        launchRocket(w, h, center.x, center.y, BurstStyle.MESH, grand = true, primary = c.accent, secondary = c.success)
                        launchRocket(w, h, right.x, right.y, BurstStyle.CRACKLE, grand = true, primary = Color(0xFFFF6B9D), secondary = Color(0xFF64DFDF))
                    }
                    if (t >= autoEndAtSec.floatValue) {
                        closing = true
                        dismissStartSec = t
                    }
                }

                // Update halos
                var i = halos.size - 1
                while (i >= 0) {
                    val halo = halos[i]
                    halo.age += dt
                    if (halo.age >= halo.life) halos.removeAt(i)
                    i--
                }

                // Update sonar rings
                i = rings.size - 1
                while (i >= 0) {
                    val ring = rings[i]
                    ring.age += dt
                    if (ring.age >= ring.life) rings.removeAt(i)
                    i--
                }

                // Update rising rockets (circular FloatArray trail, zero allocations)
                i = rockets.size - 1
                while (i >= 0) {
                    val r = rockets[i]
                    r.elapsed += dt
                    val p = (r.elapsed / r.duration).coerceIn(0f, 1f)
                    val ease = 1f - (1f - p).pow(2.2f)
                    r.x = r.startX + (r.targetX - r.startX) * ease + sin(p * PI.toFloat()) * r.arcBend
                    r.y = r.startY + (r.targetY - r.startY) * ease
                    r.trailX[r.trailHead] = r.x
                    r.trailY[r.trailHead] = r.y
                    r.trailHead = (r.trailHead + 1) % MAX_TRAIL
                    if (r.trailCount < MAX_TRAIL) r.trailCount++
                    if (p >= 1f) {
                        rockets.removeAt(i)
                        emitBurst(w, h, density, r.targetX, r.targetY, r.style, r.color, r.secondary, r.grand, r.interactive)
                    }
                    i--
                }

                // Update sparks (circular FloatArray trail, zero allocations)
                val dampScale = dt * 60f
                i = sparks.size - 1
                while (i >= 0) {
                    val s = sparks[i]
                    s.age += dt
                    if (s.age >= s.life) {
                        sparks.removeAt(i)
                    } else {
                        val damp = s.drag.pow(dampScale)
                        s.vx *= damp
                        s.vy = s.vy * damp + s.gravity * dt
                        s.x += s.vx * dt
                        s.y += s.vy * dt
                        s.trailX[s.trailHead] = s.x
                        s.trailY[s.trailHead] = s.y
                        s.trailHead = (s.trailHead + 1) % s.trailCap
                        if (s.trailCount < s.trailCap) s.trailCount++
                    }
                    i--
                }
            }

            frameTick = now

            if (dismissStartSec >= 0f && t >= dismissStartSec + FADE_OUT_SEC) {
                currentOnDismiss()
                break
            }
        }
    }

    val fadeIn = (elapsedSec / 0.42f).coerceIn(0f, 1f)
    val fadeOut = if (dismissStartSec >= 0f) {
        1f - ((elapsedSec - dismissStartSec) / FADE_OUT_SEC).coerceIn(0f, 1f)
    } else {
        1f
    }
    val overlayAlpha = fadeIn * fadeOut
    val cardReveal = ((elapsedSec - 0.14f) / 0.48f).coerceIn(0f, 1f)
    val cardEase = 1f - (1f - cardReveal).pow(3)

    val scrimColor = when {
        isLcd -> c.bg.copy(alpha = 0.78f)
        c.isDark -> Color.Black.copy(alpha = 0.48f)
        else -> Color.Black.copy(alpha = 0.64f)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = overlayAlpha }
            .background(scrimColor)
            .onSizeChanged { canvasSize = it }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    pendingTaps.add(offset)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (frameTick == -1L) return@Canvas
            val w = size.width
            val h = size.height
            val t = elapsedSec
            val gridPx = 3.dp.toPx()
            val smallPx = 2.dp.toPx()

            // 1. Twinkling stars.
            val starBase = if (isLcd) c.text else Color(0xFFFFF6DC)
            for (s in stars) {
                val pulse = 0.25f + 0.55f * (0.5f + 0.5f * sin(t * s.speed + s.phase))
                val sx = s.xFrac * w
                val sy = s.yFrac * h
                val col = starBase.copy(alpha = (pulse * (if (isLcd) 0.45f else 0.72f)).coerceIn(0f, 1f))
                if (isLcd) {
                    val px = (sx / gridPx).roundToInt() * gridPx
                    val py = (sy / gridPx).roundToInt() * gridPx
                    drawRect(col, Offset(px, py), Size(smallPx, smallPx))
                } else {
                    drawCircle(col, s.rDp.dp.toPx(), Offset(sx, sy))
                }
            }

            // 2. Soft radial flash halos.
            for (halo in halos) {
                val k = (1f - halo.age / halo.life).coerceIn(0f, 1f)
                val r = halo.radius * (0.42f + 0.58f * (1f - k))
                if (r > 1f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(halo.color.copy(alpha = 0.34f * k * k), Color.Transparent),
                            center = Offset(halo.x, halo.y),
                            radius = r
                        ),
                        radius = r,
                        center = Offset(halo.x, halo.y)
                    )
                }
            }

            // 3. Expanding Ommesh RF sonar rings & glowing 3-node hop emblem.
            for (ring in rings) {
                if (ring.age < 0f) continue
                val p = (ring.age / ring.life).coerceIn(0f, 1f)
                val ease = 1f - (1f - p).pow(3)
                val rad = ring.startRadius + (ring.maxRadius - ring.startRadius) * ease
                val col = (if (isLcd) c.text else ring.color).copy(alpha = (1f - p) * (if (isLcd) 0.78f else 0.72f))
                drawCircle(
                    color = col,
                    radius = rad,
                    center = Offset(ring.x, ring.y),
                    style = Stroke(width = maxOf(1f, ring.widthPx * (1f - p * 0.45f)))
                )
                if (ring.meshGlyph && p < 0.72f) {
                    val ga = ((1f - p / 0.72f) * 0.85f).coerceIn(0f, 1f)
                    val span = (18f + 14f * ease) * density
                    val leftPt = Offset(ring.x - span, ring.y + span * 0.55f)
                    val apexPt = Offset(ring.x, ring.y - span * 0.55f)
                    val rightPt = Offset(ring.x + span, ring.y + span * 0.55f)
                    val lineCol = (if (isLcd) c.text else ring.accentColor).copy(alpha = ga)
                    val apexCol = (if (isLcd) c.text else ring.color).copy(alpha = ga)
                    drawLine(lineCol, leftPt, apexPt, strokeWidth = 2.2.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(lineCol, apexPt, rightPt, strokeWidth = 2.2.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(lineCol, 3.2.dp.toPx(), leftPt)
                    drawCircle(lineCol, 3.2.dp.toPx(), rightPt)
                    drawCircle(apexCol, 3.8.dp.toPx(), apexPt)
                }
            }

            // 4. Rising rockets (2 tapered segments per rocket instead of 12).
            for (r in rockets) {
                if (r.trailCount >= 2) {
                    val oldest = (r.trailHead - r.trailCount + MAX_TRAIL) % MAX_TRAIL
                    val mid = (oldest + (r.trailCount shr 1)) % MAX_TRAIL
                    val tailCol = if (isLcd) c.text else r.color
                    drawLine(
                        color = tailCol.copy(alpha = 0.38f),
                        start = Offset(r.trailX[oldest], r.trailY[oldest]),
                        end = Offset(r.trailX[mid], r.trailY[mid]),
                        strokeWidth = 1.6f * density,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = tailCol.copy(alpha = 0.85f),
                        start = Offset(r.trailX[mid], r.trailY[mid]),
                        end = Offset(r.x, r.y),
                        strokeWidth = (if (isLcd) 2.0f else 2.6f) * density,
                        cap = StrokeCap.Round
                    )
                }
                val headCol = (if (isLcd) c.text else Color(0xFFFFFAF0)).copy(alpha = 0.98f)
                if (isLcd) {
                    val px = (r.x / gridPx).roundToInt() * gridPx
                    val py = (r.y / gridPx).roundToInt() * gridPx
                    drawRect(headCol, Offset(px, py), Size(gridPx, gridPx))
                } else {
                    drawCircle(headCol, 2.8.dp.toPx(), Offset(r.x, r.y))
                }
            }

            // 5. Bursting sparks (2 tapered segments + bright core tip: ~5x fewer draw calls).
            val blend = if (isLcd) BlendMode.SrcOver else BlendMode.Plus
            for (s in sparks) {
                val p = (s.age / s.life).coerceIn(0f, 1f)
                var a = 1f - p * p
                if (s.twinkle && p > 0.42f) {
                    a *= 0.40f + 0.60f * abs(sin(s.age * 24f + s.phase))
                }
                a = a.coerceIn(0f, 1f)
                if (a < 0.03f) continue

                val oldest = (s.trailHead - s.trailCount + s.trailCap) % s.trailCap
                val mid = (oldest + (s.trailCount shr 1)) % s.trailCap

                if (isLcd) {
                    val side = if (p < 0.55f) gridPx else smallPx
                    val px = (s.x / gridPx).roundToInt() * gridPx
                    val py = (s.y / gridPx).roundToInt() * gridPx
                    drawRect(s.color.copy(alpha = a), Offset(px, py), Size(side, side))
                    if (s.trailCount >= 3) {
                        val mx = (s.trailX[mid] / gridPx).roundToInt() * gridPx
                        val my = (s.trailY[mid] / gridPx).roundToInt() * gridPx
                        drawRect(s.color.copy(alpha = a * 0.5f), Offset(mx, my), Size(smallPx, smallPx))
                    }
                } else {
                    val strokeW = maxOf(1f, s.sizePx * (1f - p * 0.35f))
                    if (s.trailCount >= 3) {
                        drawLine(
                            color = s.color.copy(alpha = (a * 0.38f).coerceIn(0f, 1f)),
                            start = Offset(s.trailX[oldest], s.trailY[oldest]),
                            end = Offset(s.trailX[mid], s.trailY[mid]),
                            strokeWidth = maxOf(1f, strokeW * 0.58f),
                            cap = StrokeCap.Round,
                            blendMode = blend
                        )
                    }
                    if (s.trailCount >= 2) {
                        drawLine(
                            color = s.color.copy(alpha = (a * 0.88f).coerceIn(0f, 1f)),
                            start = Offset(s.trailX[mid], s.trailY[mid]),
                            end = Offset(s.x, s.y),
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round,
                            blendMode = blend
                        )
                    }
                    if (p < 0.45f || s.glitter) {
                        val tipCol = (if (p < 0.32f || s.glitter) Color(0xFFFFFDF5) else s.color).copy(alpha = a)
                        drawCircle(
                            color = tipCol,
                            radius = maxOf(1f, s.sizePx * 0.58f * (1f - p * 0.35f)),
                            center = Offset(s.x, s.y),
                            blendMode = blend
                        )
                    }
                }
            }
        }

        // Centered greeting card: swallows taps on itself so clicking inside doesn't fire behind buttons.
        Box(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .graphicsLayer {
                    alpha = cardEase
                    translationY = (1f - cardEase) * 14.dp.toPx()
                    val sc = 0.96f + 0.04f * cardEase
                    scaleX = sc
                    scaleY = sc
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            NewYearGreetingCard(
                year = year,
                reducedMotion = false,
                soundOn = soundOn,
                onToggleSound = { soundOn = !soundOn },
                onClose = beginClose
            )
        }
    }
}

@Composable
private fun NewYearGreetingCard(
    year: Int,
    reducedMotion: Boolean,
    soundOn: Boolean,
    onToggleSound: () -> Unit,
    onClose: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val isLcd = c.look == ThemeLook.LCD
    val isClassic = c.look == ThemeLook.CLASSIC
    val cardShape = c.shape(14.dp)
    val pillShape = c.shape(999.dp)
    val btnShape = c.shape(6.dp)

    val cardBg = when {
        isLcd -> c.elevated
        isClassic -> c.panel
        else -> c.elevated.copy(alpha = 0.97f)
    }

    val frameMod = when {
        isClassic -> Modifier
            .clip(cardShape)
            .background(cardBg)
            .ommeshClassicRaised(c)
        isLcd -> Modifier
            .clip(cardShape)
            .background(cardBg)
            .border(2.dp, c.borderStrong, cardShape)
        else -> Modifier
            .clip(cardShape)
            .background(cardBg)
            .border(1.dp, c.borderStrong, cardShape)
    }

    Box(
        modifier = Modifier
            .widthIn(max = 356.dp)
            .then(frameMod)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .size(30.dp)
                .clip(c.shape(6.dp))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 16.dp)
        }

        Column(
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OmmeshAppIcon(size = 36.dp)
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(c.warningSubtle)
                        .border(1.dp, lerp(c.borderStrong, c.warning, 0.45f), pillShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = year.toString(),
                        color = c.text,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = i18n("app.newYear.title", "year" to year),
                color = c.text,
                fontSize = 21.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = i18n("app.newYear.wish"),
                color = c.textMuted,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            if (!reducedMotion) {
                Text(
                    text = i18n("app.newYear.tapHint"),
                    color = c.textFaint,
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!reducedMotion) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(btnShape)
                            .background(c.panel)
                            .border(1.dp, c.borderStrong, btnShape)
                            .clickable(onClick = onToggleSound),
                        contentAlignment = Alignment.Center
                    ) {
                        OmmeshIcon(
                            imageVector = if (soundOn) OmmeshIcons.Sound else OmmeshIcons.SoundOff,
                            tint = c.textMuted,
                            size = 17.dp
                        )
                    }
                }
                OmmeshButton(
                    variant = OmmeshButtonVariant.PRIMARY,
                    size = OmmeshButtonSize.DEFAULT,
                    onClick = onClose
                ) {
                    Text(i18n("app.newYear.continue"))
                }
            }
        }
    }
}
