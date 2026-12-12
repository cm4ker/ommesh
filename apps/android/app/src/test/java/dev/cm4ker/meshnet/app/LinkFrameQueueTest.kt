package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.session.LinkFrameQueue
import org.junit.Assert.*
import org.junit.Test

class LinkFrameQueueTest {
    @Test fun connectionConsumesOnlyItsOwnRepliesEvenWhenOldCallbacksRaceTeardown() {
        val queue = LinkFrameQueue<Any>()
        val first = Any()
        val second = Any()
        val oldReply = byteArrayOf(0x70, 0x06, 0x02, 0)
        val newReply = byteArrayOf(0x70, 0x06, 0x02, 1)
        queue.clear()
        queue.add(first, 9L, oldReply) // retired callback published after the clear
        queue.add(second, 9L, newReply) // retry may reuse the same connect attempt ID
        assertSame(newReply, queue.poll(second, 9L))
        queue.add(second, 9L, oldReply)
        queue.add(second, 10L, newReply)
        assertSame(newReply, queue.poll(second, 10L))
        assertNull(queue.poll(second, 10L))
    }
}
