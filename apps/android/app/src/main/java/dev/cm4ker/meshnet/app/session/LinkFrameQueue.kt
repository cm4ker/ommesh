package dev.cm4ker.meshnet.app.session

import java.util.concurrent.ConcurrentLinkedQueue

/** A callback that raced teardown may still enqueue; only its own connection may consume it. */
internal class LinkFrameQueue<T : Any> {
    private data class Frame<T>(val source: T, val epoch: Long, val bytes: ByteArray)

    private val frames = ConcurrentLinkedQueue<Frame<T>>()

    fun add(source: T, epoch: Long, bytes: ByteArray) {
        frames.add(Frame(source, epoch, bytes))
    }

    fun poll(source: T, epoch: Long): ByteArray? {
        while (true) {
            val next = frames.poll() ?: return null
            if (next.source === source && next.epoch == epoch) return next.bytes
        }
    }

    fun isNotEmpty(): Boolean = frames.isNotEmpty()
    fun clear() = frames.clear()
}
