package dev.cm4ker.meshnet.app.radio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleHelloGateTest {
    private val gate = BleHelloGate<Any, Any>()
    private val esp = Any()
    private val nrf = Any()
    private val tx = Any()

    @Test fun onlyPendingSubscriptionBuffersFramesAndDeliversThemInOrderAfterAck() {
        gate.reset(esp)
        gate.connect(esp)
        gate.onMtu(esp, 251, true)
        gate.holdEarlyFrame(esp, byteArrayOf(9))
        assertTrue(gate.expectCccd(esp, tx, true))
        gate.holdEarlyFrame(nrf, byteArrayOf(8))
        gate.holdEarlyFrame(esp, byteArrayOf(1))
        gate.holdEarlyFrame(esp, byteArrayOf(2))
        assertEquals(null, gate.pollEarlyFrame(esp))
        assertTrue(gate.onCccd(esp, tx, true))
        assertEquals(null, gate.pollEarlyFrame(nrf))
        assertEquals(1, gate.pollEarlyFrame(esp)?.single()?.toInt())
        assertEquals(2, gate.pollEarlyFrame(esp)?.single()?.toInt())
        assertEquals(null, gate.pollEarlyFrame(esp))
    }

    @Test fun earlyFramesAreBoundedAndDiscardedOnFailureOrGattReplacement() {
        gate.reset(esp)
        gate.connect(esp)
        gate.onMtu(esp, 251, true)
        gate.expectCccd(esp, tx, true)
        repeat(8) { assertTrue(gate.holdEarlyFrame(esp, byteArrayOf(1))) }
        assertFalse(gate.holdEarlyFrame(esp, byteArrayOf(2)))
        assertTrue(gate.onCccd(esp, tx, false))
        assertTrue(gate.expectCccd(esp, tx, true))
        assertTrue(gate.holdEarlyFrame(esp, byteArrayOf(3)))
        gate.reset(nrf)
        gate.connect(nrf)
        gate.onMtu(nrf, 247, true)
        gate.expectCccd(nrf, tx, true)
        gate.onCccd(nrf, tx, true)
        assertEquals(null, gate.pollEarlyFrame(nrf))
    }

    @Test fun failedS3MtuThenMissingCallbackNeverEntersHello() {
        gate.reset(esp)
        gate.connect(esp)
        gate.onMtu(esp, 23, false, 6)
        assertFalse(gate.canDiscover(esp))
        assertTrue(gate.takeRetry())
        gate.reset()
        val retry = Any()
        gate.reset(retry)
        gate.connect(retry)
        gate.onMtu(esp, 247, true, 0)
        assertFalse(gate.canDiscover(retry))
        assertFalse(gate.canWrite(retry, 22))
        assertFalse(gate.takeRetry())
        assertEquals("MTU=23, GATT=6", gate.rejection)
    }

    @Test fun lateSuccessOnSameGattOrFreshLinkRecoversWithoutReplayingWrites() {
        for (retry in listOf(false, true)) {
            val fresh = BleHelloGate<Any, Any>()
            fresh.reset(esp)
            fresh.connect(esp)
            fresh.onMtu(esp, 23, false, 6)
            val owner = if (retry) Any() else esp
            if (retry) {
                assertTrue(fresh.takeRetry())
                fresh.reset(owner)
                fresh.connect(owner)
            }
            fresh.onMtu(owner, 247, true, 0)
            assertEquals(null, fresh.rejection)
            assertTrue(fresh.expectCccd(owner, tx, true))
            assertFalse(fresh.canWrite(owner, 22))
            assertTrue(fresh.onCccd(owner, tx, true))
            assertTrue(fresh.canWrite(owner, 22))
            assertTrue(fresh.canWrite(owner, 244))
            assertFalse(fresh.canWrite(owner, 245))
            assertFalse(fresh.takeRetry())
        }
    }

    @Test fun unknownFailedDefaultAndShortMtuCannotStartHello() {
        gate.reset(esp)
        gate.connect(esp)
        assertFalse(gate.canDiscover(esp))
        gate.onMtu(esp, 517, false)
        assertFalse(gate.canDiscover(esp))
        for (size in listOf(23, 24, 25, 85, 91, 518)) {
            gate.onMtu(esp, size, true)
            assertFalse(gate.canDiscover(esp))
            assertFalse(gate.expectCccd(esp, tx, true))
            assertFalse(gate.canStart(esp))
        }
    }

    @Test fun fullSelfAndDeviceInfoFitAtBoundaryAndNormalNegotiatedSizes() {
        for ((radio, size) in listOf(esp to 92, nrf to 247, esp to 251, nrf to 517)) {
            gate.reset(radio)
            assertTrue(gate.connect(radio))
            gate.onMtu(radio, size, true)
            assertTrue(gate.canDiscover(radio))
            assertTrue(gate.expectCccd(radio, tx, true))
            assertFalse(gate.canStart(radio))
            assertTrue(gate.onCccd(radio, tx, true))
            assertTrue(gate.canStart(radio))
            assertFalse(gate.onCccd(radio, tx, true))
        }
    }

    @Test fun sharedMtuMayArriveEarlyOrLateButMustBelongToThisGatt() {
        gate.reset(esp)
        assertFalse(gate.isConnected(esp))
        gate.onMtu(esp, 23, false, 6)
        assertFalse(gate.isConnected(esp))
        assertEquals("MTU=23, GATT=6", gate.rejection)
        gate.onMtu(esp, 251, true)
        assertEquals(null, gate.rejection)
        assertFalse(gate.canDiscover(esp))
        assertTrue(gate.connect(esp))
        assertTrue(gate.isConnected(esp))
        assertFalse(gate.isConnected(nrf))
        assertFalse(gate.connect(esp))
        gate.onMtu(esp, 23, false)
        assertTrue(gate.canDiscover(esp))
        assertTrue(gate.expectCccd(esp, tx, true))
        gate.reset(nrf)
        gate.connect(nrf)
        gate.onMtu(esp, 251, true)
        assertFalse(gate.canDiscover(nrf))
        gate.onMtu(nrf, 23, true)
        gate.onMtu(nrf, 247, true)
        assertTrue(gate.expectCccd(nrf, tx, true))
        assertFalse(gate.onCccd(esp, tx, true))
        assertFalse(gate.canStart(nrf))
        assertTrue(gate.onCccd(nrf, tx, true))
        assertTrue(gate.canStart(nrf))
        gate.reset()
        gate.onMtu(nrf, 247, true)
        assertFalse(gate.canStart(nrf))
    }

    @Test fun missingDescriptorLocalFailureAndWrongOrRejectedAckAreNotReady() {
        gate.reset(esp)
        gate.connect(esp)
        gate.onMtu(esp, 251, true)
        assertFalse(gate.expectCccd(esp, null, true))
        assertFalse(gate.expectCccd(esp, tx, false))
        assertFalse(gate.onCccd(esp, tx, true))
        assertTrue(gate.expectCccd(esp, tx, true))
        assertFalse(gate.onCccd(esp, Any(), true))
        assertTrue(gate.onCccd(esp, tx, false))
        assertFalse(gate.canStart(esp))
        assertTrue(gate.expectCccd(esp, tx, true))
        gate.onMtu(esp, 23, true)
        assertTrue(gate.onCccd(esp, tx, true))
        assertFalse(gate.canStart(esp))
    }
}
