package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.location.FollowPhoneManager
import dev.cm4ker.meshnet.app.location.FollowStep
import dev.cm4ker.meshnet.app.location.PhoneFix
import dev.cm4ker.meshnet.app.model.ChannelRecord
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.DeviceInfo
import dev.cm4ker.meshnet.app.model.LoginRecord
import dev.cm4ker.meshnet.app.model.McrsInfo
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.MessageRecord
import dev.cm4ker.meshnet.app.model.MessageStatus
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.model.StatusSampleRecord
import dev.cm4ker.meshnet.app.service.DirectShareManager
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.DiagnosticReport
import dev.cm4ker.meshnet.app.session.DiagnosticReportParts
import dev.cm4ker.meshnet.app.session.KeepReason
import dev.cm4ker.meshnet.app.session.LogEntry
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.session.PinEntry
import dev.cm4ker.meshnet.app.session.TcpAddress
import dev.cm4ker.meshnet.app.session.TidyRuleManager
import dev.cm4ker.meshnet.app.session.UpdateChecker
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

class AppSettingsStoreTest {
    private lateinit var prefs: FakeSharedPreferences

    @Before
    fun setUp() {
        prefs = FakeSharedPreferences()
        AppSettingsStore.init(prefs)
        FollowPhoneManager.resetForTest()
        UpdateChecker.resetForTest()
    }

    @Test
    fun migratesLegacyPrefsAndNormalizesUnitsAndSounds() {
        val legacy = FakeSharedPreferences()
        legacy.edit()
            .putString("theme_id", "amber")
            .putBoolean("chat_backdrop", true)
            .putString("unit_pressure", "мм рт. ст.")
            .putString("unit_temp", "°F")
            .putString("notify_sound_tone", "ack")
            .putString("homoglyphs_level", "cursive")
            .putBoolean("set_previews", true)
            .putLong("quiet_until", Long.MAX_VALUE)
            .putStringSet("remembered_tcp", mutableSetOf("192.168.1.10:5000", "[::1]:5001"))
            .putStringSet("blocked_senders_ch:0", mutableSetOf("Ольга"))
            .putString("bg_ch:0", "space")
            .putString("chat_sound_ch:0", "ack")
            .apply()

        val loaded = AppSettingsStore.init(legacy)
        assertEquals("catppuccin-mocha", loaded.themeId)
        assertEquals("doodles", loaded.chatBackground)
        assertEquals("mmHg", loaded.unitPressure)
        assertEquals("F", loaded.unitTemp)
        assertEquals("roger", loaded.soundDirect)
        assertEquals("roger", loaded.soundChats)
        assertTrue(loaded.lookalikesExact)
        assertTrue(loaded.lookalikesNear)
        assertTrue(loaded.lookalikesCursive)
        assertEquals("auto", loaded.previewMode)
        assertEquals(OmmeshAppPrefs.QUIET_MANUAL_FOREVER, loaded.quietManualUntil)
        assertEquals("planets", loaded.chatBackgroundOverrides["ch:0"])
        assertEquals("roger", loaded.perChatSound["ch:0"])
        assertTrue("n:oльга" in loaded.globalBlockedSenders || "n:oльгa" in loaded.globalBlockedSenders)
        assertEquals(2, loaded.rememberedTcp.size)

        // Normalize Russian "гПа" too
        assertEquals("hPa", AppSettingsStore.normalizePressureUnit("гПа"))
        assertEquals("mmHg", AppSettingsStore.normalizePressureUnit("мм рт. ст."))
        assertEquals("C", AppSettingsStore.normalizeTempUnit("°C"))
        assertEquals("F", AppSettingsStore.normalizeTempUnit("°F"))
    }

    @Test
    fun textScaleHasSevenWebStepsAndDefault100Percent() {
        val steps = OmmeshAppPrefs.TEXT_SCALE_STEPS
        assertEquals(7, steps.size)
        assertEquals(0.90f, steps[0], 0.001f)
        assertEquals(1.00f, steps[1], 0.001f)
        assertEquals(1.15f, steps[2], 0.001f)
        assertEquals(1.30f, steps[3], 0.001f)
        assertEquals(1.50f, steps[4], 0.001f)
        assertEquals(1.75f, steps[5], 0.001f)
        assertEquals(2.00f, steps[6], 0.001f)
        assertEquals(1.00f, OmmeshAppPrefs().textScale(), 0.001f)
        assertEquals(9, OmmeshAppPrefs.CHAT_BACKGROUNDS.size)
    }

    @Test
    fun parseTcpAddressSupportsIpv4Ipv6BracketedAndBare() {
        assertEquals(TcpAddress("192.168.1.42", 5000), AppSettingsStore.parseTcpAddress("192.168.1.42"))
        assertEquals(TcpAddress("192.168.1.42", 5005), AppSettingsStore.parseTcpAddress("192.168.1.42:5005"))
        assertEquals(TcpAddress("::1", 5000), AppSettingsStore.parseTcpAddress("[::1]:5000"))
        assertEquals(TcpAddress("::1", 5000), AppSettingsStore.parseTcpAddress("[::1]"))
        assertEquals(TcpAddress("::1", 5000), AppSettingsStore.parseTcpAddress("::1"))
        assertEquals(TcpAddress("fe80::1", 5000), AppSettingsStore.parseTcpAddress("fe80::1"))
        assertEquals(TcpAddress("2001:db8::1", 6000), AppSettingsStore.parseTcpAddress("[2001:db8::1]:6000"))
        assertEquals("[::1]", AppSettingsStore.formatTcpAddress("::1", 5000))
        assertEquals("[::1]:5001", AppSettingsStore.formatTcpAddress("::1", 5001))
        assertEquals("10.0.0.2", AppSettingsStore.formatTcpAddress("10.0.0.2", 5000))

        assertNull(AppSettingsStore.parseTcpAddress(""))
        assertNull(AppSettingsStore.parseTcpAddress("host:0"))
        assertNull(AppSettingsStore.parseTcpAddress("host:70000"))
        assertNull(AppSettingsStore.parseTcpAddress("host:abc"))
        assertNull(AppSettingsStore.parseTcpAddress("[::1"))
    }

    @Test
    fun rememberedBleAndTcpCapAtEightAndDeduplicateCorrectly() {
        for (i in 1..10) {
            AppSettingsStore.rememberBle("AA:BB:CC:DD:EE:${String.format("%02X", i)}", "Radio $i")
        }
        assertEquals(8, AppSettingsStore.current.rememberedBle.size)
        assertEquals("Radio 10", AppSettingsStore.current.rememberedBle.first().name)

        // Identify deduplicates stale MAC for the same radioKey
        AppSettingsStore.identifyBle("AA:BB:CC:DD:EE:0A", "radio_key_1")
        AppSettingsStore.rememberBle("11:22:33:44:55:66", "Radio 10")
        AppSettingsStore.identifyBle("11:22:33:44:55:66", "radio_key_1")
        val matching = AppSettingsStore.current.rememberedBle.filter { it.radioKey == "radio_key_1" }
        assertEquals(1, matching.size)
        assertEquals("11:22:33:44:55:66", matching.first().address)

        AppSettingsStore.forgetBle("11:22:33:44:55:66")
        assertTrue(AppSettingsStore.current.rememberedBle.none { it.address == "11:22:33:44:55:66" })

        // Radio Wi-Fi replaces previous auto-discovered Wi-Fi IP for same radio+name but keeps hand-typed entries
        AppSettingsStore.rememberTcp("10.0.0.1", 5000)
        AppSettingsStore.rememberRadioWifi("192.168.1.50", 5000, "Heltec", "rk1")
        AppSettingsStore.rememberRadioWifi("192.168.1.99", 5000, "Heltec", "rk1")
        val tcpList = AppSettingsStore.current.rememberedTcp
        assertEquals(2, tcpList.size)
        assertEquals("192.168.1.99", tcpList[0].host)
        assertEquals("10.0.0.1", tcpList[1].host)
    }

    @Test
    fun blockedSendersMatchLookalikesAndRoomKeyPrefixes() {
        AppSettingsStore.blockChannelSender("Ольга", nowMs = 1000L)
        AppSettingsStore.blockRoomAuthor("a1b2c3d4", "RoomSpam", nowMs = 2000L)
        val p = AppSettingsStore.current

        assertTrue(AppSettingsStore.isSenderBlocked(p, "ch:0", senderName = "Ольга"))
        // Latin O and a instead of Cyrillic О and а still match
        assertTrue(AppSettingsStore.isSenderBlocked(p, "ch:0", senderName = "Oльгa"))
        assertFalse(AppSettingsStore.isSenderBlocked(p, "ch:0", senderName = "Иван"))
        assertTrue(AppSettingsStore.isReactionBlocked(p, "Oльгa"))

        // Room post blocked by key prefix regardless of display name
        assertTrue(
            AppSettingsStore.isSenderBlocked(
                p,
                "c:roomkey",
                senderName = "Renamed",
                senderPrefix = "A1B2C3D4",
                isSignedRoomPost = true
            )
        )
        assertFalse(
            AppSettingsStore.isSenderBlocked(
                p,
                "c:roomkey",
                senderName = "Renamed",
                senderPrefix = "A1B2C3D4",
                isSignedRoomPost = false
            )
        )
    }

    @Test
    fun syncSettingsJsonRoundTripsAndRejectsInvalidValues() {
        val radioKey = "abcdef0123456789abcdef0123456789"
        AppSettingsStore.setTheme("lagoon", followSystem = false)
        AppSettingsStore.setChatBackground("botanical")
        AppSettingsStore.setBgStrength(75)
        AppSettingsStore.setBgScale(120)
        AppSettingsStore.setChatBackgroundOverride("ch:0", "planets")
        AppSettingsStore.setSendTries(7)
        AppSettingsStore.setOpenAtUnread(false)
        AppSettingsStore.setPreviewMode("tap")
        AppSettingsStore.setLookalikes(exact = true, near = true, cursive = false, readCyrillic = false)
        AppSettingsStore.setPerChatSound("ch:0", "sonar")
        AppSettingsStore.setPerAppNoticeLevel("42", "silent")
        AppSettingsStore.blockChannelSender("Troll", nowMs = 5555L)
        AppSettingsStore.setPinnedChat(radioKey, "c:alice", pinned = true, nowMs = 9999L)

        val exported = AppSettingsStore.exportSyncSettingsJson(activeRadioKey = radioKey)
        val parsed = JSONObject(exported)
        assertEquals("lagoon", parsed.getString("theme"))
        assertEquals("botanical", parsed.getString("background"))
        assertEquals(75, parsed.getInt("backgroundStrength"))
        assertEquals(7, parsed.getInt("sendTries"))
        assertEquals("planets", parsed.getString("chatBackground:ch:0"))
        assertEquals("sonar", parsed.getString("chatSound:ch:0"))
        assertEquals("silent", parsed.getString("appLevel:42"))

        // Adopt into a fresh store
        val freshPrefs = FakeSharedPreferences()
        AppSettingsStore.init(freshPrefs)
        val adoptedCount = AppSettingsStore.adoptSyncSettingsJson(exported, activeRadioKey = radioKey)
        assertTrue(adoptedCount >= 10)
        val after = AppSettingsStore.current
        assertEquals("lagoon", after.themeId)
        assertEquals("botanical", after.chatBackground)
        assertEquals(75, after.bgStrength)
        assertEquals(120, after.bgScale)
        assertEquals(7, after.sendTries)
        assertFalse(after.openAtUnread)
        assertEquals("tap", after.previewMode)
        assertEquals("planets", after.chatBackgroundOverrides["ch:0"])
        assertEquals("sonar", after.perChatSound["ch:0"])
        assertEquals("silent", after.perAppNoticeLevel["42"])
        assertTrue("n:troll" in after.globalBlockedSenders)
        assertTrue("c:alice" in after.pinnedChats(radioKey))

        // Invalid values are ignored
        val invalidJson = """{"theme":"nonexistent","sendTries":99,"backgroundStrength":999,"linkPreview":"bogus"}"""
        assertEquals(0, AppSettingsStore.adoptSyncSettingsJson(invalidJson))
    }

    @Test
    fun resetKeepsInstallMigrationStateWithoutPreservingUnrelatedPrefs() {
        for (clearPasswords in listOf(false, true)) {
            prefs.edit().putBoolean("capacitor_migrated_v1", true)
                .putBoolean("capacitor_migrated_v2", true)
                .putBoolean("capacitor_migrated_v3", false)
                .putInt("capacitor_migration_attempts_v3", 2)
                .putString("capacitor_example_preference", "old").commit()
            AppSettingsStore.resetAll(prefs, clearNodePasswords = clearPasswords)
            assertTrue(prefs.getBoolean("capacitor_migrated_v1", false))
            assertTrue(prefs.getBoolean("capacitor_migrated_v2", false))
            assertFalse(prefs.getBoolean("capacitor_migrated_v3", true))
            assertEquals(2, prefs.getInt("capacitor_migration_attempts_v3", 0))
            assertFalse(prefs.contains("capacitor_example_preference"))
        }
    }

    @Test
    fun resetAllWipesEverySettingsKeyWhilePreservingNodePasswords() {
        prefs.edit().putString("node_pwd_deadbeef", "secret123").apply()
        AppSettingsStore.setTheme("olive", followSystem = false)
        AppSettingsStore.setTextScaleIdx(5)
        AppSettingsStore.setChatBackground("confetti")
        AppSettingsStore.setSendTries(8)
        AppSettingsStore.setQuietForever()
        AppSettingsStore.setTidyRuleDays("rk1", 30)
        AppSettingsStore.setFollowPhone("rk1", true)

        AppSettingsStore.resetAll(prefs)

        assertEquals("secret123", prefs.getString("node_pwd_deadbeef", null))
        val reloaded = AppSettingsStore.init(prefs)
        assertEquals(OmmeshAppPrefs.DEFAULT_THEME_ID, reloaded.themeId)
        assertEquals(OmmeshAppPrefs.DEFAULT_TEXT_SCALE_IDX, reloaded.textScaleIdx)
        assertEquals(OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND, reloaded.chatBackground)
        assertEquals(OmmeshAppPrefs.DEFAULT_SEND_TRIES, reloaded.sendTries)
        assertEquals(0L, reloaded.quietManualUntil)
        assertNull(reloaded.tidyRuleDays("rk1"))
        assertFalse(reloaded.followPhone("rk1"))
        assertEquals(setOf("ch:0"), reloaded.pinnedChats("rk1"))
    }

    @Test
    fun followPhoneStepRulesAndOwnGpsSkip() {
        val now = 1_000_000L
        val roughFix = PhoneFix(lat = 55.0, lon = 73.0, accuracy = 150f, atMs = now)
        assertEquals(FollowStep.ROUGH, FollowPhoneManager.followStep(roughFix, 55.01, 73.01, null, now))

        val goodFix = PhoneFix(lat = 55.0, lon = 73.0, accuracy = 20f, atMs = now)
        // Within 50m -> NEAR
        assertEquals(FollowStep.NEAR, FollowPhoneManager.followStep(goodFix, 55.0001, 73.0001, null, now))
        // Moved > 50m, but last write was 2 min ago -> WAIT
        assertEquals(FollowStep.WAIT, FollowPhoneManager.followStep(goodFix, 55.01, 73.01, now - 120_000L, now))
        // Moved > 50m and >= 5 min since last write -> WRITE
        assertEquals(FollowStep.WRITE, FollowPhoneManager.followStep(goodFix, 55.01, 73.01, now - 5 * 60_000L, now))
        // Radio has no position (0,0) -> WRITE immediately
        assertEquals(FollowStep.WRITE, FollowPhoneManager.followStep(goodFix, 0.0, 0.0, null, now))

        // Radio with own GPS customVars["gps"] == "1" is skipped
        val snap = SessionSnapshot(
            status = SessionStatus.READY,
            selfInfo = SelfInfo(1, 20, 22, "rk_gps", 55.0, 73.0, 869618, 62500, 8, 8, "Me")
        )
        FollowPhoneManager.setEnabled("rk_gps", true)
        assertEquals("rk_gps", FollowPhoneManager.shouldFollow(snap))
        FollowPhoneManager.updateCustomVars("rk_gps", mapOf("gps" to "1"))
        assertNull(FollowPhoneManager.shouldFollow(snap))
    }

    @Test
    fun tidyRuleProtectsFavouritesActiveChatsAndOwnedNodes() {
        val nowMs = 1_750_000_000_000L
        val nowSecs = nowMs / 1000L
        val old40d = nowSecs - 40L * 86400L
        val old60d = nowSecs - 60L * 86400L
        val fresh2d = nowSecs - 2L * 86400L

        fun contact(key: String, name: String, type: Int = 1, flags: Int = 0, lastAdvert: Long, lastMod: Long = lastAdvert) =
            ContactRecord(key, type, flags, 0, "", name, lastAdvert, 0.0, 0.0, lastMod)

        val cStaleOldest = contact("aa01", "Oldest", lastAdvert = old60d)
        val cStaleNewer = contact("aa02", "Stale40", lastAdvert = old40d)
        val cFresh = contact("aa03", "Fresh", lastAdvert = fresh2d)
        val cFav = contact("aa04", "Starred", flags = 1, lastAdvert = old60d)
        val cWithChat = contact("aa05", "ChatPeer", lastAdvert = old60d)
        val cSavedPwdRep = contact("aa06", "MyRepeater", type = 2, lastAdvert = old60d)
        val cLoggedInRoom = contact("aa07", "MyRoom", type = 3, lastAdvert = old60d)
        val cPolledSensor = contact("aa08", "MySensor", type = 4, lastAdvert = old60d)
        val cFastClock = contact("aa09", "FastClock", lastAdvert = nowSecs + 3600L, lastMod = old60d)

        val msg = MessageRecord("m1", "c:aa05", MessageDirection.IN, "hi", "ChatPeer", old60d, old60d * 1000L, null, 0, MessageStatus.DELIVERED, null, null, null)
        val snap = SessionSnapshot(
            contacts = listOf(cStaleNewer, cStaleOldest, cFresh, cFav, cWithChat, cSavedPwdRep, cLoggedInRoom, cPolledSensor, cFastClock),
            messages = mapOf("c:aa05" to listOf(msg)),
            logins = mapOf("aa07" to LoginRecord(ok = true, role = 3, atMs = nowMs)),
            statusHistory = mapOf("aa08" to listOf(StatusSampleRecord(atMs = nowMs)))
        )

        val plan = TidyRuleManager.computePlan(
            snapshot = snap,
            savedPasswordKeys = setOf("aa06"),
            days = 30,
            nowMs = nowMs
        )
        // Oldest first; includes fast-clock node clamped by lastMod; excludes fresh node
        assertEquals(listOf("aa01", "aa09", "aa02"), plan.remove.map { it.publicKey })

        val keptReasons = plan.kept.associate { it.contact.publicKey to it.reason }
        assertEquals(KeepReason.FAVOURITE, keptReasons["aa04"])
        assertEquals(KeepReason.CHAT, keptReasons["aa05"])
        assertEquals(KeepReason.YOURS, keptReasons["aa06"])
        assertEquals(KeepReason.YOURS, keptReasons["aa07"])
        assertEquals(KeepReason.YOURS, keptReasons["aa08"])
        assertFalse("aa03" in keptReasons)
    }

    @Test
    fun directShareSelectsUpToFourWritablePinnedThenWrittenChats() {
        val ch0 = ChannelRecord(0, "Public", "00")
        val ch1 = ChannelRecord(1, "#mesh", "11")
        val alice = ContactRecord("aaa1", 1, 0, 0, "", "Alice", 0, 0.0, 0.0, 0)
        val bob = ContactRecord("bbb2", 1, 0, 0, "", "Bob", 0, 0.0, 0.0, 0)
        val room = ContactRecord("ccc3", 3, 0, 0, "", "TownHall", 0, 0.0, 0.0, 0)
        val repeater = ContactRecord("ddd4", 2, 0, 0, "", "HillTop", 0, 0.0, 0.0, 0)

        fun outMsg(conv: String, atMs: Long) = MessageRecord(
            "id_$conv", conv, MessageDirection.OUT, "hi", null, atMs / 1000L, atMs, null, 0, MessageStatus.DELIVERED, null, null, null
        )

        val targets = DirectShareManager.selectTargets(
            channels = listOf(ch0, ch1),
            contacts = listOf(alice, bob, room, repeater),
            messagesByConv = mapOf(
                "c:aaa1" to listOf(outMsg("c:aaa1", 1000L)),
                "c:bbb2" to listOf(outMsg("c:bbb2", 5000L)),
                "c:ccc3" to listOf(outMsg("c:ccc3", 3000L)),
                "c:ddd4" to listOf(outMsg("c:ddd4", 9999L)) // repeater is NOT writable
            ),
            pins = mapOf(
                "ch:0" to PinEntry(at = 100L, name = "Public"),
                "ch:1" to PinEntry(at = 200L, name = "#mesh")
            )
        )

        // Pinned newest first (ch:1 then ch:0), then written newest first (bob then room), max 4; repeater excluded
        assertEquals(listOf("ch:1", "ch:0", "c:bbb2", "c:ccc3"), targets.map { it.id })

        // When pinned chats already fill the cap, unpinned messages do not need to be scanned.
        val fullPinned = DirectShareManager.selectTargets(
            channels = listOf(ch0, ch1),
            contacts = listOf(alice, bob, room),
            messagesByConv = mapOf("c:aaa1" to listOf(outMsg("c:aaa1", 99_999L))),
            pins = mapOf(
                "ch:0" to PinEntry(at = 100L, name = "Public"),
                "ch:1" to PinEntry(at = 400L, name = "#mesh"),
                "c:bbb2" to PinEntry(at = 300L),
                "c:ccc3" to PinEntry(at = 200L)
            ),
            max = 4
        )
        assertEquals(listOf("ch:1", "c:bbb2", "c:ccc3", "ch:0"), fullPinned.map { it.id })
        assertEquals("hello https://ommesh.ru", DirectShareManager.composeSharedText("Title", "hello", "https://ommesh.ru"))
        assertEquals("https://ommesh.ru", DirectShareManager.composeSharedText("Title", "https://ommesh.ru", "https://ommesh.ru"))
        assertEquals("Only title", DirectShareManager.composeSharedText("Only title", "", null))
    }

    @Test
    fun diagnosticReportRedactsPrivateFieldsAndUpdateCheckerComparesSemVer() {
        val snap = SessionSnapshot(
            status = SessionStatus.READY,
            selfInfo = SelfInfo(1, 20, 22, "SUPER_SECRET_PUBKEY_HEX", 55.7558, 37.6173, 869618, 62500, 8, 8, "SecretCallsign"),
            deviceInfo = DeviceInfo(14, 100, 8, "2026-05-01", "Heltec", "1.14.0-rs", repeatEnabled = true, pathHashMode = 1),
            mcrs = McrsInfo(version = 3, board = 1, role = 2, counter = 42, caps = 0x10001, productVersion = "0.2.0"),
            floodRegionLoaded = true,
            floodRegion = "omsk-private"
        )
        val radio = DiagnosticReport.radioLines(snap, transportKind = "ble")
        val report = DiagnosticReport.formatReportText(
            DiagnosticReportParts(
                app = DiagnosticReport.appLine("0.7.0", "en"),
                agent = "Android 15 (API 35; Pixel)",
                zoneMin = 180,
                radio = radio,
                stops = listOf("2026-06-10 10:00:00 app: crashed (on screen)"),
                log = listOf(
                    LogEntry(1L, 1_750_000_000_000L, "asked this radio to run \"set password hunter2\"; not run"),
                    LogEntry(2L, 1_750_000_001_000L, "cli: set guest.password topsecret"),
                    LogEntry(3L, 1_750_000_002_000L, "cli: set ro.password readonlypw"),
                    LogEntry(4L, 1_750_000_003_000L, "cli: set wifi.pwd superwifi")
                )
            ),
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertFalse(report.contains("SecretCallsign"))
        assertFalse(report.contains("SUPER_SECRET_PUBKEY_HEX"))
        assertFalse(report.contains("55.7558"))
        assertFalse(report.contains("omsk-private"))
        assertFalse(report.contains("hunter2"))
        assertFalse(report.contains("topsecret"))
        assertFalse(report.contains("readonlypw"))
        assertFalse(report.contains("superwifi"))
        assertTrue(report.contains("ommesh-fw: 0.2.0 (#42)"))
        assertTrue(report.contains("heltec-v4/companion"))
        assertTrue(report.contains("times: UTC+3"))
        assertTrue(report.contains("region: set"))
        assertTrue(report.contains("asked this radio to run a command; not run"))

        // SemVer comparison (`version.ts`)
        assertTrue(UpdateChecker.compareVersions("0.4.0-dev.140.1", "0.4.0-dev.99.2") > 0)
        assertTrue(UpdateChecker.compareVersions("0.4.0", "0.4.0-dev.140.1") > 0)
        assertEquals(0, UpdateChecker.compareVersions("0.7.0+build1", "0.7.0+build2"))
        assertEquals(
            "${UpdateChecker.RELEASES_BASE}/download/dev/Ommesh_android.apk",
            UpdateChecker.newestApkUrl("0.13.1-dev.500.1")
        )
        assertEquals(
            "${UpdateChecker.RELEASES_BASE}/latest/download/Ommesh_android.apk",
            UpdateChecker.newestApkUrl("0.13.1")
        )

        val feedJson = """
            {
              "version": "0.8.0",
              "news": {
                "version": "0.8.0",
                "date": "2026-06-01",
                "items": [
                  { "kind": "new", "en": { "title": "Direct share", "text": "Share text straight to chats." } }
                ]
              }
            }
        """.trimIndent()
        val state = UpdateChecker.applyFeedJson(feedJson, currentVersion = "0.7.0-native", nowMs = 10_000L, prefs = prefs)
        assertEquals("0.8.0", state.latest)
        assertNotNull(state.news)
        assertTrue(UpdateChecker.isStripShown(state, nowMs = 10_000L))
        UpdateChecker.hideStrip(prefs, nowMs = 10_000L)
        assertFalse(UpdateChecker.isStripShown(UpdateChecker.state.value, nowMs = 20_000L))
        assertTrue(UpdateChecker.isStripShown(UpdateChecker.state.value, nowMs = 10_000L + UpdateChecker.HIDE_STRIP_MS))
    }
}
