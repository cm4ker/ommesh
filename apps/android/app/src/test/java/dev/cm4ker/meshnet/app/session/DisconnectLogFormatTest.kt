package dev.cm4ker.meshnet.app.session

import org.junit.Assert.assertEquals
import org.junit.Test

class DisconnectLogFormatTest {
    @Test
    fun distinguishesDroppedConnectionFromFailedReconnectAttempt() {
        assertEquals(
            "Connection closed: связь прервалась",
            OmmeshController.formatDisconnectLogLine(transportConnected = true, reason = "связь прервалась")
        )
        assertEquals(
            "Connection closed",
            OmmeshController.formatDisconnectLogLine(transportConnected = true, reason = null)
        )
        assertEquals(
            "Connect failed: связь прервалась",
            OmmeshController.formatDisconnectLogLine(transportConnected = false, reason = "связь прервалась")
        )
        assertEquals(
            "Connect failed",
            OmmeshController.formatDisconnectLogLine(transportConnected = false, reason = null)
        )
    }
}
