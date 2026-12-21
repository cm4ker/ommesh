package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.ConnectStage
import dev.cm4ker.meshnet.app.model.ConnectStageMachine
import dev.cm4ker.meshnet.app.model.LinkReconnectState
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.LogEntry
import dev.cm4ker.meshnet.app.radio.RadioConnectFailure
import dev.cm4ker.meshnet.app.session.ReconnectPolicy
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectStageMachineTest {
    @Test
    fun onlyUnsupportedTcpAppStartStopsAutomaticAttempts() {
        val failure = ReconnectPolicy.handshakeFailure(tcp = true, appStartErrorCode = 1)
        assertEquals(RadioConnectFailure.UNSUPPORTED_COMPANION, failure)
        assertFalse(ReconnectPolicy.shouldRetryInitialConnect(1, 3, failure))
        val (state, delay) = ReconnectPolicy.nextDroppedState(LinkReconnectState(), "unsupported", 100L, failure)
        assertFalse(state.reconnecting)
        assertEquals(null, delay)
        assertEquals(RadioConnectFailure.TRANSIENT, ReconnectPolicy.handshakeFailure(false, 1))
        assertEquals(RadioConnectFailure.TRANSIENT, ReconnectPolicy.handshakeFailure(true, 4))
        assertEquals(RadioConnectFailure.TRANSIENT, ReconnectPolicy.handshakeFailure(true, null))
        assertEquals(1, SessionSnapshot.fromMetaJson("""{"appStartErrorCode":1}""").appStartErrorCode)
        assertNull(SessionSnapshot.fromMetaJson("""{}""").appStartErrorCode)
        assertNull(SessionSnapshot.fromMetaJson("""{"appStartErrorCode":999}""").appStartErrorCode)
    }


    @Test
    fun normalRealRadioHandshakeAdvancesThroughAllThreeSteps() {
        var stage = ConnectStage.TRANSPORT
        // Transport is still opening while session reports DISCONNECTED: never drop to IDLE.
        stage = ConnectStageMachine.onSessionStatus(stage, SessionStatus.DISCONNECTED)
        assertEquals(ConnectStage.TRANSPORT, stage)
        assertTrue(stage.isBusy)

        // Transport connected -> controller advances to HELLO (2 / 3).
        stage = ConnectStage.HELLO
        // AppStart (0x01) and DeviceQuery (0x16) stay on step 2 / 3.
        stage = ConnectStageMachine.onOutgoingCommand(stage, 0x01)
        assertEquals(ConnectStage.HELLO, stage)
        stage = ConnectStageMachine.onOutgoingCommand(stage, 0x16)
        assertEquals(ConnectStage.HELLO, stage)
        // Session entering SYNCING after SelfInfo must not skip step 2 before DeviceQuery finishes.
        stage = ConnectStageMachine.onSessionStatus(stage, SessionStatus.SYNCING)
        assertEquals(ConnectStage.HELLO, stage)

        // DeviceQuery completed -> SetDeviceTime (0x06) advances to step 3 / 3 (HISTORY).
        stage = ConnectStageMachine.onOutgoingCommand(stage, ConnectStageMachine.CMD_SET_DEVICE_TIME)
        assertEquals(ConnectStage.HISTORY, stage)
        assertTrue(stage.isBusy)

        // SetDeviceTime completed -> GetContacts (0x04) finishes connect card into DONE (green 3 / 3).
        stage = ConnectStageMachine.onOutgoingCommand(stage, ConnectStageMachine.CMD_GET_CONTACTS)
        assertEquals(ConnectStage.DONE, stage)
        assertFalse(stage.isBusy)
        assertTrue(stage.isInProgress)
    }

    @Test
    fun skippedClockSyncStillCompletesOnGetContacts() {
        val next = ConnectStageMachine.onOutgoingCommand(
            ConnectStage.HELLO,
            ConnectStageMachine.CMD_GET_CONTACTS
        )
        assertEquals(ConnectStage.DONE, next)
    }

    @Test
    fun appStartFailureReturnsToIdleSoErrorCardShows() {
        assertEquals(
            ConnectStage.IDLE,
            ConnectStageMachine.onSessionStatus(ConnectStage.HELLO, SessionStatus.DISCONNECTED)
        )
        assertEquals(
            ConnectStage.IDLE,
            ConnectStageMachine.onSessionStatus(ConnectStage.HISTORY, SessionStatus.DISCONNECTED)
        )
        assertEquals(
            ConnectStage.IDLE,
            ConnectStageMachine.onSessionStatus(ConnectStage.DONE, SessionStatus.DISCONNECTED)
        )
    }

    @Test
    fun sessionReadySafetyNetNeverLeavesConnectStuck() {
        assertEquals(
            ConnectStage.DONE,
            ConnectStageMachine.onSessionStatus(ConnectStage.HELLO, SessionStatus.READY)
        )
        assertEquals(
            ConnectStage.DONE,
            ConnectStageMachine.onSessionStatus(ConnectStage.HISTORY, SessionStatus.READY)
        )
        // Once already in Workspace (READY), further status updates stay READY.
        assertEquals(
            ConnectStage.READY,
            ConnectStageMachine.onSessionStatus(ConnectStage.READY, SessionStatus.READY)
        )
        // Once in Workspace (READY), a transport drop (SessionStatus.DISCONNECTED) keeps READY so
        // Workspace remains mounted over cached history while auto-reconnect runs.
        assertEquals(
            ConnectStage.READY,
            ConnectStageMachine.onSessionStatus(ConnectStage.READY, SessionStatus.DISCONNECTED)
        )
    }

    @Test
    fun reconnectPolicyBackoffAndErrorClassificationMatchWebLinkTs() {
        // Exponential backoff: 1s -> 2s -> 4s -> 8s -> 16s -> 30s -> 30s
        assertEquals(1_000L, ReconnectPolicy.nextDelayMs(attempt = 1, btOff = false))
        assertEquals(2_000L, ReconnectPolicy.nextDelayMs(attempt = 2, btOff = false))
        assertEquals(4_000L, ReconnectPolicy.nextDelayMs(attempt = 3, btOff = false))
        assertEquals(8_000L, ReconnectPolicy.nextDelayMs(attempt = 4, btOff = false))
        assertEquals(16_000L, ReconnectPolicy.nextDelayMs(attempt = 5, btOff = false))
        assertEquals(30_000L, ReconnectPolicy.nextDelayMs(attempt = 6, btOff = false))
        assertEquals(30_000L, ReconnectPolicy.nextDelayMs(attempt = 10, btOff = false))

        // Bluetooth off -> constant 2s poll with attempt reset to 0
        assertEquals(2_000L, ReconnectPolicy.nextDelayMs(attempt = 5, btOff = true))
        val (btState, btDelay) = ReconnectPolicy.nextDroppedState(
            prev = LinkReconnectState(attempt = 4),
            reason = "Bluetooth is off",
            nowMs = 10_000L, failure = RadioConnectFailure.BLUETOOTH_OFF
        )
        assertTrue(btState.dropped)
        assertTrue(btState.reconnecting)
        assertTrue(btState.btOff)
        assertFalse(btState.needsPairing)
        assertEquals(0, btState.attempt)
        assertEquals(2_000L, btDelay)
        assertEquals(12_000L, btState.nextRetryAtMs)

        // Pairing failure -> stops auto-retry and flags needsPairing
        val (pairState, pairDelay) = ReconnectPolicy.nextDroppedState(
            prev = LinkReconnectState(attempt = 1),
            reason = "GATT insufficient authentication (status 5)",
            nowMs = 20_000L, failure = RadioConnectFailure.PAIRING
        )
        assertTrue(pairState.dropped)
        assertFalse(pairState.reconnecting)
        assertTrue(pairState.needsPairing)
        assertNull(pairDelay)
        assertNull(pairState.nextRetryAtMs)

        // Initial 3-try policy retries ordinary drops up to attempt 3, stops early on btOff / pairing
        assertTrue(ReconnectPolicy.shouldRetryInitialConnect(1, 3, RadioConnectFailure.TRANSIENT))
        assertTrue(ReconnectPolicy.shouldRetryInitialConnect(2, 3, RadioConnectFailure.TRANSIENT))
        assertFalse(ReconnectPolicy.shouldRetryInitialConnect(3, 3, RadioConnectFailure.TRANSIENT))
        assertFalse(ReconnectPolicy.shouldRetryInitialConnect(1, 3, RadioConnectFailure.BLUETOOTH_OFF))
        assertFalse(ReconnectPolicy.shouldRetryInitialConnect(1, 3, RadioConnectFailure.PAIRING))
    }

    @Test
    fun persistedLogRoundTripAndLocalizedDiscoveryFormatting() {
        val entries = listOf(
            LogEntry(id = 1, timestampMs = 1_730_000_001_000L, line = "Connected\nOK"),
            LogEntry(id = 2, timestampMs = 1_730_000_002_000L, line = "Sync done")
        )
        val lines = entries.map { ReconnectPolicy.serializeLogEntry(it) }
        val parsed = ReconnectPolicy.parsePersistedLogs(lines, maxLogs = 10)
        assertEquals(2, parsed.size)
        assertEquals(1_730_000_001_000L, parsed[0].timestampMs)
        assertEquals("Connected OK", parsed[0].line)
        assertEquals("Sync done", parsed[1].line)

        // Cap enforcement keeps most recent lines
        val capped = ReconnectPolicy.parsePersistedLogs(lines, maxLogs = 1)
        assertEquals(1, capped.size)
        assertEquals("Sync done", capped[0].line)

        // Localized distance & compass formatting
        val prevLang = OmmeshI18n.currentLang
        try {
            assertEquals("350 m", ReconnectPolicy.formatDistanceLocalized(0.35, lang = OmmeshI18n.LANG_EN))
            assertEquals("12.5 km", ReconnectPolicy.formatDistanceLocalized(12.5, lang = OmmeshI18n.LANG_EN))
            assertEquals("NE", ReconnectPolicy.compassLocalized(45.0, lang = OmmeshI18n.LANG_EN))
            assertEquals("350 м", ReconnectPolicy.formatDistanceLocalized(0.35, lang = OmmeshI18n.LANG_RU))
            assertEquals("СВ", ReconnectPolicy.compassLocalized(45.0, lang = OmmeshI18n.LANG_RU))
        } finally {
            OmmeshI18n.setLanguageOverride(prevLang)
        }
    }
}
