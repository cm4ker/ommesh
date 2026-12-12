package dev.cm4ker.meshnet.app.radio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TcpTransportTest {

    private fun countLiveTcpThreads(): Int =
        Thread.getAllStackTraces().keys.count { thread ->
            thread.isAlive && (
                thread.name == TcpTransport.READER_THREAD_NAME ||
                    thread.name == TcpTransport.WRITER_THREAD_NAME
                )
        }

    private fun encodeRadioFrame(payload: ByteArray): ByteArray {
        val len = payload.size
        val out = ByteArray(3 + len)
        out[0] = 0x3E // '>'
        out[1] = (len and 0xFF).toByte()
        out[2] = ((len shr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 3, len)
        return out
    }

    private fun readClientFrame(socket: Socket): ByteArray {
        val input = socket.getInputStream()
        val header = ByteArray(3)
        var off = 0
        while (off < 3) {
            val n = input.read(header, off, 3 - off)
            if (n < 0) throw IOException("EOF reading frame header")
            off += n
        }
        assertEquals('<'.code, header[0].toInt() and 0xFF)
        val len = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0xFF) shl 8)
        val body = ByteArray(len)
        var bodyOff = 0
        while (bodyOff < len) {
            val n = input.read(body, bodyOff, len - bodyOff)
            if (n < 0) throw IOException("EOF reading frame body")
            bodyOff += n
        }
        return body
    }

    @Test
    fun eofReleasesSocketAndExecutorsAndNotifiesOnce() {
        val callbackExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TcpTestMain").apply { isDaemon = true }
        }
        val createdSockets = CopyOnWriteArrayList<Socket>()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val connectedLatch = CountDownLatch(1)
            val frameLatch = CountDownLatch(1)
            val closedLatch = CountDownLatch(1)
            val closedCount = AtomicInteger(0)
            val closedReason = AtomicReference<String?>(null)
            val receivedFrame = AtomicReference<ByteArray?>(null)
            val writeOkLatch = CountDownLatch(1)
            val writeOk = AtomicBoolean(false)

            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    val inbound = readClientFrame(peer)
                    assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), inbound)
                    peer.getOutputStream().write(encodeRadioFrame(byteArrayOf(0x05, 0x2A)))
                    peer.getOutputStream().flush()
                    assertTrue(frameLatch.await(3, TimeUnit.SECONDS))
                    // Clean server-side EOF.
                }
            }.apply { isDaemon = true; start() }

            val transport = TcpTransport(
                host = "127.0.0.1",
                port = server.localPort,
                connectTimeoutMs = 2_000,
                socketFactory = { Socket().also { createdSockets.add(it) } },
                dispatchCallback = { action -> callbackExec.execute(action) }
            )

            try {
                transport.start(
                    onConnected = { connectedLatch.countDown() },
                    onFrame = { frame ->
                        receivedFrame.set(frame)
                        frameLatch.countDown()
                    },
                    onClosed = { reason ->
                        closedReason.set(reason)
                        closedCount.incrementAndGet()
                        closedLatch.countDown()
                    }
                )

                assertTrue("Transport should connect", connectedLatch.await(3, TimeUnit.SECONDS))
                transport.writeFrame(byteArrayOf(0x01, 0x02, 0x03)) { ok, _ ->
                    writeOk.set(ok)
                    writeOkLatch.countDown()
                }
                assertTrue("Write callback should arrive", writeOkLatch.await(3, TimeUnit.SECONDS))
                assertTrue("Write should succeed", writeOk.get())
                assertTrue("Frame should arrive", frameLatch.await(3, TimeUnit.SECONDS))
                assertArrayEquals(byteArrayOf(0x05, 0x2A), receivedFrame.get())

                assertTrue("onClosed should fire after server EOF", closedLatch.await(3, TimeUnit.SECONDS))
                assertTrue("Executors should terminate without explicit close()", transport.awaitExecutorsTerminated(3_000L))
                assertTrue(transport.isClosed)
                assertTrue(transport.isReaderShutdown)
                assertTrue(transport.isWriterShutdown)
                assertNotNull(transport.lastError)
                assertNotNull(closedReason.get())
                assertEquals(1, createdSockets.size)
                assertTrue("Underlying socket must be closed on EOF", createdSockets[0].isClosed)

                // Subsequent writes fail cleanly and explicit close() must not re-fire onClosed.
                val postCloseWrite = CountDownLatch(1)
                val postCloseOk = AtomicBoolean(true)
                transport.writeFrame(byteArrayOf(0x01)) { ok, _ ->
                    postCloseOk.set(ok)
                    postCloseWrite.countDown()
                }
                assertTrue(postCloseWrite.await(2, TimeUnit.SECONDS))
                assertFalse(postCloseOk.get())

                transport.close()
                // Drain callback executor to verify no second onClosed was posted.
                val drain = CountDownLatch(1)
                callbackExec.execute { drain.countDown() }
                assertTrue(drain.await(2, TimeUnit.SECONDS))
                assertEquals(1, closedCount.get())
            } finally {
                serverThread.join(2_000)
                transport.close()
                transport.awaitExecutorsTerminated(1_000L)
                callbackExec.shutdownNow()
            }
        }
    }

    @Test
    fun readErrorReleasesSocketAndExecutorsAndNotifiesOnce() {
        val callbackExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TcpTestMain").apply { isDaemon = true }
        }
        val createdSockets = CopyOnWriteArrayList<Socket>()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val connectedLatch = CountDownLatch(1)
            val closedLatch = CountDownLatch(1)
            val closedCount = AtomicInteger(0)
            val writeDone = CountDownLatch(1)

            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    readClientFrame(peer)
                    // Force RST to trigger SocketException on client read().
                    runCatching { peer.setSoLinger(true, 0) }
                }
            }.apply { isDaemon = true; start() }

            val transport = TcpTransport(
                host = "127.0.0.1",
                port = server.localPort,
                connectTimeoutMs = 2_000,
                socketFactory = { Socket().also { createdSockets.add(it) } },
                dispatchCallback = { action -> callbackExec.execute(action) }
            )

            try {
                transport.start(
                    onConnected = { connectedLatch.countDown() },
                    onFrame = {},
                    onClosed = {
                        closedCount.incrementAndGet()
                        closedLatch.countDown()
                    }
                )
                assertTrue(connectedLatch.await(3, TimeUnit.SECONDS))
                transport.writeFrame(byteArrayOf(0x01)) { _, _ -> writeDone.countDown() }
                assertTrue(writeDone.await(3, TimeUnit.SECONDS))

                assertTrue("onClosed should fire on peer reset", closedLatch.await(3, TimeUnit.SECONDS))
                assertTrue("Executors should terminate on read error", transport.awaitExecutorsTerminated(3_000L))
                assertTrue(transport.isReaderShutdown)
                assertTrue(transport.isWriterShutdown)
                assertNotNull(transport.lastError)
                assertEquals(1, createdSockets.size)
                assertTrue("Underlying socket must be closed on read error", createdSockets[0].isClosed)

                val drain = CountDownLatch(1)
                callbackExec.execute { drain.countDown() }
                assertTrue(drain.await(2, TimeUnit.SECONDS))
                assertEquals(1, closedCount.get())
            } finally {
                serverThread.join(2_000)
                transport.close()
                transport.awaitExecutorsTerminated(1_000L)
                callbackExec.shutdownNow()
            }
        }
    }

    @Test
    fun writeAndFlushFailuresCloseOnceEvenWithABlockedReader() {
        for (failOnFlush in listOf(false, true)) {
            val failure = IOException(if (failOnFlush) "flush failed" else "write failed")
            val reading = CountDownLatch(1)
            val released = CountDownLatch(1)
            val socket = object : Socket() {
                override fun connect(endpoint: SocketAddress?, timeout: Int) = Unit
                override fun getInputStream() = object : InputStream() {
                    override fun read(): Int {
                        reading.countDown()
                        released.await(5, TimeUnit.SECONDS)
                        return -1
                    }
                }
                override fun getOutputStream() = object : OutputStream() {
                    override fun write(b: Int) {
                        if (!failOnFlush) throw failure
                    }
                    override fun flush() {
                        if (failOnFlush) throw failure
                    }
                }
                override fun close() {
                    released.countDown()
                    super.close()
                }
            }
            val closed = CopyOnWriteArrayList<String?>()
            val transport = TcpTransport("127.0.0.1", 5000, 500, { socket }, { it() })
            try {
                transport.start({}, {}, { closed.add(it) })
                assertTrue(reading.await(2, TimeUnit.SECONDS))

                // A rejected local frame must leave the same socket usable.
                val rejected = CountDownLatch(1)
                transport.writeFrame(ByteArray(513)) { ok, _ -> if (!ok) rejected.countDown() }
                assertTrue(rejected.await(2, TimeUnit.SECONDS))
                assertFalse(transport.isClosed)
                assertTrue(closed.isEmpty())

                val results = CopyOnWriteArrayList<Pair<Boolean, String?>>()
                val completed = CountDownLatch(1)
                transport.writeFrame(byteArrayOf(0x0A)) { ok, reason ->
                    results.add(ok to reason)
                    completed.countDown()
                }
                assertTrue(completed.await(2, TimeUnit.SECONDS))
                assertTrue(transport.awaitExecutorsTerminated(2_000))
                assertTrue(socket.isClosed)
                assertTrue(transport.isClosed)
                assertTrue(transport.lastError?.cause === failure)
                assertEquals(listOf(false to failure.message), results)
                assertEquals(listOf(failure.message), closed)
            } finally {
                transport.close()
                transport.awaitExecutorsTerminated(2_000)
            }
        }
    }

    @Test
    fun repeatedServerDisconnectsAndReconnectsDoNotLeakSocketsOrThreads() {
        val cycles = 8
        val callbackExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TcpTestMain").apply { isDaemon = true }
        }
        val allSockets = CopyOnWriteArrayList<Socket>()
        val createdTransports = mutableListOf<TcpTransport>()
        val baselineThreads = countLiveTcpThreads()

        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val serverThread = Thread {
                for (i in 0 until cycles) {
                    server.accept().use { peer ->
                        peer.soTimeout = 3_000
                        val inbound = readClientFrame(peer)
                        assertEquals(i.toByte(), inbound[0])
                        peer.getOutputStream().write(encodeRadioFrame(byteArrayOf(0x7F, i.toByte())))
                        peer.getOutputStream().flush()
                        if (i % 2 == 1) {
                            runCatching { peer.setSoLinger(true, 0) }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            try {
                for (i in 0 until cycles) {
                    val connected = CountDownLatch(1)
                    val closed = CountDownLatch(1)
                    val closedCount = AtomicInteger(0)
                    val writeDone = CountDownLatch(1)
                    val transport = TcpTransport(
                        host = "127.0.0.1",
                        port = server.localPort,
                        connectTimeoutMs = 2_000,
                        socketFactory = { Socket().also { allSockets.add(it) } },
                        dispatchCallback = { action -> callbackExec.execute(action) }
                    )
                    createdTransports.add(transport)

                    transport.start(
                        onConnected = { connected.countDown() },
                        onFrame = {},
                        onClosed = {
                            closedCount.incrementAndGet()
                            closed.countDown()
                        }
                    )
                    assertTrue("Cycle $i should connect", connected.await(3, TimeUnit.SECONDS))
                    transport.writeFrame(byteArrayOf(i.toByte())) { ok, _ ->
                        assertTrue("Cycle $i write should succeed", ok)
                        writeDone.countDown()
                    }
                    assertTrue("Cycle $i write should complete", writeDone.await(3, TimeUnit.SECONDS))

                    // Intentionally do NOT call transport.close() — mirrors OmmeshController dropping
                    // the old transport reference on server disconnect and starting a fresh one.
                    assertTrue("Cycle $i should observe onClosed", closed.await(3, TimeUnit.SECONDS))
                    assertTrue("Cycle $i executors must terminate", transport.awaitExecutorsTerminated(3_000L))
                    assertEquals("Cycle $i onClosed must fire once", 1, closedCount.get())
                }

                assertEquals(cycles, allSockets.size)
                assertTrue("Every old socket must be closed", allSockets.all { it.isClosed })
                assertEquals(
                    "Live TCP worker threads must not accumulate across reconnects",
                    baselineThreads,
                    countLiveTcpThreads()
                )
            } finally {
                createdTransports.forEach {
                    it.close()
                    it.awaitExecutorsTerminated(1_000L)
                }
                serverThread.join(2_000)
                callbackExec.shutdownNow()
            }
        }
    }

    @Test
    fun validationFailureShutsDownExecutorsAndNotifiesOnce() {
        val baselineThreads = countLiveTcpThreads()
        for ((host, port) in listOf("" to 5000, "127.0.0.1" to 0, "127.0.0.1" to 70_000)) {
            val closedCount = AtomicInteger(0)
            val transport = TcpTransport(
                host = host,
                port = port,
                connectTimeoutMs = 500,
                socketFactory = { Socket() },
                dispatchCallback = { it() }
            )
            transport.start(
                onConnected = { throw AssertionError("Should not connect for $host:$port") },
                onFrame = {},
                onClosed = { closedCount.incrementAndGet() }
            )
            assertEquals(1, closedCount.get())
            assertTrue(transport.isClosed)
            assertTrue(transport.isReaderShutdown)
            assertTrue(transport.isWriterShutdown)
            assertTrue(transport.awaitExecutorsTerminated(1_000L))
            assertTrue(transport.lastError is TransportException)
        }
        assertEquals(baselineThreads, countLiveTcpThreads())
    }

    @Test
    fun connectFailureAndTimeoutReleaseSocketAndExecutors() {
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val refusedSockets = CopyOnWriteArrayList<Socket>()
        val refusedClosed = CountDownLatch(1)
        val refusedCount = AtomicInteger(0)

        val refused = TcpTransport(
            host = "127.0.0.1",
            port = closedPort,
            connectTimeoutMs = 1_000,
            socketFactory = { Socket().also { refusedSockets.add(it) } },
            dispatchCallback = { it() }
        )
        refused.start(
            onConnected = { throw AssertionError("Should not connect to closed port") },
            onFrame = {},
            onClosed = {
                refusedCount.incrementAndGet()
                refusedClosed.countDown()
            }
        )
        assertTrue(refusedClosed.await(3, TimeUnit.SECONDS))
        assertTrue(refused.awaitExecutorsTerminated(2_000L))
        assertEquals(1, refusedCount.get())
        assertTrue(refused.lastError is TransportException)
        assertTrue(refusedSockets.isNotEmpty() && refusedSockets.all { it.isClosed })

        // Deterministic connect timeout check via socket subclass.
        val timeoutClosed = CountDownLatch(1)
        val timeoutCount = AtomicInteger(0)
        val timeoutSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                throw SocketTimeoutException("simulated timeout")
            }
        }
        val timedOut = TcpTransport(
            host = "127.0.0.1",
            port = 5000,
            connectTimeoutMs = 150,
            socketFactory = { timeoutSocket },
            dispatchCallback = { it() }
        )
        timedOut.start(
            onConnected = { throw AssertionError("Should not connect on timeout") },
            onFrame = {},
            onClosed = {
                timeoutCount.incrementAndGet()
                timeoutClosed.countDown()
            }
        )
        assertTrue(timeoutClosed.await(3, TimeUnit.SECONDS))
        assertTrue(timedOut.awaitExecutorsTerminated(2_000L))
        assertEquals(1, timeoutCount.get())
        assertTrue(timedOut.lastError is TransportTimeoutException)
        assertTrue("Socket must be closed after connect timeout", timeoutSocket.isClosed)
    }

    @Test
    fun explicitCloseDuringConnectAndWhileConnectedSuppressesOnClosed() {
        // 1. Explicit close while connect() is blocked.
        val connectEntered = CountDownLatch(1)
        val unblockConnect = CountDownLatch(1)
        val blockingSocket = object : Socket() {
            private val closedFlag = AtomicBoolean(false)

            override fun isClosed(): Boolean = closedFlag.get()

            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectEntered.countDown()
                unblockConnect.await(3, TimeUnit.SECONDS)
                throw SocketException("Socket closed")
            }

            override fun close() {
                closedFlag.set(true)
                unblockConnect.countDown()
                super.close()
            }
        }
        val closedDuringConnect = AtomicInteger(0)
        val connecting = TcpTransport(
            host = "127.0.0.1",
            port = 5000,
            connectTimeoutMs = 5_000,
            socketFactory = { blockingSocket },
            dispatchCallback = { it() }
        )
        connecting.start(
            onConnected = {},
            onFrame = {},
            onClosed = { closedDuringConnect.incrementAndGet() }
        )
        assertTrue(connectEntered.await(2, TimeUnit.SECONDS))
        connecting.close()
        assertTrue("close() must unblock and terminate reader/writer", connecting.awaitExecutorsTerminated(2_000L))
        assertTrue(blockingSocket.isClosed)
        assertEquals("Explicit close() must not trigger onClosed", 0, closedDuringConnect.get())

        // 2. Explicit close while connected and idle in readLoop().
        val createdSockets = CopyOnWriteArrayList<Socket>()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val connected = CountDownLatch(1)
            val closedDuringActive = AtomicInteger(0)
            val serverDone = CountDownLatch(1)
            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    // Wait until client closes the socket.
                    runCatching { peer.getInputStream().read() }
                    serverDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val active = TcpTransport(
                host = "127.0.0.1",
                port = server.localPort,
                connectTimeoutMs = 2_000,
                socketFactory = { Socket().also { createdSockets.add(it) } },
                dispatchCallback = { it() }
            )
            try {
                active.start(
                    onConnected = { connected.countDown() },
                    onFrame = {},
                    onClosed = { closedDuringActive.incrementAndGet() }
                )
                assertTrue(connected.await(3, TimeUnit.SECONDS))
                active.close()
                assertTrue(active.awaitExecutorsTerminated(2_000L))
                assertTrue(serverDone.await(3, TimeUnit.SECONDS))
                assertTrue(createdSockets.isNotEmpty() && createdSockets.all { it.isClosed })
                assertEquals(0, closedDuringActive.get())
            } finally {
                serverThread.join(2_000)
                active.close()
                active.awaitExecutorsTerminated(1_000L)
            }
        }
    }

    @Test
    fun publicConstructorCleansUpAfterServerDrop() {
        val baselineThreads = countLiveTcpThreads()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val connected = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val closedCount = AtomicInteger(0)
            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.getOutputStream().flush()
                }
            }.apply { isDaemon = true; start() }

            val transport = TcpTransport("127.0.0.1", server.localPort)
            try {
                transport.start(
                    onConnected = { connected.countDown() },
                    onFrame = {},
                    onClosed = {
                        closedCount.incrementAndGet()
                        closed.countDown()
                    }
                )
                assertTrue(closed.await(3, TimeUnit.SECONDS))
                assertTrue(transport.awaitExecutorsTerminated(2_000L))
                assertEquals(1, closedCount.get())
                assertEquals(baselineThreads, countLiveTcpThreads())
            } finally {
                serverThread.join(2_000)
                transport.close()
                transport.awaitExecutorsTerminated(1_000L)
            }
        }
    }
}
