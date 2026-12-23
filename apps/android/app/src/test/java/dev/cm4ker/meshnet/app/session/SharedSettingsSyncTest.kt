package dev.cm4ker.meshnet.app.session

import dev.cm4ker.meshnet.app.radio.BleDeviceInfo
import dev.cm4ker.meshnet.app.radio.BleDeviceRole
import dev.cm4ker.meshnet.app.ui.screens.mergeBleDevicesForDisplay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedSettingsSyncTest {
    private class FakeHost(
        var currentSide: String? = "phone",
        var isEnabled: Boolean = true,
        var clockMs: Long = 10_000L
    ) : SettingsSyncEngine.Host {
        val sent = ArrayList<Pair<String, String>>()
        val times = LinkedHashMap<String, Long>()
        val held = LinkedHashMap<String, String>()

        override fun side(): String? = currentSide
        override fun tell(key: String, value: ByteArray) {
            sent.add(key to String(value, Charsets.UTF_8))
        }
        override fun enabled(): Boolean = isEnabled
        override fun loadTimes(): Map<String, Long> = LinkedHashMap(times)
        override fun saveTimes(times: Map<String, Long>) {
            this.times.clear()
            this.times.putAll(times)
        }
        override fun loadHeld(): Map<String, String> = LinkedHashMap(held)
        override fun saveHeld(held: Map<String, String>) {
            this.held.clear()
            this.held.putAll(held)
        }
        override fun now(): Long = clockMs
    }

    @Test
    fun lwwTimestampRulesAndPhoneTieBreak() {
        val host = FakeHost(currentSide = "phone", clockMs = 5_000L)
        val engine = SettingsSyncEngine(host)
        var theme = "system"
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "theme"
            override val fallback: Any = "system"
            override fun read(): Any = theme
            override fun write(value: Any?) { theme = value as String }
            override fun valid(value: Any?): Boolean = value is String
        })

        // Local change stamps now=5000 and sends [5000,"nord"]
        theme = "nord"
        engine.look()
        assertEquals(1, host.sent.size)
        assertEquals("s:theme", host.sent[0].first)
        val arr = JSONArray(host.sent[0].second)
        assertEquals(5_000L, arr.getLong(0))
        assertEquals("nord", arr.getString(1))

        // Older remote entry is rejected
        engine.take("s:theme", """[4999,"one-light"]""".toByteArray())
        assertEquals("nord", theme)

        // Exact tie on phone -> phone wins (keeps "nord")
        engine.take("s:theme", """[5000,"one-light"]""".toByteArray())
        assertEquals("nord", theme)

        // Newer remote entry wins and does NOT echo back on look()
        host.sent.clear()
        engine.take("s:theme", """[6000,"catppuccin-mocha"]""".toByteArray())
        assertEquals("catppuccin-mocha", theme)
        engine.look()
        assertTrue("Remote write must not echo back on look()", host.sent.isEmpty())

        // Local change with lagging clock still advances to prev + 1 (6001)
        host.clockMs = 5_500L
        theme = "solarized-dark"
        engine.look()
        assertEquals(1, host.sent.size)
        assertEquals(6_001L, JSONArray(host.sent[0].second).getLong(0))
    }

    @Test
    fun computerYieldsToPhoneOnTie() {
        val host = FakeHost(currentSide = "computer", clockMs = 5_000L)
        val engine = SettingsSyncEngine(host)
        var theme = "nord" // away from default -> dawn-of-time 1
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "theme"
            override val fallback: Any = "system"
            override fun read(): Any = theme
            override fun write(value: Any?) { theme = value as String }
            override fun valid(value: Any?): Boolean = value is String
        })

        // Phone's dawn-of-time (1) beats computer's dawn-of-time (1)
        engine.take("s:theme", """[1,"one-dark"]""".toByteArray())
        assertEquals("one-dark", theme)
    }

    @Test
    fun heldQueueAppliesOnResumeAndBroadcastsLocalChanges() {
        val host = FakeHost(currentSide = "phone", isEnabled = false, clockMs = 10_000L)
        val engine = SettingsSyncEngine(host)
        var bg = "none"
        var tries = 5
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "background"
            override val fallback: Any = "none"
            override fun read(): Any = bg
            override fun write(value: Any?) { bg = value as String }
            override fun valid(value: Any?): Boolean = value is String
        })
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "sendTries"
            override val fallback: Any = 5
            override fun read(): Any = tries
            override fun write(value: Any?) { tries = (value as Number).toInt() }
            override fun valid(value: Any?): Boolean = value is Number && value.toInt() in 1..8
        })

        // While disabled, remote update is held (not applied yet)
        engine.take("s:background", """[20000,"doodles"]""".toByteArray())
        assertEquals("none", bg)
        assertTrue(host.held.containsKey("background"))

        // Local change while disabled still records timestamp, sends nothing
        tries = 3
        engine.look()
        assertTrue(host.sent.isEmpty())

        // Enabling + resume() applies held background and tells peer about sendTries + background
        host.isEnabled = true
        engine.resume()
        assertEquals("doodles", bg)
        assertTrue(host.held.isEmpty())
        assertTrue(host.sent.any { it.first == "s:sendTries" && it.second == "[10000,3]" })
    }

    @Test
    fun manySettingSupportsDeletionTombstonesAndScopeSwitch() {
        val host = FakeHost(currentSide = "phone", clockMs = 10_000L)
        val engine = SettingsSyncEngine(host)
        var activeRadio = "aaaa111122223333"
        val pins = LinkedHashMap<String, MutableMap<String, JSONObject>>()
        pins[activeRadio] = linkedMapOf(
            "ch:0" to JSONObject().put("at", 0L).put("name", "Public"),
            "ch:1" to JSONObject().put("at", 1234L).put("name", "Friends")
        )
        pins["bbbb444455556666"] = linkedMapOf(
            "ch:0" to JSONObject().put("at", 0L).put("name", "Public")
        )

        engine.shareEach(object : SettingsSyncEngine.ManySetting {
            override val key = "pin"
            override fun scope(): String = activeRadio
            override fun entries(): Map<String, Any?> {
                val owner = activeRadio.take(12)
                return pins[activeRadio].orEmpty().mapKeys { "$owner/${it.key}" }
            }
            override fun write(id: String, value: Any?) {
                val conv = id.substringAfter('/')
                val map = pins.getOrPut(activeRadio) { LinkedHashMap() }
                if (value == null) map.remove(conv) else map[conv] = value as JSONObject
            }
            override fun valid(value: Any?): Boolean = value is JSONObject && value.has("at")
            override fun untouched(value: Any?): Boolean = (value as? JSONObject)?.optLong("at", -1L) == 0L
        })

        // Untouched Public pin (at=0) is NOT emitted on tellAll, only Friends pin (at=1234) is
        engine.tellAll()
        assertEquals(1, host.sent.size)
        assertEquals("s:pin:aaaa11112222/ch:1", host.sent[0].first)

        // Removing Friends pin locally sends [10000,null] tombstone
        host.sent.clear()
        pins[activeRadio]!!.remove("ch:1")
        engine.look()
        assertEquals(1, host.sent.size)
        assertEquals("s:pin:aaaa11112222/ch:1", host.sent[0].first)
        val parsed = JSONArray(host.sent[0].second)
        assertEquals(10_000L, parsed.getLong(0))
        assertTrue(parsed.isNull(1))

        // Remote deletion clears an entry cleanly
        pins[activeRadio]!!["ch:2"] = JSONObject().put("at", 5000L)
        engine.take("s:pin:aaaa11112222/ch:2", """[15000,null]""".toByteArray())
        assertNull(pins[activeRadio]!!["ch:2"])

        // Switching radio scope re-baselines without emitting false changes
        host.sent.clear()
        activeRadio = "bbbb444455556666"
        engine.look()
        assertTrue(host.sent.isEmpty())
    }

    @Test
    fun canonicalJsonIgnoresObjectKeyOrder() {
        val a = JSONObject().put("order", "latest").put("channelsFirst", false)
        val b = JSONObject().put("channelsFirst", false).put("order", "latest")
        assertEquals(SettingsSyncEngine.canonicalJson(a), SettingsSyncEngine.canonicalJson(b))
    }

    @Test
    fun rememberedDirectRadioWithoutMeshCorePrefixStaysInRadiosList() {
        val remDirect = RememberedRadio(
            address = "C9:A9:11:AF:7F:3C",
            name = "PKIO🎃",
            radioKey = "11".repeat(32),
            isRelay = false
        )
        val remPhone = RememberedRadio(
            address = "AA:BB:CC:DD:EE:FF",
            name = "Galaxy A40",
            radioKey = "22".repeat(32),
            isRelay = true
        )
        val (radios, phones) = mergeBleDevicesForDisplay(
            liveDevices = emptyList<BleDeviceInfo>(),
            rememberedBle = listOf(remDirect, remPhone),
            hiddenAddress = null
        )
        assertEquals(1, radios.size)
        assertEquals("PKIO🎃", radios[0].device.name)
        assertEquals(BleDeviceRole.RADIO, radios[0].role)
        assertEquals(1, phones.size)
        assertEquals("Galaxy A40", phones[0].device.name)
        assertEquals(BleDeviceRole.PHONE, phones[0].role)
        assertFalse(radios.any { it.device.address == remPhone.address })
    }

    @Test
    fun backupExcludedSettingSyncsOverPeerButNeverEntersOrAdoptsFromSnapshot() {
        val host = FakeHost(currentSide = "phone", clockMs = 8_000L)
        val engine = SettingsSyncEngine(host)
        var secret = ""
        engine.share(object : SettingsSyncEngine.OneSetting {
            override val key = "s3SecretKey"
            override val fallback: Any = ""
            override val includeInBackup = false
            override fun read(): Any = secret
            override fun write(value: Any?) { secret = value as String }
            override fun valid(value: Any?): Boolean = value is String && value.length <= 128
        })

        // Local change syncs to peer.
        secret = "secret-from-phone"
        engine.look()
        assertEquals(1, host.sent.size)
        assertEquals("s:s3SecretKey", host.sent[0].first)
        assertEquals("""[8000,"secret-from-phone"]""", host.sent[0].second)

        // Newer peer update applies locally.
        engine.take("s:s3SecretKey", """[9000,"secret-from-desktop"]""".toByteArray())
        assertEquals("secret-from-desktop", secret)

        // Excluded from backup snapshot and ignored by backup adopt.
        val snap = engine.snapshot()
        assertFalse(snap.has("s3SecretKey"))
        assertEquals(0, engine.adopt(JSONObject().put("s3SecretKey", "from-backup")))
        assertEquals("secret-from-desktop", secret)
    }
}
