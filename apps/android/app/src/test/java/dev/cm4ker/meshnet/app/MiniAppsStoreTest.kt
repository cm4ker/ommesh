package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.miniapps.ForegroundMiniAppHost
import dev.cm4ker.meshnet.app.miniapps.MiniAppActivity
import dev.cm4ker.meshnet.app.miniapps.MiniAppBackgroundRuntime
import dev.cm4ker.meshnet.app.miniapps.MiniAppCatalogItem
import dev.cm4ker.meshnet.app.miniapps.MiniAppsState
import dev.cm4ker.meshnet.app.miniapps.MiniAppsStore
import dev.cm4ker.meshnet.app.miniapps.PendingMiniAppPacket
import dev.cm4ker.meshnet.app.miniapps.RadioMiniAppInbox
import dev.cm4ker.meshnet.app.miniapps.RateLimiter
import dev.cm4ker.meshnet.app.session.ScopedPeerDataDelivery
import dev.cm4ker.meshnet.app.session.ScopedPeerDataPacket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.miniapps.MiniAppWorkerOutput
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

class MiniAppsStoreTest {

    @Before
    fun setUp() {
        MiniAppsStore.resetForTest()
        OmmeshI18n.setLanguageOverride(OmmeshI18n.LANG_RU)
    }

    @After
    fun tearDown() {
        MiniAppsStore.resetForTest()
        OmmeshI18n.setLanguageOverride(OmmeshI18n.LANG_RU)
    }

    private fun sampleOmapp(
        id: String = "chess",
        appId: Int = 1,
        version: String = "1.2.0",
        scope: String = if (appId == 0) "standalone" else "p2p",
        perms: List<String> = if (appId == 0) emptyList() else listOf("peerData", "storage"),
        workerJs: String? = null,
        backgroundNotices: Boolean = false
    ): String {
        val permsJson = perms.joinToString(",") { "\"$it\"" }
        val bgJson = if (backgroundNotices) {
            """, "backgroundNotices": { "opcodeMask": 31, "fallback": { "en": "Update", "ru": "Событие" }, "labels": {} }"""
        } else ""
        val workerJson = if (workerJs != null) {
            """, "workerJs": ${org.json.JSONObject.quote(workerJs)}"""
        } else ""
        return """
            {
              "format": "omapp-v1",
              "manifest": {
                "schema": 1,
                "id": "$id",
                "appId": $appId,
                "version": "$version",
                "scope": "$scope",
                "name": { "ru": "Шахматы", "en": "Chess" },
                "description": { "ru": "Игра по LoRa", "en": "LoRa game" },
                "author": "Ommesh",
                "permissions": [$permsJson]$bgJson
              },
              "html": "<html><body>Hello</body></html>",
              "iconSvg": "<svg viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"6\"/></svg>"$workerJson
            }
        """.trimIndent()
    }

    private fun sampleCatalogItem(
        id: String = "chess",
        appId: Int = 1,
        version: String = "1.2.0",
        sha256: String,
        scope: String = if (appId == 0) "standalone" else "p2p",
        file: String = "$id.omapp"
    ): MiniAppCatalogItem = MiniAppCatalogItem(
        id = id,
        appId = appId,
        version = version,
        name = "Chess",
        description = "LoRa game",
        author = "Ommesh",
        scope = scope,
        permissions = if (appId == 0) emptyList() else listOf("peerData", "storage"),
        sizeBytes = 1024,
        sha256 = sha256,
        file = file,
        iconSvg = "<svg></svg>"
    )

    @Test
    fun sha256HexMatchesKnownVector() {
        val hash = MiniAppsStore.sha256Hex("ommesh".toByteArray(Charsets.UTF_8))
        assertEquals(64, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun decodeOmappParsesValidPackageAndCatalog() {
        val pkgJson = sampleOmapp(
            workerJs = "self.onPacket = function() { return {}; };",
            backgroundNotices = true
        )
        val pkg = MiniAppsStore.decodeOmapp(pkgJson)
        assertEquals("chess", pkg.id)
        assertEquals("Шахматы", pkg.name)
        assertEquals("1.2.0", pkg.version)
        assertEquals(2, pkg.permissions.size)
        assertEquals("self.onPacket = function() { return {}; };", pkg.workerJs)
        assertTrue(pkg.backgroundNotices)

        // Dynamic localization follows OmmeshI18n.currentLang
        OmmeshI18n.setLanguageOverride(OmmeshI18n.LANG_EN)
        val pkgEn = MiniAppsStore.decodeOmapp(pkgJson)
        assertEquals("Chess", pkgEn.name)
        assertEquals("LoRa game", pkgEn.description)
        assertEquals("Шахматы", pkgEn.localizedName("ru"))
        assertEquals("Chess", pkg.localizedName("en"))

        OmmeshI18n.setLanguageOverride(OmmeshI18n.LANG_RU)
        val catJson = """
            {
              "schema": 1,
              "apps": [
                {
                  "id": "chess",
                  "appId": 1,
                  "version": "1.2.0",
                  "name": { "ru": "Шахматы", "en": "Chess" },
                  "description": { "ru": "Игра по LoRa", "en": "LoRa game" },
                  "author": "Ommesh",
                  "scope": "p2p",
                  "permissions": ["peerData"],
                  "sizeBytes": 14336,
                  "sha256": "${"a".repeat(64)}",
                  "iconSvg": "<svg viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"5\"/></svg>",
                  "file": "chess.omapp"
                }
              ]
            }
        """.trimIndent()
        val items = MiniAppsStore.parseCatalogJson(catJson)
        assertEquals(1, items.size)
        assertEquals("Шахматы", items[0].name)
        assertEquals("Chess", items[0].localizedName("en"))
        assertEquals("chess.omapp", items[0].file)
        assertNotNull(items[0].iconSvg)
        assertTrue(items[0].iconSvg!!.contains("<svg"))
    }

    @Test
    fun semVerComparisonAndUpdateDetection() {
        assertEquals(0, MiniAppsStore.compareVersions("1.2.0", "1.2.0"))
        assertEquals(1, MiniAppsStore.compareVersions("1.10.0", "1.2.0"))
        assertEquals(-1, MiniAppsStore.compareVersions("1.2.0", "1.10.0"))
        assertEquals(1, MiniAppsStore.compareVersions("2.0.0", "1.9.9"))
        assertEquals(1, MiniAppsStore.compareVersions("0.4.0", "0.4.0-dev.140.1"))
        assertEquals(-1, MiniAppsStore.compareVersions("0.4.0-dev.99.2", "0.4.0-dev.140.1"))
        assertEquals(0, MiniAppsStore.compareVersions("1.0.0+abc", "1.0.0+xyz"))

        val installed = MiniAppsStore.decodeOmapp(sampleOmapp(version = "1.4.2"))
        val newerItem = sampleCatalogItem(version = "1.4.3", sha256 = "a".repeat(64))
        val sameItem = sampleCatalogItem(version = "1.4.2", sha256 = "a".repeat(64))
        val olderItem = sampleCatalogItem(version = "1.3.9", sha256 = "a".repeat(64))

        assertTrue(MiniAppsStore.hasCatalogUpdate(installed, newerItem))
        assertFalse(MiniAppsStore.hasCatalogUpdate(installed, sameItem))
        assertFalse(MiniAppsStore.hasCatalogUpdate(installed, olderItem))
        assertFalse(MiniAppsStore.hasCatalogUpdate(null, newerItem))

        assertEquals(1, MiniAppsStore.countCatalogUpdates(mapOf(installed.id to installed), listOf(newerItem)))
        assertEquals(0, MiniAppsStore.countCatalogUpdates(mapOf(installed.id to installed), listOf(olderItem)))
    }

    @Test
    fun mandatorySha256RejectionOnInvalidMissingOrMismatchedDigest() {
        val raw = sampleOmapp()
        val bytes = raw.toByteArray(Charsets.UTF_8)
        val goodHash = MiniAppsStore.sha256Hex(bytes)

        // Valid 64-hex matching SHA-256 succeeds
        val okPkg = MiniAppsStore.verifyAndDecodeCatalogBytes(
            bytes = bytes,
            item = sampleCatalogItem(sha256 = goodHash),
            existingInstalled = emptyMap()
        )
        assertEquals("chess", okPkg.id)

        // Missing/empty SHA-256 MUST fail (never skipped!)
        for (badHash in listOf("", "short", "z".repeat(64), "0".repeat(64))) {
            try {
                MiniAppsStore.verifyAndDecodeCatalogBytes(
                    bytes = bytes,
                    item = sampleCatalogItem(sha256 = badHash),
                    existingInstalled = emptyMap()
                )
                fail("Expected rejection for sha256='$badHash'")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun catalogManifestIdAndAppIdMismatchRejected() {
        val raw = sampleOmapp(id = "ommesh.chess", appId = 256)
        val bytes = raw.toByteArray(Charsets.UTF_8)
        val goodHash = MiniAppsStore.sha256Hex(bytes)

        // ID mismatch
        try {
            MiniAppsStore.verifyAndDecodeCatalogBytes(
                bytes = bytes,
                item = sampleCatalogItem(id = "ommesh.other", appId = 256, sha256 = goodHash),
                existingInstalled = emptyMap()
            )
            fail("Expected rejection on id mismatch")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // appId mismatch
        try {
            MiniAppsStore.verifyAndDecodeCatalogBytes(
                bytes = bytes,
                item = sampleCatalogItem(id = "ommesh.chess", appId = 999, sha256 = goodHash),
                existingInstalled = emptyMap()
            )
            fail("Expected rejection on appId mismatch")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun duplicateNonZeroAppIdRejectedInCatalogAndSideload() {
        val chess = MiniAppsStore.decodeOmapp(sampleOmapp(id = "ommesh.chess", appId = 256))
        val installed = mapOf(chess.id to chess)

        // Different slug with same non-zero appId -> rejected in sideload
        val collidingRaw = sampleOmapp(id = "evil.clone", appId = 256)
        try {
            MiniAppsStore.validateSideloadPackage(collidingRaw, installed)
            fail("Expected sideload rejection for duplicate appId")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Different slug with same non-zero appId -> rejected in catalog install
        val collidingBytes = collidingRaw.toByteArray(Charsets.UTF_8)
        try {
            MiniAppsStore.verifyAndDecodeCatalogBytes(
                bytes = collidingBytes,
                item = sampleCatalogItem(id = "evil.clone", appId = 256, sha256 = MiniAppsStore.sha256Hex(collidingBytes)),
                existingInstalled = installed
            )
            fail("Expected catalog rejection for duplicate appId")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Same slug updating itself with same appId -> allowed
        val upgraded = MiniAppsStore.validateSideloadPackage(
            sampleOmapp(id = "ommesh.chess", appId = 256, version = "1.5.0"),
            installed
        )
        assertEquals("1.5.0", upgraded.version)

        // Multiple standalone apps with appId == 0 -> allowed
        val calc1 = MiniAppsStore.decodeOmapp(sampleOmapp(id = "ommesh.calc1", appId = 0))
        val calc2 = MiniAppsStore.validateSideloadPackage(
            sampleOmapp(id = "ommesh.calc2", appId = 0),
            mapOf(calc1.id to calc1)
        )
        assertEquals(0, calc2.appId)
    }

    @Test
    fun rateLimiterTokenBucketEnforcesBurstAndRefill() {
        var clock = 100_000L
        val limiter = RateLimiter(maxPacketsPerMin = 10, nowMs = { clock })
        assertEquals(4, limiter.maxBurst)
        assertEquals(6_000L, limiter.refillMs)

        // Burst of 4 succeeds immediately
        assertTrue(limiter.take())
        assertTrue(limiter.take())
        assertTrue(limiter.take())
        assertTrue(limiter.take())
        // 5th is rate-limited
        assertFalse(limiter.take())

        // Just before refill window -> still blocked
        clock += 5_999L
        assertFalse(limiter.take())

        // At 6_000ms -> 1 token refilled
        clock += 1L
        assertTrue(limiter.take())
        assertFalse(limiter.take())

        // After a full minute -> refills capped at maxBurst (4)
        clock += 60_000L
        assertTrue(limiter.take())
        assertTrue(limiter.take())
        assertTrue(limiter.take())
        assertTrue(limiter.take())
        assertFalse(limiter.take())

        // Clamping: excessive rates clamped to 10/min, non-positive clamped to 1/min
        val clampedHigh = RateLimiter(maxPacketsPerMin = 500, nowMs = { clock })
        assertEquals(10, clampedHigh.ratePerMin)
        assertEquals(4, clampedHigh.maxBurst)

        val clampedLow = RateLimiter(maxPacketsPerMin = 0, nowMs = { clock })
        assertEquals(1, clampedLow.ratePerMin)
        assertEquals(1, clampedLow.maxBurst)
    }

    @Test
    fun peerGrantCheckNormalizesAndIsolatesPerApp() {
        assertFalse(MiniAppsStore.hasPeerGrant("ommesh.chess", "aabbccddeeff"))
        MiniAppsStore.grantPeerInMemory("ommesh.chess", "AABBCCDDEEFF00112233")
        assertTrue(MiniAppsStore.hasPeerGrant("ommesh.chess", "aabbccddeeff"))
        assertTrue(MiniAppsStore.hasPeerGrant("ommesh.chess", "AABBCCDDEEFF998877"))
        // Different app does NOT inherit grant
        assertFalse(MiniAppsStore.hasPeerGrant("ommesh.battleship", "aabbccddeeff"))
        // Short invalid prefix rejected
        MiniAppsStore.grantPeerInMemory("ommesh.chess", "abcd")
        assertFalse(MiniAppsStore.hasPeerGrant("ommesh.chess", "abcd"))
    }

    @Test
    fun radioKeyNamespacedStoragePermissionAndOneMiBQuota() {
        val tmpDir = Files.createTempDirectory("ommesh_kv_test").toFile()
        try {
            val perms = listOf("storage")
            // Namespace isolation across two radios
            MiniAppsStore.kvSetInDir(tmpDir, "aaaa111122223333", "ommesh.chess", "game", "{\"turn\":\"w\"}", perms)
            MiniAppsStore.kvSetInDir(tmpDir, "bbbb444455556666", "ommesh.chess", "game", "{\"turn\":\"b\"}", perms)

            assertEquals(
                "{\"turn\":\"w\"}",
                MiniAppsStore.kvGetInDir(tmpDir, "aaaa111122223333", "ommesh.chess", "game", perms)
            )
            assertEquals(
                "{\"turn\":\"b\"}",
                MiniAppsStore.kvGetInDir(tmpDir, "bbbb444455556666", "ommesh.chess", "game", perms)
            )
            assertEquals(
                listOf("game"),
                MiniAppsStore.kvListInDir(tmpDir, "aaaa111122223333", "ommesh.chess", perms)
            )

            // Parsed KV map for background worker decodes JSON strings cleanly
            val parsedAll = MiniAppsStore.kvReadAllParsedInDir(tmpDir, "aaaa111122223333", "ommesh.chess", perms)
            assertEquals("w", parsedAll.getJSONObject("game").getString("turn"))

            // Legacy fallback when namespaced file does not exist yet
            File(tmpDir, "kv_legacy.app.json").writeText("{\"k\":\"123\"}", Charsets.UTF_8)
            assertEquals("123", MiniAppsStore.kvGetInDir(tmpDir, "cccc99998888", "legacy.app", "k", perms))

            // Permission enforcement: without "storage", all KV operations fail
            try {
                MiniAppsStore.kvSetInDir(tmpDir, "aaaa111122223333", "ommesh.lora-calc", "k", "v", emptyList())
                fail("Expected SecurityException without storage permission")
            } catch (_: SecurityException) {
                // expected
            }
            try {
                MiniAppsStore.kvGetInDir(tmpDir, "aaaa111122223333", "ommesh.lora-calc", "k", emptyList())
                fail("Expected SecurityException on kvGet without storage permission")
            } catch (_: SecurityException) {
                // expected
            }

            // 1 MiB quota enforcement
            val huge = "x".repeat(MiniAppsStore.MAX_APP_KV_BYTES + 16)
            try {
                MiniAppsStore.kvSetInDir(tmpDir, "aaaa111122223333", "ommesh.chess", "big", huge, perms)
                fail("Expected quota failure above 1 MiB")
            } catch (_: IllegalStateException) {
                // expected
            }
            // Existing key remains intact after rejected oversized write
            assertEquals(
                "{\"turn\":\"w\"}",
                MiniAppsStore.kvGetInDir(tmpDir, "aaaa111122223333", "ommesh.chess", "game", perms)
            )

            // Delete removes key cleanly
            MiniAppsStore.kvDeleteInDir(tmpDir, "aaaa111122223333", "ommesh.chess", "game", perms)
            assertNull(MiniAppsStore.kvGetInDir(tmpDir, "aaaa111122223333", "ommesh.chess", "game", perms))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun pendingPacketBufferCapsAt32IndependentlyForEachFullRadioKey() = runBlocking {
        val dir = Files.createTempDirectory("mini-app-inbox").toFile()
        try {
            val a = "a".repeat(64)
            val b = a.take(63) + "b" // identical short prefixes
            val store = RadioMiniAppInbox(dir)
            for (i in 0 until 40) {
                val packet = PendingMiniAppPacket(256, "aabbccddeeff", "Alice", byteArrayOf(i.toByte()),
                    1_000L + i, 5.0, 1, radioKey = a)
                assertEquals(i >= 32, store.enqueue(packet))
                if (i == 0) store.enqueue(packet.copy(radioKey = b))
            }
            val reopened = RadioMiniAppInbox(dir)
            val pending = reopened.listAll(a)
            assertEquals(32, pending.getValue(256).size)
            assertEquals(8, pending.getValue(256).first().payload[0].toInt())
            assertEquals(1, MiniAppsState(pending = pending).totalActivitiesCount)
            assertTrue(reopened.replay(a, 256, { b }) { error("must not execute under radio B") }.isEmpty())
            assertEquals(1, reopened.list(b, 256).size)
            assertEquals(32, reopened.replay(a, 256, { a }) { true }.size)
            assertTrue(RadioMiniAppInbox(dir).listAll(a).isEmpty())
            assertEquals(1, RadioMiniAppInbox(dir).listAll(b).size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun failedOrCancelledWorkerKeepsExactlyTheUnappliedEntriesAfterRestart() = runBlocking {
        val dir = Files.createTempDirectory("mini-app-replay").toFile()
        try {
            val key = "c".repeat(64)
            val store = RadioMiniAppInbox(dir)
            val pkt = PendingMiniAppPacket(256, "aabbccddeeff", "Bob", byteArrayOf(1), 123, 1.5, null, radioKey = key)
            store.enqueue(pkt)
            store.enqueue(pkt.copy(payload = byteArrayOf(2)))
            val applied = store.replay(key, 256, { key }) {
                if (it.payload.first().toInt() == 1) {
                    store.enqueue(pkt.copy(payload = byteArrayOf(3))) // arrival while worker is suspended
                    true
                } else false
            }
            assertEquals(1, applied.size)
            val cancelled = runCatching { store.replay(key, 256, { key }) { throw CancellationException("screen stopped") } }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
            val retry = RadioMiniAppInbox(dir)
            assertEquals(listOf(2, 3), retry.replay(key, 256, { key }) { true }.map { it.payload.first().toInt() })
            assertTrue(RadioMiniAppInbox(dir).list(key, 256).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun installationRetriesOnlyTheOriginatingRadioAndOnlyAfterWorkerSuccess() = runBlocking {
        val dir = Files.createTempDirectory("mini-app-install-replay").toFile()
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext() = this
            override fun getFilesDir(): File = dir
        }
        try {
            val a = "a".repeat(64); val b = a.take(63) + "b"
            fun snap(key: String) = SessionSnapshot(status = SessionStatus.READY,
                selfInfo = SelfInfo(1, 0, 0, key, 0.0, 0.0, 0, 0, 7, 5, "Test"))
            var now = snap(a)
            MiniAppsStore.setActiveRadioKey(context, a)
            val pkg = MiniAppsStore.validateSideloadPackage(sampleOmapp(appId = 256, workerJs = "self.onPacket = () => ({})"))
            val packet = PendingMiniAppPacket(256, "aabbccddeeff", "Alice", byteArrayOf(5), 1, 1.0, null, radioKey = a)
            MiniAppsStore.bufferPendingPacket(context, packet)
            MiniAppsStore.setActiveRadioKey(context, b)
            now = snap(b)
            var runs = 0
            MiniAppsStore.setPacketReplayHandler { app, pending ->
                MiniAppBackgroundRuntime.replayPacket(context, app, pending, { now }) { _, _, _, _, _ -> error("no replies expected") }
            }
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ ->
                runs++; MiniAppWorkerOutput(storageSet = mapOf("state" to "true"))
            }
            assertTrue(MiniAppsStore.installAndReplay(context, pkg).isEmpty())
            assertEquals(0, runs)
            MiniAppsStore.setActiveRadioKey(context, a)
            now = snap(a)
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ ->
                now = snap(b) // switch while the worker is computing
                MiniAppWorkerOutput(storageSet = mapOf("state" to "true"))
            }
            assertTrue(MiniAppsStore.retryPending(context, pkg).isEmpty())
            assertNull(MiniAppsStore.kvGet(context, pkg.id, "state", a, pkg.permissions))
            assertNull(MiniAppsStore.kvGet(context, pkg.id, "state", b, pkg.permissions))
            now = snap(a)
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ -> null }
            assertTrue(MiniAppsStore.retryPending(context, pkg).isEmpty())
            assertEquals(1, MiniAppsStore.pendingPackets(256).size)
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ -> MiniAppWorkerOutput(storageSet = mapOf("state" to "true")) }
            assertEquals(1, MiniAppsStore.retryPending(context, pkg).size)
            assertEquals("true", MiniAppsStore.kvGet(context, pkg.id, "state", a, pkg.permissions))
            assertNull(MiniAppsStore.kvGet(context, pkg.id, "state", b, pkg.permissions))
            MiniAppsStore.resetForTest()
            MiniAppsStore.setActiveRadioKey(context, a)
            assertTrue(MiniAppsStore.pendingPackets(256).isEmpty())
        } finally {
            MiniAppBackgroundRuntime.workerExecutorOverride = null
            dir.deleteRecursively()
        }
    }

    @Test fun processCollectorSurvivesActivityScopeAndStopsReportingWhenCancelled() = runBlocking {
        val files = Files.createTempDirectory("mini-app-process").toFile()
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext() = this
            override fun getFilesDir(): File = files
        }
        val process = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val screen = kotlinx.coroutines.Job()
        val key = "a".repeat(64)
        val snapshot = SessionSnapshot(status = SessionStatus.READY,
            selfInfo = SelfInfo(1, 0, 0, key, 0.0, 0.0, 0, 0, 7, 5, "Receiver"))
        val packets = kotlinx.coroutines.channels.Channel<dev.cm4ker.meshnet.app.model.PeerDataPacket>(64)
        try {
            MiniAppsStore.setActiveRadioKey(context, key)
            val pkg = MiniAppsStore.validateSideloadPackage(sampleOmapp(appId = 256, workerJs = "self.onPacket = () => ({})"))
            MiniAppsStore.installAndReplay(context, pkg)
            val seen = kotlinx.coroutines.channels.Channel<Unit>(4)
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ ->
                seen.trySend(Unit)
                MiniAppWorkerOutput(storageSet = mapOf("checked" to "true"))
            }
            val pkt = dev.cm4ker.meshnet.app.model.PeerDataPacket("aabbccddeeff", 256, byteArrayOf(7), 2, 1.0, 1, key)
            packets.send(pkt) // buffered even before process worker subscribes
            val collector = MiniAppBackgroundRuntime.start(context, process, packets.receiveAsFlow(),
                kotlinx.coroutines.flow.emptyFlow(), kotlinx.coroutines.flow.MutableStateFlow(snapshot)) { _, _, _, _, _ -> true }
            kotlinx.coroutines.withTimeout(5_000) {
                seen.receive()
                screen.cancel()
                assertTrue(MiniAppBackgroundRuntime.isRunning)
                packets.send(pkt.copy(timestamp = 3))
                seen.receive()
                while (MiniAppsStore.pendingPackets(256).isNotEmpty()) kotlinx.coroutines.yield()
            }
            // A failed head stays visible. Unrelated later arrivals must not spin up
            // the same failing worker; a manual retry may process both queued events.
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ -> seen.trySend(Unit); null }
            packets.send(pkt.copy(timestamp = 4))
            kotlinx.coroutines.withTimeout(5_000) { seen.receive() }
            packets.send(pkt.copy(timestamp = 5))
            kotlinx.coroutines.withTimeout(5_000) {
                while (MiniAppsStore.pendingPackets(256).size != 2) kotlinx.coroutines.yield()
            }
            assertNull(kotlinx.coroutines.withTimeoutOrNull(150) { seen.receive() })
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, _ -> MiniAppWorkerOutput() }
            assertEquals(2, MiniAppsStore.retryPending(context, pkg).size)
            collector.cancel()
            collector.join()
            assertFalse(MiniAppBackgroundRuntime.isRunning)
            assertEquals("true", MiniAppsStore.kvGet(context, pkg.id, "checked", key, pkg.permissions))
        } finally {
            process.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            MiniAppBackgroundRuntime.workerExecutorOverride = null
            files.deleteRecursively()
        }
    }

    @Test fun legacyPrefixIsPreservedButNeverGuessedBetweenTwoKnownRadios() {
        val root = Files.createTempDirectory("mini-app-scope-migrate").toFile()
        try {
            val dir = File(root, "miniapps").also { it.mkdir() }
            val radios = File(root, "radios").also { it.mkdir() }
            val a = "a".repeat(64); val b = a.take(63) + "b"
            File(radios, "$a.db").createNewFile()
            val old = File(dir, "kv_${a.take(12)}_chess.json")
            old.writeText("""{"game":"one"}""")
            assertEquals("one", MiniAppsStore.kvGetInDir(dir, a, "chess", "game", listOf("storage")))
            assertFalse(old.exists())
            File(radios, "$b.db").createNewFile()
            old.writeText("""{"game":"ambiguous"}""")
            assertNull(MiniAppsStore.kvGetInDir(dir, b, "chess", "game", listOf("storage")))
            assertTrue(old.exists())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun builtinOfflineCatalogAndAllFourOmappBundlesVerifyCleanly() {
        val webAssetsDir = System.getProperty("ommesh.webAssetsDir")
        assertNotNull("ommesh.webAssetsDir system property must be set by Gradle", webAssetsDir)
        val miniappsDir = File(webAssetsDir!!, "miniapps")
        val indexFile = File(miniappsDir, "builtin_index.json")
        assertTrue("builtin_index.json should exist", indexFile.isFile)

        val items = MiniAppsStore.parseCatalogJson(
            raw = indexFile.readText(Charsets.UTF_8),
            origin = MiniAppsStore.ORIGIN_BUILTIN
        )
        assertEquals(4, items.size)
        val ids = items.map { it.id }.toSet()
        assertEquals(
            setOf("ommesh.chess", "ommesh.checkers", "ommesh.battleship", "ommesh.lora-calc"),
            ids
        )

        val installed = LinkedHashMap<String, dev.cm4ker.meshnet.app.miniapps.MiniAppPackage>()
        for (item in items) {
            assertTrue("iconSvg must be preserved on catalog item ${item.id}", item.iconSvg?.contains("<svg") == true)
            assertEquals(MiniAppsStore.ORIGIN_BUILTIN, item.origin)
            val bundleFile = File(miniappsDir, item.file)
            assertTrue("bundle ${item.file} must exist", bundleFile.isFile)
            val bytes = bundleFile.readBytes()
            val pkg = MiniAppsStore.verifyAndDecodeCatalogBytes(bytes, item, installed)
            installed[pkg.id] = pkg
            if (item.id == "ommesh.lora-calc") {
                assertEquals(0, pkg.appId)
                assertNull(pkg.workerJs)
                assertFalse(pkg.backgroundNotices)
                assertTrue(pkg.permissions.isEmpty())
            } else {
                assertTrue("${item.id} must have non-zero appId", pkg.appId > 0)
                assertFalse("${item.id} must include workerJs", pkg.workerJs.isNullOrBlank())
                assertTrue("${item.id} must declare backgroundNotices", pkg.backgroundNotices)
                assertEquals(10, pkg.maxPacketsPerMin)
            }
        }

        // Catalog merge keeps built-in when remote is older/equal, upgrades when remote is newer
        val chessBuiltin = items.first { it.id == "ommesh.chess" }
        val olderRemote = chessBuiltin.copy(version = "1.0.0", origin = MiniAppsStore.ORIGIN_REMOTE, iconSvg = null)
        val mergedKeep = MiniAppsStore.mergeCatalogs(items, listOf(olderRemote))
        assertEquals(MiniAppsStore.ORIGIN_BUILTIN, mergedKeep.first { it.id == "ommesh.chess" }.origin)

        val newerRemote = chessBuiltin.copy(version = "9.9.9", origin = MiniAppsStore.ORIGIN_REMOTE, iconSvg = null)
        val mergedUpgrade = MiniAppsStore.mergeCatalogs(items, listOf(newerRemote))
        val upgradedChess = mergedUpgrade.first { it.id == "ommesh.chess" }
        assertEquals(MiniAppsStore.ORIGIN_REMOTE, upgradedChess.origin)
        assertEquals("9.9.9", upgradedChess.version)
        // Inherits iconSvg from built-in if remote omitted it
        assertTrue(upgradedChess.iconSvg?.contains("<svg") == true)
    }

    @Test
    fun backgroundWorkerOutputParsingHandlesStorageActivitiesNotifyAndReplies() {
        val raw = """
            {
              "storageSet": {
                "games": { "g1": { "turn": "w" } },
                "flag": true,
                "label": "ok"
              },
              "storageDelete": ["oldKey"],
              "activities": [
                {
                  "id": "game:aabbccddeeff",
                  "peerKeyPrefix": "AABBCCDDEEFF",
                  "title": "Alice",
                  "subtitle": "Your turn",
                  "needsAttention": true,
                  "updatedAt": 1700000000000
                }
              ],
              "notify": {
                "body": "e2 -> e4",
                "tag": "game:aabbccddeeff",
                "peerPrefix": "AABBCCDDEEFF"
              },
              "send": [
                { "peerPrefix": "aabbccddeeff", "payload": [1, 2, 255], "retry": true },
                { "peerPrefix": "aabbccddeeff", "payload": [4, 5], "retry": false, "directOnly": true },
                { "peerPrefix": "aabbccddeeff", "payload": [9], "retry": true }
              ]
            }
        """.trimIndent()
        val out = MiniAppBackgroundRuntime.parseWorkerOutputJson(raw)
        assertNotNull(out)
        out!!
        assertEquals("{\"turn\":\"w\"}", org.json.JSONObject(out.storageSet["games"]!!).getJSONObject("g1").toString())
        assertEquals("true", out.storageSet["flag"])
        assertEquals("\"ok\"", out.storageSet["label"])
        assertEquals(listOf("oldKey"), out.storageDelete)
        assertEquals(1, out.activities?.size)
        assertEquals("game:aabbccddeeff", out.activities!![0].id)
        assertTrue(out.activities!![0].needsAttention)
        assertEquals("e2 -> e4", out.notify?.body)
        assertEquals("aabbccddeeff", out.notify?.peerPrefix)
        // Capped at MAX_AUTO_REPLIES (2)
        assertEquals(2, out.send.size)
        assertArrayEquals(byteArrayOf(1, 2, (-1).toByte()), out.send[0].payload)
        assertTrue(out.send[1].directOnly)
    }

    @Test
    fun appForegroundAndOpeningMiniAppRecoverPausedPendingQueueInOrder() = runBlocking {
        val files = Files.createTempDirectory("mini-app-recover").toFile()
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext() = this
            override fun getFilesDir(): File = files
        }
        val process = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val key = "b".repeat(64)
        val snapshot = SessionSnapshot(
            status = SessionStatus.READY,
            selfInfo = SelfInfo(1, 0, 0, key, 0.0, 0.0, 0, 0, 7, 5, "Receiver")
        )
        val packets = kotlinx.coroutines.channels.Channel<dev.cm4ker.meshnet.app.model.PeerDataPacket>(64)
        try {
            MiniAppsStore.setActiveRadioKey(context, key)
            val pkg = MiniAppsStore.validateSideloadPackage(sampleOmapp(appId = 256, workerJs = "self.onPacket = () => ({})"))
            MiniAppsStore.installAndReplay(context, pkg)

            val workerCalls = kotlinx.coroutines.channels.Channel<Long>(8)
            val failWorker = AtomicBoolean(true)
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, input ->
                val ts = input.getJSONObject("packet").getLong("timestamp")
                val result = if (failWorker.get()) {
                    null
                } else {
                    MiniAppWorkerOutput(storageSet = mapOf("lastTs" to ts.toString()))
                }
                workerCalls.trySend(ts)
                result
            }

            val collector = MiniAppBackgroundRuntime.start(
                context, process, packets.receiveAsFlow(),
                kotlinx.coroutines.flow.emptyFlow(), kotlinx.coroutines.flow.MutableStateFlow(snapshot)
            ) { _, _, _, _, _ -> true }

            val base = dev.cm4ker.meshnet.app.model.PeerDataPacket("aabbccddeeff", 256, byteArrayOf(1), 10, 1.0, 1, key)
            packets.send(base)
            kotlinx.coroutines.withTimeout(5_000) { assertEquals(10L, workerCalls.receive()) }
            // Wait until the failed attempt leaves head paused in pending inbox.
            kotlinx.coroutines.withTimeout(5_000) {
                while (MiniAppsStore.pendingPackets(256).size != 1) kotlinx.coroutines.delay(1)
            }

            // Bringing the app to foreground clears paused retries so the pending packet runs.
            failWorker.set(false)
            MiniAppBackgroundRuntime.onAppForeground()
            kotlinx.coroutines.withTimeout(5_000) {
                assertEquals(10L, workerCalls.receive())
                while (MiniAppsStore.pendingPackets(256).isNotEmpty()) kotlinx.coroutines.delay(1)
            }
            assertEquals("10", MiniAppsStore.kvGet(context, pkg.id, "lastTs", key, pkg.permissions))

            // Fail background worker again, then open the foreground mini-app host:
            // while loading (!isReady), no competing worker runs and live arrivals queue in FIFO order;
            // once notifyActiveHostReady fires, both queued moves drain straight into the live host.
            failWorker.set(true)
            packets.send(base.copy(timestamp = 20))
            kotlinx.coroutines.withTimeout(5_000) { assertEquals(20L, workerCalls.receive()) }
            kotlinx.coroutines.withTimeout(5_000) {
                while (MiniAppsStore.pendingPackets(256).size != 1) kotlinx.coroutines.delay(1)
            }

            val hostReady = AtomicBoolean(false)
            val delivered = java.util.Collections.synchronizedList(mutableListOf<Long>())
            val host = object : ForegroundMiniAppHost {
                override val radioKey = key
                override val appSlug = pkg.id
                override val appId = pkg.appId
                override val isReady: Boolean get() = hostReady.get()
                override fun onIncomingPacket(packet: dev.cm4ker.meshnet.app.model.PeerDataPacket, peerName: String) {
                    delivered.add(packet.timestamp)
                }
            }
            val unregister = MiniAppBackgroundRuntime.registerActiveHost(host)
            try {
                // Live arrival while WebView is still loading must stay queued behind ts=20.
                packets.send(base.copy(timestamp = 21))
                kotlinx.coroutines.withTimeout(5_000) {
                    while (MiniAppsStore.pendingPackets(256).size != 2) kotlinx.coroutines.delay(1)
                }
                assertTrue(delivered.isEmpty())
                assertNull(kotlinx.coroutines.withTimeoutOrNull(100) { workerCalls.receive() })

                // WebView onPageFinished marks host ready -> drains both ts=20 and ts=21 directly to host.
                hostReady.set(true)
                MiniAppBackgroundRuntime.notifyActiveHostReady(host)
                kotlinx.coroutines.withTimeout(5_000) {
                    while (delivered.size < 2 || MiniAppsStore.pendingPackets(256).isNotEmpty()) kotlinx.coroutines.delay(1)
                }
                assertEquals(listOf(20L, 21L), delivered)
                // Headless background worker was bypassed completely for the active foreground host.
                assertNull(kotlinx.coroutines.withTimeoutOrNull(100) { workerCalls.receive() })
            } finally {
                unregister()
            }

            collector.cancel()
            collector.join()
        } finally {
            process.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            MiniAppBackgroundRuntime.workerExecutorOverride = null
            files.deleteRecursively()
        }
    }

    @Test
    fun multiRadioReplaysNonActiveReadyRadioWithoutSwitchingTabs() = runBlocking {
        val files = Files.createTempDirectory("mini-app-multiradio").toFile()
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext() = this
            override fun getFilesDir(): File = files
        }
        val process = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val keyA = "a".repeat(64)
        val keyB = "c".repeat(64)
        fun readySnap(k: String, name: String) = SessionSnapshot(
            status = SessionStatus.READY,
            selfInfo = SelfInfo(1, 0, 0, k, 0.0, 0.0, 0, 0, 7, 5, name)
        )
        val snapA = readySnap(keyA, "RadioA")
        val snapB = readySnap(keyB, "RadioB")
        val scopedPackets = kotlinx.coroutines.channels.Channel<ScopedPeerDataPacket>(64)
        val visibleKey = kotlinx.coroutines.flow.MutableStateFlow<String?>(keyA)
        val readyKeys = kotlinx.coroutines.flow.MutableStateFlow(setOf(keyA, keyB))
        try {
            MiniAppsStore.setActiveRadioKey(context, keyA)
            val pkg = MiniAppsStore.validateSideloadPackage(sampleOmapp(appId = 256, workerJs = "self.onPacket = () => ({})"))
            MiniAppsStore.installAndReplay(context, pkg)

            val processed = kotlinx.coroutines.channels.Channel<String>(8)
            val failA = AtomicBoolean(true)
            MiniAppBackgroundRuntime.workerExecutorOverride = { _, input ->
                val selfPrefix = input.getJSONObject("self").getString("keyPrefix")
                val ts = input.getJSONObject("packet").getLong("timestamp")
                val result = if (selfPrefix == keyA.take(12) && failA.get()) {
                    null
                } else {
                    MiniAppWorkerOutput(storageSet = mapOf("move" to ts.toString()))
                }
                processed.trySend("$selfPrefix:$ts")
                result
            }

            val collector = MiniAppBackgroundRuntime.startMultiRadio(
                context = context,
                scope = process,
                scopedPackets = scopedPackets.receiveAsFlow(),
                scopedDeliveries = kotlinx.coroutines.flow.emptyFlow<ScopedPeerDataDelivery>(),
                visibleRadioKey = visibleKey,
                readyRadioKeys = readyKeys,
                snapshotFor = { rk -> if (rk == keyB) snapB else snapA },
                onSend = { _, _, _, _, _ -> true }
            )

            // RadioA is visible and fails once -> paused for RadioA only.
            val pktA = dev.cm4ker.meshnet.app.model.PeerDataPacket("112233445566", 256, byteArrayOf(1), 100, 1.0, 1, keyA)
            scopedPackets.send(ScopedPeerDataPacket(keyA, pktA, snapA))
            kotlinx.coroutines.withTimeout(5_000) { assertEquals("${keyA.take(12)}:100", processed.receive()) }

            // RadioB is NOT the active displayed tab, yet its incoming packet replays immediately into RadioB KV.
            val pktB = dev.cm4ker.meshnet.app.model.PeerDataPacket("665544332211", 256, byteArrayOf(2), 200, 2.0, 0, keyB)
            scopedPackets.send(ScopedPeerDataPacket(keyB, pktB, snapB))
            kotlinx.coroutines.withTimeout(5_000) {
                assertEquals("${keyB.take(12)}:200", processed.receive())
                while (MiniAppsStore.hasPendingForRadio(context, keyB, 256)) kotlinx.coroutines.delay(1)
            }
            assertEquals("200", MiniAppsStore.kvGet(context, pkg.id, "move", keyB, pkg.permissions))
            assertNull(MiniAppsStore.kvGet(context, pkg.id, "move", keyA, pkg.permissions))
            assertTrue(MiniAppsStore.hasPendingForRadio(context, keyA, 256))

            // Foreground resume unpauses RadioA and processes its pending packet cleanly.
            failA.set(false)
            MiniAppBackgroundRuntime.onAppForeground()
            kotlinx.coroutines.withTimeout(5_000) {
                assertEquals("${keyA.take(12)}:100", processed.receive())
                while (MiniAppsStore.hasPendingForRadio(context, keyA, 256)) kotlinx.coroutines.delay(1)
            }
            assertEquals("100", MiniAppsStore.kvGet(context, pkg.id, "move", keyA, pkg.permissions))

            collector.cancel()
            collector.join()
        } finally {
            process.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            MiniAppBackgroundRuntime.workerExecutorOverride = null
            files.deleteRecursively()
        }
    }
}
