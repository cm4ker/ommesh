package dev.cm4ker.meshnet.app.session

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 1-to-1 port of `apps/web/src/lib/drafts.ts`:
 * Persistent per-radio, per-conversation text drafts stored in `SharedPreferences("ommesh_drafts")`
 * keyed by `"$radioKey/$convId"`, with a reactive [StateFlow] of drafts for the active radio,
 * debounced background persistence (400 ms), and synchronous [flush].
 */
object DraftsStore {
    const val PREFS_NAME = "ommesh_drafts"
    private const val SAVE_DEBOUNCE_MS = 400L

    private val lock = Any()
    private var prefsRef: SharedPreferences? = null
    private val draftsMap = LinkedHashMap<String, String>()
    private val dirtyWrites = LinkedHashMap<String, String?>()
    private var activeRadioKey: String? = null

    private val _activeDrafts = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Drafts (`convId -> text`) for the currently active radio. */
    val activeDrafts: StateFlow<Map<String, String>> = _activeDrafts.asStateFlow()

    private val _allDrafts = MutableStateFlow<Map<String, String>>(emptyMap())

    /** All drafts (`"$radioKey/$convId" -> text`) across every radio. */
    val allDrafts: StateFlow<Map<String, String>> = _allDrafts.asStateFlow()

    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "OmmeshDraftsFlush").apply { isDaemon = true }
    }
    private var pendingSaveTask: ScheduledFuture<*>? = null

    /** A channel's index names a different channel on another radio, so the radio is part of the slot. */
    fun slot(radioKey: String, convId: String): String = "$radioKey/$convId"

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            if (prefsRef === sp) return
        }
        init(sp)
    }

    fun init(prefs: SharedPreferences) {
        synchronized(lock) {
            pendingSaveTask?.cancel(false)
            pendingSaveTask = null
            dirtyWrites.clear()
            draftsMap.clear()
            prefsRef = prefs
            for ((k, v) in prefs.all) {
                if (v is String && v.isNotBlank()) {
                    draftsMap[k] = v
                }
            }
            publishFlowsLocked()
        }
    }

    fun setActiveRadio(radioKey: String?) {
        synchronized(lock) {
            if (activeRadioKey == radioKey) return
            activeRadioKey = radioKey
            publishActiveFlowLocked()
        }
    }

    fun get(radioKey: String, convId: String): String {
        if (radioKey.isEmpty() || convId.isEmpty()) return ""
        synchronized(lock) {
            return draftsMap[slot(radioKey, convId)].orEmpty()
        }
    }

    fun get(context: Context, radioKey: String, convId: String): String {
        ensureInit(context)
        return get(radioKey, convId)
    }

    fun draftsForRadio(radioKey: String): Map<String, String> {
        if (radioKey.isEmpty()) return emptyMap()
        synchronized(lock) {
            return extractForRadioLocked(radioKey)
        }
    }

    fun set(radioKey: String, convId: String, text: String) {
        if (radioKey.isEmpty() || convId.isEmpty()) return
        val key = slot(radioKey, convId)
        val next = if (text.isBlank()) "" else text
        synchronized(lock) {
            val prev = draftsMap[key].orEmpty()
            if (prev == next) return
            if (next.isEmpty()) {
                draftsMap.remove(key)
                dirtyWrites[key] = null
            } else {
                draftsMap[key] = next
                dirtyWrites[key] = next
            }
            publishFlowsLocked()
            schedulePersistLocked()
        }
    }

    fun set(context: Context, radioKey: String, convId: String, text: String) {
        ensureInit(context)
        set(radioKey, convId, text)
    }

    fun clear(radioKey: String, convId: String) {
        set(radioKey, convId, "")
    }

    fun clear(context: Context, radioKey: String, convId: String) {
        ensureInit(context)
        clear(radioKey, convId)
    }

    fun clearRadio(radioKey: String) {
        if (radioKey.isEmpty()) return
        val prefix = "$radioKey/"
        synchronized(lock) {
            val keys = draftsMap.keys.filter { it.startsWith(prefix) }
            if (keys.isEmpty()) return
            for (k in keys) {
                draftsMap.remove(k)
                dirtyWrites[k] = null
            }
            publishFlowsLocked()
            schedulePersistLocked()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            pendingSaveTask?.cancel(false)
            pendingSaveTask = null
            dirtyWrites.clear()
            draftsMap.clear()
            prefsRef?.edit()?.clear()?.apply()
            publishFlowsLocked()
        }
    }

    /**
     * Synchronously writes all pending draft edits to disk (`commit()`),
     * matching `flushDrafts()` in `apps/web/src/lib/drafts.ts`.
     */
    fun flush() {
        val prefs: SharedPreferences
        val batch: Map<String, String?>
        synchronized(lock) {
            pendingSaveTask?.cancel(false)
            pendingSaveTask = null
            prefs = prefsRef ?: return
            if (dirtyWrites.isEmpty()) return
            batch = LinkedHashMap(dirtyWrites)
            dirtyWrites.clear()
        }
        val editor = prefs.edit()
        for ((k, v) in batch) {
            if (v == null) editor.remove(k) else editor.putString(k, v)
        }
        editor.commit()
    }

    /**
     * Triggers an immediate disk commit on the dedicated drafts flush thread so `onStop()`
     * never blocks the Android main thread on SharedPreferences fsync (#232).
     */
    fun flushAsync() {
        synchronized(lock) {
            if (prefsRef == null || dirtyWrites.isEmpty()) return
            pendingSaveTask?.cancel(false)
            pendingSaveTask = null
        }
        scheduler.execute { flush() }
    }

    private fun ensureInit(context: Context) {
        synchronized(lock) {
            if (prefsRef != null) return
        }
        init(context)
    }

    private fun schedulePersistLocked() {
        if (prefsRef == null) return
        pendingSaveTask?.cancel(false)
        pendingSaveTask = scheduler.schedule(
            { persistAsync() },
            SAVE_DEBOUNCE_MS,
            TimeUnit.MILLISECONDS
        )
    }

    private fun persistAsync() {
        val prefs: SharedPreferences
        val batch: Map<String, String?>
        synchronized(lock) {
            pendingSaveTask = null
            prefs = prefsRef ?: return
            if (dirtyWrites.isEmpty()) return
            batch = LinkedHashMap(dirtyWrites)
            dirtyWrites.clear()
        }
        val editor = prefs.edit()
        for ((k, v) in batch) {
            if (v == null) editor.remove(k) else editor.putString(k, v)
        }
        editor.apply()
    }

    private fun publishFlowsLocked() {
        _allDrafts.value = HashMap(draftsMap)
        publishActiveFlowLocked()
    }

    private fun publishActiveFlowLocked() {
        val key = activeRadioKey
        _activeDrafts.value = if (key.isNullOrEmpty()) emptyMap() else extractForRadioLocked(key)
    }

    private fun extractForRadioLocked(radioKey: String): Map<String, String> {
        val prefix = "$radioKey/"
        val out = LinkedHashMap<String, String>()
        for ((k, v) in draftsMap) {
            if (k.startsWith(prefix)) {
                out[k.substring(prefix.length)] = v
            }
        }
        return out
    }
}
