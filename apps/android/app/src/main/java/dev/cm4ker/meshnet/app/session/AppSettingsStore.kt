package dev.cm4ker.meshnet.app.session

import android.content.Context
import android.content.SharedPreferences
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.ui.theme.AllOmmeshThemes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class RememberedRadio(
    val address: String,
    val name: String,
    val detail: String? = null,
    val rssi: Int? = null,
    val radioKey: String? = null,
    val isRelay: Boolean = false
)

data class RememberedTcp(
    val id: String,
    val host: String,
    val port: Int,
    val name: String,
    val radioKey: String? = null
)

data class TcpAddress(
    val host: String,
    val port: Int
)

data class BlockedSender(
    val id: String,
    val name: String,
    val at: Long
)

data class PinEntry(
    val at: Long,
    val name: String? = null
)

/**
 * Canonical Android app preferences model matching Web settings stores (`sharedSettings.ts`,
 * `noticePrefs.ts`, `quiet.ts`, `chatBackground.ts`, `textSize.ts`, `units.ts`, `lookalikes.ts`,
 * `blocked.ts`, `known.ts`, `transports/tcp.ts`, `chatPins.ts`, `followPhone.ts`, `tidy.ts`).
 */
data class OmmeshAppPrefs(
    // Theme & Appearance
    val themeId: String = DEFAULT_THEME_ID,
    val followSystemTheme: Boolean = false,
    val textScaleIdx: Int = DEFAULT_TEXT_SCALE_IDX,
    val followSystemTextSize: Boolean = true,
    val largeEmoji: Boolean = true,
    val holidaySnow: Boolean = false,
    val chatBackground: String = DEFAULT_CHAT_BACKGROUND,
    val bgStrength: Int = DEFAULT_BG_STRENGTH,
    val bgScale: Int = DEFAULT_BG_SCALE,
    val chatBackgroundOverrides: Map<String, String> = emptyMap(),
    val unitPressure: String = UNIT_PRESSURE_HPA,
    val unitTemp: String = UNIT_TEMP_C,
    val language: String = OmmeshI18n.PREF_SYSTEM,

    // Messages & Blocked
    val lookalikesExact: Boolean = true,
    val lookalikesNear: Boolean = false,
    val lookalikesCursive: Boolean = false,
    val readCyrillic: Boolean = true,
    val previewMode: String = PREVIEW_AUTO,
    val openAtUnread: Boolean = true,
    val sendTries: Int = DEFAULT_SEND_TRIES,
    val globalBlockedSenders: Set<String> = emptySet(),
    val blockedSenderMeta: Map<String, BlockedSender> = emptyMap(),
    val chatSortOrder: String = "latest",
    val chatChannelsFirst: Boolean = false,
    val autoAddContacts: Boolean = true,
    val recentReactions: List<String> = emptyList(),

    // Notifications & Quiet Hours
    val notificationsEnabled: Boolean = true,
    val directEnabled: Boolean = true,
    val channelsLevel: String = LEVEL_ALL,
    val nodesLevel: String = NODE_LEVEL_PEOPLE,
    val appsEnabled: Boolean = true,
    val perAppNoticeLevel: Map<String, String> = emptyMap(),
    val perAppSound: Map<String, String> = emptyMap(),
    val notifyVibrate: Boolean = true,
    val soundDirect: String = SIGNAL_CHIRP,
    val soundChats: String = SIGNAL_CHIRP,
    val soundNodes: String = SIGNAL_CHIRP,
    val soundApps: String = SIGNAL_HOP,
    val perChatNoticeLevel: Map<String, String> = emptyMap(),
    val perChatSound: Map<String, String> = emptyMap(),
    /** `-1L` = forever, `0L` = off, `>0L` = epoch ms. */
    val quietManualUntil: Long = 0L,
    /** `"off"`, `"hour"`, `"morning"`, `"always"`. */
    val quietManualMode: String = QUIET_HAND_OFF,
    val quietNightEnabled: Boolean = false,
    val quietNightFromMin: Int = DEFAULT_QUIET_FROM_MIN,
    val quietNightToMin: Int = DEFAULT_QUIET_TO_MIN,
    /** `"all"`, `"weekdays"`, `"weekends"`. */
    val quietNightDays: String = QUIET_DAYS_ALL,
    /** Optional 0..6 (Sunday..Saturday) override when synced from Web with custom weekdays. */
    val quietNightCustomDays: Set<Int>? = null,
    /** Epoch ms until which an interrupted scheduled night stays awake (`awake` in `quiet.ts`). */
    val quietAwakeUntil: Long = 0L,
    val quietAllowFavourites: Boolean = true,
    val quietAllowMentions: Boolean = false,

    // Connection & Sync
    val autoConnect: Boolean = true,
    val shareRadioEnabled: Boolean = false,
    val sharedSettingsEnabled: Boolean = true,
    val rememberedBle: List<RememberedRadio> = emptyList(),
    val rememberedTcp: List<RememberedTcp> = emptyList(),

    // Per-radio & Misc state
    val pinnedByRadio: Map<String, Map<String, PinEntry>> = emptyMap(),
    val mutedChats: Set<String> = emptySet(),
    val muteUntil: Map<String, Long> = emptyMap(),
    val followPhoneByRadio: Set<String> = emptySet(),
    val tidyRuleDaysByRadio: Map<String, Int> = emptyMap(),
    val lastBackupAtByRadio: Map<String, Long> = emptyMap(),
    val seenNewsVersion: String? = null
) {
    companion object {
        const val DEFAULT_THEME_ID = "one-dark"
        const val DEFAULT_TEXT_SCALE_IDX = 1
        const val DEFAULT_CHAT_BACKGROUND = "none"
        const val DEFAULT_BG_STRENGTH = 50
        const val DEFAULT_BG_SCALE = 100
        const val DEFAULT_SEND_TRIES = 5
        const val SEND_TRIES_MIN = 1
        const val SEND_TRIES_MAX = 8
        const val DEFAULT_QUIET_FROM_MIN = 23 * 60
        const val DEFAULT_QUIET_TO_MIN = 7 * 60
        const val QUIET_FOREVER = Long.MAX_VALUE
        const val QUIET_MANUAL_FOREVER = -1L

        const val UNIT_PRESSURE_HPA = "hPa"
        const val UNIT_PRESSURE_MMHG = "mmHg"
        const val UNIT_TEMP_C = "C"
        const val UNIT_TEMP_F = "F"

        const val PREVIEW_OFF = "off"
        const val PREVIEW_TAP = "tap"
        const val PREVIEW_AUTO = "auto"

        const val LEVEL_ALL = "all"
        const val LEVEL_MENTIONS = "mentions"
        const val LEVEL_OFF = "off"

        const val NODE_LEVEL_PEOPLE = "people"
        const val NODE_LEVEL_ALL = "all"
        const val NODE_LEVEL_OFF = "off"

        const val APP_LEVEL_INHERIT = "inherit"
        const val APP_LEVEL_ALL = "all"
        const val APP_LEVEL_SILENT = "silent"
        const val APP_LEVEL_OFF = "off"

        const val SIGNAL_CHIRP = "chirp"
        const val SIGNAL_ROGER = "roger"
        const val SIGNAL_HOP = "hop"
        const val SIGNAL_SONAR = "sonar"
        const val SIGNAL_NONE = "none"

        const val QUIET_HAND_OFF = "off"
        const val QUIET_HAND_HOUR = "hour"
        const val QUIET_HAND_MORNING = "morning"
        const val QUIET_HAND_ALWAYS = "always"

        const val QUIET_DAYS_ALL = "all"
        const val QUIET_DAYS_WEEKDAYS = "weekdays"
        const val QUIET_DAYS_WEEKENDS = "weekends"

        const val HOUR_MS = 60L * 60_000L
        const val DAY_MS = 24L * HOUR_MS
        const val QUIET_AHEAD_MS = 14L * DAY_MS

        /** Exact 7 Web text scale steps (`apps/web/src/theme/textSize.ts`). */
        val TEXT_SCALE_STEPS: FloatArray = floatArrayOf(0.90f, 1.00f, 1.15f, 1.30f, 1.50f, 1.75f, 2.00f)

        /** Exact 9 Web chat backgrounds (`apps/web/src/lib/chatBackground.ts`). */
        val CHAT_BACKGROUNDS: List<String> = listOf(
            "none", "doodles", "planets", "botanical", "science", "blocks", "expedition", "damask", "confetti"
        )

        val VALID_SIGNALS: List<String> = listOf(
            SIGNAL_CHIRP, SIGNAL_ROGER, SIGNAL_HOP, SIGNAL_SONAR, SIGNAL_NONE
        )

        val VALID_TIDY_DAYS: Set<Int> = setOf(7, 14, 30, 60, 90)
    }

    fun textScale(): Float = TEXT_SCALE_STEPS[textScaleIdx.coerceIn(0, TEXT_SCALE_STEPS.lastIndex)]

    fun chatBackgroundOverrideFor(convId: String?, radioKey: String? = null): String? {
        if (convId.isNullOrBlank()) return null
        val scoped = AppSettingsStore.chatSlot(radioKey, convId)
        return chatBackgroundOverrides[scoped] ?: chatBackgroundOverrides[convId]
    }

    fun effectiveBackground(convId: String?, radioKey: String? = null): String =
        chatBackgroundOverrideFor(convId, radioKey) ?: chatBackground

    fun pinnedChats(radioKey: String): Set<String> {
        val map = pinnedByRadio[radioKey] ?: return setOf("ch:0")
        return map.keys
    }

    fun pinnedChatMap(radioKey: String): Map<String, PinEntry> {
        return pinnedByRadio[radioKey] ?: mapOf("ch:0" to PinEntry(at = 0L, name = "Public"))
    }

    fun followPhone(radioKey: String): Boolean =
        radioKey.isNotEmpty() && radioKey in followPhoneByRadio

    fun tidyRuleDays(radioKey: String): Int? =
        tidyRuleDaysByRadio[radioKey]?.takeIf { it > 0 }

    fun lastBackupAt(radioKey: String): Long? =
        lastBackupAtByRadio[radioKey]?.takeIf { it > 0L }

    fun muteUntilFor(convId: String, radioKey: String? = null): Long {
        val scoped = AppSettingsStore.chatSlot(radioKey, convId)
        return muteUntil[scoped] ?: muteUntil[convId] ?: 0L
    }

    fun chatNoticeLevelFor(convId: String, radioKey: String? = null): String? {
        val scoped = AppSettingsStore.chatSlot(radioKey, convId)
        return perChatNoticeLevel[scoped] ?: perChatNoticeLevel[convId]
    }

    fun chatSoundFor(convId: String, radioKey: String? = null): String? {
        val scoped = AppSettingsStore.chatSlot(radioKey, convId)
        return perChatSound[scoped] ?: perChatSound[convId]
    }

    fun perChatSoundsForRadio(radioKey: String?): Map<String, String> {
        val norm = radioKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in perChatSound) {
            val (owner, conv) = AppSettingsStore.stripChatSlot(k)
            if (owner == null) {
                out.putIfAbsent(conv, v)
            } else if (norm.isNotEmpty() && owner == norm) {
                out[conv] = v
            }
        }
        return out
    }

    fun isChatMutedAt(
        convId: String,
        nowMs: Long = System.currentTimeMillis(),
        radioKey: String? = null
    ): Boolean {
        val scoped = AppSettingsStore.chatSlot(radioKey, convId)
        val matchedKey = when {
            scoped in mutedChats -> scoped
            scoped in perChatNoticeLevel -> return false
            convId in mutedChats -> convId
            else -> return false
        }
        val until = muteUntil[matchedKey] ?: 0L
        return until <= 0L || until > nowMs
    }

    fun effectiveChatNoticeLevel(
        convId: String,
        isDirect: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        radioKey: String? = null
    ): String {
        if (isChatMutedAt(convId, nowMs, radioKey)) return LEVEL_OFF
        val scoped = AppSettingsStore.chatSlot(radioKey, convId)
        val matchedKey = when {
            scoped in perChatNoticeLevel -> scoped
            convId in perChatNoticeLevel -> convId
            else -> null
        }
        if (matchedKey != null) {
            val own = perChatNoticeLevel[matchedKey]
            val until = muteUntil[matchedKey]
            if (own != null && (until == null || until <= 0L || until > nowMs)) return own
        }
        return if (isDirect) {
            if (directEnabled) LEVEL_ALL else LEVEL_OFF
        } else {
            channelsLevel
        }
    }

    fun effectiveAppNoticeLevel(appId: String): String {
        val own = perAppNoticeLevel[appId]
        if (own == APP_LEVEL_ALL || own == APP_LEVEL_SILENT || own == APP_LEVEL_OFF) return own
        return if (appsEnabled) APP_LEVEL_ALL else APP_LEVEL_OFF
    }

    fun effectiveSound(
        kind: String,
        convId: String? = null,
        appId: String? = null,
        radioKey: String? = null
    ): String {
        if (!appId.isNullOrBlank()) {
            perAppSound[appId]?.let { return it }
        }
        if (!convId.isNullOrBlank()) {
            chatSoundFor(convId, radioKey)?.let { return it }
        }
        return when (kind) {
            "direct" -> soundDirect
            "chats" -> soundChats
            "nodes" -> soundNodes
            "apps" -> soundApps
            else -> soundChats
        }
    }

    /** Night days as JS `Date.getDay()` indices (0 = Sunday .. 6 = Saturday). */
    fun nightDayIndices(): Set<Int> {
        quietNightCustomDays?.let { custom ->
            return custom.filter { it in 0..6 }.toSet()
        }
        return when (quietNightDays) {
            QUIET_DAYS_WEEKDAYS -> setOf(1, 2, 3, 4, 5)
            QUIET_DAYS_WEEKENDS -> setOf(0, 6)
            else -> setOf(0, 1, 2, 3, 4, 5, 6)
        }
    }

    /** Pure port of `quietSpans` in `apps/web/src/lib/quiet.ts`. */
    fun quietSpans(
        nowMs: Long,
        aheadMs: Long = QUIET_AHEAD_MS,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<Pair<Long, Long>> {
        val spans = ArrayList<Pair<Long, Long>>()
        spans.addAll(scheduledNights(nowMs, nowMs + aheadMs, timeZone))
        if (quietManualUntil == QUIET_MANUAL_FOREVER || quietManualMode == QUIET_HAND_ALWAYS) {
            spans.add(nowMs to QUIET_FOREVER)
        } else if (quietManualUntil > nowMs) {
            spans.add(nowMs to quietManualUntil)
        }
        if (spans.isEmpty()) return emptyList()
        spans.sortBy { it.first }
        val merged = ArrayList<Pair<Long, Long>>(spans.size)
        for (span in spans) {
            val last = merged.lastOrNull()
            if (last != null && span.first <= last.second) {
                merged[merged.lastIndex] = last.first to maxOf(last.second, span.second)
            } else {
                merged.add(span)
            }
        }
        return merged
    }

    /** Pure port of `nights` in `apps/web/src/lib/quiet.ts`. */
    internal fun scheduledNights(
        fromMs: Long,
        toMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<Pair<Long, Long>> {
        if (!quietNightEnabled) return emptyList()
        val allowedDays = nightDayIndices()
        if (allowedDays.isEmpty()) return emptyList()
        val fromMin = quietNightFromMin.coerceIn(0, 24 * 60 - 1)
        val toMin = quietNightToMin.coerceIn(0, 24 * 60 - 1)
        val spans = ArrayList<Pair<Long, Long>>()

        val day = Calendar.getInstance(timeZone).apply {
            timeInMillis = fromMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, -1)
        }

        while (day.timeInMillis <= toMs) {
            val jsDay = day.get(Calendar.DAY_OF_WEEK) - 1 // Sunday=0 .. Saturday=6
            if (jsDay in allowedDays) {
                val startCal = (day.clone() as Calendar).apply {
                    set(Calendar.HOUR_OF_DAY, fromMin / 60)
                    set(Calendar.MINUTE, fromMin % 60)
                }
                val endCal = (day.clone() as Calendar).apply {
                    if (toMin <= fromMin) add(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, toMin / 60)
                    set(Calendar.MINUTE, toMin % 60)
                }
                val nStart = startCal.timeInMillis
                val nEnd = endCal.timeInMillis
                if (nEnd > fromMs && nStart <= toMs) {
                    val effectiveStart = maxOf(nStart, quietAwakeUntil)
                    if (effectiveStart < nEnd) {
                        spans.add(effectiveStart to nEnd)
                    }
                }
            }
            day.add(Calendar.DAY_OF_MONTH, 1)
        }
        return spans
    }

    /**
     * When the quiet period active at [nowMs] ends (`QUIET_FOREVER` for forever),
     * or `null` when it is not quiet. Pure port of `quietEnds` in `apps/web/src/lib/quiet.ts`.
     */
    fun quietEndsAt(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        return quietSpans(nowMs, DAY_MS, timeZone)
            .firstOrNull { (from, to) -> from <= nowMs && nowMs < to }
            ?.second
    }

    /** Pure port of `quietAt` in `apps/web/src/lib/quiet.ts`. */
    fun isQuietAt(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean = quietEndsAt(nowMs, timeZone) != null

    fun isQuietForeverAt(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean = quietEndsAt(nowMs, timeZone) == QUIET_FOREVER

    /** Pure port of `nextTurn` in `apps/web/src/lib/quiet.ts`. */
    fun nextQuietTurnAt(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val end = quietEndsAt(nowMs, timeZone)
        if (end != null) return if (end >= QUIET_FOREVER) null else end
        return quietSpans(nowMs, QUIET_AHEAD_MS, timeZone)
            .firstOrNull { (from, _) -> from > nowMs }
            ?.first
    }

    /** Pure port of `morning` in `apps/web/src/lib/quiet.ts`. */
    fun morningAt(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val toMin = quietNightToMin.coerceIn(0, 24 * 60 - 1)
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, toMin / 60)
            set(Calendar.MINUTE, toMin % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis > nowMs) return cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    /**
     * Whether a message rings through Do Not Disturb (`apps/web/src/lib/quiet.ts#ringsThrough`).
     * [isFavourite] should be true only for direct messages from a favourite contact.
     */
    fun ringsThrough(isFavourite: Boolean, isMention: Boolean): Boolean =
        (quietAllowMentions && isMention) || (quietAllowFavourites && isFavourite)

    fun ringsThrough(isDirect: Boolean, isFavouriteContact: Boolean, isMention: Boolean): Boolean =
        ringsThrough(isFavourite = isDirect && isFavouriteContact, isMention = isMention)
}

/**
 * Single source of truth for all Android app preferences, backed by `SharedPreferences("ommesh_prefs")`.
 *
 * Maintains full backwards compatibility with legacy preference keys written by earlier Android builds
 * and supports LWW / snapshot JSON settings sync compatible with Web (`apps/web/src/lib/sharedSettings.ts`).
 */
object AppSettingsStore {
    const val PREFS_NAME = "ommesh_prefs"
    const val DEFAULT_TCP_PORT = 5000
    const val REMEMBERED_LIMIT = 8
    private const val RECENT_REACTIONS_LIMIT = 12

    // Legacy keys (kept in sync on write & migrated on read)
    private const val KEY_THEME_ID = "theme_id"
    private const val KEY_THEME_FOLLOW_SYSTEM = "theme_follow_system"
    private const val KEY_TEXT_SCALE_IDX = "text_scale_idx"
    private const val KEY_TEXT_FOLLOW_SYSTEM = "text_follow_system"
    private const val KEY_LARGE_EMOJI = "large_emoji"
    private const val KEY_HOLIDAY_SNOW = "holiday_snow_opt_in"
    private const val KEY_CHAT_BACKDROP_LEGACY = "chat_backdrop"
    private const val KEY_CHAT_BACKGROUND = "chat_background"
    private const val KEY_BG_STRENGTH = "bg_strength"
    private const val KEY_BG_SCALE = "bg_scale"
    private const val KEY_UNIT_PRESSURE = "unit_pressure"
    private const val KEY_UNIT_TEMP = "unit_temp"

    private const val KEY_SET_NOTIF = "set_notif"
    private const val KEY_SET_SOUND_LEGACY = "set_sound"
    private const val KEY_SET_VIBRATE = "set_vibrate"
    private const val KEY_NOTIFY_TONE_LEGACY = "notify_sound_tone"
    private const val KEY_DIRECT_ENABLED = "notice_direct_enabled"
    private const val KEY_CHANNELS_LEVEL = "notice_channels_level"
    private const val KEY_NODES_LEVEL = "notice_nodes_level"
    private const val KEY_APPS_ENABLED = "notice_apps_enabled"
    private const val KEY_APP_LEVELS_JSON = "notice_app_levels_json"
    private const val KEY_APP_SOUNDS_JSON = "notice_app_sounds_json"
    private const val KEY_SOUND_DIRECT = "sound_kind_direct"
    private const val KEY_SOUND_CHATS = "sound_kind_chats"
    private const val KEY_SOUND_NODES = "sound_kind_nodes"
    private const val KEY_SOUND_APPS = "sound_kind_apps"

    private const val KEY_QUIET_UNTIL = "quiet_until"
    private const val KEY_QUIET_MODE = "quiet_manual_mode"
    private const val KEY_QUIET_NIGHT_ON = "quiet_night_enabled"
    private const val KEY_QUIET_NIGHT_FROM = "quiet_night_from_min"
    private const val KEY_QUIET_NIGHT_TO = "quiet_night_to_min"
    private const val KEY_QUIET_NIGHT_DAYS = "quiet_night_days"
    private const val KEY_QUIET_NIGHT_CUSTOM_DAYS = "quiet_night_custom_days"
    private const val KEY_QUIET_AWAKE_UNTIL = "quiet_awake_until"
    private const val KEY_QUIET_ALLOW_FAV = "quiet_allow_favourites"
    private const val KEY_QUIET_ALLOW_MENTIONS = "quiet_allow_mentions"

    private const val KEY_SET_HOMOGLYPHS_LEGACY = "set_homoglyphs"
    private const val KEY_HOMOGLYPHS_LEVEL_LEGACY = "homoglyphs_level"
    private const val KEY_LOOKALIKES_EXACT = "lookalikes_exact"
    private const val KEY_LOOKALIKES_NEAR = "lookalikes_near"
    private const val KEY_LOOKALIKES_CURSIVE = "lookalikes_cursive"
    private const val KEY_READ_CYRILLIC = "read_cyrillic"
    private const val KEY_SET_PREVIEWS_LEGACY = "set_previews"
    private const val KEY_PREVIEW_MODE = "preview_mode"
    private const val KEY_OPEN_AT_UNREAD = "open_at_unread"
    private const val KEY_SEND_TRIES = "send_tries"
    private const val KEY_BLOCKED_GLOBAL_JSON = "blocked_senders_global_json"
    private const val KEY_CHAT_SORT_ORDER = "chat_sort_order"
    private const val KEY_CHAT_CHANNELS_FIRST = "chat_channels_first"
    private const val KEY_AUTO_ADD_CONTACTS = "auto_add_contacts"
    private const val KEY_RECENT_REACTIONS_JSON = "recent_reactions_json"

    private const val KEY_AUTO_CONNECT = "auto_connect"
    private const val KEY_SHARE_RADIO = "share_radio_enabled"
    private const val KEY_SHARED_SETTINGS = "shared_settings_enabled"
    private const val KEY_REMEMBERED_BLE_JSON = "remembered_ble_json"
    private const val KEY_REMEMBERED_TCP_JSON = "remembered_tcp_json"
    private const val KEY_REMEMBERED_TCP_LEGACY = "remembered_tcp"

    private const val KEY_PINS_BY_RADIO_JSON = "pins_by_radio_json"
    private const val KEY_PINS_INIT_LEGACY = "pins_init"
    private const val KEY_PINNED_CHATS_LEGACY = "pinned_chats"
    private const val KEY_MUTED_CHATS = "muted_chats"
    private const val KEY_FOLLOW_PHONE_JSON = "follow_phone_radios_json"
    private const val KEY_TIDY_RULE_JSON = "tidy_rule_by_radio_json"
    private const val KEY_LAST_BACKUP_JSON = "last_backup_by_radio_json"
    private const val KEY_SEEN_NEWS_VERSION = "seen_news_version"

    private const val PREFIX_BG = "bg_"
    private const val PREFIX_NOTICE = "notice_"
    private const val PREFIX_CHAT_SOUND = "chat_sound_"
    private const val PREFIX_SOUND_LEGACY = "sound_"
    private const val PREFIX_MUTE_UNTIL = "mute_until_"
    private const val PREFIX_BLOCKED_LEGACY = "blocked_senders_"
    private const val PREFIX_NODE_PWD = "node_pwd_"

    private val REPLACED_THEMES = mapOf("amber" to "catppuccin-mocha")
    private val LEGACY_BACKGROUNDS = mapOf(
        "callsigns" to "expedition",
        "network" to "doodles",
        "topo" to "botanical",
        "space" to "planets",
        "stitch" to "damask",
        "geometry" to "blocks",
        "ether" to "science",
        "aurora" to "doodles",
        "mesh" to "doodles"
    )
    private val MMHG_LANGUAGES = setOf("ru", "uk", "be", "kk")
    private val BLOCK_TWINS = mapOf(
        'а' to 'a',
        'е' to 'e',
        'ё' to 'e',
        'о' to 'o',
        'р' to 'p',
        'с' to 'c',
        'х' to 'x',
        'і' to 'i',
        'у' to 'y'
    )
    private val VALID_THEME_IDS: Set<String> by lazy { AllOmmeshThemes.map { it.id }.toSet() }
    private val BRACKETED_V6_REGEX = Regex("^\\[([^\\]]+)](?::(\\d+))?$")
    private val DIGITS_REGEX = Regex("^\\d+$")

    private val lock = Any()
    private var prefsRef: SharedPreferences? = null
    private var internalWriteDepth = 0
    private val externalListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
        synchronized(lock) {
            if (internalWriteDepth > 0 || prefsRef !== sp) return@OnSharedPreferenceChangeListener
            _prefs.value = loadFromPrefs(sp)
        }
    }

    private val _prefs = MutableStateFlow(OmmeshAppPrefs())
    val prefs: StateFlow<OmmeshAppPrefs> = _prefs.asStateFlow()

    val current: OmmeshAppPrefs get() = _prefs.value

    fun init(context: Context): OmmeshAppPrefs {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            if (prefsRef === sp) return _prefs.value
        }
        return init(sp)
    }

    fun init(sp: SharedPreferences): OmmeshAppPrefs {
        synchronized(lock) {
            prefsRef?.unregisterOnSharedPreferenceChangeListener(externalListener)
            prefsRef = sp
            OmmeshI18n.init(sp)
            val loaded = loadFromPrefs(sp)
            _prefs.value = loaded
            sp.registerOnSharedPreferenceChangeListener(externalListener)
            return loaded
        }
    }

    fun currentOrLoad(context: Context): OmmeshAppPrefs {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            if (prefsRef !== sp) {
                prefsRef?.unregisterOnSharedPreferenceChangeListener(externalListener)
                prefsRef = sp
                OmmeshI18n.init(sp)
                _prefs.value = loadFromPrefs(sp)
                sp.registerOnSharedPreferenceChangeListener(externalListener)
            }
            return _prefs.value
        }
    }

    fun reload(sp: SharedPreferences? = null): OmmeshAppPrefs {
        synchronized(lock) {
            val target = sp ?: prefsRef ?: return _prefs.value
            val loaded = loadFromPrefs(target)
            _prefs.value = loaded
            return loaded
        }
    }

    // ---- Pure normalizers & parsers ----

    fun normalizeThemeId(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return OmmeshAppPrefs.DEFAULT_THEME_ID
        val mapped = REPLACED_THEMES[trimmed] ?: trimmed
        return if (mapped in VALID_THEME_IDS) mapped else OmmeshAppPrefs.DEFAULT_THEME_ID
    }

    fun normalizeBackground(raw: String?, fallback: String = OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND): String {
        val trimmed = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (trimmed in OmmeshAppPrefs.CHAT_BACKGROUNDS) return trimmed
        LEGACY_BACKGROUNDS[trimmed]?.let { return it }
        return fallback
    }

    fun normalizePressureUnit(raw: String?, lang: String = OmmeshI18n.currentLang): String {
        val s = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (s.isEmpty()) return defaultPressureUnitForLang(lang)
        return when {
            s == "hpa" || s == "гпа" || s.contains("hectopascal") -> OmmeshAppPrefs.UNIT_PRESSURE_HPA
            s == "mmhg" || s == "mm hg" || s.contains("мм") || s.contains("рт") -> OmmeshAppPrefs.UNIT_PRESSURE_MMHG
            else -> defaultPressureUnitForLang(lang)
        }
    }

    fun defaultPressureUnitForLang(lang: String): String {
        val base = lang.trim().lowercase(Locale.ROOT).substringBefore('-')
        return if (base in MMHG_LANGUAGES) OmmeshAppPrefs.UNIT_PRESSURE_MMHG else OmmeshAppPrefs.UNIT_PRESSURE_HPA
    }

    fun normalizeTempUnit(raw: String?): String {
        val s = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (s == "f" || s == "°f" || s.contains("fahr")) {
            OmmeshAppPrefs.UNIT_TEMP_F
        } else {
            OmmeshAppPrefs.UNIT_TEMP_C
        }
    }

    fun normalizeSignal(raw: String?, fallback: String = OmmeshAppPrefs.SIGNAL_CHIRP): String {
        val s = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return when (s) {
            "ack" -> OmmeshAppPrefs.SIGNAL_ROGER
            OmmeshAppPrefs.SIGNAL_CHIRP,
            OmmeshAppPrefs.SIGNAL_ROGER,
            OmmeshAppPrefs.SIGNAL_HOP,
            OmmeshAppPrefs.SIGNAL_SONAR,
            OmmeshAppPrefs.SIGNAL_NONE -> s
            else -> fallback
        }
    }

    fun normalizePreviewMode(raw: String?, fallback: String = OmmeshAppPrefs.PREVIEW_AUTO): String {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            OmmeshAppPrefs.PREVIEW_OFF -> OmmeshAppPrefs.PREVIEW_OFF
            OmmeshAppPrefs.PREVIEW_TAP -> OmmeshAppPrefs.PREVIEW_TAP
            OmmeshAppPrefs.PREVIEW_AUTO -> OmmeshAppPrefs.PREVIEW_AUTO
            else -> fallback
        }
    }

    fun normalizeChatLevel(raw: String?, fallback: String = OmmeshAppPrefs.LEVEL_ALL): String {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            OmmeshAppPrefs.LEVEL_ALL -> OmmeshAppPrefs.LEVEL_ALL
            OmmeshAppPrefs.LEVEL_MENTIONS -> OmmeshAppPrefs.LEVEL_MENTIONS
            OmmeshAppPrefs.LEVEL_OFF -> OmmeshAppPrefs.LEVEL_OFF
            else -> fallback
        }
    }

    fun normalizeNodeLevel(raw: String?, fallback: String = OmmeshAppPrefs.NODE_LEVEL_PEOPLE): String {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            OmmeshAppPrefs.NODE_LEVEL_PEOPLE -> OmmeshAppPrefs.NODE_LEVEL_PEOPLE
            OmmeshAppPrefs.NODE_LEVEL_ALL -> OmmeshAppPrefs.NODE_LEVEL_ALL
            OmmeshAppPrefs.NODE_LEVEL_OFF -> OmmeshAppPrefs.NODE_LEVEL_OFF
            else -> fallback
        }
    }

    fun normalizeAppNoticeLevel(raw: String?, fallback: String = OmmeshAppPrefs.APP_LEVEL_INHERIT): String {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            OmmeshAppPrefs.APP_LEVEL_INHERIT -> OmmeshAppPrefs.APP_LEVEL_INHERIT
            OmmeshAppPrefs.APP_LEVEL_ALL -> OmmeshAppPrefs.APP_LEVEL_ALL
            OmmeshAppPrefs.APP_LEVEL_SILENT -> OmmeshAppPrefs.APP_LEVEL_SILENT
            OmmeshAppPrefs.APP_LEVEL_OFF -> OmmeshAppPrefs.APP_LEVEL_OFF
            else -> fallback
        }
    }

    fun normalizeQuietDays(raw: String?): String {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            OmmeshAppPrefs.QUIET_DAYS_WEEKDAYS -> OmmeshAppPrefs.QUIET_DAYS_WEEKDAYS
            OmmeshAppPrefs.QUIET_DAYS_WEEKENDS -> OmmeshAppPrefs.QUIET_DAYS_WEEKENDS
            else -> OmmeshAppPrefs.QUIET_DAYS_ALL
        }
    }

    // ---- Blocked senders (`apps/web/src/lib/blocked.ts`) ----

    /**
     * Trims, lowercases, and folds visually identical Cyrillic letters into Latin twins
     * (`nameKey` in `apps/web/src/lib/blocked.ts` and `watch.rs`).
     */
    fun nameKey(name: String): String {
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return ""
        val sb = StringBuilder(lower.length)
        for (ch in lower) {
            sb.append(BLOCK_TWINS[ch] ?: ch)
        }
        return sb.toString()
    }

    fun channelBlockId(senderName: String): String? {
        val key = nameKey(senderName)
        return if (key.isEmpty()) null else "n:$key"
    }

    fun roomBlockId(senderPrefix: String): String? {
        val norm = senderPrefix.trim().lowercase(Locale.ROOT)
        return if (norm.isEmpty()) null else "k:$norm"
    }

    fun normalizeBlockId(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        return when {
            s.startsWith("n:") -> channelBlockId(s.substring(2))
            s.startsWith("k:") -> roomBlockId(s.substring(2))
            else -> channelBlockId(s)
        }
    }

    fun isSenderBlocked(
        prefs: OmmeshAppPrefs,
        conversationId: String,
        senderName: String? = null,
        senderPrefix: String? = null,
        isSignedRoomPost: Boolean = false
    ): Boolean {
        if (prefs.globalBlockedSenders.isEmpty()) return false
        if (conversationId.startsWith("ch:")) {
            val id = senderName?.let(::channelBlockId) ?: return false
            return id in prefs.globalBlockedSenders
        }
        if (isSignedRoomPost && !senderPrefix.isNullOrBlank()) {
            val id = roomBlockId(senderPrefix) ?: return false
            return id in prefs.globalBlockedSenders
        }
        return false
    }

    fun isReactionBlocked(prefs: OmmeshAppPrefs, by: String?): Boolean {
        if (prefs.globalBlockedSenders.isEmpty() || by.isNullOrBlank()) return false
        val id = channelBlockId(by) ?: return false
        return id in prefs.globalBlockedSenders
    }

    // ---- TCP address parser (`apps/web/src/transports/tcp.ts`) ----

    /**
     * Parses `host`, `host:port`, `[::1]`, `[::1]:5000`, or bare IPv6 `::1` / `fe80::1`.
     * Defaults port to [DEFAULT_TCP_PORT] (5000) when omitted.
     */
    fun parseTcpAddress(text: String): TcpAddress? {
        val value = text.trim()
        if (value.isEmpty()) return null
        val bracketed = BRACKETED_V6_REGEX.matchEntire(value)
        if (bracketed != null) {
            val host = bracketed.groupValues[1].trim()
            if (host.isEmpty()) return null
            val portStr = bracketed.groupValues[2]
            val port = if (portStr.isEmpty()) DEFAULT_TCP_PORT else portStr.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return TcpAddress(host = host, port = port)
        }
        if (value.contains('[') || value.contains(']')) return null
        val colons = value.count { it == ':' }
        if (colons == 1) {
            val idx = value.indexOf(':')
            val host = value.substring(0, idx).trim()
            val portStr = value.substring(idx + 1).trim()
            if (host.isEmpty() || !DIGITS_REGEX.matches(portStr)) return null
            val port = portStr.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return TcpAddress(host = host, port = port)
        }
        // 0 colons = bare hostname/IPv4; >=2 colons = bare IPv6 with default port.
        if (value.any { it.isWhitespace() }) return null
        return TcpAddress(host = value, port = DEFAULT_TCP_PORT)
    }

    fun formatTcpAddress(host: String, port: Int): String {
        val shown = if (host.contains(':')) "[$host]" else host
        return if (port == DEFAULT_TCP_PORT) shown else "$shown:$port"
    }

    // ---- Mutators ----

    fun update(transform: (OmmeshAppPrefs) -> OmmeshAppPrefs): OmmeshAppPrefs {
        synchronized(lock) {
            val prev = _prefs.value
            val next = sanitize(transform(prev))
            if (next == prev) return next
            _prefs.value = next
            prefsRef?.let { sp -> writeToPrefsLocked(sp, next) }
            return next
        }
    }

    fun setTheme(themeId: String, followSystem: Boolean = false): OmmeshAppPrefs =
        update { it.copy(themeId = normalizeThemeId(themeId), followSystemTheme = followSystem) }

    fun setFollowSystemTheme(follow: Boolean): OmmeshAppPrefs =
        update { it.copy(followSystemTheme = follow) }

    fun setTextScaleIdx(idx: Int, followSystem: Boolean = false): OmmeshAppPrefs =
        update {
            it.copy(
                textScaleIdx = idx.coerceIn(0, OmmeshAppPrefs.TEXT_SCALE_STEPS.lastIndex),
                followSystemTextSize = followSystem
            )
        }

    fun setFollowSystemTextSize(follow: Boolean): OmmeshAppPrefs =
        update { it.copy(followSystemTextSize = follow) }

    fun setLargeEmoji(enabled: Boolean): OmmeshAppPrefs =
        update { it.copy(largeEmoji = enabled) }

    fun setHolidaySnow(enabled: Boolean): OmmeshAppPrefs =
        update { it.copy(holidaySnow = enabled) }

    fun setChatBackground(background: String): OmmeshAppPrefs =
        update { it.copy(chatBackground = normalizeBackground(background)) }

    fun setBgStrength(strength: Int): OmmeshAppPrefs =
        update { it.copy(bgStrength = strength.coerceIn(0, 100)) }

    fun setBgScale(scale: Int): OmmeshAppPrefs =
        update { it.copy(bgScale = scale.coerceIn(80, 160)) }

    /** Qualifies a per-chat preference key with [radioKey] so channel indices never collide across radios. */
    fun chatSlot(radioKey: String?, convId: String): String {
        if (convId.contains('/')) return convId
        val norm = radioKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (norm.isEmpty()) convId else "$norm/$convId"
    }

    /** Splits a possibly radio-scoped chat slot into `(radioKeyOrNull, convId)`. */
    fun stripChatSlot(key: String): Pair<String?, String> {
        val slash = key.indexOf('/')
        return if (slash > 0) key.substring(0, slash) to key.substring(slash + 1) else null to key
    }

    fun setChatBackgroundOverride(
        convId: String,
        background: String?,
        radioKey: String? = null
    ): OmmeshAppPrefs =
        update {
            val slot = chatSlot(radioKey, convId)
            val map = it.chatBackgroundOverrides.toMutableMap()
            if (background == null || background == "default") {
                map.remove(slot)
                map.remove(convId)
            } else {
                map[slot] = normalizeBackground(background)
            }
            it.copy(chatBackgroundOverrides = map)
        }

    fun setUnits(pressure: String? = null, temp: String? = null): OmmeshAppPrefs =
        update {
            it.copy(
                unitPressure = if (pressure != null) normalizePressureUnit(pressure, OmmeshI18n.resolve(it.language)) else it.unitPressure,
                unitTemp = if (temp != null) normalizeTempUnit(temp) else it.unitTemp
            )
        }

    fun setLanguage(preference: String): OmmeshAppPrefs {
        synchronized(lock) {
            val sp = prefsRef
            if (sp != null) {
                internalWriteDepth++
                try {
                    OmmeshI18n.setPreference(sp, preference)
                } finally {
                    internalWriteDepth--
                }
            }
            val norm = OmmeshI18n.currentPreference
            val next = _prefs.value.copy(language = norm)
            _prefs.value = next
            return next
        }
    }

    fun setLookalikes(
        exact: Boolean = current.lookalikesExact,
        near: Boolean = current.lookalikesNear,
        cursive: Boolean = current.lookalikesCursive,
        readCyrillic: Boolean = current.readCyrillic
    ): OmmeshAppPrefs = update {
        it.copy(
            lookalikesExact = exact,
            lookalikesNear = near,
            lookalikesCursive = cursive,
            readCyrillic = readCyrillic
        )
    }

    fun setPreviewMode(mode: String): OmmeshAppPrefs =
        update { it.copy(previewMode = normalizePreviewMode(mode)) }

    fun setOpenAtUnread(enabled: Boolean): OmmeshAppPrefs =
        update { it.copy(openAtUnread = enabled) }

    fun setSendTries(tries: Int): OmmeshAppPrefs =
        update { it.copy(sendTries = tries.coerceIn(OmmeshAppPrefs.SEND_TRIES_MIN, OmmeshAppPrefs.SEND_TRIES_MAX)) }

    fun blockSender(id: String, displayName: String, nowMs: Long = System.currentTimeMillis()): OmmeshAppPrefs {
        val normId = normalizeBlockId(id) ?: return current
        val safeName = displayName.trim().ifBlank { normId.substringAfter(':') }.take(64)
        return update {
            it.copy(
                globalBlockedSenders = it.globalBlockedSenders + normId,
                blockedSenderMeta = it.blockedSenderMeta + (normId to BlockedSender(normId, safeName, nowMs))
            )
        }
    }

    fun blockChannelSender(name: String, nowMs: Long = System.currentTimeMillis()): OmmeshAppPrefs {
        val id = channelBlockId(name) ?: return current
        return blockSender(id, name, nowMs)
    }

    fun blockRoomAuthor(senderPrefix: String, displayName: String, nowMs: Long = System.currentTimeMillis()): OmmeshAppPrefs {
        val id = roomBlockId(senderPrefix) ?: return current
        return blockSender(id, displayName, nowMs)
    }

    fun unblockSender(id: String): OmmeshAppPrefs {
        val normId = normalizeBlockId(id) ?: return current
        return update {
            it.copy(
                globalBlockedSenders = it.globalBlockedSenders - normId,
                blockedSenderMeta = it.blockedSenderMeta - normId
            )
        }
    }

    fun setPerChatNoticeLevel(
        convId: String,
        level: String?,
        untilMs: Long? = null,
        radioKey: String? = null
    ): OmmeshAppPrefs =
        update {
            val slot = chatSlot(radioKey, convId)
            val levels = it.perChatNoticeLevel.toMutableMap()
            val untils = it.muteUntil.toMutableMap()
            val muted = it.mutedChats.toMutableSet()
            if (level == null || level == "default") {
                levels.remove(slot)
                untils.remove(slot)
                muted.remove(slot)
                levels.remove(convId)
                untils.remove(convId)
                muted.remove(convId)
            } else {
                val norm = normalizeChatLevel(level)
                levels[slot] = norm
                if (norm == OmmeshAppPrefs.LEVEL_OFF) {
                    muted.add(slot)
                } else {
                    muted.remove(slot)
                }
                if (untilMs != null && untilMs > 0L) untils[slot] = untilMs else untils.remove(slot)
            }
            it.copy(perChatNoticeLevel = levels, muteUntil = untils, mutedChats = muted)
        }

    fun setPerChatSound(
        convId: String,
        sound: String?,
        radioKey: String? = null
    ): OmmeshAppPrefs =
        update {
            val slot = chatSlot(radioKey, convId)
            val map = it.perChatSound.toMutableMap()
            if (sound == null || sound == "default") {
                map.remove(slot)
                map.remove(convId)
            } else {
                map[slot] = normalizeSignal(sound)
            }
            it.copy(perChatSound = map)
        }

    fun setPerAppNoticeLevel(appId: String, level: String?): OmmeshAppPrefs =
        update {
            val map = it.perAppNoticeLevel.toMutableMap()
            val norm = normalizeAppNoticeLevel(level)
            if (level == null || norm == OmmeshAppPrefs.APP_LEVEL_INHERIT) map.remove(appId)
            else map[appId] = norm
            it.copy(perAppNoticeLevel = map)
        }

    fun setPerAppSound(appId: String, sound: String?): OmmeshAppPrefs =
        update {
            val map = it.perAppSound.toMutableMap()
            if (sound == null || sound == "default") map.remove(appId)
            else map[appId] = normalizeSignal(sound)
            it.copy(perAppSound = map)
        }

    fun muteChat(convId: String, untilMs: Long = 0L, radioKey: String? = null): OmmeshAppPrefs =
        update {
            val slot = chatSlot(radioKey, convId)
            val muted = it.mutedChats + slot
            val untils = it.muteUntil.toMutableMap()
            if (untilMs > 0L && untilMs < Long.MAX_VALUE / 2) {
                untils[slot] = untilMs
            } else {
                untils.remove(slot)
            }
            it.copy(mutedChats = muted, muteUntil = untils)
        }

    fun unmuteChat(convId: String, radioKey: String? = null): OmmeshAppPrefs =
        update {
            val slot = chatSlot(radioKey, convId)
            val levels = it.perChatNoticeLevel.toMutableMap()
            if (levels[slot] == OmmeshAppPrefs.LEVEL_OFF) levels.remove(slot)
            if (levels[convId] == OmmeshAppPrefs.LEVEL_OFF) levels.remove(convId)
            it.copy(
                mutedChats = it.mutedChats - slot - convId,
                muteUntil = it.muteUntil - slot - convId,
                perChatNoticeLevel = levels
            )
        }

    /** Clears expired timed mutes / timed per-chat notice overrides; returns true if anything expired. */
    fun expireMutes(nowMs: Long = System.currentTimeMillis()): Boolean {
        val expired = current.muteUntil.filterValues { it in 1L..nowMs }.keys
        if (expired.isEmpty()) return false
        update { p ->
            val muted = p.mutedChats.toMutableSet()
            val untils = p.muteUntil.toMutableMap()
            val levels = p.perChatNoticeLevel.toMutableMap()
            for (convId in expired) {
                muted.remove(convId)
                untils.remove(convId)
                levels.remove(convId)
            }
            p.copy(mutedChats = muted, muteUntil = untils, perChatNoticeLevel = levels)
        }
        return true
    }

    // ---- Quiet Hours mutators (`apps/web/src/lib/quiet.ts`) ----

    fun setQuietForHour(nowMs: Long = System.currentTimeMillis()): OmmeshAppPrefs =
        update {
            it.copy(
                quietManualMode = OmmeshAppPrefs.QUIET_HAND_HOUR,
                quietManualUntil = nowMs + OmmeshAppPrefs.HOUR_MS
            )
        }

    fun setQuietUntilMorning(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): OmmeshAppPrefs = update {
        it.copy(
            quietManualMode = OmmeshAppPrefs.QUIET_HAND_MORNING,
            quietManualUntil = it.morningAt(nowMs, timeZone)
        )
    }

    fun setQuietForever(): OmmeshAppPrefs =
        update {
            it.copy(
                quietManualMode = OmmeshAppPrefs.QUIET_HAND_ALWAYS,
                quietManualUntil = OmmeshAppPrefs.QUIET_MANUAL_FOREVER
            )
        }

    fun setQuietManualUntil(untilMs: Long): OmmeshAppPrefs =
        update {
            when {
                untilMs == OmmeshAppPrefs.QUIET_MANUAL_FOREVER || untilMs >= Long.MAX_VALUE / 2 ->
                    it.copy(
                        quietManualMode = OmmeshAppPrefs.QUIET_HAND_ALWAYS,
                        quietManualUntil = OmmeshAppPrefs.QUIET_MANUAL_FOREVER
                    )
                untilMs <= 0L ->
                    it.copy(
                        quietManualMode = OmmeshAppPrefs.QUIET_HAND_OFF,
                        quietManualUntil = 0L
                    )
                else ->
                    it.copy(
                        quietManualMode = OmmeshAppPrefs.QUIET_HAND_HOUR,
                        quietManualUntil = untilMs
                    )
            }
        }

    /** Turns quiet off by hand AND sets aside the rest of any active scheduled night (`turnedOff`). */
    fun setQuietOff(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): OmmeshAppPrefs = update {
        val activeNight = it.scheduledNights(nowMs, nowMs, timeZone)
            .firstOrNull { (from, to) -> from <= nowMs && nowMs < to }
        it.copy(
            quietManualMode = OmmeshAppPrefs.QUIET_HAND_OFF,
            quietManualUntil = 0L,
            quietAwakeUntil = activeNight?.second ?: it.quietAwakeUntil
        )
    }

    /** Extends quiet by one hour past its current end (`hourMore`). */
    fun extendQuietOneHour(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): OmmeshAppPrefs = update {
        val end = it.quietEndsAt(nowMs, timeZone) ?: nowMs
        if (end >= OmmeshAppPrefs.QUIET_FOREVER) it
        else it.copy(
            quietManualMode = OmmeshAppPrefs.QUIET_HAND_HOUR,
            quietManualUntil = end + OmmeshAppPrefs.HOUR_MS
        )
    }

    fun setQuietNightSchedule(
        enabled: Boolean = current.quietNightEnabled,
        fromMin: Int = current.quietNightFromMin,
        toMin: Int = current.quietNightToMin,
        days: String = current.quietNightDays
    ): OmmeshAppPrefs = update {
        it.copy(
            quietNightEnabled = enabled,
            quietNightFromMin = fromMin.coerceIn(0, 24 * 60 - 1),
            quietNightToMin = toMin.coerceIn(0, 24 * 60 - 1),
            quietNightDays = normalizeQuietDays(days),
            quietNightCustomDays = null
        )
    }

    fun setQuietBypass(
        allowFavourites: Boolean = current.quietAllowFavourites,
        allowMentions: Boolean = current.quietAllowMentions
    ): OmmeshAppPrefs = update {
        it.copy(quietAllowFavourites = allowFavourites, quietAllowMentions = allowMentions)
    }

    // ---- Remembered BLE & TCP (`known.ts`, `tcp.ts`, `radioWifi.ts`) ----

    fun rememberBle(
        address: String,
        name: String,
        detail: String? = null,
        rssi: Int? = null,
        radioKey: String? = null,
        isRelay: Boolean = false
    ): OmmeshAppPrefs {
        val normAddr = address.trim()
        if (normAddr.isEmpty()) return current
        return update { p ->
            val existing = p.rememberedBle.find { it.address.equals(normAddr, ignoreCase = true) }
            val resolvedKey = radioKey ?: existing?.radioKey
            val entry = RememberedRadio(
                address = normAddr,
                name = name.ifBlank { existing?.name ?: normAddr },
                detail = detail ?: existing?.detail,
                rssi = rssi,
                radioKey = resolvedKey,
                isRelay = isRelay
            )
            val rest = p.rememberedBle.filterNot { it.address.equals(normAddr, ignoreCase = true) }
            p.copy(rememberedBle = (listOf(entry) + rest).take(REMEMBERED_LIMIT))
        }
    }

    /**
     * Port of `known.ts#identify`: links [address] with [radioKey] and removes stale entries for
     * the same radio and role (e.g. after re-flashing gave the radio a new BLE MAC address).
     */
    fun identifyBle(address: String, radioKey: String): OmmeshAppPrefs {
        val normAddr = address.trim()
        val normKey = radioKey.trim().lowercase(Locale.ROOT)
        if (normAddr.isEmpty() || normKey.isEmpty()) return current
        return update { p ->
            val own = p.rememberedBle.find { it.address.equals(normAddr, ignoreCase = true) } ?: return@update p
            val next = p.rememberedBle
                .filter { d ->
                    val isOwn = d.address.equals(normAddr, ignoreCase = true)
                    if (isOwn) return@filter true
                    val sameRadio = if (d.radioKey != null) {
                        d.radioKey.equals(normKey, ignoreCase = true)
                    } else {
                        d.name == own.name
                    }
                    !(sameRadio && d.isRelay == own.isRelay)
                }
                .map { d ->
                    if (d.address.equals(normAddr, ignoreCase = true)) d.copy(radioKey = normKey) else d
                }
            p.copy(rememberedBle = next)
        }
    }

    fun forgetBle(address: String): OmmeshAppPrefs =
        update { p -> p.copy(rememberedBle = p.rememberedBle.filterNot { it.address.equals(address.trim(), ignoreCase = true) }) }

    fun rememberTcp(
        host: String,
        port: Int = DEFAULT_TCP_PORT,
        name: String? = null,
        radioKey: String? = null
    ): OmmeshAppPrefs {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || port !in 1..65535) return current
        val id = formatTcpAddress(cleanHost, port)
        return update { p ->
            val existing = p.rememberedTcp.find { it.id == id }
            val entry = RememberedTcp(
                id = id,
                host = cleanHost,
                port = port,
                name = name?.takeIf { it.isNotBlank() } ?: existing?.name ?: id,
                radioKey = radioKey ?: existing?.radioKey
            )
            val rest = p.rememberedTcp.filterNot { it.id == id }
            p.copy(rememberedTcp = (listOf(entry) + rest).take(REMEMBERED_LIMIT))
        }
    }

    /**
     * Port of `apps/web/src/lib/radioWifi.ts`: remembers the Wi-Fi IP advertised by a radio,
     * replacing its previous auto-discovered Wi-Fi entry while leaving hand-typed entries intact.
     */
    fun rememberRadioWifi(
        host: String,
        port: Int = DEFAULT_TCP_PORT,
        name: String,
        radioKey: String? = null
    ): OmmeshAppPrefs {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || port !in 1..65535) return current
        val id = formatTcpAddress(cleanHost, port)
        val cleanName = name.trim().ifBlank { id }
        val normKey = radioKey?.trim()?.lowercase(Locale.ROOT)?.ifBlank { null }
        return update { p ->
            val filtered = p.rememberedTcp.filterNot { old ->
                old.id == id || (normKey != null && old.radioKey.equals(normKey, ignoreCase = true) && old.name == cleanName)
            }
            val entry = RememberedTcp(id = id, host = cleanHost, port = port, name = cleanName, radioKey = normKey)
            p.copy(rememberedTcp = (listOf(entry) + filtered).take(REMEMBERED_LIMIT))
        }
    }

    fun forgetTcp(id: String): OmmeshAppPrefs =
        update { p -> p.copy(rememberedTcp = p.rememberedTcp.filterNot { it.id == id }) }

    // ---- Per-radio state mutators ----

    fun setPinnedChat(
        radioKey: String,
        convId: String,
        pinned: Boolean,
        channelName: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): OmmeshAppPrefs {
        if (radioKey.isEmpty() || convId.isEmpty()) return current
        return update { p ->
            val mine = p.pinnedChatMap(radioKey).toMutableMap()
            if (pinned) mine[convId] = PinEntry(at = nowMs, name = channelName)
            else mine.remove(convId)
            p.copy(pinnedByRadio = p.pinnedByRadio + (radioKey to mine))
        }
    }

    fun togglePinChat(
        radioKey: String,
        convId: String,
        channelName: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): OmmeshAppPrefs {
        val isPinned = convId in current.pinnedChats(radioKey)
        return setPinnedChat(radioKey, convId, !isPinned, channelName, nowMs)
    }

    fun setFollowPhone(radioKey: String, enabled: Boolean): OmmeshAppPrefs {
        if (radioKey.isEmpty()) return current
        return update { p ->
            val next = if (enabled) p.followPhoneByRadio + radioKey else p.followPhoneByRadio - radioKey
            p.copy(followPhoneByRadio = next)
        }
    }

    fun setTidyRuleDays(radioKey: String, days: Int?): OmmeshAppPrefs {
        if (radioKey.isEmpty()) return current
        return update { p ->
            val map = p.tidyRuleDaysByRadio.toMutableMap()
            if (days == null || days <= 0) map.remove(radioKey) else map[radioKey] = days
            p.copy(tidyRuleDaysByRadio = map)
        }
    }

    fun setLastBackupAt(radioKey: String, atMs: Long): OmmeshAppPrefs {
        if (radioKey.isEmpty()) return current
        return update { p ->
            p.copy(lastBackupAtByRadio = p.lastBackupAtByRadio + (radioKey to atMs))
        }
    }

    fun setSeenNewsVersion(version: String?): OmmeshAppPrefs =
        update { it.copy(seenNewsVersion = version?.trim()?.ifBlank { null }) }

    // ---- Complete reset ----

    /**
     * Wipes ALL app settings keys cleanly (fixing the partial reset bug in `MainActivity.kt`).
     * By default preserves saved repeater admin passwords (`node_pwd_*`) unless [clearNodePasswords] is true.
     */
    fun resetAll(prefs: SharedPreferences, clearNodePasswords: Boolean = false): OmmeshAppPrefs {
        synchronized(lock) {
            internalWriteDepth++
            try {
                val editor = prefs.edit()
                for (key in prefs.all.keys) {
                    if (CapacitorWebViewMigrator.ownsMigrationState(key)) continue
                    if (!clearNodePasswords && key.startsWith(PREFIX_NODE_PWD)) continue
                    editor.remove(key)
                }
                editor.apply()
                OmmeshI18n.setPreference(prefs, OmmeshI18n.PREF_SYSTEM)
                val defaults = OmmeshAppPrefs(
                    unitPressure = defaultPressureUnitForLang(OmmeshI18n.currentLang)
                )
                _prefs.value = defaults
                return defaults
            } finally {
                internalWriteDepth--
            }
        }
    }

    // ---- Web-compatible settings sync & backup (`sharedSettings.ts` / `settingsSync.ts`) ----

    /**
     * Exports settings in the exact Web `sharedSettings.ts` / `settingsSync.ts` snapshot JSON format.
     * When [includeDefaults] is false (default), entries at their Web fallback are omitted.
     */
    fun exportSyncSettingsJson(
        activeRadioKey: String? = null,
        includeDefaults: Boolean = false
    ): String {
        val p = current
        val out = JSONObject()

        val themeValue = if (p.followSystemTheme) "system" else p.themeId
        if (includeDefaults || themeValue != "system") out.put("theme", themeValue)
        if (includeDefaults || p.chatBackground != OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND) {
            out.put("background", p.chatBackground)
        }
        if (includeDefaults || p.bgStrength != 100) out.put("backgroundStrength", p.bgStrength)
        if (includeDefaults || p.bgScale != OmmeshAppPrefs.DEFAULT_BG_SCALE) out.put("backgroundScale", p.bgScale)

        if (includeDefaults || !p.directEnabled) out.put("noticeDirect", p.directEnabled)
        if (includeDefaults || p.channelsLevel != OmmeshAppPrefs.LEVEL_ALL) out.put("noticeChats", p.channelsLevel)
        if (includeDefaults || p.nodesLevel != OmmeshAppPrefs.NODE_LEVEL_PEOPLE) out.put("noticeNodes", p.nodesLevel)
        if (includeDefaults || !p.appsEnabled) out.put("noticeApps", p.appsEnabled)

        val soundsIsDefault = p.soundDirect == OmmeshAppPrefs.SIGNAL_CHIRP &&
            p.soundChats == OmmeshAppPrefs.SIGNAL_CHIRP &&
            p.soundNodes == OmmeshAppPrefs.SIGNAL_CHIRP &&
            p.soundApps == OmmeshAppPrefs.SIGNAL_HOP
        if (includeDefaults || !soundsIsDefault) {
            out.put(
                "sounds",
                JSONObject()
                    .put("direct", p.soundDirect)
                    .put("chats", p.soundChats)
                    .put("nodes", p.soundNodes)
                    .put("apps", p.soundApps)
            )
        }

        val hand = when {
            p.quietManualUntil == OmmeshAppPrefs.QUIET_MANUAL_FOREVER -> OmmeshAppPrefs.QUIET_HAND_ALWAYS
            p.quietManualUntil > 0L -> p.quietManualMode.takeIf { it != OmmeshAppPrefs.QUIET_HAND_OFF } ?: OmmeshAppPrefs.QUIET_HAND_HOUR
            else -> OmmeshAppPrefs.QUIET_HAND_OFF
        }
        val webUntil = if (p.quietManualUntil > 0L) p.quietManualUntil else 0L
        val daysList = p.nightDayIndices().sorted()
        val quietIsDefault = hand == OmmeshAppPrefs.QUIET_HAND_OFF &&
            webUntil == 0L &&
            !p.quietNightEnabled &&
            p.quietNightFromMin == OmmeshAppPrefs.DEFAULT_QUIET_FROM_MIN &&
            p.quietNightToMin == OmmeshAppPrefs.DEFAULT_QUIET_TO_MIN &&
            daysList == listOf(0, 1, 2, 3, 4, 5, 6) &&
            p.quietAwakeUntil == 0L &&
            p.quietAllowFavourites &&
            !p.quietAllowMentions
        if (includeDefaults || !quietIsDefault) {
            out.put(
                "quiet",
                JSONObject()
                    .put("hand", hand)
                    .put("until", webUntil)
                    .put("nightly", p.quietNightEnabled)
                    .put("from", p.quietNightFromMin)
                    .put("to", p.quietNightToMin)
                    .put("days", JSONArray(daysList))
                    .put("awake", p.quietAwakeUntil)
                    .put("favourites", p.quietAllowFavourites)
                    .put("mentions", p.quietAllowMentions)
            )
        }

        if (includeDefaults || !p.openAtUnread) out.put("openAtUnread", p.openAtUnread)
        if (includeDefaults || !p.largeEmoji) out.put("jumboEmoji", p.largeEmoji)
        if (includeDefaults || p.chatSortOrder != "latest" || p.chatChannelsFirst) {
            out.put(
                "chatOrder",
                JSONObject()
                    .put("order", p.chatSortOrder)
                    .put("channelsFirst", p.chatChannelsFirst)
            )
        }
        if (includeDefaults || p.previewMode != OmmeshAppPrefs.PREVIEW_AUTO) out.put("linkPreview", p.previewMode)
        if (includeDefaults || p.sendTries != OmmeshAppPrefs.DEFAULT_SEND_TRIES) out.put("sendTries", p.sendTries)

        val lookIsDefault = p.lookalikesExact && !p.lookalikesNear && !p.lookalikesCursive && p.readCyrillic
        if (includeDefaults || !lookIsDefault) {
            out.put(
                "lookalikes",
                JSONObject()
                    .put("on", p.lookalikesExact)
                    .put("near", p.lookalikesNear)
                    .put("cursive", p.lookalikesCursive)
                    .put("read", p.readCyrillic)
            )
        }
        if (includeDefaults || p.recentReactions.isNotEmpty()) {
            out.put("recentReactions", JSONArray(p.recentReactions.take(RECENT_REACTIONS_LIMIT)))
        }

        // Per-ID entries (`<family>:<id>`)
        for ((convId, bg) in p.chatBackgroundOverrides) {
            out.put("chatBackground:$convId", bg)
        }
        for ((convId, lvl) in p.perChatNoticeLevel) {
            out.put("chatLevel:$convId", lvl)
        }
        for ((convId, until) in p.muteUntil) {
            if (until > 0L) out.put("chatUntil:$convId", until)
        }
        for ((convId, sig) in p.perChatSound) {
            out.put("chatSound:$convId", sig)
        }
        for ((appId, lvl) in p.perAppNoticeLevel) {
            if (lvl != OmmeshAppPrefs.APP_LEVEL_INHERIT) out.put("appLevel:$appId", lvl)
        }
        for ((appId, sig) in p.perAppSound) {
            out.put("appSound:$appId", sig)
        }
        for (blockId in p.globalBlockedSenders) {
            val meta = p.blockedSenderMeta[blockId]
            val name = meta?.name ?: blockId.substringAfter(':')
            val at = meta?.at ?: 0L
            out.put("blocked:$blockId", JSONObject().put("name", name).put("at", at))
        }
        if (!activeRadioKey.isNullOrBlank()) {
            val owner = activeRadioKey.take(12)
            for ((convId, pin) in p.pinnedByRadio[activeRadioKey].orEmpty()) {
                if (pin.at == 0L) continue // skip untouched default Public pin
                val pinObj = JSONObject().put("at", pin.at)
                if (pin.name != null) pinObj.put("name", pin.name)
                out.put("pin:$owner/$convId", pinObj)
            }
        }
        return out.toString()
    }

    /**
     * Adopts settings from a Web `settingsSync.ts` / backup JSON snapshot, validating every value
     * strictly and returning the count of adopted entries.
     */
    fun adoptSyncSettingsJson(json: String, activeRadioKey: String? = null): Int {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return 0
        var written = 0
        update { prev ->
            var next = prev
            val keys = root.keys()
            while (keys.hasNext()) {
                val fullName = keys.next()
                val raw = root.opt(fullName) ?: continue
                val colonIdx = fullName.indexOf(':')
                if (colonIdx < 0) {
                    when (fullName) {
                        "theme" -> if (raw is String) {
                            if (raw == "system") {
                                next = next.copy(followSystemTheme = true)
                                written++
                            } else {
                                val mapped = REPLACED_THEMES[raw] ?: raw
                                if (mapped in VALID_THEME_IDS) {
                                    next = next.copy(themeId = mapped, followSystemTheme = false)
                                    written++
                                }
                            }
                        }
                        "background" -> if (raw is String) {
                            val bg = normalizeBackgroundOrNull(raw)
                            if (bg != null) {
                                next = next.copy(chatBackground = bg)
                                written++
                            }
                        }
                        "backgroundStrength" -> if (raw is Number) {
                            val v = raw.toInt()
                            if (v in 0..100) {
                                next = next.copy(bgStrength = v)
                                written++
                            }
                        }
                        "backgroundScale" -> if (raw is Number) {
                            val v = raw.toInt()
                            if (v in 80..160) {
                                next = next.copy(bgScale = v)
                                written++
                            }
                        }
                        "noticeDirect" -> if (raw is Boolean) {
                            next = next.copy(directEnabled = raw)
                            written++
                        }
                        "noticeChats" -> if (raw is String && raw in setOf("all", "mentions", "off")) {
                            next = next.copy(channelsLevel = raw)
                            written++
                        }
                        "noticeNodes" -> if (raw is String && raw in setOf("people", "all", "off")) {
                            next = next.copy(nodesLevel = raw)
                            written++
                        }
                        "noticeApps" -> if (raw is Boolean) {
                            next = next.copy(appsEnabled = raw)
                            written++
                        }
                        "sounds" -> if (raw is JSONObject) {
                            val d = validSignalOrNull(raw.optString("direct", ""))
                            val c = validSignalOrNull(raw.optString("chats", ""))
                            val n = validSignalOrNull(raw.optString("nodes", ""))
                            val aRaw = if (raw.has("apps") && !raw.isNull("apps")) validSignalOrNull(raw.optString("apps", "")) else next.soundApps
                            if (d != null && c != null && n != null && aRaw != null) {
                                next = next.copy(soundDirect = d, soundChats = c, soundNodes = n, soundApps = aRaw)
                                written++
                            }
                        }
                        "quiet" -> if (raw is JSONObject) {
                            val hand = raw.optString("hand", "")
                            val daysArr = raw.optJSONArray("days")
                            if (hand in setOf("off", "hour", "morning", "always") &&
                                raw.has("until") && raw.has("from") && raw.has("to") && raw.has("awake") &&
                                raw.has("nightly") && raw.has("favourites") && raw.has("mentions") &&
                                daysArr != null
                            ) {
                                val daySet = LinkedHashSet<Int>()
                                var daysValid = true
                                for (i in 0 until daysArr.length()) {
                                    val d = daysArr.optInt(i, -1)
                                    if (d !in 0..6) {
                                        daysValid = false
                                        break
                                    }
                                    daySet.add(d)
                                }
                                if (daysValid) {
                                    val untilMs = when (hand) {
                                        "always" -> OmmeshAppPrefs.QUIET_MANUAL_FOREVER
                                        "off" -> 0L
                                        else -> raw.optLong("until", 0L).coerceAtLeast(0L)
                                    }
                                    val (daysPreset, customDays) = classifyDaySet(daySet)
                                    next = next.copy(
                                        quietManualMode = hand,
                                        quietManualUntil = untilMs,
                                        quietNightEnabled = raw.optBoolean("nightly", false),
                                        quietNightFromMin = raw.optInt("from", OmmeshAppPrefs.DEFAULT_QUIET_FROM_MIN).coerceIn(0, 24 * 60 - 1),
                                        quietNightToMin = raw.optInt("to", OmmeshAppPrefs.DEFAULT_QUIET_TO_MIN).coerceIn(0, 24 * 60 - 1),
                                        quietNightDays = daysPreset,
                                        quietNightCustomDays = customDays,
                                        quietAwakeUntil = raw.optLong("awake", 0L).coerceAtLeast(0L),
                                        quietAllowFavourites = raw.optBoolean("favourites", true),
                                        quietAllowMentions = raw.optBoolean("mentions", false)
                                    )
                                    written++
                                }
                            }
                        }
                        "openAtUnread" -> if (raw is Boolean) {
                            next = next.copy(openAtUnread = raw)
                            written++
                        }
                        "jumboEmoji" -> if (raw is Boolean) {
                            next = next.copy(largeEmoji = raw)
                            written++
                        }
                        "chatOrder" -> if (raw is JSONObject) {
                            val order = raw.optString("order", "")
                            if (order in setOf("latest", "name", "unread") && raw.has("channelsFirst")) {
                                next = next.copy(
                                    chatSortOrder = order,
                                    chatChannelsFirst = raw.optBoolean("channelsFirst", false)
                                )
                                written++
                            }
                        }
                        "linkPreview" -> if (raw is String && raw in setOf("off", "tap", "auto")) {
                            next = next.copy(previewMode = raw)
                            written++
                        }
                        "sendTries" -> if (raw is Number) {
                            val v = raw.toInt()
                            if (v in OmmeshAppPrefs.SEND_TRIES_MIN..OmmeshAppPrefs.SEND_TRIES_MAX) {
                                next = next.copy(sendTries = v)
                                written++
                            }
                        }
                        "lookalikes" -> if (raw is JSONObject && raw.has("on") && raw.has("near")) {
                            next = next.copy(
                                lookalikesExact = raw.optBoolean("on", true),
                                lookalikesNear = raw.optBoolean("near", false),
                                lookalikesCursive = if (raw.has("cursive")) raw.optBoolean("cursive", false) else next.lookalikesCursive,
                                readCyrillic = if (raw.has("read")) raw.optBoolean("read", true) else next.readCyrillic
                            )
                            written++
                        }
                        "recentReactions" -> if (raw is JSONArray && raw.length() <= RECENT_REACTIONS_LIMIT) {
                            val list = ArrayList<String>(raw.length())
                            var ok = true
                            for (i in 0 until raw.length()) {
                                val item = raw.opt(i)
                                if (item is String && item.length <= 16) list.add(item) else {
                                    ok = false
                                    break
                                }
                            }
                            if (ok) {
                                next = next.copy(recentReactions = list)
                                written++
                            }
                        }
                    }
                } else {
                    val family = fullName.substring(0, colonIdx)
                    val id = fullName.substring(colonIdx + 1)
                    if (id.isEmpty()) continue
                    when (family) {
                        "chatBackground" -> if (raw is String) {
                            val bg = normalizeBackgroundOrNull(raw)
                            if (bg != null) {
                                next = next.copy(chatBackgroundOverrides = next.chatBackgroundOverrides + (id to bg))
                                written++
                            }
                        }
                        "chatLevel" -> if (raw is String && raw in setOf("all", "mentions", "off")) {
                            val muted = if (raw == "off") next.mutedChats + id else next.mutedChats - id
                            next = next.copy(
                                perChatNoticeLevel = next.perChatNoticeLevel + (id to raw),
                                mutedChats = muted
                            )
                            written++
                        }
                        "chatUntil" -> if (raw is Number) {
                            next = next.copy(muteUntil = next.muteUntil + (id to raw.toLong()))
                            written++
                        }
                        "chatSound" -> if (raw is String) {
                            val sig = validSignalOrNull(raw)
                            if (sig != null) {
                                next = next.copy(perChatSound = next.perChatSound + (id to sig))
                                written++
                            }
                        }
                        "appLevel" -> if (raw is String && raw in setOf("all", "silent", "off")) {
                            next = next.copy(perAppNoticeLevel = next.perAppNoticeLevel + (id to raw))
                            written++
                        }
                        "appSound" -> if (raw is String) {
                            val sig = validSignalOrNull(raw)
                            if (sig != null) {
                                next = next.copy(perAppSound = next.perAppSound + (id to sig))
                                written++
                            }
                        }
                        "blocked" -> if (raw is JSONObject) {
                            val normId = normalizeBlockId(id)
                            val bName = raw.optString("name", "")
                            if (normId != null && bName.isNotEmpty() && bName.length <= 64 && raw.has("at")) {
                                val at = raw.optLong("at", 0L)
                                next = next.copy(
                                    globalBlockedSenders = next.globalBlockedSenders + normId,
                                    blockedSenderMeta = next.blockedSenderMeta + (normId to BlockedSender(normId, bName, at))
                                )
                                written++
                            }
                        }
                        "pin" -> if (raw is JSONObject && !activeRadioKey.isNullOrBlank()) {
                            val slash = id.indexOf('/')
                            if (slash > 0 && id.substring(0, slash) == activeRadioKey.take(12) && raw.has("at")) {
                                val convId = id.substring(slash + 1)
                                val pinName = if (raw.has("name") && !raw.isNull("name")) raw.optString("name") else null
                                val mine = next.pinnedChatMap(activeRadioKey).toMutableMap()
                                mine[convId] = PinEntry(at = raw.optLong("at", 0L), name = pinName)
                                next = next.copy(pinnedByRadio = next.pinnedByRadio + (activeRadioKey to mine))
                                written++
                            }
                        }
                    }
                }
            }
            next
        }
        return written
    }

    // ---- Internal persistence & migration ----

    private fun sanitize(p: OmmeshAppPrefs): OmmeshAppPrefs {
        val resolvedLang = OmmeshI18n.resolve(p.language)
        return p.copy(
            themeId = normalizeThemeId(p.themeId),
            textScaleIdx = p.textScaleIdx.coerceIn(0, OmmeshAppPrefs.TEXT_SCALE_STEPS.lastIndex),
            chatBackground = normalizeBackground(p.chatBackground),
            bgStrength = p.bgStrength.coerceIn(0, 100),
            bgScale = p.bgScale.coerceIn(80, 160),
            unitPressure = normalizePressureUnit(p.unitPressure, resolvedLang),
            unitTemp = normalizeTempUnit(p.unitTemp),
            previewMode = normalizePreviewMode(p.previewMode),
            sendTries = p.sendTries.coerceIn(OmmeshAppPrefs.SEND_TRIES_MIN, OmmeshAppPrefs.SEND_TRIES_MAX),
            channelsLevel = normalizeChatLevel(p.channelsLevel),
            nodesLevel = normalizeNodeLevel(p.nodesLevel),
            soundDirect = normalizeSignal(p.soundDirect, OmmeshAppPrefs.SIGNAL_CHIRP),
            soundChats = normalizeSignal(p.soundChats, OmmeshAppPrefs.SIGNAL_CHIRP),
            soundNodes = normalizeSignal(p.soundNodes, OmmeshAppPrefs.SIGNAL_CHIRP),
            soundApps = normalizeSignal(p.soundApps, OmmeshAppPrefs.SIGNAL_HOP),
            quietNightFromMin = p.quietNightFromMin.coerceIn(0, 24 * 60 - 1),
            quietNightToMin = p.quietNightToMin.coerceIn(0, 24 * 60 - 1),
            quietNightDays = normalizeQuietDays(p.quietNightDays),
            rememberedBle = p.rememberedBle.take(REMEMBERED_LIMIT),
            rememberedTcp = p.rememberedTcp.take(REMEMBERED_LIMIT)
        )
    }

    private fun loadFromPrefs(sp: SharedPreferences): OmmeshAppPrefs {
        val all = sp.all
        val language = sp.getString(OmmeshI18n.PREF_KEY, OmmeshI18n.PREF_SYSTEM) ?: OmmeshI18n.PREF_SYSTEM
        val resolvedLang = OmmeshI18n.resolve(language)

        // Theme & appearance
        val themeId = normalizeThemeId(sp.getString(KEY_THEME_ID, OmmeshAppPrefs.DEFAULT_THEME_ID))
        val followSystemTheme = sp.getBoolean(KEY_THEME_FOLLOW_SYSTEM, false)
        val textScaleIdx = sp.getInt(KEY_TEXT_SCALE_IDX, OmmeshAppPrefs.DEFAULT_TEXT_SCALE_IDX)
            .coerceIn(0, OmmeshAppPrefs.TEXT_SCALE_STEPS.lastIndex)
        val followSystemTextSize = sp.getBoolean(KEY_TEXT_FOLLOW_SYSTEM, true)
        val largeEmoji = sp.getBoolean(KEY_LARGE_EMOJI, true)
        val holidaySnow = sp.getBoolean(KEY_HOLIDAY_SNOW, false)
        val chatBackground = when {
            sp.contains(KEY_CHAT_BACKGROUND) -> normalizeBackground(sp.getString(KEY_CHAT_BACKGROUND, null))
            sp.contains(KEY_CHAT_BACKDROP_LEGACY) -> if (sp.getBoolean(KEY_CHAT_BACKDROP_LEGACY, true)) "doodles" else "none"
            else -> OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND
        }
        val bgStrength = sp.getInt(KEY_BG_STRENGTH, OmmeshAppPrefs.DEFAULT_BG_STRENGTH).coerceIn(0, 100)
        val bgScale = sp.getInt(KEY_BG_SCALE, OmmeshAppPrefs.DEFAULT_BG_SCALE).coerceIn(80, 160)
        val bgOverrides = LinkedHashMap<String, String>()
        for ((k, v) in all) {
            if (k.startsWith(PREFIX_BG) && v is String && v != "default") {
                val convId = k.removePrefix(PREFIX_BG)
                if (convId.isNotEmpty()) bgOverrides[convId] = normalizeBackground(v)
            }
        }
        val unitPressure = if (sp.contains(KEY_UNIT_PRESSURE)) {
            normalizePressureUnit(sp.getString(KEY_UNIT_PRESSURE, null), resolvedLang)
        } else {
            defaultPressureUnitForLang(resolvedLang)
        }
        val unitTemp = normalizeTempUnit(sp.getString(KEY_UNIT_TEMP, OmmeshAppPrefs.UNIT_TEMP_C))

        // Lookalikes (migrate legacy homoglyphs_level / set_homoglyphs)
        val legacyHomoLevel = sp.getString(KEY_HOMOGLYPHS_LEVEL_LEGACY, null)
        val legacyHomoOn = sp.getBoolean(KEY_SET_HOMOGLYPHS_LEGACY, true)
        val lookalikesExact = if (sp.contains(KEY_LOOKALIKES_EXACT)) {
            sp.getBoolean(KEY_LOOKALIKES_EXACT, true)
        } else if (legacyHomoLevel != null) {
            legacyHomoLevel != "off"
        } else {
            legacyHomoOn
        }
        val lookalikesNear = if (sp.contains(KEY_LOOKALIKES_NEAR)) {
            sp.getBoolean(KEY_LOOKALIKES_NEAR, false)
        } else {
            legacyHomoLevel == "near" || legacyHomoLevel == "cursive"
        }
        val lookalikesCursive = if (sp.contains(KEY_LOOKALIKES_CURSIVE)) {
            sp.getBoolean(KEY_LOOKALIKES_CURSIVE, false)
        } else {
            legacyHomoLevel == "cursive"
        }
        val readCyrillic = sp.getBoolean(KEY_READ_CYRILLIC, true)

        // Previews (migrate legacy preview_mode / set_previews)
        val previewMode = when {
            sp.contains(KEY_PREVIEW_MODE) -> normalizePreviewMode(sp.getString(KEY_PREVIEW_MODE, null))
            sp.contains(KEY_SET_PREVIEWS_LEGACY) -> if (sp.getBoolean(KEY_SET_PREVIEWS_LEGACY, false)) {
                OmmeshAppPrefs.PREVIEW_AUTO
            } else {
                OmmeshAppPrefs.PREVIEW_TAP
            }
            else -> OmmeshAppPrefs.PREVIEW_AUTO
        }
        val openAtUnread = sp.getBoolean(KEY_OPEN_AT_UNREAD, true)
        val sendTries = sp.getInt(KEY_SEND_TRIES, OmmeshAppPrefs.DEFAULT_SEND_TRIES)
            .coerceIn(OmmeshAppPrefs.SEND_TRIES_MIN, OmmeshAppPrefs.SEND_TRIES_MAX)

        // Blocked senders (global JSON + migration of legacy per-conversation blocked_senders_*)
        val blockedSet = LinkedHashSet<String>()
        val blockedMeta = LinkedHashMap<String, BlockedSender>()
        sp.getString(KEY_BLOCKED_GLOBAL_JSON, null)?.let { raw ->
            runCatching {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val normId = normalizeBlockId(k) ?: continue
                    val entry = obj.optJSONObject(k)
                    val name = entry?.optString("name", "")?.ifBlank { normId.substringAfter(':') }
                        ?: normId.substringAfter(':')
                    val at = entry?.optLong("at", 0L) ?: 0L
                    blockedSet.add(normId)
                    blockedMeta[normId] = BlockedSender(normId, name, at)
                }
            }
        }
        for ((k, v) in all) {
            if (k.startsWith(PREFIX_BLOCKED_LEGACY) && k != KEY_BLOCKED_GLOBAL_JSON && v is Set<*>) {
                for (item in v) {
                    val rawName = item as? String ?: continue
                    val normId = normalizeBlockId(rawName) ?: continue
                    if (blockedSet.add(normId)) {
                        blockedMeta[normId] = BlockedSender(normId, rawName.trim(), 0L)
                    }
                }
            }
        }

        val chatSortOrder = when (sp.getString(KEY_CHAT_SORT_ORDER, "latest")?.lowercase(Locale.US)) {
            "name" -> "name"
            "unread" -> "unread"
            else -> "latest"
        }
        val chatChannelsFirst = sp.getBoolean(KEY_CHAT_CHANNELS_FIRST, false)
        val autoAddContacts = sp.getBoolean(KEY_AUTO_ADD_CONTACTS, true)
        val recentReactions = parseStringListJson(sp.getString(KEY_RECENT_REACTIONS_JSON, null))
            .take(RECENT_REACTIONS_LIMIT)

        // Notifications & sounds
        val notificationsEnabled = sp.getBoolean(KEY_SET_NOTIF, true)
        val directEnabled = sp.getBoolean(KEY_DIRECT_ENABLED, true)
        val channelsLevel = normalizeChatLevel(sp.getString(KEY_CHANNELS_LEVEL, OmmeshAppPrefs.LEVEL_ALL))
        val nodesLevel = normalizeNodeLevel(sp.getString(KEY_NODES_LEVEL, OmmeshAppPrefs.NODE_LEVEL_PEOPLE))
        val appsEnabled = sp.getBoolean(KEY_APPS_ENABLED, true)
        val perAppNoticeLevel = parseStringMapJson(sp.getString(KEY_APP_LEVELS_JSON, null))
            .mapValues { normalizeAppNoticeLevel(it.value) }
            .filterValues { it != OmmeshAppPrefs.APP_LEVEL_INHERIT }
        val perAppSound = parseStringMapJson(sp.getString(KEY_APP_SOUNDS_JSON, null))
            .mapValues { normalizeSignal(it.value) }
        val notifyVibrate = sp.getBoolean(KEY_SET_VIBRATE, true)

        val legacySoundEnabled = sp.getBoolean(KEY_SET_SOUND_LEGACY, true)
        val legacyTone = if (!legacySoundEnabled) {
            OmmeshAppPrefs.SIGNAL_NONE
        } else {
            normalizeSignal(sp.getString(KEY_NOTIFY_TONE_LEGACY, OmmeshAppPrefs.SIGNAL_CHIRP))
        }
        val soundDirect = if (sp.contains(KEY_SOUND_DIRECT)) {
            normalizeSignal(sp.getString(KEY_SOUND_DIRECT, null), OmmeshAppPrefs.SIGNAL_CHIRP)
        } else legacyTone
        val soundChats = if (sp.contains(KEY_SOUND_CHATS)) {
            normalizeSignal(sp.getString(KEY_SOUND_CHATS, null), OmmeshAppPrefs.SIGNAL_CHIRP)
        } else legacyTone
        val soundNodes = if (sp.contains(KEY_SOUND_NODES)) {
            normalizeSignal(sp.getString(KEY_SOUND_NODES, null), OmmeshAppPrefs.SIGNAL_CHIRP)
        } else legacyTone
        val soundApps = if (sp.contains(KEY_SOUND_APPS)) {
            normalizeSignal(sp.getString(KEY_SOUND_APPS, null), OmmeshAppPrefs.SIGNAL_HOP)
        } else if (!legacySoundEnabled) {
            OmmeshAppPrefs.SIGNAL_NONE
        } else {
            OmmeshAppPrefs.SIGNAL_HOP
        }

        val perChatNoticeLevel = LinkedHashMap<String, String>()
        val perChatSound = LinkedHashMap<String, String>()
        val muteUntil = LinkedHashMap<String, Long>()
        for ((k, v) in all) {
            when {
                k.startsWith(PREFIX_NOTICE) &&
                    k != KEY_DIRECT_ENABLED && k != KEY_CHANNELS_LEVEL && k != KEY_NODES_LEVEL &&
                    k != KEY_APPS_ENABLED && k != KEY_APP_LEVELS_JSON && k != KEY_APP_SOUNDS_JSON &&
                    v is String && v != "default" -> {
                    val convId = k.removePrefix(PREFIX_NOTICE)
                    if (convId.isNotEmpty()) perChatNoticeLevel[convId] = normalizeChatLevel(v)
                }
                k.startsWith(PREFIX_CHAT_SOUND) && v is String && v != "default" -> {
                    val convId = k.removePrefix(PREFIX_CHAT_SOUND)
                    if (convId.isNotEmpty()) perChatSound[convId] = normalizeSignal(v)
                }
                k.startsWith(PREFIX_SOUND_LEGACY) &&
                    !k.startsWith("sound_kind_") && v is String && v != "default" -> {
                    val convId = k.removePrefix(PREFIX_SOUND_LEGACY)
                    if (convId.isNotEmpty() && convId !in perChatSound) {
                        perChatSound[convId] = normalizeSignal(v)
                    }
                }
                k.startsWith(PREFIX_MUTE_UNTIL) && v is Long && v > 0L -> {
                    val convId = k.removePrefix(PREFIX_MUTE_UNTIL)
                    if (convId.isNotEmpty()) muteUntil[convId] = v
                }
            }
        }
        val mutedChats = sp.getStringSet(KEY_MUTED_CHATS, emptySet())?.toSet().orEmpty()

        // Quiet hours
        val rawQuietUntil = sp.getLong(KEY_QUIET_UNTIL, 0L)
        val quietManualUntil = when {
            rawQuietUntil == OmmeshAppPrefs.QUIET_MANUAL_FOREVER || rawQuietUntil >= Long.MAX_VALUE / 2 ->
                OmmeshAppPrefs.QUIET_MANUAL_FOREVER
            rawQuietUntil > 0L -> rawQuietUntil
            else -> 0L
        }
        val quietManualMode = sp.getString(KEY_QUIET_MODE, null)?.takeIf {
            it in setOf("off", "hour", "morning", "always")
        } ?: when {
            quietManualUntil == OmmeshAppPrefs.QUIET_MANUAL_FOREVER -> OmmeshAppPrefs.QUIET_HAND_ALWAYS
            quietManualUntil > 0L -> OmmeshAppPrefs.QUIET_HAND_HOUR
            else -> OmmeshAppPrefs.QUIET_HAND_OFF
        }
        val quietNightEnabled = sp.getBoolean(KEY_QUIET_NIGHT_ON, false)
        val quietNightFromMin = sp.getInt(KEY_QUIET_NIGHT_FROM, OmmeshAppPrefs.DEFAULT_QUIET_FROM_MIN)
            .coerceIn(0, 24 * 60 - 1)
        val quietNightToMin = sp.getInt(KEY_QUIET_NIGHT_TO, OmmeshAppPrefs.DEFAULT_QUIET_TO_MIN)
            .coerceIn(0, 24 * 60 - 1)
        val quietNightDays = normalizeQuietDays(sp.getString(KEY_QUIET_NIGHT_DAYS, OmmeshAppPrefs.QUIET_DAYS_ALL))
        val quietNightCustomDays = parseIntSetJson(sp.getString(KEY_QUIET_NIGHT_CUSTOM_DAYS, null))
        val quietAwakeUntil = sp.getLong(KEY_QUIET_AWAKE_UNTIL, 0L).coerceAtLeast(0L)
        val quietAllowFavourites = sp.getBoolean(KEY_QUIET_ALLOW_FAV, true)
        val quietAllowMentions = sp.getBoolean(KEY_QUIET_ALLOW_MENTIONS, false)

        // Connection & remembered radios
        val autoConnect = sp.getBoolean(KEY_AUTO_CONNECT, true)
        val shareRadioEnabled = sp.getBoolean(KEY_SHARE_RADIO, false)
        val sharedSettingsEnabled = sp.getBoolean(KEY_SHARED_SETTINGS, true)
        val rememberedBle = parseRememberedBleJson(sp.getString(KEY_REMEMBERED_BLE_JSON, null))
        val rememberedTcp = parseRememberedTcp(
            sp.getString(KEY_REMEMBERED_TCP_JSON, null),
            sp.getStringSet(KEY_REMEMBERED_TCP_LEGACY, null)
        )

        // Per-radio state
        val pinnedByRadio = parsePinsByRadioJson(sp.getString(KEY_PINS_BY_RADIO_JSON, null))
        val followPhoneByRadio = parseStringListJson(sp.getString(KEY_FOLLOW_PHONE_JSON, null)).toSet()
        val tidyRuleDaysByRadio = parseIntMapJson(sp.getString(KEY_TIDY_RULE_JSON, null))
        val lastBackupAtByRadio = parseLongMapJson(sp.getString(KEY_LAST_BACKUP_JSON, null))
        val seenNewsVersion = sp.getString(KEY_SEEN_NEWS_VERSION, null)?.ifBlank { null }

        return OmmeshAppPrefs(
            themeId = themeId,
            followSystemTheme = followSystemTheme,
            textScaleIdx = textScaleIdx,
            followSystemTextSize = followSystemTextSize,
            largeEmoji = largeEmoji,
            holidaySnow = holidaySnow,
            chatBackground = chatBackground,
            bgStrength = bgStrength,
            bgScale = bgScale,
            chatBackgroundOverrides = bgOverrides,
            unitPressure = unitPressure,
            unitTemp = unitTemp,
            language = language,
            lookalikesExact = lookalikesExact,
            lookalikesNear = lookalikesNear,
            lookalikesCursive = lookalikesCursive,
            readCyrillic = readCyrillic,
            previewMode = previewMode,
            openAtUnread = openAtUnread,
            sendTries = sendTries,
            globalBlockedSenders = blockedSet,
            blockedSenderMeta = blockedMeta,
            chatSortOrder = chatSortOrder,
            chatChannelsFirst = chatChannelsFirst,
            autoAddContacts = autoAddContacts,
            recentReactions = recentReactions,
            notificationsEnabled = notificationsEnabled,
            directEnabled = directEnabled,
            channelsLevel = channelsLevel,
            nodesLevel = nodesLevel,
            appsEnabled = appsEnabled,
            perAppNoticeLevel = perAppNoticeLevel,
            perAppSound = perAppSound,
            notifyVibrate = notifyVibrate,
            soundDirect = soundDirect,
            soundChats = soundChats,
            soundNodes = soundNodes,
            soundApps = soundApps,
            perChatNoticeLevel = perChatNoticeLevel,
            perChatSound = perChatSound,
            quietManualUntil = quietManualUntil,
            quietManualMode = quietManualMode,
            quietNightEnabled = quietNightEnabled,
            quietNightFromMin = quietNightFromMin,
            quietNightToMin = quietNightToMin,
            quietNightDays = quietNightDays,
            quietNightCustomDays = quietNightCustomDays,
            quietAwakeUntil = quietAwakeUntil,
            quietAllowFavourites = quietAllowFavourites,
            quietAllowMentions = quietAllowMentions,
            autoConnect = autoConnect,
            shareRadioEnabled = shareRadioEnabled,
            sharedSettingsEnabled = sharedSettingsEnabled,
            rememberedBle = rememberedBle,
            rememberedTcp = rememberedTcp,
            pinnedByRadio = pinnedByRadio,
            mutedChats = mutedChats,
            muteUntil = muteUntil,
            followPhoneByRadio = followPhoneByRadio,
            tidyRuleDaysByRadio = tidyRuleDaysByRadio,
            lastBackupAtByRadio = lastBackupAtByRadio,
            seenNewsVersion = seenNewsVersion
        )
    }

    private fun writeToPrefsLocked(sp: SharedPreferences, p: OmmeshAppPrefs) {
        internalWriteDepth++
        try {
            val existingKeys = sp.all.keys.toList()
            val ed = sp.edit()

            // Remove stale dynamic prefix keys before rewriting current ones
            for (k in existingKeys) {
                when {
                    k.startsWith(PREFIX_BG) -> ed.remove(k)
                    k.startsWith(PREFIX_NOTICE) &&
                        k != KEY_DIRECT_ENABLED && k != KEY_CHANNELS_LEVEL && k != KEY_NODES_LEVEL &&
                        k != KEY_APPS_ENABLED && k != KEY_APP_LEVELS_JSON && k != KEY_APP_SOUNDS_JSON -> ed.remove(k)
                    k.startsWith(PREFIX_CHAT_SOUND) -> ed.remove(k)
                    k.startsWith(PREFIX_MUTE_UNTIL) -> ed.remove(k)
                }
            }

            // Theme & appearance
            ed.putString(KEY_THEME_ID, p.themeId)
            ed.putBoolean(KEY_THEME_FOLLOW_SYSTEM, p.followSystemTheme)
            ed.putInt(KEY_TEXT_SCALE_IDX, p.textScaleIdx)
            ed.putBoolean(KEY_TEXT_FOLLOW_SYSTEM, p.followSystemTextSize)
            ed.putBoolean(KEY_LARGE_EMOJI, p.largeEmoji)
            ed.putBoolean(KEY_HOLIDAY_SNOW, p.holidaySnow)
            ed.putString(KEY_CHAT_BACKGROUND, p.chatBackground)
            ed.putBoolean(KEY_CHAT_BACKDROP_LEGACY, p.chatBackground != "none")
            ed.putInt(KEY_BG_STRENGTH, p.bgStrength)
            ed.putInt(KEY_BG_SCALE, p.bgScale)
            for ((convId, bg) in p.chatBackgroundOverrides) {
                ed.putString(PREFIX_BG + convId, bg)
            }
            ed.putString(KEY_UNIT_PRESSURE, p.unitPressure)
            ed.putString(KEY_UNIT_TEMP, p.unitTemp)
            ed.putString(OmmeshI18n.PREF_KEY, p.language)

            // Messages & blocked
            ed.putBoolean(KEY_LOOKALIKES_EXACT, p.lookalikesExact)
            ed.putBoolean(KEY_LOOKALIKES_NEAR, p.lookalikesNear)
            ed.putBoolean(KEY_LOOKALIKES_CURSIVE, p.lookalikesCursive)
            ed.putBoolean(KEY_SET_HOMOGLYPHS_LEGACY, p.lookalikesExact || p.lookalikesNear || p.lookalikesCursive)
            ed.putString(
                KEY_HOMOGLYPHS_LEVEL_LEGACY,
                when {
                    p.lookalikesCursive -> "cursive"
                    p.lookalikesNear -> "near"
                    p.lookalikesExact -> "exact"
                    else -> "off"
                }
            )
            ed.putBoolean(KEY_READ_CYRILLIC, p.readCyrillic)
            ed.putString(KEY_PREVIEW_MODE, p.previewMode)
            ed.putBoolean(KEY_SET_PREVIEWS_LEGACY, p.previewMode == OmmeshAppPrefs.PREVIEW_AUTO)
            ed.putBoolean(KEY_OPEN_AT_UNREAD, p.openAtUnread)
            ed.putInt(KEY_SEND_TRIES, p.sendTries)

            val blockedObj = JSONObject()
            for (id in p.globalBlockedSenders) {
                val meta = p.blockedSenderMeta[id]
                blockedObj.put(
                    id,
                    JSONObject()
                        .put("name", meta?.name ?: id.substringAfter(':'))
                        .put("at", meta?.at ?: 0L)
                )
            }
            ed.putString(KEY_BLOCKED_GLOBAL_JSON, blockedObj.toString())
            ed.putString(KEY_CHAT_SORT_ORDER, p.chatSortOrder)
            ed.putBoolean(KEY_CHAT_CHANNELS_FIRST, p.chatChannelsFirst)
            ed.putBoolean(KEY_AUTO_ADD_CONTACTS, p.autoAddContacts)
            ed.putString(KEY_RECENT_REACTIONS_JSON, JSONArray(p.recentReactions).toString())

            // Notifications & quiet hours
            ed.putBoolean(KEY_SET_NOTIF, p.notificationsEnabled)
            ed.putBoolean(KEY_DIRECT_ENABLED, p.directEnabled)
            ed.putString(KEY_CHANNELS_LEVEL, p.channelsLevel)
            ed.putString(KEY_NODES_LEVEL, p.nodesLevel)
            ed.putBoolean(KEY_APPS_ENABLED, p.appsEnabled)
            ed.putString(KEY_APP_LEVELS_JSON, JSONObject(p.perAppNoticeLevel).toString())
            ed.putString(KEY_APP_SOUNDS_JSON, JSONObject(p.perAppSound).toString())
            ed.putBoolean(KEY_SET_VIBRATE, p.notifyVibrate)
            ed.putString(KEY_SOUND_DIRECT, p.soundDirect)
            ed.putString(KEY_SOUND_CHATS, p.soundChats)
            ed.putString(KEY_SOUND_NODES, p.soundNodes)
            ed.putString(KEY_SOUND_APPS, p.soundApps)
            ed.putBoolean(KEY_SET_SOUND_LEGACY, p.soundDirect != OmmeshAppPrefs.SIGNAL_NONE || p.soundChats != OmmeshAppPrefs.SIGNAL_NONE)
            ed.putString(KEY_NOTIFY_TONE_LEGACY, p.soundDirect)

            for ((convId, lvl) in p.perChatNoticeLevel) {
                ed.putString(PREFIX_NOTICE + convId, lvl)
            }
            for ((convId, sig) in p.perChatSound) {
                ed.putString(PREFIX_CHAT_SOUND + convId, sig)
            }
            ed.putStringSet(KEY_MUTED_CHATS, p.mutedChats)
            for ((convId, until) in p.muteUntil) {
                if (until > 0L) ed.putLong(PREFIX_MUTE_UNTIL + convId, until)
            }

            ed.putLong(KEY_QUIET_UNTIL, p.quietManualUntil)
            ed.putString(KEY_QUIET_MODE, p.quietManualMode)
            ed.putBoolean(KEY_QUIET_NIGHT_ON, p.quietNightEnabled)
            ed.putInt(KEY_QUIET_NIGHT_FROM, p.quietNightFromMin)
            ed.putInt(KEY_QUIET_NIGHT_TO, p.quietNightToMin)
            ed.putString(KEY_QUIET_NIGHT_DAYS, p.quietNightDays)
            if (p.quietNightCustomDays != null) {
                ed.putString(KEY_QUIET_NIGHT_CUSTOM_DAYS, JSONArray(p.quietNightCustomDays.sorted()).toString())
            } else {
                ed.remove(KEY_QUIET_NIGHT_CUSTOM_DAYS)
            }
            ed.putLong(KEY_QUIET_AWAKE_UNTIL, p.quietAwakeUntil)
            ed.putBoolean(KEY_QUIET_ALLOW_FAV, p.quietAllowFavourites)
            ed.putBoolean(KEY_QUIET_ALLOW_MENTIONS, p.quietAllowMentions)

            // Connection & sync
            ed.putBoolean(KEY_AUTO_CONNECT, p.autoConnect)
            ed.putBoolean(KEY_SHARE_RADIO, p.shareRadioEnabled)
            ed.putBoolean(KEY_SHARED_SETTINGS, p.sharedSettingsEnabled)
            ed.putString(KEY_REMEMBERED_BLE_JSON, encodeRememberedBleJson(p.rememberedBle))
            ed.putString(KEY_REMEMBERED_TCP_JSON, encodeRememberedTcpJson(p.rememberedTcp))
            ed.putStringSet(KEY_REMEMBERED_TCP_LEGACY, p.rememberedTcp.map { "${it.host}:${it.port}" }.toSet())

            // Per-radio state
            ed.putString(KEY_PINS_BY_RADIO_JSON, encodePinsByRadioJson(p.pinnedByRadio))
            ed.putString(KEY_FOLLOW_PHONE_JSON, JSONArray(p.followPhoneByRadio.toList()).toString())
            ed.putString(KEY_TIDY_RULE_JSON, encodeIntMapJson(p.tidyRuleDaysByRadio))
            ed.putString(KEY_LAST_BACKUP_JSON, encodeLongMapJson(p.lastBackupAtByRadio))
            if (p.seenNewsVersion != null) ed.putString(KEY_SEEN_NEWS_VERSION, p.seenNewsVersion)
            else ed.remove(KEY_SEEN_NEWS_VERSION)

            ed.apply()
        } finally {
            internalWriteDepth--
        }
    }

    private fun normalizeBackgroundOrNull(raw: String): String? {
        val trimmed = raw.trim().lowercase(Locale.US)
        if (trimmed in OmmeshAppPrefs.CHAT_BACKGROUNDS) return trimmed
        return LEGACY_BACKGROUNDS[trimmed]
    }

    private fun validSignalOrNull(raw: String): String? {
        val s = raw.trim().lowercase(Locale.US)
        return when (s) {
            "ack" -> OmmeshAppPrefs.SIGNAL_ROGER
            in OmmeshAppPrefs.VALID_SIGNALS -> s
            else -> null
        }
    }

    private fun classifyDaySet(days: Set<Int>): Pair<String, Set<Int>?> = when (days) {
        setOf(0, 1, 2, 3, 4, 5, 6) -> OmmeshAppPrefs.QUIET_DAYS_ALL to null
        setOf(1, 2, 3, 4, 5) -> OmmeshAppPrefs.QUIET_DAYS_WEEKDAYS to null
        setOf(0, 6) -> OmmeshAppPrefs.QUIET_DAYS_WEEKENDS to null
        else -> OmmeshAppPrefs.QUIET_DAYS_ALL to days
    }

    private fun parseStringListJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.optString(it) }.filter { it.isNotEmpty() }
        }.getOrElse { emptyList() }
    }

    private fun parseStringMapJson(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) map[k] = v
            }
            map
        }.getOrElse { emptyMap() }
    }

    private fun parseIntSetJson(raw: String?): Set<Int>? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val arr = JSONArray(raw)
            val set = LinkedHashSet<Int>()
            for (i in 0 until arr.length()) {
                val d = arr.optInt(i, -1)
                if (d in 0..6) set.add(d)
            }
            set
        }.getOrNull()
    }

    private fun parseIntMapJson(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optInt(k, 0)
                if (v > 0) map[k] = v
            }
            map
        }.getOrElse { emptyMap() }
    }

    private fun encodeIntMapJson(map: Map<String, Int>): String {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        return obj.toString()
    }

    private fun parseLongMapJson(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, 0L)
                if (v > 0L) map[k] = v
            }
            map
        }.getOrElse { emptyMap() }
    }

    private fun encodeLongMapJson(map: Map<String, Long>): String {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        return obj.toString()
    }

    private fun parseRememberedBleJson(raw: String?): List<RememberedRadio> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val addr = o.optString("address", "").trim()
                    if (addr.isEmpty()) continue
                    add(
                        RememberedRadio(
                            address = addr,
                            name = o.optString("name", addr),
                            detail = if (o.isNull("detail")) null else o.optString("detail", "").ifBlank { null },
                            rssi = if (o.has("rssi") && !o.isNull("rssi")) o.optInt("rssi") else null,
                            radioKey = if (o.isNull("radioKey")) null else o.optString("radioKey", "").ifBlank { null },
                            isRelay = o.optBoolean("isRelay", false)
                        )
                    )
                }
            }.take(REMEMBERED_LIMIT)
        }.getOrElse { emptyList() }
    }

    private fun encodeRememberedBleJson(list: List<RememberedRadio>): String {
        val arr = JSONArray()
        for (r in list.take(REMEMBERED_LIMIT)) {
            arr.put(
                JSONObject()
                    .put("address", r.address)
                    .put("name", r.name)
                    .put("detail", r.detail ?: JSONObject.NULL)
                    .put("rssi", r.rssi ?: JSONObject.NULL)
                    .put("radioKey", r.radioKey ?: JSONObject.NULL)
                    .put("isRelay", r.isRelay)
            )
        }
        return arr.toString()
    }

    private fun parseRememberedTcp(rawJson: String?, legacySet: Set<String>?): List<RememberedTcp> {
        if (!rawJson.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = JSONArray(rawJson)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val host = o.optString("host", "").trim()
                        val port = o.optInt("port", DEFAULT_TCP_PORT)
                        if (host.isEmpty() || port !in 1..65535) continue
                        val id = o.optString("id", "").ifBlank { formatTcpAddress(host, port) }
                        add(
                            RememberedTcp(
                                id = id,
                                host = host,
                                port = port,
                                name = o.optString("name", id).ifBlank { id },
                                radioKey = if (o.isNull("radioKey")) null else o.optString("radioKey", "").ifBlank { null }
                            )
                        )
                    }
                }.take(REMEMBERED_LIMIT)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        if (legacySet.isNullOrEmpty()) return emptyList()
        return legacySet.sorted().mapNotNull { entry ->
            val addr = parseTcpAddress(entry) ?: return@mapNotNull null
            val id = formatTcpAddress(addr.host, addr.port)
            RememberedTcp(id = id, host = addr.host, port = addr.port, name = id, radioKey = null)
        }.take(REMEMBERED_LIMIT)
    }

    private fun encodeRememberedTcpJson(list: List<RememberedTcp>): String {
        val arr = JSONArray()
        for (t in list.take(REMEMBERED_LIMIT)) {
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("host", t.host)
                    .put("port", t.port)
                    .put("name", t.name)
                    .put("radioKey", t.radioKey ?: JSONObject.NULL)
            )
        }
        return arr.toString()
    }

    private fun parsePinsByRadioJson(raw: String?): Map<String, Map<String, PinEntry>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, Map<String, PinEntry>>()
            val radios = root.keys()
            while (radios.hasNext()) {
                val rk = radios.next()
                val radioObj = root.optJSONObject(rk) ?: continue
                val map = LinkedHashMap<String, PinEntry>()
                val convs = radioObj.keys()
                while (convs.hasNext()) {
                    val cid = convs.next()
                    val pinObj = radioObj.optJSONObject(cid) ?: continue
                    val name = if (pinObj.has("name") && !pinObj.isNull("name")) pinObj.optString("name") else null
                    map[cid] = PinEntry(at = pinObj.optLong("at", 0L), name = name)
                }
                result[rk] = map
            }
            result
        }.getOrElse { emptyMap() }
    }

    private fun encodePinsByRadioJson(map: Map<String, Map<String, PinEntry>>): String {
        val root = JSONObject()
        for ((rk, pins) in map) {
            val rObj = JSONObject()
            for ((cid, pin) in pins) {
                val pObj = JSONObject().put("at", pin.at)
                if (pin.name != null) pObj.put("name", pin.name)
                rObj.put(cid, pObj)
            }
            root.put(rk, rObj)
        }
        return root.toString()
    }
}
