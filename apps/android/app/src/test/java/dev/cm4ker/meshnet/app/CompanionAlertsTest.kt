package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.AlertProfile
import dev.cm4ker.meshnet.app.model.CompanionAlerts
import dev.cm4ker.meshnet.app.model.CompanionWiringGuide
import dev.cm4ker.meshnet.app.model.McrsInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import org.junit.Assert.*
import org.junit.Test

class CompanionAlertsTest {
    @Test fun decodeFreshSessionAndEncodeSameDraft() {
        val s = SessionSnapshot.fromMetaJson("""{"status":"ready","alerts":{"link":123,"schema":1,"discovery":"supported","phase":"temporary","report":{"outputs":5,"durable":false,"profile":[1,2,2,100,5,164,1]}}}""")
        val a = s.companionAlerts
        assertEquals(123L,a.link); assertEquals(5,a.outputs); assertFalse(a.durable)
        val p = checkNotNull(a.profile)
        assertEquals(1380,p.start); assertEquals(420,p.end)
        assertArrayEquals(byteArrayOf(1,2,2,100,5,164.toByte(),1),p.bytes())
        assertNull(CompanionAlerts.parse(null).profile)
        assertEquals(0L,SessionSnapshot.fromMetaJson("""{"status":"ready"}""").companionAlerts.link)
    }
    @Test fun externalLedIsOfferedOnlyByNegotiatedSchemaAndOutput() {
        fun sample(schema: Int, caps: Int, led: Int): CompanionAlerts =
            SessionSnapshot.fromMetaJson("""{"status":"ready","alerts":{"link":123,"schema":$schema,"discovery":"supported","phase":"loaded","report":{"outputs":$caps,"durable":true,"profile":[$led,0,0,255,255,255,255]}}}""").companionAlerts
        assertEquals(listOf(0, 1), sample(1, 7, 0).ledOptions)
        assertEquals(listOf(0, 1), sample(1, 15, 0).ledOptions)
        assertEquals(listOf(0, 1), sample(2, 7, 0).ledOptions)
        assertEquals(listOf(0, 2), sample(2, 8, 2).ledOptions)
        val t096 = sample(2, 15, 2)
        assertEquals(listOf(0, 1, 2), t096.ledOptions)
        assertArrayEquals(byteArrayOf(2,0,0,-1,-1,-1,-1), t096.profile!!.bytes())
        assertEquals(listOf(0), sample(0, 15, 0).ledOptions)
    }
    @Test fun tinyNameRequiresFreshT096WithExplicitToneCapability() {
        val info = McrsInfo(version = 3, board = 9, role = 2, caps = 0x1c0000L)
        val a = CompanionAlerts(link = 1, discovery = "supported", schema = 2, outputs = 15,
            profile = AlertProfile(0,0,0,65535,65535))
        assertTrue(a.supportsTiny(info))
        for (c in listOf(0x0c0000L, 0x140000L, 0x180000L, 0x100000L, 0L))
            assertFalse(a.supportsTiny(info.copy(caps = c)))
        assertFalse(a.supportsTiny(info.copy(board = 7)))
        assertFalse(a.supportsTiny(info.copy(role = 1)))
        assertFalse(a.copy(link = 0).supportsTiny(info))
        assertFalse(a.copy(discovery = "probing").supportsTiny(info))
        assertFalse(a.copy(schema = 1).supportsTiny(info))
        assertFalse(a.copy(outputs = 9).supportsTiny(info))
        assertFalse(a.copy(profile = null).supportsTiny(info))
        assertFalse(a.supportsTiny(null))
    }
    @Test fun approvedWiringDiagramsRequireLiveBoardAndExactOutputs() {
        val t096 = McrsInfo(version = 3, board = 9, role = 2, caps = 0x1c0000L)
        val a = CompanionAlerts(link = 1, discovery = "supported", schema = 2, outputs = 15,
            profile = AlertProfile(0,0,0,65535,65535))
        val guide = checkNotNull(CompanionWiringGuide.forLiveRadio(a, t096))
        assertEquals(CompanionWiringGuide.HELTEC_T096, guide)
        assertEquals(listOf(1, 2), guide.availableModes(a))
        assertEquals(listOf(1), guide.availableModes(a.copy(outputs = 11)))
        assertEquals(listOf(2), guide.availableModes(a.copy(outputs = 13)))
        assertNull(CompanionWiringGuide.forLiveRadio(a, t096.copy(board = 7))) // Not an alias for T114.
        assertNull(CompanionWiringGuide.forLiveRadio(a, t096.copy(board = 255)))
        assertNull(CompanionWiringGuide.forLiveRadio(a, t096.copy(role = 1)))
        assertNull(CompanionWiringGuide.forLiveRadio(a, null))
        assertNull(CompanionWiringGuide.forLiveRadio(a.copy(link = 0), t096))
        assertNull(CompanionWiringGuide.forLiveRadio(a.copy(outputs = 7), t096))
        assertNull(CompanionWiringGuide.forLiveRadio(a.copy(outputs = 9), t096))
    }

    @Test fun d320WiringCoversTenBoardsWithoutInventingOutputs() {
        val info = McrsInfo(version = 3, role = 2, caps = 0x11c0000L)
        val a = CompanionAlerts(link = 1, discovery = "supported", schema = 2, outputs = 15,
            profile = AlertProfile(0,0,0,65535,65535))
        for (board in 1..10) {
            val alerts = when (board) {
                6 -> a.copy(schema = 1, outputs = 1)
                10 -> a.copy(schema = 1, outputs = 7)
                else -> a
            }
            val live = when (board) {
                6 -> info.copy(board = board, caps = 1L shl 18)
                10 -> info.copy(board = board, caps = info.caps and (1L shl 19).inv())
                else -> info.copy(board = board)
            }
            val guide = checkNotNull(CompanionWiringGuide.forLiveRadio(alerts, live))
            assertEquals(board, guide.mcrsBoardId)
            assertEquals(board !in setOf(6, 10), guide.hasExternalLed(alerts))
            assertEquals(if (board == 6) emptyList<Int>() else listOf(1, 2), guide.availableModes(alerts))
            assertTrue(guide.hasOnboardLed(alerts))
            assertEquals(board == 9, guide.usesApprovedArtwork(alerts))
            assertNull(CompanionWiringGuide.forLiveRadio(alerts.copy(phase = "unverified"), live))
        }
        val t114 = checkNotNull(CompanionWiringGuide.forLiveRadio(a, info.copy(board = 7)))
        assertEquals("P2-10 · D31", t114.piezoA)
        assertEquals("P2-11 · D29", t114.piezoB)
        assertEquals("P2-12 · D30", t114.externalLed)
        assertFalse(t114.hasExternalLed(a.copy(outputs = 7)))
        assertEquals(listOf(1), t114.availableModes(a.copy(outputs = 3)))
        assertNull(CompanionWiringGuide.forLiveRadio(a, info.copy(board = 7, caps = 0x1c0000L)))
        assertNull(CompanionWiringGuide.forLiveRadio(a, info.copy(board = 6)))
        assertNull(CompanionWiringGuide.forLiveRadio(a, info.copy(board = 255)))
    }

    @Test fun localClockUsesStrictHoursAndMinutes() {
        assertEquals(0,AlertProfile.parseTime("00:00")); assertEquals(1439,AlertProfile.parseTime("23:59"))
        for (s in listOf("24:00","23:60","99:99","x:12","1:3","12:00AM"," 15:00","-1:05"))
            assertNull(AlertProfile.parseTime(s))
        assertEquals("07:05",AlertProfile.time(425))
    }
}
