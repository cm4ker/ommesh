package dev.cm4ker.meshnet.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.cm4ker.meshnet.app.ui.theme.AllOmmeshThemes
import dev.cm4ker.meshnet.app.ui.theme.OnyxColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultipartBubbleContrastTest {
    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }

    @Test
    fun receivedPartsRemainLegibleWhileWaitingAndAfterTimeoutInEveryTheme() {
        for (c in AllOmmeshThemes) {
            for (surface in listOf(c.bubbleAssembling, c.bubbleIncomplete)) {
                assertEquals("wallpaper must not bleed through: ${c.id}", 1f, surface.alpha, 0f)
                assertTrue("received text: ${c.id}", contrast(c.bubbleText, surface) >= 4.5f)
            }
        }
    }

    @Test
    fun onyxIncompleteLabelsAndTimeStayLegibleOnTheirActualSurfaces() {
        val c = OnyxColors
        val surface = c.bubbleIncomplete
        assertTrue(contrast(c.bubbleTextFaint, surface) >= 4.5f)
        // The header, missing-part chip, and received/total badge have different fills.
        for (alpha in listOf(0f, 0.12f, 0.18f)) {
            val fill = c.bubbleWarning.copy(alpha = alpha).compositeOver(surface)
            assertTrue("warning on fill $alpha", contrast(c.bubbleWarning, fill) >= 4.5f)
        }
    }
}
