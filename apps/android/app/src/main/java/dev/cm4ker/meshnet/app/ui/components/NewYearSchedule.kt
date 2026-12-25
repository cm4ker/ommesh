package dev.cm4ker.meshnet.app.ui.components

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure New Year celebration schedule and seasonal snow window logic,
 * matching `apps/web/src/lib/newYear.ts` 1-to-1.
 */
object NewYearSchedule {
    /** Cap each coroutine delay hop to one hour to handle clock jumps and Doze wakeups cleanly. */
    const val MAX_TIMER_CHUNK_MS: Long = 60L * 60_000L

    /** Local calendar date falls in December 20 through January 10 inclusive. */
    fun isHolidaySeason(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val month = cal.get(Calendar.MONTH)
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return (month == Calendar.DECEMBER && day >= 20) ||
            (month == Calendar.JANUARY && day <= 10)
    }

    /** Local clock is right at 00:00 on January 1 (`00:00:00.000` .. `00:00:59.999`). */
    fun isNewYearMidnightMinute(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        return cal.get(Calendar.MONTH) == Calendar.JANUARY &&
            cal.get(Calendar.DAY_OF_MONTH) == 1 &&
            cal.get(Calendar.HOUR_OF_DAY) == 0 &&
            cal.get(Calendar.MINUTE) == 0
    }

    /** Local calendar year for [nowMs]. */
    fun yearAt(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }.get(Calendar.YEAR)

    /**
     * Milliseconds until the next automatic 00:00 January 1 celebration should fire.
     * Returns `0L` if [nowMs] is already inside the 00:00 minute of January 1 and
     * that year has not been celebrated yet.
     */
    fun msUntilNextCelebration(
        nowMs: Long,
        celebratedYear: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val year = cal.get(Calendar.YEAR)
        if (isNewYearMidnightMinute(nowMs, timeZone) && celebratedYear < year) return 0L
        val next = Calendar.getInstance(timeZone).apply {
            clear()
            set(year + 1, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return (next.timeInMillis - nowMs).coerceAtLeast(0L)
    }

    /**
     * Next delay chunk before re-checking the clock.
     * Wakes two seconds early in the final five minutes so timer drift never misses 00:00:00.
     */
    fun nextTimerDelayMs(remainingMs: Long): Long = when {
        remainingMs <= 0L -> 0L
        remainingMs <= 10_000L -> remainingMs
        remainingMs <= 5L * 60_000L -> maxOf(1_000L, remainingMs - 2_000L)
        else -> minOf(remainingMs, MAX_TIMER_CHUNK_MS)
    }

    /**
     * Year displayed during a manual preview: November and December preview the
     * upcoming year (e.g. Dec 25, 2026 -> 2027); earlier months show the current year.
     */
    fun previewYearFor(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val month = cal.get(Calendar.MONTH)
        val year = cal.get(Calendar.YEAR)
        return if (month >= Calendar.NOVEMBER) year + 1 else year
    }
}

data class ActiveNewYearCelebration(
    val year: Int,
    val preview: Boolean,
    val id: Int
)

data class NewYearUiState(
    val active: ActiveNewYearCelebration? = null,
    val forceSnow: Boolean = false
)

/** Process-scoped reactive trigger for New Year fireworks and forced snow preview. */
object NewYearController {
    private var nextId = 0
    private val _state = MutableStateFlow(NewYearUiState())
    val state: StateFlow<NewYearUiState> = _state.asStateFlow()

    fun previewFireworks(year: Int = NewYearSchedule.previewYearFor()) {
        val id = ++nextId
        _state.update { it.copy(active = ActiveNewYearCelebration(year = year, preview = true, id = id)) }
    }

    fun triggerMidnight(year: Int) {
        val id = ++nextId
        _state.update { it.copy(active = ActiveNewYearCelebration(year = year, preview = false, id = id)) }
    }

    fun dismiss() {
        _state.update { if (it.active == null) it else it.copy(active = null) }
    }

    fun setForceSnow(forced: Boolean) {
        _state.update { it.copy(forceSnow = forced) }
    }
}
