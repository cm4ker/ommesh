package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.ui.components.NewYearController
import dev.cm4ker.meshnet.app.ui.components.NewYearSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class NewYearScheduleTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun utcMs(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 0,
        minute: Int = 0,
        second: Int = 0,
        ms: Int = 0
    ): Long = Calendar.getInstance(utc).apply {
        clear()
        set(year, month, day, hour, minute, second)
        set(Calendar.MILLISECOND, ms)
    }.timeInMillis

    @Test
    fun holidaySeasonCoversDec20ThroughJan10() {
        assertFalse(NewYearSchedule.isHolidaySeason(utcMs(2026, Calendar.DECEMBER, 19, 23, 59, 59), utc))
        assertTrue(NewYearSchedule.isHolidaySeason(utcMs(2026, Calendar.DECEMBER, 20, 0, 0, 0), utc))
        assertTrue(NewYearSchedule.isHolidaySeason(utcMs(2026, Calendar.DECEMBER, 25, 12, 0, 0), utc))
        assertTrue(NewYearSchedule.isHolidaySeason(utcMs(2026, Calendar.DECEMBER, 31, 23, 59, 59), utc))
        assertTrue(NewYearSchedule.isHolidaySeason(utcMs(2027, Calendar.JANUARY, 1, 0, 0, 0), utc))
        assertTrue(NewYearSchedule.isHolidaySeason(utcMs(2027, Calendar.JANUARY, 10, 23, 59, 59), utc))
        assertFalse(NewYearSchedule.isHolidaySeason(utcMs(2027, Calendar.JANUARY, 11, 0, 0, 0), utc))
        assertFalse(NewYearSchedule.isHolidaySeason(utcMs(2026, Calendar.JULY, 15, 12, 0, 0), utc))
    }

    @Test
    fun midnightWindowMatchesOnly00_00OnJan1() {
        assertFalse(NewYearSchedule.isNewYearMidnightMinute(utcMs(2026, Calendar.DECEMBER, 31, 23, 59, 59, 999), utc))
        assertTrue(NewYearSchedule.isNewYearMidnightMinute(utcMs(2027, Calendar.JANUARY, 1, 0, 0, 0, 0), utc))
        assertTrue(NewYearSchedule.isNewYearMidnightMinute(utcMs(2027, Calendar.JANUARY, 1, 0, 0, 59, 999), utc))
        assertFalse(NewYearSchedule.isNewYearMidnightMinute(utcMs(2027, Calendar.JANUARY, 1, 0, 1, 0, 0), utc))
        assertFalse(NewYearSchedule.isNewYearMidnightMinute(utcMs(2027, Calendar.JANUARY, 1, 10, 0, 0, 0), utc))
        assertFalse(NewYearSchedule.isNewYearMidnightMinute(utcMs(2027, Calendar.JANUARY, 2, 0, 0, 0, 0), utc))
    }

    @Test
    fun msUntilNextCelebrationFiresOnceAtMidnightAndSkipsLaterOnJan1() {
        val oneSecBefore = utcMs(2026, Calendar.DECEMBER, 31, 23, 59, 59, 0)
        assertEquals(1_000L, NewYearSchedule.msUntilNextCelebration(oneSecBefore, 2026, utc))

        val exactMidnight = utcMs(2027, Calendar.JANUARY, 1, 0, 0, 0, 0)
        assertEquals(0L, NewYearSchedule.msUntilNextCelebration(exactMidnight, 2026, utc))
        assertEquals(
            0L,
            NewYearSchedule.msUntilNextCelebration(utcMs(2027, Calendar.JANUARY, 1, 0, 0, 42, 0), 2026, utc)
        )

        val nextYearMidnight = utcMs(2028, Calendar.JANUARY, 1, 0, 0, 0, 0)
        assertEquals(
            nextYearMidnight - exactMidnight,
            NewYearSchedule.msUntilNextCelebration(exactMidnight, 2027, utc)
        )

        val fivePast = utcMs(2027, Calendar.JANUARY, 1, 0, 5, 0, 0)
        assertEquals(
            nextYearMidnight - fivePast,
            NewYearSchedule.msUntilNextCelebration(fivePast, 2026, utc)
        )
    }

    @Test
    fun timerChunkTightensBeforeMidnight() {
        assertEquals(0L, NewYearSchedule.nextTimerDelayMs(0L))
        assertEquals(3_500L, NewYearSchedule.nextTimerDelayMs(3_500L))
        assertEquals(58_000L, NewYearSchedule.nextTimerDelayMs(60_000L))
        assertEquals(NewYearSchedule.MAX_TIMER_CHUNK_MS, NewYearSchedule.nextTimerDelayMs(10L * 86_400_000L))
    }

    @Test
    fun previewYearTargetsUpcomingYearInNovDec() {
        assertEquals(2027, NewYearSchedule.previewYearFor(utcMs(2026, Calendar.DECEMBER, 25), utc))
        assertEquals(2027, NewYearSchedule.previewYearFor(utcMs(2026, Calendar.NOVEMBER, 1), utc))
        assertEquals(2027, NewYearSchedule.previewYearFor(utcMs(2027, Calendar.JANUARY, 1), utc))
        assertEquals(2027, NewYearSchedule.previewYearFor(utcMs(2027, Calendar.JUNE, 15), utc))
    }

    @Test
    fun controllerPreviewAndDismissFlow() {
        NewYearController.dismiss()
        assertNull(NewYearController.state.value.active)
        NewYearController.previewFireworks(2027)
        val active = NewYearController.state.value.active
        assertNotNull(active)
        assertEquals(2027, active!!.year)
        assertTrue(active.preview)
        NewYearController.dismiss()
        assertNull(NewYearController.state.value.active)
    }

    @Test
    fun holidaySnowDefaultsToOff() {
        assertFalse(OmmeshAppPrefs().holidaySnow)
    }
}
