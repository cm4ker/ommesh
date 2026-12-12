package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.AlertProfile
import dev.cm4ker.meshnet.app.model.CompanionAlerts
import dev.cm4ker.meshnet.app.model.CompanionWiringGuide
import dev.cm4ker.meshnet.app.model.McepFeature
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.McrsInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import org.junit.Assert.*
import org.junit.Test

class CompanionAlertsTest {
    private fun fullAlertFeatures(): List<McepFeature> = listOf(
        McepFeature(McepFeatures.ALERTS, 1),
        McepFeature(McepFeatures.ALERT_PIEZO, 1),
        McepFeature(McepFeatures.ALERT_EXT_LED, 1),
        McepFeature(McepFeatures.ALERT_FOCUS, 1),
        McepFeature(McepFeatures.ALERT_REMINDER, 1)
    )

    @Test fun decodeFreshSessionAndEncodeSameDraft() {
        val s = SessionSnapshot.fromMetaJson(
            """{"status":"ready","mcrs":{"version":4,"board":1,"role":2,"counter":5,"caps":0,"productVersion":"ommesh-fw 1","features":[{"id":18,"version":1},{"id":19,"version":1}]},"alerts":{"link":123,"piezoSupported":true,"extLedSupported":false,"discovery":"supported","phase":"","report":{"outputs":5,"durable":false,"profile":[1,2,2,100,5,164,1]}}}"""
        )
        val a = s.companionAlerts
        assertEquals(123L, a.link)
        assertEquals(5, a.outputs)
        assertFalse(a.durable)
        assertTrue(a.piezoSupported)
        assertFalse(a.extLedSupported)
        assertTrue(s.mcrs!!.hasFeature(McepFeatures.ALERTS, 1))
        assertTrue(s.mcrs!!.hasFeature(McepFeatures.ALERT_PIEZO, 1))
        assertFalse(s.mcrs!!.hasFeature(McepFeatures.ALERT_EXT_LED, 1))
        val p = checkNotNull(a.profile)
        assertEquals(1380, p.start)
        assertEquals(420, p.end)
        assertArrayEquals(byteArrayOf(1, 2, 2, 100, 5, 164.toByte(), 1), p.bytes())
        assertNull(CompanionAlerts.parse(null).profile)
        assertEquals(0L, SessionSnapshot.fromMetaJson("""{"status":"ready"}""").companionAlerts.link)
    }

    @Test fun externalLedIsOfferedOnlyByNegotiatedFeatureAndOutput() {
        fun sample(ext: Boolean, outputs: Int, led: Int): CompanionAlerts =
            SessionSnapshot.fromMetaJson(
                """{"status":"ready","alerts":{"link":123,"extLedSupported":$ext,"discovery":"supported","phase":"","report":{"outputs":$outputs,"durable":true,"profile":[$led,0,0,255,255,255,255]}}}"""
            ).companionAlerts
        assertEquals(listOf(0, 1), sample(false, 7, 0).ledOptions)
        assertEquals(listOf(0, 1), sample(false, 15, 0).ledOptions)
        assertEquals(listOf(0, 1), sample(true, 7, 0).ledOptions)
        assertEquals(listOf(0, 2), sample(true, 8, 2).ledOptions)
        val full = sample(true, 15, 2)
        assertEquals(listOf(0, 1, 2), full.ledOptions)
        assertArrayEquals(byteArrayOf(2, 0, 0, -1, -1, -1, -1), full.profile!!.bytes())
        assertEquals(listOf(0), sample(false, 0, 0).ledOptions)
    }

    @Test fun tinyNameRequiresPiezoFeatureAndSoundOutputs() {
        val info = McrsInfo(version = 4, board = 1, role = 2, features = fullAlertFeatures())
        val a = CompanionAlerts(
            link = 1,
            discovery = "supported",
            piezoSupported = true,
            extLedSupported = true,
            outputs = 15,
            profile = AlertProfile(0, 0, 0, 65535, 65535)
        )
        assertTrue(a.supportsTiny(info))
        assertTrue(a.supportsTiny(info.copy(board = 9)))
        assertFalse(a.supportsTiny(info.copy(features = listOf(McepFeature(McepFeatures.ALERTS, 1)))))
        assertFalse(a.supportsTiny(info.copy(role = 1)))
        assertFalse(a.copy(link = 0).supportsTiny(info))
        assertFalse(a.copy(discovery = "probing").supportsTiny(info))
        assertFalse(a.copy(piezoSupported = false).supportsTiny(info))
        assertFalse(a.copy(outputs = 9).supportsTiny(info))
        assertFalse(a.copy(profile = null).supportsTiny(info))
        assertFalse(a.supportsTiny(null))
    }

    @Test fun wiringCoversAllTenBoardsViaMcepFeatures() {
        val baseInfo = McrsInfo(version = 4, role = 2, features = fullAlertFeatures())
        val baseAlerts = CompanionAlerts(
            link = 1,
            discovery = "supported",
            piezoSupported = true,
            extLedSupported = true,
            outputs = 15,
            profile = AlertProfile(0, 0, 0, 65535, 65535)
        )
        for (board in 1..10) {
            val alerts = when (board) {
                6 -> baseAlerts.copy(piezoSupported = false, extLedSupported = false, outputs = 1)
                10 -> baseAlerts.copy(extLedSupported = false, outputs = 7)
                else -> baseAlerts
            }
            val live = when (board) {
                6 -> baseInfo.copy(board = board, features = listOf(McepFeature(McepFeatures.ALERTS, 1)))
                10 -> baseInfo.copy(
                    board = board,
                    features = fullAlertFeatures().filterNot { it.id == McepFeatures.ALERT_EXT_LED }
                )
                else -> baseInfo.copy(board = board)
            }
            val guide = checkNotNull(CompanionWiringGuide.forLiveRadio(alerts, live))
            assertEquals(board, guide.mcrsBoardId)
            assertEquals(board !in setOf(6, 10), guide.hasExternalLed(alerts))
            assertEquals(if (board == 6) emptyList<Int>() else listOf(1, 2), guide.availableModes(alerts))
            assertTrue(guide.hasOnboardLed(alerts))
            assertEquals(board == 9, guide.usesApprovedArtwork(alerts))
            assertTrue(guide.guideUrl.startsWith("${CompanionWiringGuide.ALL_BOARDS_GUIDE_URL}#"))
            assertNull(CompanionWiringGuide.forLiveRadio(alerts.copy(phase = "unverified"), live))
        }
        val t114 = checkNotNull(CompanionWiringGuide.forLiveRadio(baseAlerts, baseInfo.copy(board = 7)))
        assertEquals("P2-10 · D31", t114.piezoA)
        assertEquals("P2-11 · D29", t114.piezoB)
        assertEquals("P2-12 · D30", t114.externalLed)
        assertFalse(t114.hasExternalLed(baseAlerts.copy(outputs = 7)))
        assertEquals(listOf(1), t114.availableModes(baseAlerts.copy(outputs = 3)))
        assertNull(CompanionWiringGuide.forLiveRadio(baseAlerts, baseInfo.copy(board = 255)))
        assertNull(CompanionWiringGuide.forLiveRadio(baseAlerts, baseInfo.copy(role = 1)))
        assertNull(CompanionWiringGuide.forLiveRadio(baseAlerts, null))
    }

    @Test fun localClockUsesStrictHoursAndMinutes() {
        assertEquals(0, AlertProfile.parseTime("00:00"))
        assertEquals(1439, AlertProfile.parseTime("23:59"))
        for (s in listOf("24:00", "23:60", "99:99", "x:12", "1:3", "12:00AM", " 15:00", "-1:05"))
            assertNull(AlertProfile.parseTime(s))
        assertEquals("07:05", AlertProfile.time(425))
    }
}
