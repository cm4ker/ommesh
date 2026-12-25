package dev.cm4ker.meshnet.app.ui.components

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Cap snow invalidations to ~30 fps so 120 Hz displays do not burn battery on slow-drifting flakes. */
private const val SNOW_FRAME_INTERVAL_NANOS = 33_333_333L

private class SnowFlake(
    var xFraction: Float,
    var yFraction: Float,
    val radiusDp: Float,
    val speedFractionPerSec: Float,
    val driftDp: Float,
    val driftFreq: Float,
    val phase: Float,
    val layer: Int
)

/**
 * Subtle seasonal snowfall painted over the app during December 20 – January 10.
 *
 * Consumes no touch events, updates at ~30 fps with pre-computed depth colours
 * (zero per-frame allocations), pauses when the Activity is not resumed or while
 * the midnight fireworks overlay is active, and stays completely off when system
 * "Remove animations" is enabled.
 */
@Composable
fun HolidaySnowOverlay(
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    if (!enabled) return

    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }
    if (reduceMotion) return

    var resumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
            else if (event == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    if (!resumed) return

    val flakes = remember {
        val rng = Random(20270101)
        List(30) {
            val depth = rng.nextFloat()
            val layer = when {
                depth < 0.38f -> 0
                depth < 0.76f -> 1
                else -> 2
            }
            SnowFlake(
                xFraction = rng.nextFloat(),
                yFraction = rng.nextFloat(),
                radiusDp = 1.1f + depth * 1.9f,
                speedFractionPerSec = 0.024f + depth * 0.042f,
                driftDp = 6f + depth * 13f,
                driftFreq = 0.45f + rng.nextFloat() * 0.7f,
                phase = rng.nextFloat() * (2f * PI.toFloat()),
                layer = layer
            )
        }
    }

    var frameTick by remember { mutableLongStateOf(0L) }
    var elapsedSec by remember { mutableStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastDrawNanos = -1L
        val rng = Random(System.nanoTime())
        while (true) {
            val now = withFrameNanos { it }
            if (lastDrawNanos >= 0L && now - lastDrawNanos < SNOW_FRAME_INTERVAL_NANOS) {
                continue
            }
            val dt = if (lastDrawNanos < 0L) 0f else ((now - lastDrawNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.08f)
            lastDrawNanos = now
            elapsedSec += dt
            for (f in flakes) {
                f.yFraction += f.speedFractionPerSec * dt
                if (f.yFraction > 1.03f) {
                    f.yFraction = -0.03f
                    f.xFraction = rng.nextFloat()
                }
            }
            frameTick = now
        }
    }

    val isLcd = c.look == ThemeLook.LCD
    val layerColors = remember(c) {
        val base = when {
            isLcd -> c.text
            c.isDark -> lerp(Color(0xFFEAF3FF), c.accent, 0.14f)
            else -> lerp(c.text, c.accent, 0.45f)
        }
        val scale = if (isLcd || !c.isDark) 0.72f else 1f
        arrayOf(
            base.copy(alpha = 0.18f * scale),
            base.copy(alpha = 0.28f * scale),
            base.copy(alpha = 0.40f * scale)
        )
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        if (frameTick == -1L) return@Canvas
        val w = size.width
        val h = size.height
        val t = elapsedSec
        val gridPx = 3.dp.toPx()
        val smallPx = 2.dp.toPx()

        for (f in flakes) {
            val drawX = f.xFraction * w + sin(t * f.driftFreq + f.phase) * f.driftDp.dp.toPx()
            val drawY = f.yFraction * h
            val color = layerColors[f.layer]
            if (isLcd) {
                val px = (drawX / gridPx).roundToInt() * gridPx
                val py = (drawY / gridPx).roundToInt() * gridPx
                val side = if (f.radiusDp > 2.2f) gridPx else smallPx
                drawRect(color = color, topLeft = Offset(px, py), size = Size(side, side))
            } else {
                drawCircle(color = color, radius = f.radiusDp.dp.toPx(), center = Offset(drawX, drawY))
            }
        }
    }
}
