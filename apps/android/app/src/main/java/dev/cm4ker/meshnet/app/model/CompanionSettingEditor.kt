package dev.cm4ker.meshnet.app.model

/** Editor state is scoped to the live connection, not to an individual reply or command phase. */
internal data class CompanionSettingEditor<T>(
    val link: Long,
    val baseline: T,
    val draft: T = baseline
) {
    fun withReport(currentLink: Long, report: T): CompanionSettingEditor<T> = when {
        currentLink != link -> CompanionSettingEditor(currentLink, report)
        report == baseline -> this
        // Update an untouched form to new readback. A deliberate edit (including one made after
        // Apply was queued) must survive whatever readback the command returns.
        draft == baseline -> copy(baseline = report, draft = report)
        else -> copy(baseline = report)
    }
}

internal data class AlertFormDraft(
    val led: Int,
    val tone: Int,
    val pattern: Int,
    val quiet: Boolean,
    val start: String,
    val end: String
) {
    fun asProfile(): AlertProfile? {
        val a = if (quiet) AlertProfile.parseTime(start) ?: return null else AlertProfile.NO_QUIET
        val b = if (quiet) AlertProfile.parseTime(end) ?: return null else AlertProfile.NO_QUIET
        return if (!quiet || a != b) AlertProfile(led, tone, pattern, a, b) else null
    }

    companion object {
        fun from(profile: AlertProfile): AlertFormDraft {
            val quiet = profile.start != AlertProfile.NO_QUIET
            return AlertFormDraft(
                led = profile.led, tone = profile.tone, pattern = profile.pattern, quiet = quiet,
                start = if (quiet) AlertProfile.time(profile.start) else "23:00",
                end = if (quiet) AlertProfile.time(profile.end) else "07:00"
            )
        }
    }
}

internal data class ReminderFormDraft(val repeat: Boolean, val interval: String) {
    fun asMinutes(): Int? = if (repeat) CompanionReminder.parseInterval(interval) else 0

    companion object {
        fun from(minutes: Int) = ReminderFormDraft(
            repeat = minutes != 0,
            interval = (minutes.takeIf { it > 0 } ?: CompanionReminder.DEFAULT_MINUTES).toString()
        )
    }
}


/** Local request envelope; the core validates and serializes the two radio commands. */
internal object CompanionSettingsAction {
    const val REFRESH = 7
    const val APPLY = 8

    fun encode(profile: AlertProfile?, minutes: Int?): ByteArray? {
        if (profile == null && minutes == null) return null
        if (minutes != null && minutes !in 0..CompanionReminder.MAX_MINUTES) return null
        val mask = (if (profile != null) 1 else 0) or (if (minutes != null) 2 else 0)
        return byteArrayOf(mask.toByte()) + (profile?.bytes() ?: byteArrayOf()) +
            (minutes?.let { CompanionReminder.encode(it) } ?: byteArrayOf())
    }
}
