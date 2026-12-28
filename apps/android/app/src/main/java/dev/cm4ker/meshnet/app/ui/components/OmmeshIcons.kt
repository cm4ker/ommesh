package dev.cm4ker.meshnet.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon

/**
 * Exact Ommesh SVG icons from `apps/web/src/components/Icons.tsx` & `apps/web/src/lib/glyphs.ts`.
 * Every path uses the exact 24x24 viewBox, 1.75 strokeWidth, round caps/joins.
 */
object OmmeshIcons {
    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.75f,
        strokePaths: List<String> = emptyList(),
        fillPaths: List<String> = emptyList(),
        customStroke: List<Pair<String, Float>> = emptyList()
    ): ImageVector {
        val builder = ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        for (d in strokePaths) {
            builder.addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.White),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        for ((d, sw) in customStroke) {
            builder.addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.White),
                strokeLineWidth = sw,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        for (d in fillPaths) {
            builder.addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                fill = SolidColor(Color.White)
            )
        }
        return builder.build()
    }

    private fun circlePath(cx: Float, cy: Float, r: Float): String =
        "M${cx - r},$cy a$r,$r 0 1,0 ${r * 2},0 a$r,$r 0 1,0 -${r * 2},0"

    private fun rectPath(x: Float, y: Float, w: Float, h: Float, rx: Float = 0f): String {
        if (rx <= 0f) return "M$x,$y h$w v$h h-$w Z"
        val r = minOf(rx, w / 2f, h / 2f)
        return "M${x + r},$y h${w - 2 * r} a$r,$r 0 0,1 $r,$r v${h - 2 * r} a$r,$r 0 0,1 -$r,$r h-${w - 2 * r} a$r,$r 0 0,1 -$r,-$r v-${h - 2 * r} a$r,$r 0 0,1 $r,-$r Z"
    }

    val Nodes: ImageVector by lazy {
        strokeIcon(
            name = "Nodes",
            customStroke = listOf("M12 5.5 5.5 17.5h13Z" to 1.5f),
            fillPaths = listOf(
                circlePath(12f, 5.5f, 2.4f),
                circlePath(5.5f, 17.5f, 2.4f),
                circlePath(18.5f, 17.5f, 2.4f)
            )
        )
    }

    val Settings: ImageVector by lazy {
        strokeIcon(
            name = "Settings",
            strokePaths = listOf(
                "M10.54 4.95 10.8 2.48h2.4l.26 2.47 2.49 1.03 1.93-1.57 1.71 1.71-1.57 1.93 1.03 2.49 2.47.26v2.4l-2.47.26-1.03 2.49 1.57 1.93-1.71 1.71-1.93-1.57-2.49 1.03-.26 2.47h-2.4l-.26-2.47-2.49-1.03-1.93 1.57-1.71-1.71 1.57-1.93-1.03-2.49-2.47-.26v-2.4l2.47-.26 1.03-2.49-1.57-1.93 1.71-1.71 1.93 1.57Z",
                circlePath(12f, 12f, 3f)
            )
        )
    }

    /** Exact `AppsIcon` from `apps/web/src/components/Icons.tsx`: 2x2 rounded squares. */
    val Apps: ImageVector by lazy {
        strokeIcon(
            name = "Apps",
            strokePaths = listOf(
                rectPath(4f, 4f, 6.5f, 6.5f, 1.5f),
                rectPath(13.5f, 4f, 6.5f, 6.5f, 1.5f),
                rectPath(4f, 13.5f, 6.5f, 6.5f, 1.5f),
                rectPath(13.5f, 13.5f, 6.5f, 6.5f, 1.5f)
            )
        )
    }

    val Bluetooth: ImageVector by lazy {
        strokeIcon("Bluetooth", strokePaths = listOf("M7 7l10 10-5 4V3l5 4L7 17"))
    }

    val Wifi: ImageVector by lazy {
        strokeIcon(
            "Wifi",
            strokePaths = listOf(
                "M2.5 9a14 14 0 0 1 19 0",
                "M5.5 12.5a9.5 9.5 0 0 1 13 0",
                "M8.5 16a5 5 0 0 1 7 0",
                circlePath(12f, 19.5f, 0.75f)
            )
        )
    }

    val Play: ImageVector by lazy {
        strokeIcon("Play", strokePaths = listOf("M8 5.5v13l10.5-6.5z"))
    }

    val Plus: ImageVector by lazy {
        strokeIcon("Plus", strokePaths = listOf("M12 5v14", "M5 12h14"))
    }

    val Search: ImageVector by lazy {
        strokeIcon("Search", strokePaths = listOf(circlePath(11f, 11f, 6.5f), "M16 16l4.5 4.5"))
    }

    val Close: ImageVector by lazy {
        strokeIcon("Close", strokePaths = listOf("M6 6l12 12", "M18 6L6 18"))
    }

    val Back: ImageVector by lazy {
        strokeIcon("Back", strokePaths = listOf("M15 5l-7 7 7 7"))
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight", strokePaths = listOf("M9 5l7 7-7 7"))
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown", strokePaths = listOf("M7 10l5 5 5-5"))
    }

    val ChevronUp: ImageVector by lazy {
        strokeIcon("ChevronUp", strokePaths = listOf("M7 14l5-5 5 5"))
    }

    /** Variant A: inbox tray with downward arrow matching `SPOOLER_GLYPH`. */
    val Spooler: ImageVector by lazy {
        strokeIcon(
            "Spooler",
            strokePaths = listOf(
                "M4 13v5a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-5",
                "M4 13h4.5l1.5 2h4l1.5-2H20",
                "M12 4v7.5",
                "M8.8 8.5 12 11.7l3.2-3.2"
            )
        )
    }

    val Sort: ImageVector by lazy {
        strokeIcon("Sort", strokePaths = listOf("M4 7h16", "M7 12h10", "M10 17h4"))
    }

    val Sliders: ImageVector by lazy {
        strokeIcon(
            "Sliders",
            strokePaths = listOf(
                "M4 7h10", "M18 7h2", "M4 17h4", "M12 17h8",
                circlePath(16f, 7f, 2f),
                circlePath(10f, 17f, 2f)
            )
        )
    }

    val Terminal: ImageVector by lazy {
        strokeIcon(
            "Terminal",
            strokePaths = listOf(
                rectPath(3f, 5f, 18f, 14f, 2f),
                "M7 10l3 2-3 2",
                "M12 15h5"
            )
        )
    }

    val Air: ImageVector by lazy {
        strokeIcon(
            "Air",
            strokePaths = listOf(
                "M12 21v-8.5",
                circlePath(12f, 10.5f, 1.6f),
                "M8.3 7a5.2 5.2 0 0 0 0 7",
                "M15.7 7a5.2 5.2 0 0 1 0 7",
                "M5.6 4.4a9 9 0 0 0 0 12.2",
                "M18.4 4.4a9 9 0 0 1 0 12.2"
            )
        )
    }

    val Radio: ImageVector by lazy {
        strokeIcon(
            "Radio",
            strokePaths = listOf(
                circlePath(12f, 13f, 2.5f),
                "M7.5 17.5a6.5 6.5 0 0 1 0-9",
                "M16.5 8.5a6.5 6.5 0 0 1 0 9",
                "M4.5 20.5a10.5 10.5 0 0 1 0-15",
                "M19.5 5.5a10.5 10.5 0 0 1 0 15"
            )
        )
    }

    val Waves: ImageVector by lazy {
        strokeIcon(
            "Waves",
            strokePaths = listOf(
                "M3 8.5c1.5-1.4 3-1.4 4.5 0s3 1.4 4.5 0 3-1.4 4.5 0 3 1.4 4.5 0",
                "M3 13c1.5-1.4 3-1.4 4.5 0s3 1.4 4.5 0 3-1.4 4.5 0 3 1.4 4.5 0",
                "M3 17.5c1.5-1.4 3-1.4 4.5 0s3 1.4 4.5 0 3-1.4 4.5 0 3 1.4 4.5 0"
            )
        )
    }

    val Person: ImageVector by lazy {
        strokeIcon(
            "Person",
            strokePaths = listOf(
                circlePath(12f, 8f, 4f),
                "M4 21c0-4 3.6-7 8-7s8 3 8 7"
            )
        )
    }

    val Gauge: ImageVector by lazy {
        strokeIcon(
            "Gauge",
            strokePaths = listOf(
                "M4.5 16.5a7.5 7.5 0 1 1 15 0",
                "M12 16.5l3.5-4.5"
            )
        )
    }

    val Users: ImageVector by lazy {
        strokeIcon(
            "Users",
            strokePaths = listOf(
                circlePath(9f, 8f, 3.5f),
                "M3 20c0-3.5 2.7-6 6-6s6 2.5 6 6",
                "M16 4.5a3.5 3.5 0 0 1 0 7",
                "M17.5 14.5c2 .8 3.5 2.8 3.5 5.5"
            )
        )
    }

    val Shield: ImageVector by lazy {
        strokeIcon("Shield", strokePaths = listOf("M12 3l7 3v5c0 5-3.5 8.5-7 10-3.5-1.5-7-5-7-10V6z"))
    }

    val Bell: ImageVector by lazy {
        strokeIcon(
            "Bell",
            strokePaths = listOf(
                "M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15z",
                "M10 20.5a2 2 0 0 0 4 0"
            )
        )
    }

    val BellOff: ImageVector by lazy {
        strokeIcon(
            "BellOff",
            strokePaths = listOf(
                "M8.5 5.2A6 6 0 0 1 18 11v4.5",
                "M6 11v5l-1.5 2H18",
                "M10 20.5a2 2 0 0 0 4 0",
                "M3.5 3.5l17 17"
            )
        )
    }

    val Speaker: ImageVector by lazy {
        strokeIcon(
            "Speaker",
            strokePaths = listOf(
                "M4 9.5h3.5L12 6v12l-4.5-3.5H4z",
                "M15.5 9.5a3.5 3.5 0 0 1 0 5",
                "M18 7a7 7 0 0 1 0 10"
            )
        )
    }

    val At: ImageVector by lazy {
        strokeIcon(
            "At",
            strokePaths = listOf(
                circlePath(12f, 12f, 3.5f),
                "M15.5 12v1.5a2.5 2.5 0 0 0 5 0V12a8.5 8.5 0 1 0-3.2 6.6"
            )
        )
    }

    val TextIcon: ImageVector by lazy {
        strokeIcon("TextIcon", strokePaths = listOf("M5 6h14", "M12 6v13", "M8 19h8"))
    }

    val Picture: ImageVector by lazy {
        strokeIcon(
            "Picture",
            strokePaths = listOf(
                rectPath(3.5f, 4.5f, 17f, 15f, 2f),
                "M3.5 16.5l5-5 4 4 2.5-2.5 5.5 5",
                circlePath(15.5f, 9f, 1.5f)
            )
        )
    }

    val Attach: ImageVector by lazy {
        strokeIcon(
            "Attach",
            strokePaths = listOf(
                "M20 11.5l-8 8a5 5 0 0 1-7-7l8.5-8.5a3.3 3.3 0 0 1 4.7 4.7l-8.4 8.4a1.7 1.7 0 0 1-2.4-2.4l7.6-7.6"
            )
        )
    }

    val FileIcon: ImageVector by lazy {
        strokeIcon(
            "FileIcon",
            strokePaths = listOf(
                "M7 3.5h7l4 4v13H7z",
                "M14 3.5v4h4"
            )
        )
    }

    val Clipboard: ImageVector by lazy {
        strokeIcon(
            "Clipboard",
            strokePaths = listOf(
                "M9 5H6.5a1.5 1.5 0 0 0-1.5 1.5v13A1.5 1.5 0 0 0 6.5 21h11a1.5 1.5 0 0 0 1.5-1.5v-13A1.5 1.5 0 0 0 17.5 5H15",
                rectPath(9f, 3f, 6f, 4f, 1f)
            )
        )
    }

    val Palette: ImageVector by lazy {
        strokeIcon(
            "Palette",
            strokePaths = listOf(
                "M12 3a9 9 0 1 0 0 18c1.2 0 1.7-.8 1.4-1.8-.4-1.2.4-2.2 1.6-2.2H18a3 3 0 0 0 3-3A9 9 0 0 0 12 3z",
                circlePath(8f, 11f, 1f),
                circlePath(12f, 7.5f, 1f),
                circlePath(16f, 11f, 1f)
            )
        )
    }

    val Log: ImageVector by lazy {
        strokeIcon(
            "Log",
            strokePaths = listOf(
                "M5 4h14v16H5z",
                "M8 8h8",
                "M8 12h8",
                "M8 16h5"
            )
        )
    }

    val Power: ImageVector by lazy {
        strokeIcon(
            "Power",
            strokePaths = listOf(
                "M12 3v8",
                "M6.5 6.5a8 8 0 1 0 11 0"
            )
        )
    }

    val Info: ImageVector by lazy {
        strokeIcon(
            "Info",
            strokePaths = listOf(
                circlePath(12f, 12f, 8.5f),
                "M12 11v5",
                "M12 8v.5"
            )
        )
    }

    val Help: ImageVector by lazy {
        strokeIcon(
            "Help",
            strokePaths = listOf(
                circlePath(12f, 12f, 8.5f),
                "M9.6 9.7a2.5 2.5 0 0 1 4.9.5c0 1.6-2.5 1.9-2.5 3.3",
                "M12 17v.5"
            )
        )
    }

    val Location: ImageVector by lazy {
        strokeIcon(
            "Location",
            strokePaths = listOf(
                "M12 21s-6-5.5-6-11a6 6 0 0 1 12 0c0 5.5-6 11-6 11z",
                circlePath(12f, 10f, 2f)
            )
        )
    }

    val Send: ImageVector by lazy {
        strokeIcon("Send", strokePaths = listOf("M4 12l16-8-6 16-2-6z"))
    }

    val Check: ImageVector by lazy {
        strokeIcon("Check", strokePaths = listOf("M5 12.5l4.5 4.5L19 7"))
    }

    val DoubleCheck: ImageVector by lazy {
        strokeIcon(
            "DoubleCheck",
            strokePaths = listOf(
                "M3 12.5l4.5 4.5L14 10.5",
                "M10 12.5l4.5 4.5L21 10.5"
            )
        )
    }

    val Clock: ImageVector by lazy {
        strokeIcon("Clock", strokePaths = listOf(circlePath(12f, 12f, 8f), "M12 8v4l3 2"))
    }

    val Alert: ImageVector by lazy {
        strokeIcon(
            "Alert",
            strokePaths = listOf(
                "M12 4l9 16H3z",
                "M12 10v4",
                "M12 17v.5"
            )
        )
    }

    val Lock: ImageVector by lazy {
        strokeIcon(
            "Lock",
            strokePaths = listOf(
                rectPath(5f, 11f, 14f, 9f, 1.5f),
                "M8 11V8a4 4 0 0 1 8 0v3"
            )
        )
    }

    val Unlock: ImageVector by lazy {
        strokeIcon(
            "Unlock",
            strokePaths = listOf(
                rectPath(5f, 11f, 14f, 9f, 1.5f),
                "M8 11V8a4 4 0 0 1 7.46-2"
            )
        )
    }

    val Repeater: ImageVector by lazy {
        strokeIcon(
            "Repeater",
            strokePaths = listOf(
                "M8.5 21L12 10.5 15.5 21",
                "M9.2 5.2a4 4 0 0 0 0 5.6",
                "M14.8 5.2a4 4 0 0 1 0 5.6",
                "M6.7 2.7a7.5 7.5 0 0 0 0 10.6",
                "M17.3 2.7a7.5 7.5 0 0 1 0 10.6"
            ),
            fillPaths = listOf(circlePath(12f, 8f, 1.5f))
        )
    }

    /** Simplified single-wave repeater tower legible at 12-13dp for compact route hop indicators. */
    val RelayMini: ImageVector by lazy {
        strokeIcon(
            name = "RelayMini",
            strokeWidth = 2.0f,
            strokePaths = listOf(
                "M8.5 20.5L12 11l3.5 9.5",
                "M8.2 5.2a5.4 5.4 0 0 0 0 7.6",
                "M15.8 5.2a5.4 5.4 0 0 1 0 7.6"
            ),
            fillPaths = listOf(circlePath(12f, 9f, 1.7f))
        )
    }

    val Room: ImageVector by lazy {
        strokeIcon(
            "Room",
            strokePaths = listOf(
                "M4 20V8l8-5 8 5v12z",
                "M10 20v-6h4v6"
            )
        )
    }

    val Sensor: ImageVector by lazy {
        strokeIcon(
            "Sensor",
            strokePaths = listOf(
                circlePath(12f, 12f, 3f),
                "M12 3v3", "M12 18v3", "M3 12h3", "M18 12h3"
            )
        )
    }

    val StarFilled: ImageVector by lazy {
        strokeIcon(
            "StarFilled",
            fillPaths = listOf("M12 3.5l2.6 5.4 5.9.8-4.3 4.1 1.1 5.9L12 16.9l-5.3 2.8 1.1-5.9-4.3-4.1 5.9-.8z")
        )
    }

    val Pin: ImageVector by lazy {
        strokeIcon(
            "Pin",
            strokePaths = listOf(
                "M9 3.5h6",
                "M10 3.5v5.2L7 12v1.5h10V12l-3-3.3V3.5",
                "M12 13.5v7"
            )
        )
    }

    val Copy: ImageVector by lazy {
        strokeIcon(
            "Copy",
            strokePaths = listOf(
                rectPath(8f, 8f, 12f, 12f, 2f),
                "M16 8V5a1 1 0 0 0-1-1H5a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h3"
            )
        )
    }

    val Refresh: ImageVector by lazy {
        strokeIcon(
            "Refresh",
            strokePaths = listOf(
                "M20 12a8 8 0 1 1-2.3-5.7",
                "M20 4v5h-5"
            )
        )
    }

    val Fit: ImageVector by lazy {
        strokeIcon(
            "Fit",
            strokePaths = listOf(
                "M4 9V4h5", "M20 9V4h-5", "M4 15v5h5", "M20 15v5h-5"
            )
        )
    }

    val Locate: ImageVector by lazy {
        strokeIcon(
            "Locate",
            strokePaths = listOf(
                circlePath(12f, 12f, 3.5f),
                "M12 2.5v4", "M12 17.5v4", "M2.5 12h4", "M17.5 12h4"
            )
        )
    }

    val Group: ImageVector by lazy {
        strokeIcon(
            "Group",
            strokePaths = listOf(
                circlePath(8f, 9f, 3f),
                circlePath(16f, 9f, 3f),
                circlePath(12f, 16.5f, 3f)
            )
        )
    }

    val Coverage: ImageVector by lazy {
        strokeIcon(
            "Coverage",
            strokePaths = listOf(
                "M13.25 7.67 10.75 12h-5l-2.5-4.33 2.5-4.33h5z",
                "M13.25 16.33 10.75 20.66h-5l-2.5-4.33L5.75 12h5z",
                "M20.75 12l-2.5 4.33h-5L10.75 12l2.5-4.33h5z"
            )
        )
    }

    val Trash: ImageVector by lazy {
        strokeIcon(
            "Trash",
            strokePaths = listOf(
                "M3 6h18",
                "M8 6V4h8v2",
                "M6 6l1 14a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-14",
                "M10 11v6",
                "M14 11v6"
            )
        )
    }

    val Reply: ImageVector by lazy {
        strokeIcon(
            "Reply",
            strokePaths = listOf(
                "M9.5 15L4 9.5 9.5 4",
                "M4 9.5h10a6 6 0 0 1 6 6V20"
            )
        )
    }

    val Share: ImageVector by lazy {
        strokeIcon(
            "Share",
            strokePaths = listOf(
                "M12 14.5v-11M8 7.5l4-4 4 4",
                "M7 10.5H5.5v10h13v-10H17"
            )
        )
    }

    val Select: ImageVector by lazy {
        strokeIcon(
            "Select",
            strokePaths = listOf(
                circlePath(12f, 12f, 8.5f),
                "M8.5 12.5l2.5 2.5 4.5-5"
            )
        )
    }

    val Block: ImageVector by lazy {
        strokeIcon(
            "Block",
            strokePaths = listOf(
                circlePath(12f, 12f, 8.5f),
                "M6 6l12 12"
            )
        )
    }

    val Star: ImageVector by lazy {
        strokeIcon(
            "Star",
            strokePaths = listOf(
                "M12 3.5l2.6 5.3 5.9.8-4.2 4.1 1 5.8L12 16.7l-5.3 2.8 1-5.8-4.2-4.1 5.9-.8z"
            )
        )
    }

    val More: ImageVector by lazy {
        strokeIcon(
            "More",
            fillPaths = listOf(
                circlePath(5.5f, 12f, 1.5f),
                circlePath(12f, 12f, 1.5f),
                circlePath(18.5f, 12f, 1.5f)
            )
        )
    }

    // ---- Additional icons ported 1-to-1 from apps/web/src/components/Icons.tsx ----

    val Contacts: ImageVector by lazy { Users }

    val Eye: ImageVector by lazy {
        strokeIcon(
            "Eye",
            strokePaths = listOf(
                "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z",
                circlePath(12f, 12f, 3f)
            )
        )
    }

    val EyeOff: ImageVector by lazy {
        strokeIcon(
            "EyeOff",
            strokePaths = listOf(
                "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z",
                circlePath(12f, 12f, 3f),
                "M4 20L20 4"
            )
        )
    }

    val Usb: ImageVector by lazy {
        strokeIcon(
            "Usb",
            strokePaths = listOf(
                "M12 3v18",
                "M12 21l-3-3",
                "M12 21l3-3",
                "M12 9l4-2v4",
                "M12 13l-4-2V7",
                circlePath(12f, 3f, 1f)
            )
        )
    }

    val Phone: ImageVector by lazy {
        strokeIcon(
            "Phone",
            strokePaths = listOf(
                rectPath(7f, 3f, 10f, 18f, 2f),
                "M11 18h2"
            )
        )
    }

    val Port: ImageVector by lazy {
        strokeIcon(
            "Port",
            strokePaths = listOf(
                rectPath(3.5f, 8f, 17f, 8f, 1.5f),
                "M8 12h.01",
                "M12 12h.01",
                "M16 12h.01"
            )
        )
    }

    val Stop: ImageVector by lazy {
        strokeIcon("Stop", strokePaths = listOf(rectPath(7f, 7f, 10f, 10f, 1.5f)))
    }

    val Pause: ImageVector by lazy {
        strokeIcon("Pause", strokePaths = listOf("M9 6.5v11", "M15 6.5v11"))
    }

    val Minus: ImageVector by lazy {
        strokeIcon("Minus", strokePaths = listOf("M5 12h14"))
    }

    val PersonAdd: ImageVector by lazy {
        strokeIcon(
            "PersonAdd",
            strokePaths = listOf(
                circlePath(9f, 8f, 4f),
                "M2 21c0-4 3.1-7 7-7s7 3 7 7",
                "M19 8v6",
                "M16 11h6"
            )
        )
    }

    val Signal: ImageVector by lazy {
        strokeIcon(
            "Signal",
            strokePaths = listOf("M4 18v-3", "M9 18v-7", "M14 18V7", "M19 18V4")
        )
    }

    val Ping: ImageVector by lazy {
        strokeIcon(
            "Ping",
            strokePaths = listOf(
                "M4 8h15",
                "M15 4l4 4-4 4",
                "M20 16H5",
                "M9 12l-4 4 4 4"
            )
        )
    }

    val Save: ImageVector by lazy {
        strokeIcon(
            "Save",
            strokePaths = listOf(
                "M5 4h11l3 3v13H5z",
                "M8 4v5h7V4",
                "M8 20v-6h8v6"
            )
        )
    }

    val Direct: ImageVector by lazy {
        strokeIcon(
            "Direct",
            strokePaths = listOf(
                circlePath(5f, 12f, 2.4f),
                circlePath(19f, 12f, 2.4f),
                "M8 12h8"
            )
        )
    }

    val LinkOff: ImageVector by lazy {
        strokeIcon(
            "LinkOff",
            strokePaths = listOf(
                "M10 14l4-4",
                "M8.5 15.5l-2 2a3 3 0 0 1-4-4l2-2",
                "M15.5 8.5l2-2a3 3 0 0 1 4 4l-2 2",
                "M4 4l16 16"
            )
        )
    }

    val Map: ImageVector by lazy {
        strokeIcon(
            "Map",
            strokePaths = listOf(
                "M3 6l6-2 6 2 6-2v14l-6 2-6-2-6 2z",
                "M9 4v14",
                "M15 6v14"
            )
        )
    }

    val LocateOn: ImageVector by lazy {
        strokeIcon(
            "LocateOn",
            strokePaths = listOf(
                "M12 2.5v4", "M12 17.5v4", "M2.5 12h4", "M17.5 12h4"
            ),
            fillPaths = listOf(circlePath(12f, 12f, 3.5f))
        )
    }

    val Heading: ImageVector by lazy {
        strokeIcon(
            "Heading",
            strokePaths = listOf("M12 3l7 18-7-4-7 4z"),
            fillPaths = listOf("M12 3l7 18-7-4-7 4z")
        )
    }

    val Compass: ImageVector by lazy {
        strokeIcon(
            "Compass",
            strokePaths = listOf("M12 3l4 9h-8z", "M8 12l4 9 4-9"),
            fillPaths = listOf("M12 3l4 9h-8z")
        )
    }

    val Battery: ImageVector by lazy {
        strokeIcon(
            "Battery",
            strokePaths = listOf(
                rectPath(2.5f, 7f, 16.5f, 10f, 2f),
                "M21.5 10.5v3",
                "M6 10.5v3",
                "M9 10.5v3"
            )
        )
    }

    val Down: ImageVector by lazy {
        strokeIcon("Down", strokePaths = listOf("M12 5v14", "M6 13l6 6 6-6"))
    }

    val Up: ImageVector by lazy {
        strokeIcon("Up", strokePaths = listOf("M12 19V5", "M6 11l6-6 6 6"))
    }

    val Filter: ImageVector by lazy {
        strokeIcon("Filter", strokePaths = listOf("M4 5h16l-6.2 7.4V18l-3.6 2v-7.6z"))
    }

    val Survey: ImageVector by lazy {
        strokeIcon(
            "Survey",
            strokePaths = listOf(
                "M4 18.5c3.5 0 4-5 8-5s4.5-5 8-5",
                circlePath(4f, 18.5f, 1.6f),
                circlePath(12f, 13.5f, 1.6f),
                circlePath(20f, 8.5f, 1.6f)
            )
        )
    }

    val CloudUp: ImageVector by lazy {
        strokeIcon(
            "CloudUp",
            strokePaths = listOf(
                "M4 14.9A7 7 0 1 1 15.7 8h1.8a4.5 4.5 0 0 1 2.5 8.2",
                "M12 12v9",
                "M8 16l4-4 4 4"
            )
        )
    }

    val CloudCheck: ImageVector by lazy {
        strokeIcon(
            "CloudCheck",
            strokePaths = listOf(
                "M17.5 19H9a7 7 0 1 1 6.7-9h1.8a4.5 4.5 0 1 1 0 9z",
                "M8.6 13.2l2.2 2.2 3.8-4"
            )
        )
    }

    val Sound: ImageVector by lazy {
        strokeIcon(
            "Sound",
            strokePaths = listOf(
                "M4 9.5v5h3.5l4.5 4v-13l-4.5 4z",
                "M15.5 9a4.2 4.2 0 0 1 0 6",
                "M18 6.5a7.8 7.8 0 0 1 0 11"
            )
        )
    }

    val SoundOff: ImageVector by lazy {
        strokeIcon(
            "SoundOff",
            strokePaths = listOf(
                "M4 9.5v5h3.5l4.5 4v-13l-4.5 4z",
                "M16 9.5l5 5",
                "M21 9.5l-5 5"
            )
        )
    }

    val Smile: ImageVector by lazy {
        strokeIcon(
            "Smile",
            strokePaths = listOf(
                circlePath(12f, 12f, 9f),
                "M8.5 14.5a4.5 4.5 0 0 0 7 0",
                "M9 9.5h.01",
                "M15 9.5h.01"
            )
        )
    }

    val Sad: ImageVector by lazy {
        strokeIcon(
            "Sad",
            strokePaths = listOf(
                circlePath(12f, 12f, 9f),
                "M8.5 16.5a4.5 4.5 0 0 1 7 0",
                "M9 9.5h.01",
                "M15 9.5h.01"
            )
        )
    }

    val Heart: ImageVector by lazy {
        strokeIcon(
            "Heart",
            strokePaths = listOf("M12 20s-7.5-4.6-7.5-10.2A4.2 4.2 0 0 1 12 7.3a4.2 4.2 0 0 1 7.5 2.5C19.5 15.4 12 20 12 20z")
        )
    }

    val HeartFilled: ImageVector by lazy {
        strokeIcon(
            "HeartFilled",
            fillPaths = listOf("M12 20s-7.5-4.6-7.5-10.2A4.2 4.2 0 0 1 12 7.3a4.2 4.2 0 0 1 7.5 2.5C19.5 15.4 12 20 12 20z")
        )
    }

    val ThumbUp: ImageVector by lazy {
        strokeIcon(
            "ThumbUp",
            strokePaths = listOf(
                "M7 11v9H4v-9z",
                "M7 11l4-7c1.5 0 2.5 1 2.5 2.5V10h5a2 2 0 0 1 2 2.3l-1.2 6A2 2 0 0 1 17.3 20H7"
            )
        )
    }

    val ThumbDown: ImageVector by lazy {
        strokeIcon(
            "ThumbDown",
            strokePaths = listOf(
                "M7 13V4H4v9z",
                "M7 13l4 7c1.5 0 2.5-1 2.5-2.5V14h5a2 2 0 0 0 2-2.3l-1.2-6A2 2 0 0 0 17.3 4H7"
            )
        )
    }

    val Party: ImageVector by lazy {
        strokeIcon(
            "Party",
            strokePaths = listOf(
                "M4 20l4-11 7 7z",
                "M13 3.5v2",
                "M18.5 5.5L17 7",
                "M20.5 11h-2",
                "M15.5 9.5c1-1 2.5-1 3.5 0"
            )
        )
    }

    val Leaf: ImageVector by lazy {
        strokeIcon(
            "Leaf",
            strokePaths = listOf(
                "M5 19C5 10 10 5 19 5c0 9-5 14-14 14z",
                "M5 19l7-7"
            )
        )
    }

    val Cup: ImageVector by lazy {
        strokeIcon(
            "Cup",
            strokePaths = listOf(
                "M5 9h11v5a5 5 0 0 1-5 5h-1a5 5 0 0 1-5-5z",
                "M16 10.5h1.5a2.5 2.5 0 0 1 0 5H16",
                "M9 3.5V6",
                "M12.5 3.5V6"
            )
        )
    }

    val Car: ImageVector by lazy {
        strokeIcon(
            "Car",
            strokePaths = listOf(
                "M5 16.5v-4l2.2-5h9.6l2.2 5v4z",
                "M5 16.5v2",
                "M19 16.5v2",
                "M8 13.5h.01",
                "M16 13.5h.01"
            )
        )
    }

    val Ball: ImageVector by lazy {
        strokeIcon(
            "Ball",
            strokePaths = listOf(
                circlePath(12f, 12f, 9f),
                "M5.6 5.6a9 9 0 0 1 0 12.8",
                "M18.4 5.6a9 9 0 0 0 0 12.8"
            )
        )
    }

    val Bulb: ImageVector by lazy {
        strokeIcon(
            "Bulb",
            strokePaths = listOf(
                "M9.5 18h5",
                "M10.5 21h3",
                "M12 3a6 6 0 0 0-3.5 10.9V15.5h7v-1.6A6 6 0 0 0 12 3z"
            )
        )
    }

    val Edit: ImageVector by lazy {
        strokeIcon("Edit", strokePaths = listOf("M4 20h4L19 9l-4-4L4 16z"))
    }

    val Hash: ImageVector by lazy {
        strokeIcon("Hash", strokePaths = listOf("M9 4L7 20", "M17 4l-2 16", "M4.5 9h15", "M3.5 15h15"))
    }

    val Key: ImageVector by lazy {
        strokeIcon(
            "Key",
            strokePaths = listOf(
                circlePath(8f, 15f, 4f),
                "M11 12l9-9",
                "M17 6l3 3"
            )
        )
    }

    val PinOff: ImageVector by lazy {
        strokeIcon(
            "PinOff",
            strokePaths = listOf(
                "M9 3.5h6",
                "M10 3.5v5.2L7 12v1.5h10V12l-3-3.3V3.5",
                "M12 13.5v7",
                "M4 4l16 16"
            )
        )
    }

    val Moon: ImageVector by lazy {
        strokeIcon(
            "Moon",
            strokePaths = listOf("M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z")
        )
    }

    val Preview: ImageVector by lazy {
        strokeIcon(
            "Preview",
            strokePaths = listOf(
                rectPath(3f, 4f, 18f, 16f, 2.5f),
                "M7 9h6",
                "M7 13h10",
                "M7 17h7"
            )
        )
    }

    val Chart: ImageVector by lazy {
        strokeIcon(
            "Chart",
            strokePaths = listOf(
                "M4 19h16",
                "M6 15l4-5 3 3 5-7"
            )
        )
    }

    val External: ImageVector by lazy {
        strokeIcon(
            "External",
            strokePaths = listOf(
                "M14 4h6v6",
                "M20 4l-9 9",
                "M18 14v5.5H4.5V6H10"
            )
        )
    }
}

/**
 * Exact Ommesh Chat tab icon (`ChatIcon` from `Icons.tsx`):
 * the speech bubble with the 3-node mesh inside. When [active] is true,
 * the top apex node turns green (`apexColor`), matching `.tabbar button.on .apex`.
 */
@Composable
fun OmmeshChatTabIcon(
    tint: Color,
    apexColor: Color,
    active: Boolean,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier
) {
    val bubblePath = remember {
        PathParser().parsePathString(
            "M7.5 3h9a5 5 0 0 1 5 5v5.5a5 5 0 0 1-5 5H9.5l-6 3v-5a5 5 0 0 1-1-3V8a5 5 0 0 1 5-5Z"
        ).toPath()
    }
    val scaledBubble = remember { Path() }
    val scaleMatrix = remember { androidx.compose.ui.graphics.Matrix() }
    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 24f
        val sy = this.size.height / 24f
        scaledBubble.reset()
        scaledBubble.addPath(bubblePath)
        scaleMatrix.reset()
        scaleMatrix.scale(sx, sy)
        scaledBubble.transform(scaleMatrix)
        drawPath(
            path = scaledBubble,
            color = tint,
            style = Stroke(width = 1.75f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = tint,
            start = Offset(7.5f * sx, 13f * sy),
            end = Offset(12f * sx, 8.5f * sy),
            strokeWidth = 1.4f * sx,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(12f * sx, 8.5f * sy),
            end = Offset(16.5f * sx, 13f * sy),
            strokeWidth = 1.4f * sx,
            cap = StrokeCap.Round
        )
        drawCircle(color = tint, radius = 1.75f * sx, center = Offset(7.5f * sx, 13f * sy))
        drawCircle(color = tint, radius = 1.75f * sx, center = Offset(16.5f * sx, 13f * sy))
        drawCircle(
            color = if (active) apexColor else tint,
            radius = 1.75f * sx,
            center = Offset(12f * sx, 8.5f * sy)
        )
    }
}

/**
 * Exact Ommesh app icon from `apps/web/public/icon.svg` (64x64 viewBox).
 */
@Composable
fun OmmeshAppIcon(
    size: Dp = 28.dp,
    modifier: Modifier = Modifier
) {
    val bubblePath = remember {
        PathParser().parsePathString(
            "M23 15h18a10 10 0 0 1 10 10v11a10 10 0 0 1-10 10H27L15 52V42a10 10 0 0 1-2-6V25a10 10 0 0 1 10-10Z"
        ).toPath()
    }
    val scaledBubble = remember { Path() }
    val scaleMatrix = remember { androidx.compose.ui.graphics.Matrix() }
    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 64f
        val sy = this.size.height / 64f
        drawRoundRect(
            color = Color(0xFF3B414D),
            topLeft = Offset.Zero,
            size = Size(this.size.width, this.size.height),
            cornerRadius = CornerRadius(14f * sx, 14f * sy)
        )
        scaledBubble.reset()
        scaledBubble.addPath(bubblePath)
        scaleMatrix.reset()
        scaleMatrix.scale(sx, sy)
        scaledBubble.transform(scaleMatrix)
        val blue = Color(0xFF74ADE8)
        val green = Color(0xFFA1C181)
        drawPath(
            path = scaledBubble,
            color = blue,
            style = Stroke(width = 3.5f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = blue,
            start = Offset(23f * sx, 34f * sy),
            end = Offset(32f * sx, 25f * sy),
            strokeWidth = 2.5f * sx,
            cap = StrokeCap.Round
        )
        drawLine(
            color = blue,
            start = Offset(32f * sx, 25f * sy),
            end = Offset(41f * sx, 34f * sy),
            strokeWidth = 2.5f * sx,
            cap = StrokeCap.Round
        )
        drawCircle(color = blue, radius = 3.5f * sx, center = Offset(23f * sx, 34f * sy))
        drawCircle(color = blue, radius = 3.5f * sx, center = Offset(41f * sx, 34f * sy))
        drawCircle(color = green, radius = 3.5f * sx, center = Offset(32f * sx, 25f * sy))
    }
}

@Composable
fun OmmeshIcon(
    imageVector: ImageVector,
    tint: Color,
    size: Dp = 18.dp,
    contentDescription: String? = null,
    modifier: Modifier = Modifier
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size)
    )
}
