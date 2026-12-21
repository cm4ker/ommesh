package dev.cm4ker.meshnet.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.cm4ker.meshnet.app.R
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Beyond colour: corners, rules and typography for Olive (LCD) and Pebble (Classic),
 * matching `ThemeLook` in `apps/web/src/theme/themes.ts` and `styles/looks.css`.
 */
enum class ThemeLook { LCD, CLASSIC }

/**
 * Shared colours that stay identical in every theme, matching `sharedTokens` in
 * `apps/web/src/theme/themes.ts` (1-to-1 hex/alpha values).
 */
object OmmeshSharedTokens {
    val onFill = Color(0xFFFFFFFF)
    val toastBg = Color(0xF01C1F24)
    val toastBorder = Color(0x14FFFFFF)
    val toastText = Color(0xFFF1F3F6)
    val toastMuted = Color(0xFF9AA3B1)
    val toastAccent = Color(0xFF74A9EC)
    val toastIcon = Color(0xFF2E3A4B)
    val toastTrack = Color(0xFF3A404B)
    val toastRingText = Color(0xFFE9EDF3)
    val toastErrorBg = Color(0xF5341A1A)
    val toastErrorBorder = Color(0xFF6B3434)
    val toastError = Color(0xFFFF9B93)
    val toastErrorIcon = Color(0xFF5A2A2A)
    val windowClose = Color(0xFFC42B1C)
}

/**
 * Exact Ommesh palette tokens from `apps/web/src/theme/themes.ts` (all 12 themes).
 */
@Immutable
data class OmmeshColors(
    val id: String,
    val displayName: String,
    val isDark: Boolean,
    val bg: Color,
    val panel: Color,
    val chrome: Color,
    val elevated: Color,
    val hover: Color,
    val selected: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val textMuted: Color,
    val textFaint: Color,
    val accent: Color,
    val accentContrast: Color,
    val danger: Color,
    val warning: Color,
    val success: Color,
    val bubbleOut: Color,
    val bubbleIn: Color,
    val bubbleText: Color = text,
    val bubbleTextMuted: Color = textMuted,
    val bubbleTextFaint: Color = textFaint,
    val bubbleAccent: Color = accent,
    val bubbleDanger: Color = danger,
    val bubbleWarning: Color = warning,
    val bubbleIsDark: Boolean = isDark,
    val look: ThemeLook? = null
) {
    val accentSubtle: Color get() = lerp(bg, accent, 0.18f)
    /** Translucent bubble-local accent tint, matching `--accent-subtle` inside bubbles (`themes.css:98`). */
    val bubbleAccentSubtle: Color get() = bubbleAccent.copy(alpha = 0.16f)
    val dangerSubtle: Color get() = lerp(bg, danger, 0.14f)
    val successSubtle: Color get() = lerp(bg, success, 0.14f)
    val warningSubtle: Color get() = lerp(bg, warning, 0.14f)
    val bubbleBad: Color get() = lerp(bubbleOut, danger, 0.26f)
    // Keep the bubble ink on its own surface, even over a contrasting chat wallpaper.
    val bubbleIncomplete: Color get() = warning.copy(alpha = 0.08f).compositeOver(bubbleIn)
    val bubbleAssembling: Color get() =
        if (bubbleIsDark != isDark) bubbleIn else bubbleIn.copy(alpha = 0.72f).compositeOver(bg)
    val onFill: Color get() = OmmeshSharedTokens.onFill
    val isSquareLook: Boolean get() = look != null

    /** Square corners (`0.dp`) in LCD/Classic looks, matching `:root[data-look] * { border-radius: 0 !important }`. */
    fun radius(dp: Dp): Dp = if (look != null) 0.dp else dp

    /** Rounded shape in standard themes, sharp `RectangleShape` in LCD/Classic looks. */
    fun shape(dp: Dp): Shape = if (look != null) RectangleShape else RoundedCornerShape(dp)
}

/** Classic Pebble raised bevel: light top/left (`elevated`), dark bottom/right (`borderStrong`). */
fun Modifier.ommeshClassicRaised(c: OmmeshColors): Modifier =
    if (c.look != ThemeLook.CLASSIC) {
        this
    } else {
        drawBehind {
            val w = size.width
            val h = size.height
            val stroke = 2.dp.toPx()
            val half = stroke / 2f
            drawLine(c.elevated, Offset(0f, half), Offset(w, half), stroke)
            drawLine(c.elevated, Offset(half, 0f), Offset(half, h), stroke)
            drawLine(c.borderStrong, Offset(0f, h - half), Offset(w, h - half), stroke)
            drawLine(c.borderStrong, Offset(w - half, 0f), Offset(w - half, h), stroke)
        }
    }

/** Classic Pebble sunken bevel: dark top/left (`border`), light bottom/right (`elevated`). */
fun Modifier.ommeshClassicSunken(c: OmmeshColors): Modifier =
    if (c.look != ThemeLook.CLASSIC) {
        this
    } else {
        drawBehind {
            val w = size.width
            val h = size.height
            val stroke = 2.dp.toPx()
            val half = stroke / 2f
            drawLine(c.border, Offset(0f, half), Offset(w, half), stroke)
            drawLine(c.border, Offset(half, 0f), Offset(half, h), stroke)
            drawLine(c.elevated, Offset(0f, h - half), Offset(w, h - half), stroke)
            drawLine(c.elevated, Offset(w - half, 0f), Offset(w - half, h), stroke)
        }
    }

/**
 * Olive LCD pixel grid + 24dp inset glass vignette matching `:root[data-look="lcd"] body::after`
 * in `apps/web/src/styles/looks.css:84-94` (`box-shadow: inset 0 0 24px color-mix(in srgb, var(--text) 35%, transparent)`).
 */
fun Modifier.ommeshLcdGlass(c: OmmeshColors): Modifier =
    if (c.look != ThemeLook.LCD) {
        this
    } else {
        drawWithContent {
            drawContent()
            val step = 3.dp.toPx()
            val gridColor = c.text.copy(alpha = 0.05f)
            val stroke = 1f
            var x = 0f
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), stroke)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), stroke)
                y += step
            }
            val depth = 24.dp.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
            if (depth > 0f) {
                val edge = c.text.copy(alpha = 0.24f)
                val clear = Color.Transparent
                // Top inset vignette
                drawRect(
                    brush = Brush.verticalGradient(listOf(edge, clear), startY = 0f, endY = depth),
                    topLeft = Offset.Zero,
                    size = Size(size.width, depth)
                )
                // Bottom inset vignette
                drawRect(
                    brush = Brush.verticalGradient(listOf(clear, edge), startY = size.height - depth, endY = size.height),
                    topLeft = Offset(0f, size.height - depth),
                    size = Size(size.width, depth)
                )
                // Left inset vignette
                drawRect(
                    brush = Brush.horizontalGradient(listOf(edge, clear), startX = 0f, endX = depth),
                    topLeft = Offset.Zero,
                    size = Size(depth, size.height)
                )
                // Right inset vignette
                drawRect(
                    brush = Brush.horizontalGradient(listOf(clear, edge), startX = size.width - depth, endX = size.width),
                    topLeft = Offset(size.width - depth, 0f),
                    size = Size(depth, size.height)
                )
            }
        }
    }

/** Bundled pixel font (`Handjet`, weights 400..700) for Olive LCD theme (`looks.css:10-65`). */
val HandjetLcdFont: FontFamily = FontFamily(
    Font(R.font.handjet_regular, FontWeight.Normal),
    Font(R.font.handjet_medium, FontWeight.Medium),
    Font(R.font.handjet_semibold, FontWeight.SemiBold),
    Font(R.font.handjet_bold, FontWeight.Bold)
)

/** Bundled handwritten accent font (`Caveat`) for the People / Thanks screen. */
val CaveatThanksFont: FontFamily = FontFamily(
    Font(R.font.caveat_thanks, FontWeight.Medium)
)

private val LcdTypography: Typography by lazy {
    val base = Typography()
    base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = HandjetLcdFont),
        displayMedium = base.displayMedium.copy(fontFamily = HandjetLcdFont),
        displaySmall = base.displaySmall.copy(fontFamily = HandjetLcdFont),
        headlineLarge = base.headlineLarge.copy(fontFamily = HandjetLcdFont),
        headlineMedium = base.headlineMedium.copy(fontFamily = HandjetLcdFont),
        headlineSmall = base.headlineSmall.copy(fontFamily = HandjetLcdFont),
        titleLarge = base.titleLarge.copy(fontFamily = HandjetLcdFont),
        titleMedium = base.titleMedium.copy(fontFamily = HandjetLcdFont),
        titleSmall = base.titleSmall.copy(fontFamily = HandjetLcdFont),
        bodyLarge = base.bodyLarge.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium),
        bodyMedium = base.bodyMedium.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium),
        bodySmall = base.bodySmall.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium),
        labelLarge = base.labelLarge.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium),
        labelMedium = base.labelMedium.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium),
        labelSmall = base.labelSmall.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium)
    )
}

val OneDarkColors = OmmeshColors(
    id = "one-dark",
    displayName = "One Dark",
    isDark = true,
    bg = Color(0xFF282C33),
    panel = Color(0xFF2F343E),
    chrome = Color(0xFF3B414D),
    elevated = Color(0xFF2F343E),
    hover = Color(0xFF363C46),
    selected = Color(0xFF454A56),
    border = Color(0xFF363C46),
    borderStrong = Color(0xFF464B57),
    text = Color(0xFFDCE0E5),
    textMuted = Color(0xFFA9AFBC),
    textFaint = Color(0xFF878A98),
    accent = Color(0xFF74ADE8),
    accentContrast = Color(0xFF282C33),
    danger = Color(0xFFD07277),
    warning = Color(0xFFDEC184),
    success = Color(0xFFA1C181),
    bubbleOut = Color(0xFF3A4A63),
    bubbleIn = Color(0xFF353A44)
)

val OneLightColors = OmmeshColors(
    id = "one-light",
    displayName = "One Light",
    isDark = false,
    bg = Color(0xFFFAFAFA),
    panel = Color(0xFFEBEBEC),
    chrome = Color(0xFFDCDCDD),
    elevated = Color(0xFFFAFAFA),
    hover = Color(0xFFDFDFE0),
    selected = Color(0xFFCACACA),
    border = Color(0xFFDFDFE0),
    borderStrong = Color(0xFFC9C9CA),
    text = Color(0xFF242529),
    textMuted = Color(0xFF5C5E63),
    textFaint = Color(0xFF8A8C91),
    accent = Color(0xFF5C78E2),
    accentContrast = Color(0xFFFAFAFA),
    danger = Color(0xFFD36151),
    warning = Color(0xFFB48F2C),
    success = Color(0xFF659F58),
    bubbleOut = Color(0xFFDFE6F7),
    bubbleIn = Color(0xFFECECED)
)

val CatppuccinMochaColors = OmmeshColors(
    id = "catppuccin-mocha",
    displayName = "Catppuccin",
    isDark = true,
    bg = Color(0xFF1E1E2E),
    panel = Color(0xFF262637),
    chrome = Color(0xFF313244),
    elevated = Color(0xFF262637),
    hover = Color(0xFF2C2D40),
    selected = Color(0xFF45475A),
    border = Color(0xFF2C2D40),
    borderStrong = Color(0xFF45475A),
    text = Color(0xFFCDD6F4),
    textMuted = Color(0xFFA6ADC8),
    textFaint = Color(0xFF7F849C),
    accent = Color(0xFFCBA6F7),
    accentContrast = Color(0xFF11111B),
    danger = Color(0xFFF38BA8),
    warning = Color(0xFFF9E2AF),
    success = Color(0xFFA6E3A1),
    bubbleOut = Color(0xFF4E4466),
    bubbleIn = Color(0xFF313244)
)

val DuskColors = OmmeshColors(
    id = "dusk",
    displayName = "Сумерки",
    isDark = true,
    bg = Color(0xFF1F1519),
    panel = Color(0xFF291C21),
    chrome = Color(0xFF35242B),
    elevated = Color(0xFF2C1F25),
    hover = Color(0xFF36252C),
    selected = Color(0xFF452F38),
    border = Color(0xFF33232A),
    borderStrong = Color(0xFF4A343D),
    text = Color(0xFFFBECEB),
    textMuted = Color(0xFFD4B2B3),
    textFaint = Color(0xFF9E8084),
    accent = Color(0xFFFF8B5E),
    accentContrast = Color(0xFF2A130C),
    danger = Color(0xFFFE4F75),
    warning = Color(0xFFFFC76B),
    success = Color(0xFF8BD49A),
    bubbleOut = Color(0xFF7A2944),
    bubbleIn = Color(0xFF30222A)
)

val GrapeColors = OmmeshColors(
    id = "grape",
    displayName = "Виноград",
    isDark = true,
    bg = Color(0xFF1B1429),
    panel = Color(0xFF231A35),
    chrome = Color(0xFF2E2344),
    elevated = Color(0xFF261D3A),
    hover = Color(0xFF2F2447),
    selected = Color(0xFF3B2E58),
    border = Color(0xFF2C2242),
    borderStrong = Color(0xFF3E3259),
    text = Color(0xFFEFE9FF),
    textMuted = Color(0xFFBDB0DC),
    textFaint = Color(0xFF8A7EAA),
    accent = Color(0xFFB692FF),
    accentContrast = Color(0xFF1B1429),
    danger = Color(0xFFFF7A93),
    warning = Color(0xFFF5C66B),
    success = Color(0xFF7FDCA0),
    bubbleOut = Color(0xFF4A2E85),
    bubbleIn = Color(0xFF2B2140)
)

val LagoonColors = OmmeshColors(
    id = "lagoon",
    displayName = "Лагуна",
    isDark = true,
    bg = Color(0xFF0E1F2B),
    panel = Color(0xFF132936),
    chrome = Color(0xFF1A3545),
    elevated = Color(0xFF16303F),
    hover = Color(0xFF1B3848),
    selected = Color(0xFF234656),
    border = Color(0xFF1D3746),
    borderStrong = Color(0xFF2A4A5C),
    text = Color(0xFFE2F2F7),
    textMuted = Color(0xFFA2C3CF),
    textFaint = Color(0xFF6F929F),
    accent = Color(0xFF36C5D9),
    accentContrast = Color(0xFF06222C),
    danger = Color(0xFFFF7B7B),
    warning = Color(0xFFF2C46D),
    success = Color(0xFF6FD49A),
    bubbleOut = Color(0xFF125669),
    bubbleIn = Color(0xFF1B3444)
)

val OnyxColors = OmmeshColors(
    id = "onyx",
    displayName = "Оникс",
    isDark = true,
    bg = Color(0xFF000000),
    panel = Color(0xFF0E0E10),
    chrome = Color(0xFF161618),
    elevated = Color(0xFF1C1C1E),
    hover = Color(0xFF1C1C1F),
    selected = Color(0xFF2A2A2E),
    border = Color(0xFF1F1F22),
    borderStrong = Color(0xFF3A3A3F),
    text = Color(0xFFF2F2F5),
    textMuted = Color(0xFFA8A8B0),
    textFaint = Color(0xFF6E6E76),
    accent = Color(0xFF5AA2FF),
    accentContrast = Color(0xFF00142E),
    danger = Color(0xFFFF6B6B),
    warning = Color(0xFFFFC857),
    success = Color(0xFF5FD38A),
    bubbleOut = Color(0xFFCFE3FF),
    bubbleIn = Color(0xFFE9E9EC),
    bubbleText = Color(0xFF111114),
    bubbleTextMuted = Color(0xFF44444C),
    bubbleTextFaint = Color(0xFF66666E),
    bubbleAccent = Color(0xFF1F6FD6),
    bubbleDanger = Color(0xFFC62828),
    bubbleWarning = Color(0xFF704000),
    bubbleIsDark = false
)

val ApricotColors = OmmeshColors(
    id = "apricot",
    displayName = "Абрикос",
    isDark = false,
    bg = Color(0xFFFFF7F1),
    panel = Color(0xFFFFECE0),
    chrome = Color(0xFFFFE0CC),
    elevated = Color(0xFFFFFFFF),
    hover = Color(0xFFFFE6D6),
    selected = Color(0xFFFFD2B8),
    border = Color(0xFFF7DFCF),
    borderStrong = Color(0xFFEEC3A8),
    text = Color(0xFF33190E),
    textMuted = Color(0xFF74503F),
    textFaint = Color(0xFFA07F70),
    accent = Color(0xFFD9491A),
    accentContrast = Color(0xFFFFFFFF),
    danger = Color(0xFF9F1746),
    warning = Color(0xFFB7791F),
    success = Color(0xFF3F9142),
    bubbleOut = Color(0xFFFFD9C2),
    bubbleIn = Color(0xFFFFFFFF)
)

val BerryColors = OmmeshColors(
    id = "berry",
    displayName = "Ягода",
    isDark = false,
    bg = Color(0xFFFFF5F9),
    panel = Color(0xFFFFE8F1),
    chrome = Color(0xFFFFDBEA),
    elevated = Color(0xFFFFFFFF),
    hover = Color(0xFFFFE2EE),
    selected = Color(0xFFFFC9DF),
    border = Color(0xFFF8DBE7),
    borderStrong = Color(0xFFEFBCD1),
    text = Color(0xFF3A1027),
    textMuted = Color(0xFF7A4762),
    textFaint = Color(0xFFA67A90),
    accent = Color(0xFFD6246E),
    accentContrast = Color(0xFFFFFFFF),
    danger = Color(0xFFA42D15),
    warning = Color(0xFFB7791F),
    success = Color(0xFF3F9142),
    bubbleOut = Color(0xFFFFD1E4),
    bubbleIn = Color(0xFFFFFFFF)
)

val MintColors = OmmeshColors(
    id = "mint",
    displayName = "Мята",
    isDark = false,
    bg = Color(0xFFF2FAF5),
    panel = Color(0xFFE4F4EA),
    chrome = Color(0xFFD5EEDF),
    elevated = Color(0xFFFFFFFF),
    hover = Color(0xFFDCF0E3),
    selected = Color(0xFFC3E6D0),
    border = Color(0xFFD3EADC),
    borderStrong = Color(0xFFAAD3BA),
    text = Color(0xFF13291C),
    textMuted = Color(0xFF46614F),
    textFaint = Color(0xFF6F8A79),
    accent = Color(0xFF0A875C),
    accentContrast = Color(0xFFFFFFFF),
    danger = Color(0xFFD64545),
    warning = Color(0xFFB7791F),
    success = Color(0xFF3A9D23),
    bubbleOut = Color(0xFFC6F0D6),
    bubbleIn = Color(0xFFFFFFFF)
)

val OliveColors = OmmeshColors(
    id = "olive",
    displayName = "Олива",
    isDark = false,
    bg = Color(0xFFC5CF9A),
    panel = Color(0xFFBBC68D),
    chrome = Color(0xFFAEBA80),
    elevated = Color(0xFFCDD6A5),
    hover = Color(0xFFB7C288),
    selected = Color(0xFFA3B074),
    border = Color(0xFFA4B077),
    borderStrong = Color(0xFF56613A),
    text = Color(0xFF1D2610),
    textMuted = Color(0xFF3C4826),
    textFaint = Color(0xFF5F6B45),
    accent = Color(0xFF27330F),
    accentContrast = Color(0xFFC5CF9A),
    danger = Color(0xFF6B1D10),
    warning = Color(0xFF5A4A0A),
    success = Color(0xFF27330F),
    bubbleOut = Color(0xFFAEBB80),
    bubbleIn = Color(0xFFD0D8AA),
    look = ThemeLook.LCD
)

val PebbleColors = OmmeshColors(
    id = "pebble",
    displayName = "Галька",
    isDark = false,
    bg = Color(0xFFD4D0C8),
    panel = Color(0xFFD4D0C8),
    chrome = Color(0xFFD4D0C8),
    elevated = Color(0xFFFFFFFF),
    hover = Color(0xFFE0DDD6),
    selected = Color(0xFFB9C4DE),
    border = Color(0xFF808080),
    borderStrong = Color(0xFF404040),
    text = Color(0xFF000000),
    textMuted = Color(0xFF333333),
    textFaint = Color(0xFF6B6B6B),
    accent = Color(0xFF0A246A),
    accentContrast = Color(0xFFFFFFFF),
    danger = Color(0xFFC00000),
    warning = Color(0xFF806000),
    success = Color(0xFF008000),
    bubbleOut = Color(0xFFFFFFE1),
    bubbleIn = Color(0xFFFFFFFF),
    look = ThemeLook.CLASSIC
)

val AllOmmeshThemes: List<OmmeshColors> = listOf(
    OneDarkColors,
    CatppuccinMochaColors,
    DuskColors,
    GrapeColors,
    LagoonColors,
    OnyxColors,
    OneLightColors,
    ApricotColors,
    BerryColors,
    MintColors,
    OliveColors,
    PebbleColors
)

fun findOmmeshTheme(id: String?): OmmeshColors =
    AllOmmeshThemes.find { it.id == id } ?: OneDarkColors

fun OmmeshColors.localizedName(lang: String = OmmeshI18n.currentLang): String {
    val key = when (id) {
        "one-dark" -> "radio.themes.oneDark"
        "one-light" -> "radio.themes.oneLight"
        "catppuccin-mocha" -> "radio.themes.catppuccin"
        "dusk" -> "radio.themes.dusk"
        "grape" -> "radio.themes.grape"
        "lagoon" -> "radio.themes.lagoon"
        "onyx" -> "radio.themes.onyx"
        "apricot" -> "radio.themes.apricot"
        "berry" -> "radio.themes.berry"
        "mint" -> "radio.themes.mint"
        "olive" -> "radio.themes.olive"
        "pebble" -> "radio.themes.pebble"
        else -> return displayName
    }
    return OmmeshI18n.t(key, lang = lang)
}

/**
 * Handjet's x-height ratio is `3840 / 8160 ≈ 0.4706`. Web's Olive LCD look sets
 * `font-size-adjust: 0.62` (`apps/web/src/styles/looks.css:80`), scaling Handjet up by
 * ~1.3175x so its narrow, short glyphs match the visual height of standard UI text.
 */
const val LCD_FONT_SIZE_ADJUST: Float = 0.62f / (3840f / 8160f)

/**
 * Logical user text scale (`0.90..2.00`, matching Web `--text-scale` in `theme/textSize.ts`)
 * before any look-specific font-size adjustment (such as [LCD_FONT_SIZE_ADJUST]).
 */
val LocalOmmeshTextScale = staticCompositionLocalOf { 1f }

val LocalOmmeshColors = staticCompositionLocalOf { OneDarkColors }

/**
 * Caps text growth at 150% for frame chrome (list headings, tab bar, rail), matching Web
 * `--chrome-scale: min(var(--text-scale), 1.5)` (`apps/web/src/styles/base.css:18`).
 */
@Composable
fun OmmeshChromeScale(content: @Composable () -> Unit) {
    val c = LocalOmmeshColors.current
    val logicalScale = LocalOmmeshTextScale.current
    val currentDensity = androidx.compose.ui.platform.LocalDensity.current
    val lookMultiplier = if (c.look == ThemeLook.LCD) LCD_FONT_SIZE_ADJUST else 1f
    val chromeFontScale = minOf(logicalScale, 1.5f) * lookMultiplier
    if (kotlin.math.abs(currentDensity.fontScale - chromeFontScale) < 0.001f) {
        content()
    } else {
        val chromeDensity = androidx.compose.runtime.remember(currentDensity, chromeFontScale) {
            androidx.compose.ui.unit.Density(
                density = currentDensity.density,
                fontScale = chromeFontScale
            )
        }
        CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides chromeDensity,
            content = content
        )
    }
}

@Composable
fun OmmeshTheme(
    palette: OmmeshColors = OneDarkColors,
    textScale: Float = 1f,
    followSystemTextSize: Boolean = true,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
    val logicalTextScale = if (followSystemTextSize) {
        baseDensity.fontScale.coerceIn(0.90f, 2.00f)
    } else {
        textScale.coerceIn(0.90f, 2.00f)
    }
    val lookFontMultiplier = if (palette.look == ThemeLook.LCD) LCD_FONT_SIZE_ADJUST else 1f
    val effectiveFontScale = logicalTextScale * lookFontMultiplier
    val scaledDensity = androidx.compose.runtime.remember(baseDensity, effectiveFontScale) {
        androidx.compose.ui.unit.Density(
            density = baseDensity.density,
            fontScale = effectiveFontScale
        )
    }
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !palette.isDark
            insets.isAppearanceLightNavigationBars = !palette.isDark
        }
    }

    val m3 = if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.accentContrast,
            background = palette.bg,
            onBackground = palette.text,
            surface = palette.panel,
            onSurface = palette.text,
            surfaceVariant = palette.chrome,
            onSurfaceVariant = palette.textMuted,
            outline = palette.borderStrong,
            error = palette.danger
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.accentContrast,
            background = palette.bg,
            onBackground = palette.text,
            surface = palette.panel,
            onSurface = palette.text,
            surfaceVariant = palette.chrome,
            onSurfaceVariant = palette.textMuted,
            outline = palette.borderStrong,
            error = palette.danger
        )
    }

    val activeLang by OmmeshI18n.activeLangFlow.collectAsState()
    CompositionLocalProvider(
        LocalOmmeshColors provides palette,
        LocalOmmeshLang provides activeLang,
        LocalOmmeshTextScale provides logicalTextScale,
        androidx.compose.ui.platform.LocalDensity provides scaledDensity
    ) {
        MaterialTheme(
            colorScheme = m3,
            typography = if (palette.look == ThemeLook.LCD) LcdTypography else MaterialTheme.typography
        ) {
            val baseStyle = LocalTextStyle.current.copy(lineHeight = TextUnit.Unspecified)
            val lookStyle = when (palette.look) {
                ThemeLook.LCD -> baseStyle.copy(fontFamily = HandjetLcdFont, fontWeight = FontWeight.Medium)
                ThemeLook.CLASSIC -> baseStyle.copy(fontFamily = FontFamily.SansSerif)
                null -> baseStyle
            }
            CompositionLocalProvider(LocalTextStyle provides lookStyle) {
                if (palette.look == ThemeLook.LCD) {
                    Box(modifier = Modifier.fillMaxSize().ommeshLcdGlass(palette)) {
                        content()
                    }
                } else {
                    content()
                }
            }
        }
    }
}

/**
 * Exact `hue(seed)` hash from `apps/web/src/lib/format.ts`.
 */
fun avatarHue(seed: String): Float {
    var h = 0u
    for (i in seed.indices) {
        h = h * 31u + seed[i].code.toUInt()
    }
    return (h % 360u).toFloat()
}

/**
 * Exact OKLCH -> sRGB conversion matching CSS `oklch(L C H)` used for avatars and sender names.
 */
fun oklchToColor(l: Double, c: Double, hDeg: Double): Color {
    val hRad = hDeg * PI / 180.0
    val a = c * cos(hRad)
    val b = c * sin(hRad)

    val l_ = l + 0.3963377774 * a + 0.2158037573 * b
    val m_ = l - 0.1055613458 * a - 0.0638541728 * b
    val s_ = l - 0.0894841775 * a - 1.2914855480 * b

    val l3 = l_ * l_ * l_
    val m3 = m_ * m_ * m_
    val s3 = s_ * s_ * s_

    val rLin = +4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3
    val gLin = -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3
    val bLin = -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3

    fun linearToSrgb(x: Double): Float {
        val clamped = x.coerceIn(0.0, 1.0)
        val out = if (clamped <= 0.0031308) {
            12.92 * clamped
        } else {
            1.055 * clamped.pow(1.0 / 2.4) - 0.055
        }
        return out.toFloat().coerceIn(0f, 1f)
    }

    return Color(linearToSrgb(rLin), linearToSrgb(gLin), linearToSrgb(bLin), 1f)
}

private val avatarBgLut: Array<Color> by lazy { Array(360) { h -> oklchToColor(0.62, 0.11, h.toDouble()) } }
private val avatarFgLut: Array<Color> by lazy { Array(360) { h -> oklchToColor(0.20, 0.03, h.toDouble()) } }
private val senderDarkLut: Array<Color> by lazy { Array(360) { h -> oklchToColor(0.78, 0.10, h.toDouble()) } }
private val senderLightLut: Array<Color> by lazy { Array(360) { h -> oklchToColor(0.50, 0.14, h.toDouble()) } }

private fun avatarHueIndex(seed: String): Int {
    var h = 0u
    for (i in seed.indices) {
        h = h * 31u + seed[i].code.toUInt()
    }
    return (h % 360u).toInt()
}

fun avatarBgColor(seed: String): Color = avatarBgLut[avatarHueIndex(seed)]

fun avatarFgColor(seed: String): Color = avatarFgLut[avatarHueIndex(seed)]

fun senderNameColor(seed: String, darkBubble: Boolean): Color =
    if (darkBubble) senderDarkLut[avatarHueIndex(seed)] else senderLightLut[avatarHueIndex(seed)]
