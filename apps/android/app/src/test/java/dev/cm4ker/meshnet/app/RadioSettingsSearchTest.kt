package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.AllowedRepeatFreq
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.ui.screens.AirTone
import dev.cm4ker.meshnet.app.ui.screens.AppSettings
import dev.cm4ker.meshnet.app.ui.screens.MeshProtocolConsts
import dev.cm4ker.meshnet.app.ui.screens.ParsedPrivateKey
import dev.cm4ker.meshnet.app.ui.screens.SETTINGS_INDEX
import dev.cm4ker.meshnet.app.ui.screens.SettingSearchContext
import dev.cm4ker.meshnet.app.ui.screens.SettingsSubPage
import dev.cm4ker.meshnet.app.ui.screens.airPacketTone
import dev.cm4ker.meshnet.app.ui.screens.airPacketTypeName
import dev.cm4ker.meshnet.app.ui.screens.canRemoteControl
import dev.cm4ker.meshnet.app.ui.screens.findSettings
import dev.cm4ker.meshnet.app.ui.screens.foldSearchText
import dev.cm4ker.meshnet.app.ui.screens.formatClockMinutes
import dev.cm4ker.meshnet.app.ui.screens.isContactTrusted
import dev.cm4ker.meshnet.app.ui.screens.isValidOwnPin
import dev.cm4ker.meshnet.app.ui.screens.keyDigits
import dev.cm4ker.meshnet.app.ui.screens.pinFaultKey
import dev.cm4ker.meshnet.app.ui.screens.placeOpen
import dev.cm4ker.meshnet.app.ui.screens.rankSetting
import dev.cm4ker.meshnet.app.ui.screens.readPrivateKeyText
import dev.cm4ker.meshnet.app.ui.screens.repeatAllowed
import dev.cm4ker.meshnet.app.ui.screens.repeatFreqsText
import dev.cm4ker.meshnet.app.ui.screens.triesSpanMs
import dev.cm4ker.meshnet.app.ui.screens.trustUsed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioSettingsSearchTest {

    private fun fullCtx() = SettingSearchContext(
        online = true,
        firmware = 14,
        hasWifi = true,
        hasAlerts = true,
        hasSpooler = true,
        hasGps = true,
        hasConsole = true,
        trustUsed = true,
        lookalikesOn = true,
        hasResetRoutes = true,
        canShareRadio = true
    )

    private fun sampleSelf(
        advertLoc: Int = 0,
        telemBase: Int = 0,
        telemLoc: Int = 0,
        telemEnv: Int = 0
    ) = SelfInfo(
        advType = 1,
        txPower = 14,
        maxTxPower = 22,
        publicKey = "11".repeat(32),
        lat = 55.0,
        lon = 73.0,
        frequencyKhz = 869_525L,
        bandwidthHz = 250_000L,
        spreadingFactor = 11,
        codingRate = 5,
        name = "Alpha",
        telemetryModeBase = telemBase,
        telemetryModeLocation = telemLoc,
        telemetryModeEnvironment = telemEnv,
        manualAddContacts = 0,
        advertLocPolicy = advertLoc,
        multiAcks = 0
    )

    @Test
    fun settingsSubPageCoversWebPagesAndNativeCompanionAlerts() {
        assertEquals(38, SettingsSubPage.entries.count { it != SettingsSubPage.COMPANION_ALERTS })
        assertTrue(SettingsSubPage.COMPANION_ALERTS in SettingsSubPage.entries)
        assertTrue(SettingsSubPage.SPOOLER in SettingsSubPage.entries)
        for (page in SettingsSubPage.entries) {
            assertTrue("titleKey blank for $page", page.titleKey.isNotBlank())
        }
    }

    @Test
    fun settingsIndexHasFullCoverageAndRespectsContextFilters() {
        assertTrue("Expected >= 90 indexed settings, got ${SETTINGS_INDEX.size}", SETTINGS_INDEX.size >= 90)
        val allPages = SettingsSubPage.entries.toSet()
        val indexedPages = SETTINGS_INDEX.map { it.page }.toSet()
        assertEquals("Every SettingsSubPage should be indexed", allPages, indexedPages)

        val restricted = SettingSearchContext(
            online = true,
            firmware = 12,
            hasWifi = false,
            hasAlerts = false,
            hasSpooler = false,
            hasGps = false,
            hasConsole = false,
            trustUsed = false,
            lookalikesOn = false,
            hasResetRoutes = false,
            canShareRadio = false,
            looksForBuilds = false
        )
        val restrictedIds = SETTINGS_INDEX.filter { it.onlyWhen(restricted) }.map { it.id }.toSet()
        assertFalse("remote requires fw >= 14", "remote" in restrictedIds)
        assertFalse("power.off requires fw >= 14", "power.off" in restrictedIds)
        assertFalse("wifi requires hasWifi", "wifi" in restrictedIds)
        assertFalse("companionAlerts requires hasAlerts feature", "companionAlerts" in restrictedIds)
        assertFalse("spooler requires hasSpooler feature", "spooler" in restrictedIds)
        assertFalse("console requires hasConsole", "console" in restrictedIds)
        assertFalse("trusted requires trustUsed", "trusted" in restrictedIds)
        assertFalse("privacy.location requires hasGps", "privacy.location" in restrictedIds)
        assertFalse("messages.near requires lookalikesOn", "messages.near" in restrictedIds)
        assertFalse("messages.routesNodes requires hasResetRoutes", "messages.routesNodes" in restrictedIds)
        assertFalse("connection.share requires canShareRadio", "connection.share" in restrictedIds)
        assertFalse("about.updates hidden on Google Play builds", "about.updates" in restrictedIds)

        val fullIds = SETTINGS_INDEX.filter { it.onlyWhen(fullCtx()) }.map { it.id }.toSet()
        assertTrue("remote" in fullIds)
        assertTrue("power.off" in fullIds)
        assertTrue("wifi" in fullIds)
        assertTrue("companionAlerts" in fullIds)
        assertTrue("spooler" in fullIds)
        assertTrue("console" in fullIds)
        assertTrue("trusted" in fullIds)
        assertTrue("connection.share" in fullIds)
        assertTrue("about.updates" in fullIds)
    }

    @Test
    fun foldAndRankSettingOrdering() {
        assertEquals("еж", foldSearchText("ЁЖ "))
        assertEquals("cafe", foldSearchText("Café"))

        val exact = rankSetting("bluetooth", "Bluetooth", "Connection › Bluetooth", "pin ble")
        val prefix = rankSetting("blue", "Bluetooth", "Connection › Bluetooth", "pin ble")
        val word = rankSetting("pin", "Bluetooth PIN", "Connection › Bluetooth", "ble")
        val sub = rankSetting("tooth", "Bluetooth", "Connection › Bluetooth", "ble")
        val place = rankSetting("connection", "PIN", "Connection › Bluetooth", "ble")
        val synonym = rankSetting("pairing", "Bluetooth", "Connection › Bluetooth", "pin pairing ble")
        val miss = rankSetting("zzzz", "Bluetooth", "Connection › Bluetooth", "pin ble")

        assertEquals(100, exact)
        assertEquals(80, prefix)
        assertEquals(60, word)
        assertEquals(45, sub)
        assertEquals(35, place)
        assertEquals(20, synonym)
        assertEquals(0, miss)
    }

    @Test
    fun findSettingsReturnsEmptyForBlankQuery() {
        assertTrue(findSettings("   ", fullCtx(), "en").isEmpty())
    }

    @Test
    fun repeatAllowedChecksFrequencyBands() {
        assertTrue(repeatAllowed(869_525, null))
        assertTrue(repeatAllowed(869_525, emptyList()))

        val bands = listOf(
            AllowedRepeatFreq(433_000, 434_790),
            AllowedRepeatFreq(869_400, 869_650)
        )
        assertTrue(repeatAllowed(869_525, bands))
        assertTrue(repeatAllowed(433_000, bands))
        assertFalse(repeatAllowed(915_000, bands))
        assertEquals("433–434.79, 869.4–869.65", repeatFreqsText(bands))
    }

    @Test
    fun privacyAndContactFlagHelpers() {
        assertFalse(placeOpen(sampleSelf(advertLoc = 0, telemLoc = 0), hasGps = true))
        assertTrue(placeOpen(sampleSelf(advertLoc = 1, telemLoc = 0), hasGps = false))
        assertTrue(placeOpen(sampleSelf(advertLoc = 0, telemLoc = 1), hasGps = true))
        assertFalse(placeOpen(sampleSelf(advertLoc = 0, telemLoc = 1), hasGps = false))

        assertFalse(trustUsed(sampleSelf(telemBase = 0, telemLoc = 0, telemEnv = 0)))
        assertTrue(trustUsed(sampleSelf(telemBase = 1)))
        assertTrue(trustUsed(sampleSelf(telemEnv = 1)))
        assertFalse(trustUsed(sampleSelf(telemBase = 2, telemLoc = 2, telemEnv = 2)))

        assertFalse(isContactTrusted(0x01))
        assertTrue(isContactTrusted(0x02))
        assertTrue(isContactTrusted(0x0E))
        assertFalse(canRemoteControl(0x0F))
        assertTrue(canRemoteControl(0x10))
    }

    @Test
    fun sendTriesSpanFollowsDirectRetryLadder() {
        assertEquals(0L, triesSpanMs(1))
        assertEquals(0L, triesSpanMs(2))
        assertEquals(45_000L, triesSpanMs(3))
        assertEquals(165_000L, triesSpanMs(4))
        assertEquals(465_000L, triesSpanMs(5))
        assertEquals(1_185_000L, triesSpanMs(6))
    }

    @Test
    fun blePinValidationRejectsLeadingZero() {
        assertEquals("radio.pin.zero", pinFaultKey("012345"))
        assertNull(pinFaultKey("123456"))
        assertFalse(isValidOwnPin("012345"))
        assertFalse(isValidOwnPin("12345"))
        assertTrue(isValidOwnPin("123456"))
    }

    @Test
    fun privateKeyValidationMatchesMeshcoreClampingRules() {
        // Construct a valid clamped 64-byte private key hex: b0 & 7 == 0, b31 & 0x80 == 0, b31 & 0x40 != 0
        val validBytes = ByteArray(64) { 0x42 }
        validBytes[0] = (validBytes[0].toInt() and 0xF8).toByte() // 0x40
        validBytes[31] = ((validBytes[31].toInt() and 0x3F) or 0x40).toByte() // 0x42
        val validHex = validBytes.joinToString("") { "%02x".format(it) }

        assertEquals(validHex, keyDigits("0x${validHex.chunked(8).joinToString(" ")}"))

        val okBare = readPrivateKeyText(validHex)
        assertTrue(okBare is ParsedPrivateKey.Found)
        assertEquals(validHex, (okBare as ParsedPrivateKey.Found).privateKeyHex)

        // Bad clamping bit (unclamped b0 = 0x41)
        val badClamp = "41" + validHex.substring(2)
        val shapeFault = readPrivateKeyText(badClamp)
        assertTrue(shapeFault is ParsedPrivateKey.Fault && shapeFault.code == "shape")

        // Reserved public key prefix 0x00 in ommesh-key JSON
        val badPrefixJson = """{"format":"ommesh-key","version":1,"name":"Test","publicKey":"00${"11".repeat(31)}","privateKey":"$validHex"}"""
        val prefixFault = readPrivateKeyText(badPrefixJson)
        assertTrue(prefixFault is ParsedPrivateKey.Fault && prefixFault.code == "prefix")

        // Valid ommesh-backup envelope extracts key seamlessly
        val backupJson = """{"format":"ommesh-backup","version":1,"saved":"2026-01-01T00:00:00Z","key":{"name":"Moved","publicKey":"12${"ab".repeat(31)}","privateKey":"$validHex"}}"""
        val fromBackup = readPrivateKeyText(backupJson)
        assertTrue(fromBackup is ParsedPrivateKey.Found)
        assertEquals("Moved", (fromBackup as ParsedPrivateKey.Found).name)
        assertNotNull(fromBackup.savedMs)

        // Too short & non-hex
        val shortFault = readPrivateKeyText("abcd")
        assertTrue(shortFault is ParsedPrivateKey.Fault && shortFault.code == "length" && shortFault.digits == 4)
        val notHexFault = readPrivateKeyText("zzzz".repeat(32))
        assertTrue(notHexFault is ParsedPrivateKey.Fault && notHexFault.code == "notHex")
    }

    @Test
    fun airPacketTypeNamesAndTones() {
        assertEquals("ADVERT", airPacketTypeName(MeshProtocolConsts.PAYLOAD_ADVERT))
        assertEquals(AirTone.ADV, airPacketTone(MeshProtocolConsts.PAYLOAD_ADVERT))
        assertEquals("TXT_MSG", airPacketTypeName(MeshProtocolConsts.PAYLOAD_TXT_MSG))
        assertEquals(AirTone.MSG, airPacketTone(MeshProtocolConsts.PAYLOAD_TXT_MSG))
        assertEquals("GRP_TXT", airPacketTypeName(MeshProtocolConsts.PAYLOAD_GROUP_TEXT))
        assertEquals(AirTone.MSG, airPacketTone(MeshProtocolConsts.PAYLOAD_GROUP_TEXT))
        assertEquals("ACK", airPacketTypeName(MeshProtocolConsts.PAYLOAD_ACK))
        assertEquals(AirTone.SVC, airPacketTone(MeshProtocolConsts.PAYLOAD_ACK))
        assertEquals("RAW", airPacketTypeName(MeshProtocolConsts.PAYLOAD_RAW_CUSTOM))
        assertEquals("TYPE 12", airPacketTypeName(12))
    }

    @Test
    fun appSettingsTextScaleSupportsAll7WebSteps() {
        assertEquals(7, OmmeshAppPrefs.TEXT_SCALE_STEPS.size)
        assertEquals(0.90f, AppSettings(textScaleIdx = 0).textScale(), 0.001f)
        assertEquals(1.00f, AppSettings(textScaleIdx = 1).textScale(), 0.001f)
        assertEquals(2.00f, AppSettings(textScaleIdx = 6).textScale(), 0.001f)
        assertEquals(2.00f, AppSettings(textScaleIdx = 99).textScale(), 0.001f)
        assertEquals("23:30", formatClockMinutes(23 * 60 + 30))
    }
}
