package dev.cm4ker.meshnet.app.ui.screens

import dev.cm4ker.meshnet.app.model.SensorSeriesChannel
import dev.cm4ker.meshnet.app.model.SensorSeriesPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PowerHistoryTest {
    private val watts = SensorSeriesChannel(3, 0x80, min = 0.0, avg = 0.0, max = 0.0)
    private val volts = SensorSeriesChannel(3, 0x74, min = 4.5, avg = 4.81, max = 5.0)
    private val amps = SensorSeriesChannel(3, 0x75, min = -0.006, avg = -0.006, max = -0.006)

    @Test fun signedPowerUsesBothEndsAndTheMatchingChannel() {
        val history = NodeAdminHelpers.powerSummary(watts, listOf(volts, amps, watts))
        val shown = NodeAdminHelpers.summarizeSeries(history, "C", "hPa")
        assertEquals("node.unit.milliwatt", shown.unitKey)
        assertEquals(-30.0, shown.min, 1e-8)
        assertEquals(-28.86, shown.avg, 1e-8)
        assertEquals(-27.0, shown.max, 1e-8)
        assertSame(watts, NodeAdminHelpers.powerSummary(watts, listOf(volts, amps.copy(channel = 2))))
    }

    @Test fun crossingZeroIncludesBothExtremes() {
        val history = NodeAdminHelpers.powerSummary(watts, listOf(volts, amps.copy(avg = 0.0, max = 0.01)))
        assertEquals(-0.030, history.min, 1e-8)
        assertEquals(0.0, history.avg, 1e-8)
        assertEquals(0.05, history.max, 1e-8)
    }

    @Test fun leaveMeasuredPointsAndOtherSensorsAlone() {
        val measured = watts.copy(points = listOf(SensorSeriesPoint(101L, 0.26)))
        assertSame(measured, NodeAdminHelpers.powerSummary(measured, listOf(volts, amps)))
        assertSame(volts, NodeAdminHelpers.powerSummary(volts, listOf(volts, amps)))
    }
}
