package dev.cm4ker.meshnet.app.session

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import dev.cm4ker.meshnet.app.attachments.AttachmentsEngine
import dev.cm4ker.meshnet.app.routing.NeighbourSort
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.ui.theme.AllOmmeshThemes
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * Pure LWW timestamped settings synchronization engine ported 1-to-1 from
 * `apps/web/src/lib/settingsSync.ts`.
 *
 * Wire format over `PEER_ENTRY` (`0xF1 0x01`):
 * - Key: `s:<key>` (singleton) or `s:<key>:<id>` (per-chat / per-node / per-app entry)
 * - Value: UTF-8 JSON `[time, value]`, with `value = null` for a per-ID entry reset to default.
 *
 * Rules:
 * - Later timestamp wins; on exact tie, `"phone"` wins over `"computer"`.
 * - An entry never touched here yet but away from its default has dawn-of-time timestamp `1`.
 * - A local change is dated `max(now, prevTime + 1)` so a lagging clock still beats what it follows.
 * - While `enabled()` is false, incoming peer settings are stored in `held` and applied on `resume()`.
 */
class SettingsSyncEngine(private val host: Host) {
    interface OneSetting {
        val key: String
        val fallback: Any?
        /** Whether backup snapshots include this setting; false keeps S3 secrets out of backups. */
        val includeInBackup: Boolean get() = true
        fun read(): Any?
        fun write(value: Any?)
        fun valid(value: Any?): Boolean
    }

    interface ManySetting {
        val key: String
        fun entries(): Map<String, Any?>?
        fun write(id: String, value: Any?)
        fun valid(value: Any?): Boolean
        fun untouched(value: Any?): Boolean = false
        fun scope(): String = ""
    }

    interface Host {
        /** `"phone"` or `"computer"` when connected through a shared-radio relay; `null` otherwise. */
        fun side(): String?
        /** Sends `s:<name>` + UTF-8 JSON `[time, value]` to the peer. */
        fun tell(key: String, value: ByteArray)
        /** Whether shared settings sync is enabled on this device. */
        fun enabled(): Boolean
        fun loadTimes(): Map<String, Long>
        fun saveTimes(times: Map<String, Long>)
        fun loadHeld(): Map<String, String>
        fun saveHeld(held: Map<String, String>)
        fun now(): Long = System.currentTimeMillis()
    }

    private val lock = Any()
    private val ones = LinkedHashMap<String, OneSetting>()
    private val manys = LinkedHashMap<String, ManySetting>()
    private val seen = LinkedHashMap<String, String>()
    private val scopes = LinkedHashMap<String, String>()
    private val times = LinkedHashMap<String, Long>().apply { putAll(host.loadTimes()) }
    private val held = LinkedHashMap<String, String>().apply { putAll(host.loadHeld()) }

    fun share(one: OneSetting) = synchronized(lock) {
        ones[one.key] = one
        seen[one.key] = canonicalJson(one.read())
    }

    fun shareEach(many: ManySetting) = synchronized(lock) {
        manys[many.key] = many
        baselineLocked(many)
    }

    /** Re-baselines any per-ID setting whose scope (e.g. active radio key) has changed. */
    fun syncScopes() = synchronized(lock) {
        for (many in manys.values) {
            val curScope = many.scope()
            if (scopes[many.key] != curScope) {
                baselineLocked(many)
            }
        }
    }

    /** Compares every registered setting with the last seen value; timestamps and sends changes. */
    fun look() {
        val toTell = ArrayList<Pair<String, ByteArray>>()
        synchronized(lock) {
            val changed = ArrayList<String>()
            for (one in ones.values) {
                val value = canonicalJson(one.read())
                if (seen[one.key] == value) continue
                seen[one.key] = value
                changed.add(one.key)
            }
            for (many in manys.values) {
                val curScope = many.scope()
                if (scopes[many.key] != curScope) {
                    baselineLocked(many)
                    continue
                }
                val entries = many.entries() ?: continue
                val prefix = "${many.key}:"
                val ids = LinkedHashSet<String>(entries.keys)
                for (name in seen.keys) {
                    if (name.startsWith(prefix)) ids.add(name.substring(prefix.length))
                }
                for (id in ids) {
                    val name = prefix + id
                    val has = entries.containsKey(id)
                    val value = if (has) canonicalJson(entries[id]) else "null"
                    if ((seen[name] ?: "null") == value) continue
                    if (!has) seen.remove(name) else seen[name] = value
                    changed.add(name)
                }
            }
            if (changed.isEmpty()) return
            val now = host.now()
            for (name in changed) {
                val prev = times[name] ?: 0L
                times[name] = maxOf(now, prev + 1L)
            }
            host.saveTimes(LinkedHashMap(times))
            if (carryingLocked()) {
                for (name in changed) {
                    toTell.add(buildTellLocked(name))
                }
            }
        }
        for ((k, v) in toTell) host.tell(k, v)
    }

    /** Sends every setting that has ever been changed (or differs from default) so the peer catches up. */
    fun tellAll() {
        val toTell = ArrayList<Pair<String, ByteArray>>()
        synchronized(lock) {
            if (!carryingLocked()) return
            val names = LinkedHashSet<String>(ones.keys)
            for (many in manys.values) {
                for (id in many.entries()?.keys.orEmpty()) {
                    names.add("${many.key}:$id")
                }
            }
            // Entries reset back to default still carry a timestamp in `times`.
            for (name in times.keys) {
                if (splitName(name).second != null) names.add(name)
            }
            for (name in names) {
                if (timeOfLocked(name) > 0L) {
                    toTell.add(buildTellLocked(name))
                }
            }
        }
        for ((k, v) in toTell) host.tell(k, v)
    }

    /** Applies all entries held while sharing was disabled, then broadcasts local changes to the peer. */
    fun resume() {
        val drained: List<Pair<String, String>>
        synchronized(lock) {
            drained = held.entries.map { it.key to it.value }
            held.clear()
            host.saveHeld(emptyMap())
        }
        for ((name, text) in drained) {
            take(SETTING_PREFIX + name, text.toByteArray(Charsets.UTF_8))
        }
        tellAll()
    }

    /** Applies a single incoming `PEER_ENTRY` (`s:<name>` -> JSON `[time, value]`) if it wins LWW. */
    fun take(key: String, value: ByteArray) {
        if (!key.startsWith(SETTING_PREFIX)) return
        val name = key.substring(SETTING_PREFIX.length)
        if (name.isEmpty()) return
        val text = String(value, Charsets.UTF_8)

        synchronized(lock) {
            if (!host.enabled()) {
                held[name] = text
                host.saveHeld(LinkedHashMap(held))
                return
            }
            val parsed = runCatching { JSONTokener(text).nextValue() }.getOrNull()
            if (parsed !is JSONArray || parsed.length() != 2) return
            val rawAt = parsed.opt(0)
            if (rawAt !is Number) return
            val at = rawAt.toLong()
            val theirs: Any? = if (parsed.isNull(1)) null else parsed.opt(1)

            val mine = timeOfLocked(name)
            // Two changes as old as each other: the phone's stands.
            if (at < mine || (at == mine && host.side() != "computer")) return

            val (family, id) = splitName(name)
            if (canonicalJson(theirs) != canonicalJson(currentLocked(name))) {
                if (id == null) {
                    val one = ones[family] ?: return
                    if (!one.valid(theirs)) return
                    one.write(theirs)
                    seen[name] = canonicalJson(one.read())
                } else {
                    val many = manys[family] ?: return
                    if (theirs != null && !many.valid(theirs)) return
                    many.write(id, theirs)
                    val cur = many.entries()?.get(id)
                    if (cur == null) seen.remove(name) else seen[name] = canonicalJson(cur)
                }
            } else if (!ones.containsKey(family) && !manys.containsKey(family)) {
                return
            }
            times[name] = at
            host.saveTimes(LinkedHashMap(times))
        }
    }

    /** Exports non-default settings in the exact Web backup/settings snapshot JSON shape. */
    fun snapshot(): JSONObject = synchronized(lock) {
        val out = JSONObject()
        for (one in ones.values) {
            if (!one.includeInBackup) continue
            val v = one.read()
            if (canonicalJson(v) != canonicalJson(one.fallback)) {
                out.put(one.key, v ?: JSONObject.NULL)
            }
        }
        for (many in manys.values) {
            for ((id, v) in many.entries().orEmpty()) {
                if (!many.untouched(v)) {
                    out.put("${many.key}:$id", v ?: JSONObject.NULL)
                }
            }
        }
        out
    }

    /** Adopts settings from a snapshot JSON object, returning how many valid entries were written. */
    fun adopt(values: JSONObject): Int = synchronized(lock) {
        var written = 0
        val keys = values.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val raw: Any? = if (values.isNull(name)) null else values.opt(name)
            val (family, id) = splitName(name)
            if (id == null) {
                val one = ones[family] ?: continue
                if (!one.includeInBackup || !one.valid(raw)) continue
                one.write(raw)
                seen[name] = canonicalJson(one.read())
                written++
            } else {
                val many = manys[family] ?: continue
                if (raw != null && !many.valid(raw)) continue
                many.write(id, raw)
                val cur = many.entries()?.get(id)
                if (cur == null) seen.remove(name) else seen[name] = canonicalJson(cur)
                written++
            }
        }
        written
    }

    private fun carryingLocked(): Boolean = host.enabled() && host.side() != null

    private fun buildTellLocked(name: String): Pair<String, ByteArray> {
        val at = timeOfLocked(name)
        val cur = currentLocked(name)
        val arr = JSONArray().put(at).put(cur ?: JSONObject.NULL)
        return (SETTING_PREFIX + name) to arr.toString().toByteArray(Charsets.UTF_8)
    }

    private fun baselineLocked(many: ManySetting) {
        val prefix = "${many.key}:"
        val iter = seen.keys.iterator()
        while (iter.hasNext()) {
            if (iter.next().startsWith(prefix)) iter.remove()
        }
        for ((id, v) in many.entries().orEmpty()) {
            seen[prefix + id] = canonicalJson(v)
        }
        scopes[many.key] = many.scope()
    }

    private fun currentLocked(name: String): Any? {
        val (family, id) = splitName(name)
        if (id == null) return ones[family]?.read()
        return manys[family]?.entries()?.get(id)
    }

    private fun timeOfLocked(name: String): Long {
        times[name]?.let { return it }
        val (family, id) = splitName(name)
        if (id == null) {
            val one = ones[family] ?: return 0L
            return if (canonicalJson(one.read()) != canonicalJson(one.fallback)) 1L else 0L
        }
        val many = manys[family] ?: return 0L
        val v = many.entries()?.get(id) ?: return 0L
        return if (!many.untouched(v)) 1L else 0L
    }

    companion object {
        const val SETTING_PREFIX = "s:"

        internal fun splitName(name: String): Pair<String, String?> {
            val idx = name.indexOf(':')
            return if (idx < 0) name to null else name.substring(0, idx) to name.substring(idx + 1)
        }

        internal fun canonicalJson(value: Any?): String = when (value) {
            null, JSONObject.NULL -> "null"
            is Boolean -> value.toString()
            is Int, is Long, is Short, is Byte -> value.toString()
            is Double -> {
                if (value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
                    value.toLong().toString()
                } else {
                    value.toString()
                }
            }
            is Float -> canonicalJson(value.toDouble())
            is String -> JSONObject.quote(value)
            is JSONArray -> buildString {
                append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) append(',')
                    append(canonicalJson(if (value.isNull(i)) null else value.opt(i)))
                }
                append(']')
            }
            is JSONObject -> buildString {
                append('{')
                val keys = ArrayList<String>()
                val it = value.keys()
                while (it.hasNext()) keys.add(it.next())
                keys.sort()
                for (i in keys.indices) {
                    if (i > 0) append(',')
                    val k = keys[i]
                    append(JSONObject.quote(k))
                    append(':')
                    append(canonicalJson(if (value.isNull(k)) null else value.opt(k)))
                }
                append('}')
            }
            else -> JSONObject.quote(value.toString())
        }
    }
}

/**
 * Android binding of [SettingsSyncEngine] registering all 29 shared settings matching
 * `apps/web/src/lib/sharedSettings.ts` byte-for-byte with Desktop & Web.
 */
class AndroidSharedSettingsSync(
    context: Context,
    private val routingEngine: RoutingEngine,
    private val sideProvider: () -> String?,
    private val radioKeyProvider: () -> String?,
    private val tellPeer: (key: String, value: ByteArray) -> Unit
) {
    private val appContext: Context = context.applicationContext
    private val appPrefs: SharedPreferences =
        appContext.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val mapPrefs: SharedPreferences =
        appContext.getSharedPreferences(MAP_PREFS_NAME, Context.MODE_PRIVATE)
    private val attachPrefs: SharedPreferences =
        appContext.getSharedPreferences(AttachmentsEngine.PREFS_NAME, Context.MODE_PRIVATE)
    private val syncPrefs: SharedPreferences =
        appContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)

    val engine: SettingsSyncEngine = SettingsSyncEngine(object : SettingsSyncEngine.Host {
        override fun side(): String? = sideProvider()
        override fun tell(key: String, value: ByteArray) = tellPeer(key, value)
        override fun enabled(): Boolean = AppSettingsStore.current.sharedSettingsEnabled
        override fun loadTimes(): Map<String, Long> = parseLongMap(syncPrefs.getString(KEY_TIMES, null))
        override fun saveTimes(times: Map<String, Long>) {
            val obj = JSONObject()
            for ((k, v) in times) obj.put(k, v)
            syncPrefs.edit().putString(KEY_TIMES, obj.toString()).apply()
        }
        override fun loadHeld(): Map<String, String> = parseStringMap(syncPrefs.getString(KEY_HELD, null))
        override fun saveHeld(held: Map<String, String>) {
            val obj = JSONObject()
            for ((k, v) in held) obj.put(k, v)
            syncPrefs.edit().putString(KEY_HELD, obj.toString()).apply()
        }
    })

    private var appPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var mapPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var attachPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val attachDebounceHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }
    private val attachLookRunnable = Runnable { engine.look() }

    init {
        AttachmentsEngine.load(appContext)
        registerAll()
    }

    fun startObserving() {
        if (appPrefsListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key != null && (key.startsWith(PREFIX_BATTERY) || key.startsWith(PREFIX_ANTENNA))) {
                    engine.look()
                }
            }
            appPrefsListener = listener
            appPrefs.registerOnSharedPreferenceChangeListener(listener)
        }
        if (mapPrefsListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == KEY_MESH_SORT || key == KEY_MESH_FAV_FIRST) {
                    engine.look()
                }
            }
            mapPrefsListener = listener
            mapPrefs.registerOnSharedPreferenceChangeListener(listener)
        }
        if (attachPrefsListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                // Debounce keystrokes while editing S3 URLs/keys in AttachmentsServerSubPage.
                val h = attachDebounceHandler
                if (h != null) {
                    h.removeCallbacks(attachLookRunnable)
                    h.postDelayed(attachLookRunnable, ATTACH_SYNC_DEBOUNCE_MS)
                } else {
                    engine.look()
                }
            }
            attachPrefsListener = listener
            attachPrefs.registerOnSharedPreferenceChangeListener(listener)
        }
    }

    fun stopObserving() {
        appPrefsListener?.let { appPrefs.unregisterOnSharedPreferenceChangeListener(it) }
        appPrefsListener = null
        mapPrefsListener?.let { mapPrefs.unregisterOnSharedPreferenceChangeListener(it) }
        mapPrefsListener = null
        attachDebounceHandler?.removeCallbacks(attachLookRunnable)
        attachPrefsListener?.let { attachPrefs.unregisterOnSharedPreferenceChangeListener(it) }
        attachPrefsListener = null
    }

    fun syncScopes() = engine.syncScopes()
    fun onLocalSettingsChanged() = engine.look()
    fun onPeerReady() {
        engine.syncScopes()
        engine.tellAll()
    }
    fun onPeerEntry(key: String, value: ByteArray) {
        engine.syncScopes()
        engine.take(key, value)
    }
    fun onEnabledChanged(enabled: Boolean) {
        if (enabled) engine.resume()
    }

    private fun registerAll() {
        // ---- 19 singleton settings ----

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "theme"
            override val fallback: Any = "system"
            override fun read(): Any {
                val p = AppSettingsStore.current
                return if (p.followSystemTheme) "system" else p.themeId
            }
            override fun write(value: Any?) {
                val s = value as? String ?: return
                if (s == "system") {
                    AppSettingsStore.update { it.copy(followSystemTheme = true) }
                } else {
                    val mapped = REPLACED_THEMES[s] ?: s
                    if (mapped in VALID_THEME_IDS) {
                        AppSettingsStore.setTheme(mapped, followSystem = false)
                    }
                }
            }
            override fun valid(value: Any?): Boolean {
                val s = value as? String ?: return false
                if (s == "system") return true
                val mapped = REPLACED_THEMES[s] ?: s
                return mapped in VALID_THEME_IDS
            }
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "background"
            override val fallback: Any = "none"
            override fun read(): Any = AppSettingsStore.current.chatBackground
            override fun write(value: Any?) {
                val s = normalizeBg(value) ?: return
                AppSettingsStore.setChatBackground(s)
            }
            override fun valid(value: Any?): Boolean = normalizeBg(value) != null
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "backgroundStrength"
            override val fallback: Any = 100
            override fun read(): Any = AppSettingsStore.current.bgStrength
            override fun write(value: Any?) {
                val n = (value as? Number)?.toInt() ?: return
                if (n in 0..100) AppSettingsStore.setBgStrength(n)
            }
            override fun valid(value: Any?): Boolean = value is Number && value.toInt() in 0..100
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "backgroundScale"
            override val fallback: Any = 100
            override fun read(): Any = AppSettingsStore.current.bgScale
            override fun write(value: Any?) {
                val n = (value as? Number)?.toInt() ?: return
                if (n in 80..160) AppSettingsStore.setBgScale(n)
            }
            override fun valid(value: Any?): Boolean = value is Number && value.toInt() in 80..160
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "noticeDirect"
            override val fallback: Any = true
            override fun read(): Any = AppSettingsStore.current.directEnabled
            override fun write(value: Any?) {
                val b = value as? Boolean ?: return
                AppSettingsStore.update { it.copy(directEnabled = b) }
            }
            override fun valid(value: Any?): Boolean = value is Boolean
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "noticeChats"
            override val fallback: Any = "all"
            override fun read(): Any = AppSettingsStore.current.channelsLevel
            override fun write(value: Any?) {
                val s = value as? String ?: return
                if (s in VALID_CHAT_LEVELS) AppSettingsStore.update { it.copy(channelsLevel = s) }
            }
            override fun valid(value: Any?): Boolean = value is String && value in VALID_CHAT_LEVELS
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "noticeNodes"
            override val fallback: Any = "people"
            override fun read(): Any = AppSettingsStore.current.nodesLevel
            override fun write(value: Any?) {
                val s = value as? String ?: return
                if (s in VALID_NODE_LEVELS) AppSettingsStore.update { it.copy(nodesLevel = s) }
            }
            override fun valid(value: Any?): Boolean = value is String && value in VALID_NODE_LEVELS
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "noticeApps"
            override val fallback: Any = true
            override fun read(): Any = AppSettingsStore.current.appsEnabled
            override fun write(value: Any?) {
                val b = value as? Boolean ?: return
                AppSettingsStore.update { it.copy(appsEnabled = b) }
            }
            override fun valid(value: Any?): Boolean = value is Boolean
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "sounds"
            override val fallback: Any = JSONObject()
                .put("direct", OmmeshAppPrefs.SIGNAL_CHIRP)
                .put("chats", OmmeshAppPrefs.SIGNAL_CHIRP)
                .put("nodes", OmmeshAppPrefs.SIGNAL_CHIRP)
                .put("apps", OmmeshAppPrefs.SIGNAL_HOP)
            override fun read(): Any {
                val p = AppSettingsStore.current
                return JSONObject()
                    .put("direct", p.soundDirect)
                    .put("chats", p.soundChats)
                    .put("nodes", p.soundNodes)
                    .put("apps", p.soundApps)
            }
            override fun write(value: Any?) {
                val o = value as? JSONObject ?: return
                val d = validSignal(o.opt("direct")) ?: return
                val c = validSignal(o.opt("chats")) ?: return
                val n = validSignal(o.opt("nodes")) ?: return
                val a = if (o.has("apps") && !o.isNull("apps")) validSignal(o.opt("apps")) ?: return else AppSettingsStore.current.soundApps
                AppSettingsStore.update {
                    it.copy(soundDirect = d, soundChats = c, soundNodes = n, soundApps = a)
                }
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                if (validSignal(o.opt("direct")) == null) return false
                if (validSignal(o.opt("chats")) == null) return false
                if (validSignal(o.opt("nodes")) == null) return false
                if (o.has("apps") && !o.isNull("apps") && validSignal(o.opt("apps")) == null) return false
                return true
            }
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "quiet"
            override val fallback: Any = JSONObject()
                .put("hand", OmmeshAppPrefs.QUIET_HAND_OFF)
                .put("until", 0L)
                .put("nightly", false)
                .put("from", OmmeshAppPrefs.DEFAULT_QUIET_FROM_MIN)
                .put("to", OmmeshAppPrefs.DEFAULT_QUIET_TO_MIN)
                .put("days", JSONArray(listOf(0, 1, 2, 3, 4, 5, 6)))
                .put("awake", 0L)
                .put("favourites", true)
                .put("mentions", false)
            override fun read(): Any {
                val p = AppSettingsStore.current
                val hand = when {
                    p.quietManualUntil == OmmeshAppPrefs.QUIET_MANUAL_FOREVER -> OmmeshAppPrefs.QUIET_HAND_ALWAYS
                    p.quietManualUntil > 0L -> p.quietManualMode.takeIf { it != OmmeshAppPrefs.QUIET_HAND_OFF }
                        ?: OmmeshAppPrefs.QUIET_HAND_HOUR
                    else -> OmmeshAppPrefs.QUIET_HAND_OFF
                }
                val webUntil = if (p.quietManualUntil > 0L) p.quietManualUntil else 0L
                return JSONObject()
                    .put("hand", hand)
                    .put("until", webUntil)
                    .put("nightly", p.quietNightEnabled)
                    .put("from", p.quietNightFromMin)
                    .put("to", p.quietNightToMin)
                    .put("days", JSONArray(p.nightDayIndices().sorted()))
                    .put("awake", p.quietAwakeUntil)
                    .put("favourites", p.quietAllowFavourites)
                    .put("mentions", p.quietAllowMentions)
            }
            override fun write(value: Any?) {
                val o = value as? JSONObject ?: return
                if (!valid(o)) return
                val hand = o.optString("hand")
                val daysArr = o.optJSONArray("days") ?: return
                val daySet = LinkedHashSet<Int>()
                for (i in 0 until daysArr.length()) daySet.add(daysArr.optInt(i))
                val (preset, custom) = classifyDaySet(daySet)
                val untilMs = when (hand) {
                    "always" -> OmmeshAppPrefs.QUIET_MANUAL_FOREVER
                    "off" -> 0L
                    else -> o.optLong("until", 0L).coerceAtLeast(0L)
                }
                AppSettingsStore.update {
                    it.copy(
                        quietManualMode = hand,
                        quietManualUntil = untilMs,
                        quietNightEnabled = o.optBoolean("nightly", false),
                        quietNightFromMin = o.optInt("from", OmmeshAppPrefs.DEFAULT_QUIET_FROM_MIN).coerceIn(0, 24 * 60 - 1),
                        quietNightToMin = o.optInt("to", OmmeshAppPrefs.DEFAULT_QUIET_TO_MIN).coerceIn(0, 24 * 60 - 1),
                        quietNightDays = preset,
                        quietNightCustomDays = custom,
                        quietAwakeUntil = o.optLong("awake", 0L).coerceAtLeast(0L),
                        quietAllowFavourites = o.optBoolean("favourites", true),
                        quietAllowMentions = o.optBoolean("mentions", false)
                    )
                }
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                val hand = o.opt("hand") as? String ?: return false
                if (hand !in VALID_QUIET_HANDS) return false
                if (o.opt("until") !is Number || o.opt("from") !is Number ||
                    o.opt("to") !is Number || o.opt("awake") !is Number
                ) return false
                if (o.opt("nightly") !is Boolean || o.opt("favourites") !is Boolean || o.opt("mentions") !is Boolean) {
                    return false
                }
                val days = o.opt("days") as? JSONArray ?: return false
                for (i in 0 until days.length()) {
                    val d = days.opt(i)
                    if (d !is Number || d.toInt() !in 0..6) return false
                }
                return true
            }
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "openAtUnread"
            override val fallback: Any = true
            override fun read(): Any = AppSettingsStore.current.openAtUnread
            override fun write(value: Any?) {
                val b = value as? Boolean ?: return
                AppSettingsStore.update { it.copy(openAtUnread = b) }
            }
            override fun valid(value: Any?): Boolean = value is Boolean
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "jumboEmoji"
            override val fallback: Any = true
            override fun read(): Any = AppSettingsStore.current.largeEmoji
            override fun write(value: Any?) {
                val b = value as? Boolean ?: return
                AppSettingsStore.update { it.copy(largeEmoji = b) }
            }
            override fun valid(value: Any?): Boolean = value is Boolean
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "chatOrder"
            override val fallback: Any = JSONObject().put("order", "latest").put("channelsFirst", false)
            override fun read(): Any {
                val p = AppSettingsStore.current
                return JSONObject().put("order", p.chatSortOrder).put("channelsFirst", p.chatChannelsFirst)
            }
            override fun write(value: Any?) {
                val o = value as? JSONObject ?: return
                val order = o.opt("order") as? String ?: return
                val chFirst = o.opt("channelsFirst") as? Boolean ?: return
                if (order in VALID_CHAT_ORDERS) {
                    AppSettingsStore.update { it.copy(chatSortOrder = order, chatChannelsFirst = chFirst) }
                }
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                val order = o.opt("order") as? String ?: return false
                return order in VALID_CHAT_ORDERS && o.opt("channelsFirst") is Boolean
            }
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "nodeOrder"
            override val fallback: Any = JSONObject().put("order", "heard").put("pinned", false)
            override fun read(): Any {
                val rawOrder = mapPrefs.getString(KEY_MESH_SORT, "heard") ?: "heard"
                val webOrder = when (rawOrder) {
                    "nearest" -> "near"
                    "name", "relays", "heard", "near" -> rawOrder
                    else -> "heard"
                }
                val pinned = mapPrefs.getBoolean(KEY_MESH_FAV_FIRST, false)
                return JSONObject().put("order", webOrder).put("pinned", pinned)
            }
            override fun write(value: Any?) {
                val o = value as? JSONObject ?: return
                val webOrder = o.opt("order") as? String ?: return
                val pinned = o.opt("pinned") as? Boolean ?: return
                if (webOrder !in VALID_NODE_ORDERS) return
                val androidOrder = if (webOrder == "near") "nearest" else webOrder
                mapPrefs.edit()
                    .putString(KEY_MESH_SORT, androidOrder)
                    .putBoolean(KEY_MESH_FAV_FIRST, pinned)
                    .apply()
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                val order = o.opt("order") as? String ?: return false
                return order in VALID_NODE_ORDERS && o.opt("pinned") is Boolean
            }
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "neighbourSort"
            override val fallback: Any = "signal"
            override fun read(): Any = when (routingEngine.state.value.neighbourSort) {
                NeighbourSort.HEARD -> "heard"
                NeighbourSort.SIGNAL -> "signal"
            }
            override fun write(value: Any?) {
                val s = value as? String ?: return
                when (s) {
                    "signal" -> routingEngine.setNeighbourSort(NeighbourSort.SIGNAL)
                    "heard" -> routingEngine.setNeighbourSort(NeighbourSort.HEARD)
                }
            }
            override fun valid(value: Any?): Boolean = value == "signal" || value == "heard"
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "linkPreview"
            override val fallback: Any = "auto"
            override fun read(): Any = AppSettingsStore.current.previewMode
            override fun write(value: Any?) {
                val s = value as? String ?: return
                if (s in VALID_PREVIEW_MODES) AppSettingsStore.setPreviewMode(s)
            }
            override fun valid(value: Any?): Boolean = value is String && value in VALID_PREVIEW_MODES
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "sendTries"
            override val fallback: Any = OmmeshAppPrefs.DEFAULT_SEND_TRIES
            override fun read(): Any = AppSettingsStore.current.sendTries
            override fun write(value: Any?) {
                val n = (value as? Number)?.toInt() ?: return
                if (n in OmmeshAppPrefs.SEND_TRIES_MIN..OmmeshAppPrefs.SEND_TRIES_MAX) {
                    AppSettingsStore.update { it.copy(sendTries = n) }
                }
            }
            override fun valid(value: Any?): Boolean =
                value is Number && value.toInt() in OmmeshAppPrefs.SEND_TRIES_MIN..OmmeshAppPrefs.SEND_TRIES_MAX
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "lookalikes"
            override val fallback: Any = JSONObject()
                .put("on", true)
                .put("near", false)
                .put("cursive", false)
                .put("read", true)
            override fun read(): Any {
                val p = AppSettingsStore.current
                return JSONObject()
                    .put("on", p.lookalikesExact)
                    .put("near", p.lookalikesNear)
                    .put("cursive", p.lookalikesCursive)
                    .put("read", p.readCyrillic)
            }
            override fun write(value: Any?) {
                val o = value as? JSONObject ?: return
                val on = o.opt("on") as? Boolean ?: return
                val near = o.opt("near") as? Boolean ?: return
                AppSettingsStore.update {
                    it.copy(
                        lookalikesExact = on,
                        lookalikesNear = near,
                        lookalikesCursive = if (o.has("cursive") && o.opt("cursive") is Boolean) {
                            o.optBoolean("cursive")
                        } else it.lookalikesCursive,
                        readCyrillic = if (o.has("read") && o.opt("read") is Boolean) {
                            o.optBoolean("read")
                        } else it.readCyrillic
                    )
                }
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                if (o.opt("on") !is Boolean || o.opt("near") !is Boolean) return false
                if (o.has("cursive") && !o.isNull("cursive") && o.opt("cursive") !is Boolean) return false
                if (o.has("read") && !o.isNull("read") && o.opt("read") !is Boolean) return false
                return true
            }
        })

        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "recentReactions"
            override val fallback: Any = JSONArray()
            override fun read(): Any = JSONArray(AppSettingsStore.current.recentReactions.take(RECENT_REACTIONS_LIMIT))
            override fun write(value: Any?) {
                val arr = value as? JSONArray ?: return
                if (!valid(arr)) return
                val list = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) list.add(arr.optString(i))
                AppSettingsStore.update { it.copy(recentReactions = list) }
            }
            override fun valid(value: Any?): Boolean {
                val arr = value as? JSONArray ?: return false
                if (arr.length() > RECENT_REACTIONS_LIMIT) return false
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    if (item !is String || item.length > 16) return false
                }
                return true
            }
        })

        // S3 attachment settings sync one field per entry so each stays well inside the 176-byte
        // BLE frame limit, and `includeInBackup = false` keeps credentials out of backup files.
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "s3On"
            override val fallback: Any = false
            override val includeInBackup = false
            override fun read(): Any = AttachmentsEngine.load(appContext).enabled
            override fun write(value: Any?) {
                val v = value as? Boolean ?: return
                AttachmentsEngine.update(appContext) { it.copy(enabled = v) }
            }
            override fun valid(value: Any?): Boolean = value is Boolean
        })
        fun shareS3String(
            settingKey: String,
            getter: (dev.cm4ker.meshnet.app.attachments.AttachmentsSettings) -> String,
            setter: (dev.cm4ker.meshnet.app.attachments.AttachmentsSettings, String) -> dev.cm4ker.meshnet.app.attachments.AttachmentsSettings
        ) {
            engine.share(object : SettingsSyncEngine.OneSetting {
                override val key = settingKey
                override val fallback: Any = ""
                override val includeInBackup = false
                override fun read(): Any = getter(AttachmentsEngine.load(appContext))
                override fun write(value: Any?) {
                    val v = value as? String ?: return
                    if (v.length > S3_FIELD_MAX_LEN) return
                    AttachmentsEngine.update(appContext) { setter(it, v) }
                }
                override fun valid(value: Any?): Boolean =
                    value is String && value.length <= S3_FIELD_MAX_LEN
            })
        }
        shareS3String("s3Endpoint", { it.endpoint }, { s, v -> s.copy(endpoint = v) })
        shareS3String("s3Bucket", { it.bucket }, { s, v -> s.copy(bucket = v) })
        shareS3String("s3Region", { it.region }, { s, v -> s.copy(region = v) })
        shareS3String("s3AccessKey", { it.accessKey }, { s, v -> s.copy(accessKey = v) })
        shareS3String("s3SecretKey", { it.secretKey }, { s, v -> s.copy(secretKey = v) })
        shareS3String("s3PublicBase", { it.publicBase }, { s, v -> s.copy(publicBase = v) })
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "s3PathStyle"
            override val fallback: Any = "auto"
            override val includeInBackup = false
            override fun read(): Any = when (AttachmentsEngine.load(appContext).pathStyle) {
                true -> "path"
                false -> "host"
                null -> "auto"
            }
            override fun write(value: Any?) {
                val choice = (value as? String)?.trim()?.lowercase(Locale.US) ?: return
                val next = when (choice) {
                    "path" -> true
                    "host" -> false
                    "auto" -> null
                    else -> return
                }
                AttachmentsEngine.update(appContext) { it.copy(pathStyle = next) }
            }
            override fun valid(value: Any?): Boolean =
                (value as? String)?.trim()?.lowercase(Locale.US) in VALID_S3_PATH_STYLES
        })

        // ---- 10 per-ID setting families ----

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "chatBackground"
            override fun entries(): Map<String, Any?> = AppSettingsStore.current.chatBackgroundOverrides
            override fun write(id: String, value: Any?) {
                if (value == null) {
                    AppSettingsStore.update { it.copy(chatBackgroundOverrides = it.chatBackgroundOverrides - id) }
                } else {
                    val bg = normalizeBg(value) ?: return
                    AppSettingsStore.update { it.copy(chatBackgroundOverrides = it.chatBackgroundOverrides + (id to bg)) }
                }
            }
            override fun valid(value: Any?): Boolean = normalizeBg(value) != null
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "chatLevel"
            override fun entries(): Map<String, Any?> {
                val p = AppSettingsStore.current
                val out = LinkedHashMap<String, String>(p.perChatNoticeLevel)
                for (conv in p.mutedChats) {
                    if (conv !in out) out[conv] = OmmeshAppPrefs.LEVEL_OFF
                }
                return out
            }
            override fun write(id: String, value: Any?) {
                if (value == null) {
                    AppSettingsStore.update {
                        it.copy(
                            perChatNoticeLevel = it.perChatNoticeLevel - id,
                            mutedChats = it.mutedChats - id
                        )
                    }
                } else {
                    val lvl = value as? String ?: return
                    if (lvl !in VALID_CHAT_LEVELS) return
                    AppSettingsStore.update {
                        val nextMuted = if (lvl == OmmeshAppPrefs.LEVEL_OFF) it.mutedChats + id else it.mutedChats - id
                        it.copy(
                            perChatNoticeLevel = it.perChatNoticeLevel + (id to lvl),
                            mutedChats = nextMuted
                        )
                    }
                }
            }
            override fun valid(value: Any?): Boolean = value is String && value in VALID_CHAT_LEVELS
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "chatUntil"
            override fun entries(): Map<String, Any?> = AppSettingsStore.current.muteUntil.filterValues { it > 0L }
            override fun write(id: String, value: Any?) {
                if (value == null) {
                    AppSettingsStore.update { it.copy(muteUntil = it.muteUntil - id) }
                } else {
                    val until = (value as? Number)?.toLong() ?: return
                    AppSettingsStore.update {
                        if (until <= 0L) it.copy(muteUntil = it.muteUntil - id)
                        else it.copy(muteUntil = it.muteUntil + (id to until))
                    }
                }
            }
            override fun valid(value: Any?): Boolean = value is Number
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "chatSound"
            override fun entries(): Map<String, Any?> = AppSettingsStore.current.perChatSound
            override fun write(id: String, value: Any?) {
                if (value == null) {
                    AppSettingsStore.update { it.copy(perChatSound = it.perChatSound - id) }
                } else {
                    val sig = validSignal(value) ?: return
                    AppSettingsStore.update { it.copy(perChatSound = it.perChatSound + (id to sig)) }
                }
            }
            override fun valid(value: Any?): Boolean = validSignal(value) != null
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "appLevel"
            override fun entries(): Map<String, Any?> =
                AppSettingsStore.current.perAppNoticeLevel.filterValues { it in VALID_APP_LEVELS }
            override fun write(id: String, value: Any?) {
                if (value == null) {
                    AppSettingsStore.update { it.copy(perAppNoticeLevel = it.perAppNoticeLevel - id) }
                } else {
                    val lvl = value as? String ?: return
                    if (lvl in VALID_APP_LEVELS) {
                        AppSettingsStore.update { it.copy(perAppNoticeLevel = it.perAppNoticeLevel + (id to lvl)) }
                    }
                }
            }
            override fun valid(value: Any?): Boolean = value is String && value in VALID_APP_LEVELS
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "appSound"
            override fun entries(): Map<String, Any?> = AppSettingsStore.current.perAppSound
            override fun write(id: String, value: Any?) {
                if (value == null) {
                    AppSettingsStore.update { it.copy(perAppSound = it.perAppSound - id) }
                } else {
                    val sig = validSignal(value) ?: return
                    AppSettingsStore.update { it.copy(perAppSound = it.perAppSound + (id to sig)) }
                }
            }
            override fun valid(value: Any?): Boolean = validSignal(value) != null
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "pin"
            override fun scope(): String = radioKeyProvider()?.lowercase(Locale.ROOT).orEmpty()
            override fun entries(): Map<String, Any?>? {
                val rk = radioKeyProvider()?.takeIf { it.isNotBlank() } ?: return null
                val owner = rk.lowercase(Locale.ROOT).take(12)
                val pins = AppSettingsStore.current.pinnedChatMap(rk)
                val out = LinkedHashMap<String, Any?>(pins.size)
                for ((conv, pin) in pins) {
                    val o = JSONObject().put("at", pin.at)
                    if (pin.name != null) o.put("name", pin.name)
                    out["$owner/$conv"] = o
                }
                return out
            }
            override fun write(id: String, value: Any?) {
                val rk = radioKeyProvider()?.takeIf { it.isNotBlank() } ?: return
                val owner = rk.lowercase(Locale.ROOT).take(12)
                val slash = id.indexOf('/')
                if (slash <= 0 || id.substring(0, slash).lowercase(Locale.ROOT) != owner) return
                val conv = id.substring(slash + 1)
                if (conv.isEmpty()) return
                AppSettingsStore.update { p ->
                    val cur = p.pinnedChatMap(rk).toMutableMap()
                    if (value == null) {
                        cur.remove(conv)
                    } else {
                        val o = value as? JSONObject ?: return@update p
                        val at = (o.opt("at") as? Number)?.toLong() ?: return@update p
                        val name = if (o.has("name") && !o.isNull("name")) o.optString("name") else null
                        cur[conv] = PinEntry(at = at, name = name)
                    }
                    p.copy(pinnedByRadio = p.pinnedByRadio + (rk to cur))
                }
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                if (o.opt("at") !is Number) return false
                if (o.has("name") && !o.isNull("name") && o.opt("name") !is String) return false
                return true
            }
            override fun untouched(value: Any?): Boolean =
                (value as? JSONObject)?.optLong("at", -1L) == 0L
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "blocked"
            override fun entries(): Map<String, Any?> {
                val p = AppSettingsStore.current
                val out = LinkedHashMap<String, Any?>(p.globalBlockedSenders.size)
                for (id in p.globalBlockedSenders) {
                    val meta = p.blockedSenderMeta[id]
                    val name = meta?.name ?: id.substringAfter(':')
                    val at = meta?.at ?: 0L
                    out[id] = JSONObject().put("name", name).put("at", at)
                }
                return out
            }
            override fun write(id: String, value: Any?) {
                val normId = AppSettingsStore.normalizeBlockId(id) ?: return
                if (value == null) {
                    AppSettingsStore.update {
                        it.copy(
                            globalBlockedSenders = it.globalBlockedSenders - normId,
                            blockedSenderMeta = it.blockedSenderMeta - normId
                        )
                    }
                } else {
                    val o = value as? JSONObject ?: return
                    val name = o.opt("name") as? String ?: return
                    val at = (o.opt("at") as? Number)?.toLong() ?: return
                    if (name.length > 64) return
                    AppSettingsStore.update {
                        it.copy(
                            globalBlockedSenders = it.globalBlockedSenders + normId,
                            blockedSenderMeta = it.blockedSenderMeta + (normId to BlockedSender(normId, name, at))
                        )
                    }
                }
            }
            override fun valid(value: Any?): Boolean {
                val o = value as? JSONObject ?: return false
                val name = o.opt("name") as? String ?: return false
                return name.length <= 64 && o.opt("at") is Number
            }
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "battery"
            override fun entries(): Map<String, Any?> {
                val out = LinkedHashMap<String, Any?>()
                for ((k, v) in appPrefs.all) {
                    if (k.startsWith(PREFIX_BATTERY) && v is String) {
                        val nodeKey = k.removePrefix(PREFIX_BATTERY).lowercase(Locale.ROOT)
                        val norm = normalizeBattery(v)
                        if (nodeKey.isNotEmpty() && norm != null) out[nodeKey] = norm
                    }
                }
                return out
            }
            override fun write(id: String, value: Any?) {
                val nodeKey = id.trim().lowercase(Locale.ROOT)
                if (nodeKey.isEmpty()) return
                val ed = appPrefs.edit()
                if (value == null) {
                    ed.remove(PREFIX_BATTERY + nodeKey)
                } else {
                    val norm = normalizeBattery(value) ?: return
                    ed.putString(PREFIX_BATTERY + nodeKey, norm)
                }
                ed.apply()
            }
            override fun valid(value: Any?): Boolean = normalizeBattery(value) != null
        })

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "antenna"
            override fun entries(): Map<String, Any?> {
                val out = LinkedHashMap<String, Any?>()
                for ((k, v) in appPrefs.all) {
                    if (k.startsWith(PREFIX_ANTENNA) && v is Number) {
                        val nodeKey = k.removePrefix(PREFIX_ANTENNA)
                        val metres = v.toDouble()
                        if (nodeKey.isNotEmpty() && metres in 0.0..1000.0) out[nodeKey] = metres
                    }
                }
                return out
            }
            override fun write(id: String, value: Any?) {
                val nodeKey = id.trim()
                if (nodeKey.isEmpty()) return
                val ed = appPrefs.edit()
                if (value == null) {
                    ed.remove(PREFIX_ANTENNA + nodeKey)
                } else {
                    val metres = (value as? Number)?.toDouble() ?: return
                    if (metres !in 0.0..1000.0) return
                    ed.putFloat(PREFIX_ANTENNA + nodeKey, metres.toFloat())
                }
                ed.apply()
            }
            override fun valid(value: Any?): Boolean =
                value is Number && value.toDouble() in 0.0..1000.0
        })
    }

    companion object {
        private const val MAP_PREFS_NAME = "ommesh_map_prefs"
        private const val SYNC_PREFS_NAME = "ommesh_shared_sync"
        private const val KEY_TIMES = "times_json"
        private const val KEY_HELD = "held_json"
        private const val KEY_MESH_SORT = "mesh_sort"
        private const val KEY_MESH_FAV_FIRST = "mesh_fav_first"
        private const val PREFIX_BATTERY = "battery_type_"
        private const val PREFIX_ANTENNA = "ant_h_"
        private const val RECENT_REACTIONS_LIMIT = 12
        private const val S3_FIELD_MAX_LEN = 128
        private const val ATTACH_SYNC_DEBOUNCE_MS = 600L
        private val VALID_S3_PATH_STYLES = setOf("auto", "path", "host")

        private val VALID_THEME_IDS: Set<String> by lazy { AllOmmeshThemes.map { it.id }.toSet() }
        private val REPLACED_THEMES = mapOf("amber" to "catppuccin-mocha")
        private val LEGACY_BACKGROUNDS = mapOf(
            "topography" to "expedition",
            "constellations" to "planets",
            "circuit" to "science",
            "wave" to "damask",
            "mesh" to "doodles",
            "stars" to "planets",
            "dots" to "confetti",
            "grid" to "blocks",
            "leaves" to "botanical"
        )
        private val VALID_CHAT_LEVELS = setOf("all", "mentions", "off")
        private val VALID_NODE_LEVELS = setOf("people", "all", "off")
        private val VALID_APP_LEVELS = setOf("all", "silent", "off")
        private val VALID_QUIET_HANDS = setOf("off", "hour", "morning", "always")
        private val VALID_CHAT_ORDERS = setOf("latest", "name", "unread")
        private val VALID_NODE_ORDERS = setOf("heard", "name", "near", "relays")
        private val VALID_PREVIEW_MODES = setOf("off", "tap", "auto")
        private val VALID_BATTERY_TYPES = setOf("liion", "linear", "lifepo4", "naion", "lto1s", "lto2s", "none")

        private fun normalizeBg(value: Any?): String? {
            val s = (value as? String)?.trim()?.lowercase(Locale.US) ?: return null
            if (s in OmmeshAppPrefs.CHAT_BACKGROUNDS) return s
            return LEGACY_BACKGROUNDS[s]
        }

        private fun validSignal(value: Any?): String? {
            val s = (value as? String)?.trim()?.lowercase(Locale.US) ?: return null
            return when (s) {
                "ack" -> OmmeshAppPrefs.SIGNAL_ROGER
                in OmmeshAppPrefs.VALID_SIGNALS -> s
                else -> null
            }
        }

        private fun normalizeBattery(value: Any?): String? {
            val s = (value as? String)?.trim()?.lowercase(Locale.US) ?: return null
            return when (s) {
                "li-ion" -> "liion"
                "na-ion" -> "naion"
                "lto" -> "lto2s"
                in VALID_BATTERY_TYPES -> s
                else -> null
            }
        }

        private fun classifyDaySet(days: Set<Int>): Pair<String, Set<Int>?> = when (days) {
            setOf(0, 1, 2, 3, 4, 5, 6) -> OmmeshAppPrefs.QUIET_DAYS_ALL to null
            setOf(1, 2, 3, 4, 5) -> OmmeshAppPrefs.QUIET_DAYS_WEEKDAYS to null
            setOf(0, 6) -> OmmeshAppPrefs.QUIET_DAYS_WEEKENDS to null
            else -> OmmeshAppPrefs.QUIET_DAYS_ALL to days
        }

        private fun parseLongMap(raw: String?): Map<String, Long> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val out = LinkedHashMap<String, Long>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optLong(k, 0L)
                    if (v > 0L) out[k] = v
                }
                out
            }.getOrElse { emptyMap() }
        }

        private fun parseStringMap(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val out = LinkedHashMap<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "")
                    if (v.isNotEmpty()) out[k] = v
                }
                out
            }.getOrElse { emptyMap() }
        }
    }
}
