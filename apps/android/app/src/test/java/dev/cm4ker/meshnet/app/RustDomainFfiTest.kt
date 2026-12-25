package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.location.CommunityCoverageStore
import dev.cm4ker.meshnet.app.location.CoverageTone
import dev.cm4ker.meshnet.app.model.BatteryInfo
import dev.cm4ker.meshnet.app.model.ChunkedMessageList
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.DeviceInfo
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.LoginRecord
import dev.cm4ker.meshnet.app.model.McepFeature
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.McrsInfo
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.MessageRecord
import dev.cm4ker.meshnet.app.model.MessageStatus
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.text.CliCatalog
import dev.cm4ker.meshnet.app.text.CliTarget
import dev.cm4ker.meshnet.app.text.SharedDomainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RustDomainFfiTest {
    @Test
    fun radioPresetsBandwidthsAndBatteryCurvesComeFromRust() {
        val presets = DomainHelpers.radioPresets
        assertTrue("Expected canonical presets from Rust", presets.size >= 5)
        assertTrue(presets.any { it.id == "eu-narrow" && it.nameRu == "EU узкий" })
        assertTrue(presets.any { it.id == "oms" && it.frequencyKhz == 868_731L })

        val bws = DomainHelpers.loraBandwidthsHz
        assertEquals(10, bws.size)
        assertEquals(7_800L, bws.first())
        assertEquals(500_000L, bws.last())

        assertEquals("EU узкий", DomainHelpers.presetLabel(869_618L, 62_500L, 8, 8, ru = true))
        assertEquals("869.525 · SF9", DomainHelpers.presetLabel(869_525L, 125_000L, 9, 5, ru = true))

        // OCV curves vs linear vs none
        assertEquals(100, DomainHelpers.batteryPercent("liion", 4200))
        assertEquals(0, DomainHelpers.batteryPercent("liion", 3050))
        assertNull(DomainHelpers.batteryPercent("none", 3900))
        assertEquals(50, DomainHelpers.batteryPercent("linear", 3600))
        val lifepo4Mid = DomainHelpers.batteryPercent("lifepo4", 3260)
        assertNotNull(lifepo4Mid)
        assertTrue("LiFePO4 3.26V should be near middle of flat shelf, was $lifepo4Mid", lifepo4Mid in 40..60)
        val batt = BatteryInfo(batteryMv = 3720, storageUsedKb = 0, storageTotalKb = 0)
        assertEquals(DomainHelpers.batteryPercent("liion", 3720), batt.percent("liion"))

        val fn = DomainHelpers.historyFileName("Мой узел / 01", nowMs = 1_700_000_000_000L)
        assertTrue("Expected json filename, got $fn", fn.endsWith(".json"))
        assertTrue(fn.startsWith("ommesh-"))
    }

    @Test
    fun parsePastedKeyAndEmojiAndHashtagWorkViaRust() {
        val hex64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val hex32 = "00112233445566778899aabbccddeeff"

        val cRaw = SharedDomainText.parsePastedKey(hex64)
        assertNotNull(cRaw)
        assertFalse(cRaw!!.isChannelSecret)
        assertEquals(hex64, cRaw.keyHex)

        val cUri = SharedDomainText.parsePastedKey("meshcore://contact?public_key=$hex64&name=Alice")
        assertNotNull(cUri)
        assertFalse(cUri!!.isChannelSecret)
        assertEquals(hex64, cUri.keyHex)
        assertEquals("Alice", cUri.name)

        val chRaw = SharedDomainText.parsePastedKey(hex32)
        assertNotNull(chRaw)
        assertTrue(chRaw!!.isChannelSecret)
        assertEquals(hex32, chRaw.keyHex)

        val chUri = SharedDomainText.parsePastedKey("meshcore://channel?name=Ops&secret=$hex32")
        assertNotNull(chUri)
        assertTrue(chUri!!.isChannelSecret)
        assertEquals("Ops", chUri.name)
        assertEquals(hex32, chUri.keyHex)

        val hash1 = SharedDomainText.hashtagChannelSecretHex("#omsk")
        val hash2 = SharedDomainText.hashtagChannelSecretHex("omsk")
        assertEquals(32, hash1.length)
        assertEquals(hash1, hash2)

        assertEquals(1, SharedDomainText.emojiOnlyCount("🔥"))
        assertEquals(3, SharedDomainText.emojiOnlyCount("👍 🔥 🎉"))
        assertNull(SharedDomainText.emojiOnlyCount("👍 👍 👍 👍"))
        assertNull(SharedDomainText.emojiOnlyCount("привет 🔥"))
        assertEquals("🔥", SharedDomainText.firstEmojiGrapheme("🔥Привет"))
        assertNull(SharedDomainText.firstEmojiGrapheme("Привет"))
    }

    @Test
    fun filterAndSortNodesHandlesFavouritesYoursAndSilentDays() {
        val now = 1_750_000_000L
        val contacts = listOf(
            ContactRecord(
                publicKey = "aa".repeat(32),
                type = 2,
                flags = 1, // favourite
                outPathLen = 0,
                outPath = "",
                name = "RelayA",
                lastAdvert = now - 60,
                lat = 55.0,
                lon = 73.3,
                lastMod = now - 60
            ),
            ContactRecord(
                publicKey = "bb".repeat(32),
                type = 2, // repeater: hidden when silent
                flags = 0,
                outPathLen = 2,
                outPath = "1122",
                name = "OldRepeater",
                lastAdvert = now - 20 * 86_400L, // 20 days ago
                lat = 55.1,
                lon = 73.4,
                lastMod = now - 20 * 86_400L
            ),
            ContactRecord(
                publicKey = "cc".repeat(32),
                type = 2,
                flags = 0,
                outPathLen = 1,
                outPath = "33",
                name = "MyRepeater",
                lastAdvert = now - 300,
                lat = 55.02,
                lon = 73.31,
                lastMod = now - 300
            ),
            ContactRecord(
                publicKey = "dd".repeat(32),
                type = 1, // person: never hidden when silent
                flags = 0,
                outPathLen = 0xff,
                outPath = "",
                name = "OldPerson",
                lastAdvert = now - 40 * 86_400L,
                lat = 0.0,
                lon = 0.0,
                lastMod = now - 40 * 86_400L
            ),
            ContactRecord(
                publicKey = "ee".repeat(32),
                type = 2, // fast-clock repeater: lastAdvert in future, lastMod 50 min ago
                flags = 0,
                outPathLen = 0xff,
                outPath = "",
                name = "FastClockRelay",
                lastAdvert = now + 7_200L,
                lat = 0.0,
                lon = 0.0,
                lastMod = now - 3_000L
            )
        )
        val logins = mapOf(
            "cc".repeat(32) to LoginRecord(ok = true, role = 1, atMs = now * 1000L)
        )

        val res7 = DomainHelpers.filterAndSortNodes(
            contacts = contacts,
            logins = logins,
            filter = "all",
            sort = "heard",
            favouritesFirst = true,
            query = "",
            silentDays = 7,
            nowSecs = now,
            selfLat = 55.0,
            selfLon = 73.3
        )
        assertEquals(4, res7.contacts.size)
        assertEquals(1, res7.hiddenSilent)
        // RelayA (fav, 1m) -> MyRepeater (5m) -> FastClockRelay (clamped to 50m) -> OldPerson (40d)
        assertEquals(
            listOf("RelayA", "MyRepeater", "FastClockRelay", "OldPerson"),
            res7.contacts.map { it.name }
        )

        val yours = DomainHelpers.filterAndSortNodes(
            contacts = contacts,
            logins = logins,
            filter = "yours",
            sort = "heard",
            favouritesFirst = true,
            query = "",
            silentDays = null,
            nowSecs = now
        )
        assertEquals(listOf("MyRepeater"), yours.contacts.map { it.name })
    }

    @Test
    fun communityCoverageParsesLiveTupleFormatAndPicksLevel() {
        val liveJson = """
            {
              "samples": 7,
              "days": 30,
              "levels": [
                {
                  "cellM": 2000,
                  "cells": [
                    {
                      "lat": 55.0,
                      "lon": 73.3,
                      "n": 5,
                      "ok": 4,
                      "snr": 6.5,
                      "best": 8.0,
                      "tone": "good",
                      "nodes": [["aa11", "NodeA", 4, 6.5]],
                      "senders": [["bb22", "SenderB", 5]]
                    }
                  ]
                },
                {
                  "cellM": 500,
                  "cells": [
                    {
                      "lat": 55.0,
                      "lon": 73.3,
                      "n": 2,
                      "ok": 0,
                      "tone": "none"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val cov = CommunityCoverageStore.parseCoverage(liveJson)
        assertNotNull(cov)
        assertEquals(2, cov!!.levels.size)
        // Sorted ascending by cellM
        assertEquals(500, cov.levels[0].cellM)
        assertEquals(2000, cov.levels[1].cellM)
        assertEquals(CoverageTone.NONE, cov.levels[0].cells[0].tone)
        assertEquals(CoverageTone.GOOD, cov.levels[1].cells[0].tone)
        assertEquals("NodeA", cov.levels[1].cells[0].nodes[0].name)
        assertEquals("SenderB", cov.levels[1].cells[0].senders[0].name)

        val pickedHighZoom = CommunityCoverageStore.pickLevel(cov, mapZoom = 14.0, lat = 55.0)
        val pickedLowZoom = CommunityCoverageStore.pickLevel(cov, mapZoom = 7.0, lat = 55.0)
        assertEquals(500, pickedHighZoom!!.cellM)
        assertEquals(2000, pickedLowZoom!!.cellM)

        val hex = CommunityCoverageStore.hexVertices(55.0, 73.3, 500)
        assertEquals(6, hex.size)
    }

    @Test
    fun cliMasksSensitiveCommandsAndSupportsMcrsCapabilities() {
        val maskedAdmin = CliCatalog.maskSensitive("password supersecret")
        assertTrue("Admin password must be masked: $maskedAdmin", !maskedAdmin.contains("supersecret"))
        val maskedGuest = CliCatalog.maskSensitive("set guest.password guestpass")
        assertTrue("Guest password must be masked: $maskedGuest", !maskedGuest.contains("guestpass"))
        val maskedRo = CliCatalog.maskSensitive("set ro.password readonlypw")
        assertTrue("RO password must be masked: $maskedRo", !maskedRo.contains("readonlypw"))
        val maskedWifi = CliCatalog.maskSensitive("set wifi.pwd wifipass")
        assertTrue("Wi-Fi password must be masked: $maskedWifi", !maskedWifi.contains("wifipass"))
        val maskedPin = CliCatalog.maskSensitive("set pin 654321")
        assertTrue("PIN must be masked: $maskedPin", !maskedPin.contains("654321"))
        assertEquals("get radio", CliCatalog.maskSensitive("get radio"))

        assertTrue(CliCatalog.isDangerous("spooler format"))
        assertTrue(CliCatalog.isDangerous("spooler clear"))
        assertTrue(CliCatalog.isDangerous("room.clear"))
        assertTrue(CliCatalog.isDangerous("set ro.password secret"))
        assertFalse(CliCatalog.isDangerous("spooler stats"))

        val mcrs = McrsInfo(version = 1, caps = 1L shl 16)
        val rsCommands = CliCatalog.commandsFor(CliTarget.RADIO, isRs = true, mcrs = mcrs)
        assertTrue(rsCommands.isNotEmpty())

        // MCEP v4 features must survive Kotlin -> Rust UniFFI JSON serialization.
        val spoolerMcrs = McrsInfo(
            version = 4,
            board = 1,
            role = 1,
            counter = 410,
            caps = (1L shl 4) or (1L shl 6),
            productVersion = "ommesh-fw 0.14.0",
            features = listOf(McepFeature(id = McepFeatures.SPOOLER, version = 2))
        )
        val nodeCmds = CliCatalog.commandsFor(CliTarget.NODE, isRs = true, mcrs = spoolerMcrs).map { it.text }
        assertTrue("Expected spooler stats via MCEP v4 features", nodeCmds.contains("spooler stats"))
        assertTrue("Expected mcep command on MCEP v4", nodeCmds.contains("mcep"))
        assertTrue("Expected batt.cutoff via ADC cap", nodeCmds.contains("get batt.cutoff"))

        val alertsMcrs = McrsInfo(
            version = 4,
            board = 1,
            role = 2,
            counter = 410,
            caps = 1L shl 0,
            productVersion = "ommesh-fw 0.14.0",
            features = listOf(McepFeature(id = McepFeatures.ALERTS, version = 1))
        )
        val radioCmds = CliCatalog.commandsFor(CliTarget.RADIO, isRs = true, mcrs = alertsMcrs).map { it.text }
        assertTrue("Expected alert command via FEAT_ALERTS", radioCmds.contains("alert"))
        assertFalse("alert.tone requires FEAT_ALERT_PIEZO", radioCmds.contains("set alert.tone "))
    }

    @Test
    fun chunkedMessageListRemoveByIdPreservesOrderAndImmutability() {
        fun m(id: String) = MessageRecord(
            id = id,
            conversation = "ch:0",
            direction = MessageDirection.IN,
            text = id,
            senderName = "A",
            timestamp = 1L,
            receivedAt = 1L,
            snr = null,
            hops = null,
            status = MessageStatus.DELIVERED,
            ackTag = null,
            roundTripMs = null,
            error = null
        )

        val base = ChunkedMessageList.fromList(listOf(m("1"), m("2"), m("3")))
        val after = base.removeById("2")
        assertEquals(listOf("1", "2", "3"), base.map { it.id })
        assertEquals(listOf("1", "3"), after.map { it.id })
        assertEquals(ChunkedMessageList.EMPTY.size, ChunkedMessageList.fromList(listOf(m("x"))).removeById("x").size)
    }

    @Test
    fun regionHelpersAndSnapshotParsingMatchWebSpec() {
        // Canonical Rust region_name validation via UniFFI
        assertEquals("msk", DomainHelpers.regionName("  #MSK "))
        assertEquals("msk-sao", DomainHelpers.regionName("msk-sao"))
        assertEquals("a".repeat(30), DomainHelpers.regionName("a".repeat(30)))
        assertNull(DomainHelpers.regionName("a".repeat(31)))
        assertNull(DomainHelpers.regionName("ru mow"))
        assertNull(DomainHelpers.regionName("bad_name"))
        assertNull(DomainHelpers.regionName("москва"))
        assertNull(DomainHelpers.regionName(""))

        // Firmware protocol version gating matches `regionSupport` in packages/meshcore/src/session.ts
        fun dev(ver: Int) = DeviceInfo(
            firmwareVerCode = ver,
            maxContacts = 100,
            maxChannels = 8,
            buildDate = "",
            manufacturer = "",
            firmwareVersion = ""
        )
        val v7 = DomainHelpers.regionSupport(dev(7))
        assertFalse(v7.channel)
        assertFalse(v7.radio)
        val v8 = DomainHelpers.regionSupport(dev(8))
        assertTrue(v8.channel)
        assertFalse(v8.radio)
        val v11 = DomainHelpers.regionSupport(dev(11))
        assertTrue(v11.channel)
        assertTrue(v11.radio)
        assertFalse(v11.unscoped)
        val v12 = DomainHelpers.regionSupport(dev(12))
        assertTrue(v12.unscoped)
        assertFalse(v12.strangers)
        val v13 = DomainHelpers.regionSupport(dev(13))
        assertTrue(v13.strangers)

        // Exact Russian labels matching `RegionSheet.tsx`
        assertEquals("Нет", DomainHelpers.regionLabelRu(null, null, channel = false))
        assertEquals("omsk", DomainHelpers.regionLabelRu("omsk", null, channel = false))
        assertEquals("Нет", DomainHelpers.regionLabelRu(null, null, channel = true))
        assertEquals("Как у радио (omsk)", DomainHelpers.regionLabelRu(null, "omsk", channel = true))
        assertEquals("Без региона", DomainHelpers.regionLabelRu(DomainHelpers.REGION_UNSCOPED, "omsk", channel = true))
        assertEquals("omsk-south", DomainHelpers.regionLabelRu("omsk-south", "omsk", channel = true))

        // SessionSnapshot parses floodRegion, floodRegionLoaded, channelRegions, and regionSurvey
        val metaJson = """
            {
              "status": "ready",
              "floodRegion": "omsk",
              "floodRegionLoaded": true,
              "channelRegions": {
                "8b8b8b8b8b8b8b8b8b8b8b8b8b8b8b8b": "omsk-south",
                "42424242424242424242424242424242": "*"
              },
              "regionSurvey": {
                "phase": "done",
                "done": 2,
                "total": 2,
                "asked": 2,
                "answered": 2,
                "regions": [
                  { "name": "omsk", "repeaters": 2 },
                  { "name": "*", "repeaters": 1 }
                ]
              }
            }
        """.trimIndent()
        val snap = SessionSnapshot.fromMetaJson(metaJson)
        assertEquals("omsk", snap.floodRegion)
        assertTrue(snap.floodRegionLoaded)
        assertEquals("omsk-south", snap.channelRegions["8b".repeat(16)])
        assertEquals("*", snap.channelRegions["42".repeat(16)])
        val survey = snap.regionSurvey!!
        assertEquals("done", survey.phase)
        assertEquals(2, survey.asked)
        assertEquals(2, survey.answered)
        assertEquals(2, survey.regions.size)
        assertEquals("omsk", survey.regions[0].name)
        assertEquals(2, survey.regions[0].repeaters)
    }

    @Test
    fun tidyPlanRunsInRustAndNeverRemovesHeardSlowClockRepeaters() {
        val nowSec = 1_750_000_000L
        val nowMs = nowSec * 1000L
        val daySec = 86_400L

        val slowClockRepeater = ContactRecord(
            publicKey = "11".repeat(32),
            type = 2,
            flags = 0,
            outPathLen = 1,
            outPath = "aa",
            name = "PereletaKrupskoy",
            lastAdvert = nowSec - 700 * daySec, // reset/slow remote RTC
            lat = 55.0,
            lon = 73.0,
            lastMod = nowSec - 300L // local radio stored advert 5 min ago
        )
        val droppedAdvertRepeater = ContactRecord(
            publicKey = "22".repeat(32),
            type = 2,
            flags = 0,
            outPathLen = 1,
            outPath = "bb",
            name = "RebootedRpt",
            lastAdvert = nowSec - 40 * daySec,
            lat = 55.0,
            lon = 73.0,
            lastMod = nowSec - 40 * daySec,
            lastHeardAt = nowMs - 3_600_000L // heard via LogRxData / reply 1h ago
        )
        val fastClockStale = ContactRecord(
            publicKey = "33".repeat(32),
            type = 2,
            flags = 0,
            outPathLen = 255,
            outPath = "",
            name = "FastClockOld",
            lastAdvert = nowSec + daySec, // fast remote clock
            lat = 0.0,
            lon = 0.0,
            lastMod = nowSec - 50 * daySec // actually 50 days old
        )
        val favStale = ContactRecord(
            publicKey = "44".repeat(32),
            type = 2,
            flags = 1,
            outPathLen = 255,
            outPath = "",
            name = "FavOld",
            lastAdvert = nowSec - 60 * daySec,
            lat = 0.0,
            lon = 0.0,
            lastMod = nowSec - 60 * daySec
        )

        val snap = SessionSnapshot(
            contacts = listOf(slowClockRepeater, droppedAdvertRepeater, fastClockStale, favStale)
        )
        val plan = dev.cm4ker.meshnet.app.session.TidyRuleManager.computePlan(
            snapshot = snap,
            savedPasswordKeys = emptySet(),
            days = 30,
            nowMs = nowMs
        )
        assertEquals(listOf("FastClockOld"), plan.remove.map { it.name })
        assertEquals(listOf("FavOld"), plan.kept.map { it.contact.name })
        assertEquals(nowMs - 300_000L, slowClockRepeater.lastWordMs(nowMs))
        assertEquals(nowMs - 3_600_000L, droppedAdvertRepeater.lastWordMs(nowMs))
        assertEquals(nowMs - 3_600_000L, droppedAdvertRepeater.heardAtMs)

        // Pure-Kotlin cached ContactRecord.heardAtMs must match Rust domain_contact_heard_at_ms identically.
        val edgeCases = listOf(
            slowClockRepeater,
            droppedAdvertRepeater,
            fastClockStale,
            favStale,
            ContactRecord(
                publicKey = "55".repeat(32), type = 1, flags = 0, outPathLen = 255, outPath = "",
                name = "NoMod", lastAdvert = 1_700_000_000L, lat = 0.0, lon = 0.0, lastMod = 0L, lastHeardAt = null
            ),
            ContactRecord(
                publicKey = "66".repeat(32), type = 1, flags = 0, outPathLen = 255, outPath = "",
                name = "NegativeHeard", lastAdvert = 0L, lat = 0.0, lon = 0.0, lastMod = 0L, lastHeardAt = -5_000L
            ),
            ContactRecord(
                publicKey = "77".repeat(32), type = 2, flags = 0, outPathLen = 255, outPath = "",
                name = "MaxUint32", lastAdvert = UInt.MAX_VALUE.toLong() + 100L, lat = 0.0, lon = 0.0,
                lastMod = UInt.MAX_VALUE.toLong(), lastHeardAt = null
            )
        )
        for (ct in edgeCases) {
            assertEquals("heardAtMs mismatch for ${ct.name}", DomainHelpers.contactHeardAtMs(ct), ct.heardAtMs)
        }

        // Silent-node hiding in Rust also honours lastHeardAt.
        val filtered = DomainHelpers.filterAndSortNodes(
            contacts = listOf(slowClockRepeater, droppedAdvertRepeater, fastClockStale),
            logins = emptyMap(),
            filter = "all",
            sort = "heard",
            favouritesFirst = false,
            query = "",
            silentDays = 30,
            nowSecs = nowSec
        )
        assertEquals(1, filtered.hiddenSilent)
        assertEquals(listOf("RebootedRpt", "PereletaKrupskoy"), filtered.contacts.map { it.name })
    }
}
