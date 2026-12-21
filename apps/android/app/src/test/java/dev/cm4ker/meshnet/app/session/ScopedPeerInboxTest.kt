package dev.cm4ker.meshnet.app.session

import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class ScopedPeerInboxTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private fun snapshot(key: String) = SessionSnapshot(
        selfInfo = SelfInfo(1, 0, 0, key, 0.0, 0.0, 0, 0, 7, 5, "Test")
    )

    private fun packet(key: String, n: Int) =
        PeerDataPacket("0123456789ab", 256, byteArrayOf(n.toByte()), n.toLong(), 1.0, null, key)

    @Test
    fun packetsAndReceiptsWaitForTheProcessSubscriber() = runBlocking {
        val inbox = ScopedPeerInbox()
        val p = packet(a, 1)
        val d = PeerDataDelivery("one", 256, p.senderPrefix, "delivered", 1, radioKey = b)
        inbox.packet(p, snapshot(a))
        inbox.delivery(d)
        assertSame(p, withTimeoutOrNull(1_000) { inbox.packets.first() }?.packet)
        assertSame(d, withTimeoutOrNull(1_000) { inbox.deliveries.first() }?.delivery)
    }

    @Test
    fun aReconnectCannotChangeTheOwnerOfAnAlreadyReceivedPacket() = runBlocking {
        val inbox = ScopedPeerInbox()
        val p = packet(a, 1)
        val switched = snapshot(b)
        val next = async(start = CoroutineStart.UNDISPATCHED) { inbox.packets.first() }
        inbox.packet(p, switched)
        val queued = withTimeout(1_000) { next.await() }
        assertEquals(a, queued.radioKey)
        assertSame(switched, queued.snapshot)
    }

    @Test
    fun receiptsAreIndependentAndConsumedOncePerRadio() = runBlocking {
        val inbox = ScopedPeerInbox()
        val d = PeerDataDelivery("one", 256, "0123456789ab", "delivered", 1, radioKey = a)
        inbox.delivery(d)
        inbox.delivery(d.copy(packetId = "two", radioKey = b))
        val first = withTimeout(1_000) { inbox.deliveries.first() }
        val second = withTimeout(1_000) { inbox.deliveries.first() }
        assertEquals(a, first.radioKey)
        assertSame(d, first.delivery)
        assertEquals(b, second.radioKey)
        assertEquals("two", second.delivery.packetId)
    }

    @Test
    fun aFullQueueSuspendsTheForwarderAndResumesInOrder() = runBlocking {
        val inbox = ScopedPeerInbox()
        val snap = snapshot(a)
        val sender = launch(start = CoroutineStart.UNDISPATCHED) {
            repeat(65) { inbox.packet(packet(a, it), snap) }
        }
        assertFalse(sender.isCompleted)
        val items = withTimeout(2_000) { inbox.packets.take(65).toList() }
        sender.join()
        assertEquals((0L..64L).toList(), items.map { it.packet.timestamp })
    }

    @Test
    fun aPacketSurvivesADetachedSnapshotWithoutBorrowingAnIdentity() = runBlocking {
        val inbox = ScopedPeerInbox()
        val snap = SessionSnapshot()
        inbox.packet(packet(a, 1), snap)
        inbox.packet(packet(b, 2), snapshot(b))
        val items = withTimeout(1_000) { inbox.packets.take(2).toList() }
        assertEquals(listOf(a, b), items.map { it.radioKey })
        assertSame(snap, items.first().snapshot)
    }
}
