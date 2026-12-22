package dev.cm4ker.meshnet.app.radio

import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleRelayServerOwnershipTest {
    private class StubContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private data class QueuedWork(
        val delayMs: Long,
        val token: Any?,
        val task: () -> Unit
    )

    @Test
    fun attachClaimsSlotSynchronouslyAndRunsRelayCoreOffCallerThread() {
        val queue = ArrayDeque<QueuedWork>()
        val cancelledTokens = mutableListOf<Any>()
        var onWorker = false
        val server = BleRelayServer(
            relayExecutor = { delayMs, token, task ->
                queue.addLast(QueuedWork(delayMs, token, task))
            },
            cancelToken = { token ->
                cancelledTokens.add(token)
                queue.removeAll { it.token === token }
            },
            isOnRelayThread = { onWorker }
        )

        fun drainImmediate() {
            while (true) {
                val idx = queue.indexOfFirst { it.delayMs == 0L }
                if (idx < 0) break
                val item = queue.removeAt(idx)
                onWorker = true
                try {
                    item.task()
                } finally {
                    onWorker = false
                }
            }
        }

        val ctx = StubContext()
        val sentFrames = mutableListOf<ByteArray>()
        val writeResults = mutableListOf<Triple<Long, Boolean, String?>>()

        assertTrue(server.canAttachSlot("slot-1"))
        assertTrue(server.canAttachSlot("slot-2"))

        // attachRadio claims ownership synchronously and queues core/radioUp onto the relay worker.
        server.attachRadio(
            context = ctx,
            radioAddress = "AA:BB:CC:DD:EE:01",
            radioName = "Radio One",
            share = false,
            onSendToRadio = { frame, done ->
                sentFrames.add(frame)
                done(true, null)
            },
            onPageFrame = {},
            onPageWriteDone = { id, ok, err -> writeResults.add(Triple(id, ok, err)) },
            slotId = "slot-1"
        )

        assertTrue(server.isOwnedBy("slot-1"))
        assertFalse(server.isOwnedBy("slot-2"))
        assertFalse(server.canAttachSlot("slot-2"))
        assertEquals("slot-1", server.ownerSlotIdFlow.value)
        assertEquals("Radio One", server.ownerRadioName.value)
        // Nothing executed synchronously on the caller's thread yet.
        assertEquals(1, queue.size)
        assertTrue(sentFrames.isEmpty())

        // Another slot cannot steal ownership while slot-1 owns the server.
        server.attachRadio(
            context = ctx,
            radioAddress = "AA:BB:CC:DD:EE:02",
            radioName = "Radio Two",
            share = false,
            onSendToRadio = { _, done -> done(true, null) },
            onPageFrame = {},
            onPageWriteDone = { _, _, _ -> },
            slotId = "slot-2"
        )
        assertTrue(server.isOwnedBy("slot-1"))
        assertEquals(1, queue.size)

        // Draining the worker attaches Client.PAGE and brings the Rust Radio mux up.
        drainImmediate()
        assertEquals(RelayServerState.OFF, server.state.value)

        // stopForSlot for a non-owner is ignored.
        server.stopForSlot("slot-2")
        assertTrue(server.isOwnedBy("slot-1"))

        // Stopping slot-1 and immediately attaching slot-2 before the worker drains keeps slot-2 as owner.
        server.stopForSlot("slot-1")
        assertNull(server.ownerSlotIdFlow.value)
        assertTrue(server.canAttachSlot("slot-2"))

        server.attachRadio(
            context = ctx,
            radioAddress = "AA:BB:CC:DD:EE:02",
            radioName = "Radio Two",
            share = false,
            onSendToRadio = { _, done -> done(true, null) },
            onPageFrame = {},
            onPageWriteDone = { _, _, _ -> },
            slotId = "slot-2"
        )
        assertTrue(server.isOwnedBy("slot-2"))
        assertEquals("Radio Two", server.ownerRadioName.value)

        // Drain FIFO: stopInternal runs first (cancelling only timer tokens), then attach(slot-2) runs.
        drainImmediate()
        assertTrue(cancelledTokens.isNotEmpty())
        assertTrue(server.isOwnedBy("slot-2"))
        assertEquals("slot-2", server.ownerSlotIdFlow.value)
        assertEquals("Radio Two", server.ownerRadioName.value)

        // Final cleanup tears down slot-2 cleanly.
        server.stopForSlot("slot-2")
        drainImmediate()
        assertFalse(server.isOwnedBy("slot-2"))
        assertNull(server.ownerSlotIdFlow.value)
        assertEquals(RelayServerState.OFF, server.state.value)
    }
}
