package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.CompanionAlerts
import dev.cm4ker.meshnet.app.model.CompanionReminder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CompanionReminderTest {
    @Test fun onlyRadioReadbackProvidesConfirmedSettings() {
        fun read(capable: Boolean, minutes: Int, durable: Boolean) = CompanionAlerts.parse(
            JSONObject("""{"link":42,"reminderSupported":$capable,"reminderPhase":"loaded",
                "reminderReport":{"minutes":$minutes,"durable":$durable}}""")
        )
        assertFalse(CompanionAlerts.parse(JSONObject("""{"link":42}""")).reminderSupported)
        assertNull(read(false, 15, true).reminder)
        assertNull(read(true, -1, true).reminder)
        assertNull(read(true, 1441, true).reminder)
        assertEquals(CompanionReminder(15, false), read(true, 15, false).reminder)
        assertEquals(CompanionReminder(0, true), read(true, 0, true).reminder)
    }

    @Test fun exactIntervalCanBeEditedOrTurnedOff() {
        assertEquals(1, CompanionReminder.parseInterval("1"))
        assertEquals(15, CompanionReminder.parseInterval("15"))
        assertEquals(1440, CompanionReminder.parseInterval("1440"))
        for (invalid in listOf("", "0", "-1", "1441", "1.5", " 15", "00001"))
            assertNull(CompanionReminder.parseInterval(invalid))
        assertArrayEquals(byteArrayOf(0, 0), CompanionReminder.encode(0))
        assertArrayEquals(byteArrayOf(15, 0), CompanionReminder.encode(15))
        assertArrayEquals(byteArrayOf(160.toByte(), 5), CompanionReminder.encode(1440))
    }
}
