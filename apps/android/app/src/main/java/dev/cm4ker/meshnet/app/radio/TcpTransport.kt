package dev.cm4ker.meshnet.app.radio

import android.os.Handler
import android.os.Looper
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.core.domainFrameForStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private fun defaultCallbackDispatcher(): (() -> Unit) -> Unit {
    val looper = runCatching { Looper.getMainLooper() }.getOrNull()
    if (looper != null) {
        val handler = Handler(looper)
        return { action -> handler.post(action) }
    }
    return { action -> action() }
}

/**
 * MeshCore TCP companion transport (`<` + u16 LE length outbound, `>` + u16 LE length inbound).
 * Uses the same resynchronizing byte-stream decoder as `crates/meshcore-protocol/src/framing.rs`.
 */
class TcpTransport internal constructor(
    private val host: String,
    private val port: Int,
    private val connectTimeoutMs: Int,
    private val socketFactory: () -> Socket,
    private val dispatchCallback: (() -> Unit) -> Unit
) : RadioTransport {
    constructor(host: String, port: Int) : this(
        host = host,
        port = port,
        connectTimeoutMs = CONNECT_TIMEOUT_MS,
        socketFactory = { Socket() },
        dispatchCallback = defaultCallbackDispatcher()
    )

    private val normalizedHost: String = normalizeHost(host)

    override val label: String = formatLabel(normalizedHost, port)

    @Volatile
    override var lastError: Throwable? = null
        private set

    private val stateLock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    // Only explicit cancellation suppresses events already posted to the FIFO callback
    // dispatcher. Remote EOF is ordered after all frames decoded by the reader.
    private val cancelled = AtomicBoolean(false)
    @Volatile private var readerThread: Thread? = null
    @Volatile private var writerThread: Thread? = null
    private val reader = Executors.newSingleThreadExecutor { r ->
        Thread(r, READER_THREAD_NAME).apply {
            isDaemon = true
            readerThread = this
        }
    }
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, WRITER_THREAD_NAME).apply {
            isDaemon = true
            writerThread = this
        }
    }
    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var notifyClosed: (String?) -> Unit = {}

    internal val isClosed: Boolean get() = closed.get()
    internal val isReaderShutdown: Boolean get() = reader.isShutdown
    internal val isWriterShutdown: Boolean get() = writer.isShutdown

    internal fun awaitExecutorsTerminated(timeoutMs: Long = 2_000L): Boolean {
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val readerDone = reader.awaitTermination(
            (deadlineNs - System.nanoTime()).coerceAtLeast(0L),
            TimeUnit.NANOSECONDS
        )
        val writerDone = writer.awaitTermination(
            (deadlineNs - System.nanoTime()).coerceAtLeast(0L),
            TimeUnit.NANOSECONDS
        )
        if (!readerDone || !writerDone) return false
        // ThreadPoolExecutor signals awaitTermination() from processWorkerExit() on the
        // worker thread itself, before Thread.run() returns and isAlive becomes false.
        // Join both worker threads so callers observing live JVM threads see a clean exit.
        return joinWorkerThread(readerThread, deadlineNs) &&
            joinWorkerThread(writerThread, deadlineNs)
    }

    private fun joinWorkerThread(thread: Thread?, deadlineNs: Long): Boolean {
        if (thread == null || !thread.isAlive) return true
        if (Thread.currentThread() === thread) return false
        val remainingNs = deadlineNs - System.nanoTime()
        if (remainingNs <= 0L) return !thread.isAlive
        val remainingMs = ((remainingNs + 999_999L) / 1_000_000L).coerceAtLeast(1L)
        thread.join(remainingMs)
        return !thread.isAlive
    }

    override fun start(
        onConnected: () -> Unit,
        onFrame: (ByteArray) -> Unit,
        onClosed: (String?) -> Unit
    ) {
        if (closed.get() || !started.compareAndSet(false, true)) return
        notifyClosed = onClosed
        lastError = null
        if (normalizedHost.isBlank()) {
            closeWithError(TransportException(OmmeshI18n.t("connect.error.typeAddress")))
            return
        }
        if (port !in 1..65535) {
            closeWithError(
                TransportException(OmmeshI18n.t("connect.error.notAddress", "address" to "$host:$port"))
            )
            return
        }
        try {
            reader.execute {
                var sock: Socket? = null
                try {
                    if (closed.get()) return@execute
                    val candidate = socketFactory()
                    candidate.tcpNoDelay = true
                    candidate.keepAlive = true
                    val aborted = synchronized(stateLock) {
                        if (closed.get()) {
                            true
                        } else {
                            socket = candidate
                            false
                        }
                    }
                    if (aborted) {
                        runCatching { candidate.close() }
                        return@execute
                    }
                    sock = candidate
                    candidate.connect(InetSocketAddress(normalizedHost, port), connectTimeoutMs)
                    val out = candidate.getOutputStream()
                    val abortedAfterConnect = synchronized(stateLock) {
                        if (closed.get()) {
                            true
                        } else {
                            output = out
                            false
                        }
                    }
                    if (abortedAfterConnect) return@execute
                    dispatchCallback { if (!cancelled.get()) onConnected() }

                    readLoop(candidate.getInputStream(), onFrame)
                    if (!closed.get()) {
                        val msg = OmmeshI18n.t("connect.error.connectionClosed")
                        closeWithError(TransportException(msg), sock)
                    }
                } catch (e: SocketTimeoutException) {
                    val err = TransportTimeoutException(
                        OmmeshI18n.t(
                            "connect.error.noAnswer",
                            "what" to label,
                            "seconds" to ((connectTimeoutMs + 999) / 1000).coerceAtLeast(1)
                        )
                    )
                    closeWithError(err, sock)
                } catch (e: Exception) {
                    val msg = e.message?.takeIf { it.isNotBlank() }
                        ?: OmmeshI18n.t("connect.error.linkDropped")
                    closeWithError(TransportException(msg, e), sock)
                } finally {
                    closed.set(true)
                    releaseResources(sock)
                }
            }
        } catch (_: RejectedExecutionException) {
            closed.set(true)
            releaseResources()
        }
    }

    private fun readLoop(input: InputStream, onFrame: (ByteArray) -> Unit) {
        val buf = ByteArray(4096)
        val decoder = StreamFrameDecoder()
        while (!closed.get()) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            val frames = decoder.push(buf, n)
            for (frame in frames) {
                dispatchCallback { if (!cancelled.get()) onFrame(frame) }
            }
        }
    }

    override fun writeFrame(frame: ByteArray, onResult: (ok: Boolean, error: String?) -> Unit) {
        if (closed.get() || writer.isShutdown) {
            dispatchCallback { onResult(false, OmmeshI18n.t("connect.error.connectionClosed")) }
            return
        }
        try {
            writer.execute {
                if (closed.get()) {
                    dispatchCallback { onResult(false, OmmeshI18n.t("connect.error.connectionClosed")) }
                    return@execute
                }
                try {
                    val out = output ?: throw IllegalStateException(OmmeshI18n.t("common.error.notConnected"))
                    val packet = domainFrameForStream(frame)
                        ?: throw IllegalArgumentException(
                            OmmeshI18n.t("common.error.tooLong", "bytes" to frame.size, "max" to 512)
                        )
                    out.write(packet)
                    out.flush()
                    dispatchCallback { onResult(true, null) }
                } catch (e: Exception) {
                    val msg = e.message?.takeIf { it.isNotBlank() }
                        ?: OmmeshI18n.t("connect.error.linkDropped")
                    // The reader can still be blocked when the socket fails on write.
                    // Share its one-shot close path so the controller can reconnect.
                    if (e is IOException) closeWithError(TransportException(msg, e))
                    dispatchCallback { onResult(false, msg) }
                }
            }
        } catch (_: RejectedExecutionException) {
            dispatchCallback { onResult(false, OmmeshI18n.t("connect.error.connectionClosed")) }
        }
    }

    override fun close() {
        cancelled.set(true)
        closed.set(true)
        releaseResources()
    }

    private fun closeWithError(
        error: TransportException,
        extraSocket: Socket? = null
    ) {
        val shouldNotify = closed.compareAndSet(false, true)
        if (shouldNotify) {
            lastError = error
        }
        releaseResources(extraSocket)
        if (shouldNotify) {
            dispatchCallback { if (!cancelled.get()) notifyClosed(error.message) }
        }
    }

    private fun releaseResources(extraSocket: Socket? = null) {
        val currentSocket = synchronized(stateLock) {
            val s = socket
            socket = null
            output = null
            s
        }
        if (currentSocket != null) {
            runCatching { currentSocket.close() }
        }
        if (extraSocket != null && extraSocket !== currentSocket) {
            runCatching { extraSocket.close() }
        }
        shutdownExecutor(reader, readerThread)
        shutdownExecutor(writer, writerThread)
    }

    private fun shutdownExecutor(executor: ExecutorService, workerThread: Thread?) {
        // Avoid interrupting the currently exiting worker thread before it finishes posting
        // callbacks; external callers still use shutdownNow() to cancel queued work.
        if (Thread.currentThread() === workerThread) {
            executor.shutdown()
        } else {
            executor.shutdownNow()
        }
    }

    companion object {
        const val DEFAULT_TCP_PORT = 5000
        const val CONNECT_TIMEOUT_MS = 10_000
        internal const val READER_THREAD_NAME = "OmmeshTcpReader"
        internal const val WRITER_THREAD_NAME = "OmmeshTcpWriter"

        /**
         * Strips surrounding brackets from IPv6 literals like `[::1]` or `[fe80::1]`
         * so [InetSocketAddress] resolves both bracketed and bare IPv6 hosts cleanly.
         */
        fun normalizeHost(rawHost: String): String {
            val trimmed = rawHost.trim()
            return if (trimmed.length > 2 && trimmed.startsWith("[") && trimmed.endsWith("]")) {
                trimmed.substring(1, trimmed.length - 1).trim()
            } else {
                trimmed
            }
        }

        /** Formats a human-readable TCP label, bracketing IPv6 literals. */
        fun formatLabel(host: String, port: Int): String {
            val clean = normalizeHost(host)
            val shown = if (clean.contains(':')) "[$clean]" else clean
            return "TCP $shown:$port"
        }

        /**
         * Parses `host`, `host:port`, `fe80::1`, `[fe80::1]`, or `[fe80::1]:5001` into `(host, port)`,
         * matching `apps/web/src/transports/tcp.ts::parseAddress`.
         */
        fun parseAddress(text: String, defaultPort: Int = DEFAULT_TCP_PORT): Pair<String, Int>? {
            val value = text.trim()
            if (value.isEmpty()) return null
            val bracketed = Regex("""^\[([^\]]+)](?::(\d+))?$""").matchEntire(value)
            if (bracketed != null) {
                val h = bracketed.groupValues[1].trim()
                if (h.isEmpty()) return null
                val p = bracketed.groupValues[2].ifEmpty { null }?.toIntOrNull() ?: defaultPort
                return if (p in 1..65535) h to p else null
            }
            val colonCount = value.count { it == ':' }
            if (colonCount == 1) {
                val idx = value.indexOf(':')
                val h = value.substring(0, idx).trim()
                val portStr = value.substring(idx + 1).trim()
                if (h.isEmpty() || portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
                val p = portStr.toIntOrNull() ?: return null
                return if (p in 1..65535) h to p else null
            }
            // No colon = bare IPv4/hostname; multiple colons = bare IPv6 without port.
            return if (defaultPort in 1..65535) value to defaultPort else null
        }
    }
}

/**
 * Pure Kotlin mirror of `crates/meshcore-protocol/src/framing.rs::StreamFrameDecoder`
 * so stray `>` bytes before or inside invalid lengths resynchronize cleanly.
 */
internal class StreamFrameDecoder(private val maxFrameSize: Int = 512) {
    private enum class State { IDLE, LEN1, LEN2, BODY }

    private var state = State.IDLE
    private var length = 0
    private var body = ByteArray(0)
    private var pos = 0

    fun push(chunk: ByteArray, count: Int = chunk.size): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        for (i in 0 until count) {
            val b = chunk[i].toInt() and 0xFF
            when (state) {
                State.IDLE -> {
                    if (b == RADIO_TO_APP) state = State.LEN1
                }
                State.LEN1 -> {
                    length = b
                    state = State.LEN2
                }
                State.LEN2 -> {
                    val lo = length
                    length = lo or (b shl 8)
                    if (length == 0 || length > maxFrameSize) {
                        if (lo == RADIO_TO_APP) {
                            length = b
                            state = State.LEN2
                        } else {
                            state = if (b == RADIO_TO_APP) State.LEN1 else State.IDLE
                        }
                    } else {
                        body = ByteArray(length)
                        pos = 0
                        state = State.BODY
                    }
                }
                State.BODY -> {
                    body[pos++] = b.toByte()
                    if (pos >= length) {
                        out.add(body)
                        body = ByteArray(0)
                        pos = 0
                        state = State.IDLE
                    }
                }
            }
        }
        return out
    }

    companion object {
        private const val RADIO_TO_APP = 0x3E // '>'
    }
}
