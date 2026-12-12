package dev.cm4ker.meshnet.app.model

import org.json.JSONObject
import java.util.Locale

/** Ephemeral state of the current verified radio handshake (not an app preference). */
data class CompanionAlerts(
    val link: Long = 0,
    val discovery: String = "",
    val phase: String = "",
    val outputs: Int = 0,
    val durable: Boolean = false,
    val profile: AlertProfile? = null,
    val schema: Int = 0,
    val focusSupported: Boolean = false,
    val reminderSupported: Boolean = false,
    val reminderPhase: String = "",
    val reminder: CompanionReminder? = null
) {
    /** Only options that the current INFO + GET negotiated; never guess a GPIO from a board name. */
    val ledOptions: List<Int> get() = buildList {
        add(0)
        if (schema in 1..2 && outputs and 1 != 0) add(1)
        if (schema == 2 && outputs and 8 != 0) add(2)
    }
    /** A label for pattern 0 only, gated by the current connection's INFO + actual sound outputs. */
    fun supportsTiny(info: McrsInfo?): Boolean {
        val needed = (1L shl 18) or (1L shl 19) or (1L shl 20)
        return link != 0L && discovery == "supported" && schema == 2 && profile != null &&
            outputs and 6 != 0 && info != null && info.version >= 1 && info.board == 9 &&
            info.role == 2 && (info.caps and needed) == needed
    }
    companion object {
        fun parse(json: JSONObject?): CompanionAlerts {
            if (json == null) return CompanionAlerts()
            val r = json.optJSONObject("report")
            val p = r?.optJSONArray("profile")
            val profile = if (p != null && p.length() == 7) {
                val bytes = IntArray(7) { p.optInt(it, -1) }
                if (bytes.any { it !in 0..255 }) null
                else AlertProfile(bytes[0],bytes[1],bytes[2],bytes[3] or (bytes[4] shl 8),bytes[5] or (bytes[6] shl 8))
            } else null
            val reminderSupported = json.optBoolean("reminderSupported")
            val reminder = json.optJSONObject("reminderReport")?.takeIf { reminderSupported }?.let {
                val minutes = it.optInt("minutes", -1)
                if (minutes in 0..CompanionReminder.MAX_MINUTES)
                    CompanionReminder(minutes, it.optBoolean("durable"))
                else null
            }
            return CompanionAlerts(json.optLong("link"), json.optString("discovery"), json.optString("phase"),
                r?.optInt("outputs") ?: 0, r?.optBoolean("durable") ?: false, profile, json.optInt("schema"),
                json.optBoolean("focusSupported"), reminderSupported, json.optString("reminderPhase"), reminder)
        }
    }
}

data class CompanionReminder(val minutes: Int, val durable: Boolean) {
    companion object {
        const val DEFAULT_MINUTES = 15
        const val MAX_MINUTES = 1440
        const val READ_OP = 5
        const val SET_OP = 6

        fun encode(minutes: Int): ByteArray =
            byteArrayOf(minutes.toByte(), (minutes shr 8).toByte())

        fun parseInterval(value: String): Int? =
            value.takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }
                ?.toIntOrNull()?.takeIf { it in 1..MAX_MINUTES }
    }
}

data class AlertProfile(val led: Int, val tone: Int, val pattern: Int, val start: Int, val end: Int) {
    fun bytes() = byteArrayOf(led.toByte(), tone.toByte(), pattern.toByte(),
        start.toByte(), (start ushr 8).toByte(), end.toByte(), (end ushr 8).toByte())
    companion object {
        const val NO_QUIET = 65535
        fun parseTime(value: String): Int? {
            if (!Regex("""(?:[01][0-9]|2[0-3]):[0-5][0-9]""").matches(value)) return null
            return value.substring(0, 2).toInt() * 60 + value.substring(3).toInt()
        }
        fun time(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
    }
}
