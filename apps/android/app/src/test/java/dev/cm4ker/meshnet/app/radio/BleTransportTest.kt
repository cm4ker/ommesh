package dev.cm4ker.meshnet.app.radio

import android.content.Context
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleTransportTest {

    @Test
    fun bluetoothReceiverUsesExportedFlagOnApi33Plus() {
        assertNull(BleScanner.bluetoothReceiverFlags(Build.VERSION_CODES.S_V2))
        assertEquals(
            Context.RECEIVER_EXPORTED,
            BleScanner.bluetoothReceiverFlags(Build.VERSION_CODES.TIRAMISU)
        )
        assertEquals(
            Context.RECEIVER_EXPORTED,
            BleScanner.bluetoothReceiverFlags(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
    }

    @Test
    fun bondPollIntervalIsShorterThanPairTimeout() {
        assertEquals(1_000L, BleTransport.BOND_POLL_MS)
        assertEquals(40_000L, BleTransport.PAIR_TIMEOUT_MS)
    }

    @Test
    fun trafficExtendsTheIdleDeadlineWithoutRepeatingHigh() {
        var now = 0L
        var deadline = 0L
        val requests = mutableListOf<String>()
        val gate = BlePriorityGate<Any>(
            restartIdleTimer = { delay -> deadline = now + delay; true },
            requestHigh = { requests.add("high") },
            requestBalanced = { requests.add("balanced") }
        )
        val gatt = Any()
        repeat(10) {
            gate.activity(gatt)
            assertEquals(now + 15_000L, deadline)
            now += 3_000L
        }
        assertEquals(listOf("high"), requests)
        now = deadline
        gate.idle(gatt)
        gate.activity(gatt)
        assertEquals(listOf("high", "balanced", "high"), requests)
    }

    @Test
    fun rejectedHighIsRetriedAndAnAcceptedRequestBelongsToOneGattOnly() {
        data class Link(val address: String)
        var calls = 0
        val gate = BlePriorityGate<Link>({ true }, { ++calls > 1 }, {})
        val first = Link("radio")
        val replacement = first.copy()
        repeat(3) { gate.activity(first) }
        assertEquals(2, calls)
        gate.activity(replacement)
        assertEquals(3, calls)
        gate.reset()
        gate.activity(replacement)
        assertEquals(4, calls)
    }

    @Test
    fun aFailedIdleTimerCannotLeaveAnActiveBoost() {
        var scheduled = false
        var high = 0
        var balanced = 0
        val gate = BlePriorityGate<Any>({ scheduled }, { high++; true }, { balanced++ })
        val gatt = Any()
        gate.activity(gatt)
        assertEquals(0, high)
        scheduled = true
        gate.activity(gatt)
        scheduled = false
        gate.activity(gatt)
        assertEquals(1, balanced)
        scheduled = true
        gate.activity(gatt)
        assertEquals(2, high)
    }
}
