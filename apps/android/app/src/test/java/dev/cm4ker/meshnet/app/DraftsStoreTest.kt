package dev.cm4ker.meshnet.app

import android.content.SharedPreferences
import dev.cm4ker.meshnet.app.session.DraftsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArraySet

/** Pure JVM in-memory [SharedPreferences] implementation for unit testing Android stores. */
internal class FakeSharedPreferences : SharedPreferences {
    private val data = LinkedHashMap<String, Any?>()
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getAll(): MutableMap<String, *> = synchronized(data) { LinkedHashMap(data) }

    override fun getString(key: String?, defValue: String?): String? =
        synchronized(data) { (data[key] as? String) ?: defValue }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(data) { (data[key] as? Set<String>)?.toMutableSet() ?: defValues }

    override fun getInt(key: String?, defValue: Int): Int =
        synchronized(data) { (data[key] as? Int) ?: defValue }

    override fun getLong(key: String?, defValue: Long): Long =
        synchronized(data) { (data[key] as? Long) ?: defValue }

    override fun getFloat(key: String?, defValue: Float): Float =
        synchronized(data) { (data[key] as? Float) ?: defValue }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        synchronized(data) { (data[key] as? Boolean) ?: defValue }

    override fun contains(key: String?): Boolean = synchronized(data) { data.containsKey(key) }

    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners.remove(listener)
    }

    private inner class FakeEditor : SharedPreferences.Editor {
        private var clearRequested = false
        private val pending = LinkedHashMap<String, Any?>()
        private val removed = LinkedHashSet<String>()

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) {
                if (value == null) {
                    removed.add(key)
                    pending.remove(key)
                } else {
                    pending[key] = value
                    removed.remove(key)
                }
            }
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) {
                if (values == null) {
                    removed.add(key)
                    pending.remove(key)
                } else {
                    pending[key] = LinkedHashSet(values)
                    removed.remove(key)
                }
            }
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) {
                pending[key] = value
                removed.remove(key)
            }
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) {
                pending[key] = value
                removed.remove(key)
            }
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) {
                pending[key] = value
                removed.remove(key)
            }
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) {
                pending[key] = value
                removed.remove(key)
            }
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) {
                removed.add(key)
                pending.remove(key)
            }
        }

        override fun clear(): SharedPreferences.Editor = apply {
            clearRequested = true
            pending.clear()
            removed.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            val changed = ArrayList<String>()
            synchronized(data) {
                if (clearRequested) {
                    changed.addAll(data.keys)
                    data.clear()
                }
                for (k in removed) {
                    if (data.remove(k) != null) changed.add(k)
                }
                for ((k, v) in pending) {
                    data[k] = v
                    changed.add(k)
                }
            }
            for (k in changed.distinct()) {
                for (l in listeners) l.onSharedPreferenceChanged(this@FakeSharedPreferences, k)
            }
        }
    }
}

class DraftsStoreTest {
    private lateinit var prefs: FakeSharedPreferences

    @Before
    fun setUp() {
        prefs = FakeSharedPreferences()
        DraftsStore.init(prefs)
        DraftsStore.setActiveRadio(null)
    }

    @Test
    fun isolatesDraftsPerRadioAndConversation() {
        DraftsStore.setActiveRadio("radioA")
        DraftsStore.set("radioA", "ch:0", "Hello Public on A")
        DraftsStore.set("radioB", "ch:0", "Hello Public on B")
        DraftsStore.set("radioA", "c:alice", "  keep spacing  ")

        assertEquals("Hello Public on A", DraftsStore.get("radioA", "ch:0"))
        assertEquals("Hello Public on B", DraftsStore.get("radioB", "ch:0"))
        assertEquals("  keep spacing  ", DraftsStore.get("radioA", "c:alice"))

        assertEquals(
            mapOf("ch:0" to "Hello Public on A", "c:alice" to "  keep spacing  "),
            DraftsStore.activeDrafts.value
        )

        DraftsStore.setActiveRadio("radioB")
        assertEquals(mapOf("ch:0" to "Hello Public on B"), DraftsStore.activeDrafts.value)
    }

    @Test
    fun whitespaceOnlyClearsDraftAndFlushPersistsAcrossRestart() {
        DraftsStore.setActiveRadio("r1")
        DraftsStore.set("r1", "ch:0", "Unsent note")
        DraftsStore.set("r1", "ch:1", "Second")
        DraftsStore.flush()

        assertEquals("Unsent note", prefs.getString("r1/ch:0", null))
        assertEquals("Second", prefs.getString("r1/ch:1", null))

        // Blank text clears draft
        DraftsStore.set("r1", "ch:1", "   \n\t  ")
        DraftsStore.flush()
        assertEquals("", DraftsStore.get("r1", "ch:1"))
        assertNull(prefs.getString("r1/ch:1", null))

        // Re-initialize from prefs (simulating app restart)
        DraftsStore.init(prefs)
        DraftsStore.setActiveRadio("r1")
        assertEquals("Unsent note", DraftsStore.get("r1", "ch:0"))
        assertEquals(mapOf("ch:0" to "Unsent note"), DraftsStore.activeDrafts.value)

        DraftsStore.clear("r1", "ch:0")
        DraftsStore.flush()
        assertTrue(DraftsStore.activeDrafts.value.isEmpty())
        assertNull(prefs.getString("r1/ch:0", null))
    }

    @Test
    fun clearRadioRemovesOnlyThatRadiosDrafts() {
        DraftsStore.set("r1", "ch:0", "One")
        DraftsStore.set("r1", "c:bob", "Two")
        DraftsStore.set("r2", "ch:0", "Keep")
        DraftsStore.flush()

        DraftsStore.clearRadio("r1")
        DraftsStore.flush()

        assertEquals("", DraftsStore.get("r1", "ch:0"))
        assertEquals("", DraftsStore.get("r1", "c:bob"))
        assertEquals("Keep", DraftsStore.get("r2", "ch:0"))
    }

    @Test
    fun flushAsyncPersistsPendingDraftsOnBackgroundThread() {
        DraftsStore.set("r1", "ch:0", "Async draft")
        DraftsStore.flushAsync()

        val deadline = System.currentTimeMillis() + 3_000L
        while (prefs.getString("r1/ch:0", null) != "Async draft" && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertEquals("Async draft", prefs.getString("r1/ch:0", null))
    }
}
