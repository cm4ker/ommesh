package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.session.DiagnosticReport
import dev.cm4ker.meshnet.app.session.UpdateChecker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdateFeedTest {
    @Before fun reset() = UpdateChecker.resetForTest()

    @Test fun incompleteResponseKeepsLastVerifiedUpdateAndCheckTime() {
        val prefs = FakeSharedPreferences()
        val current = "0.13.1-dev.452.1"
        val known = UpdateChecker.applyFeedJson("""{"version":"0.13.1-dev.453.1"}""", current, 1000L, prefs)
        assertEquals("0.13.1-dev.453.1", known.latest)
        for (invalid in listOf("{}", "not JSON", """{"version":123}""", """{"version":"latest"}""")) {
            assertEquals(known, UpdateChecker.applyFeedJson(invalid, current, 2000L, prefs))
            UpdateChecker.resetForTest()
            assertEquals(known, UpdateChecker.restoreCached(prefs, current))
        }
        val checked = UpdateChecker.applyFeedJson("""{"version":"$current"}""", current, 3000L, prefs)
        assertNull(checked.latest)
        assertEquals(3000L, checked.checkedAtMs)
    }

    @Test fun invalidFirstResponseDoesNotMarkFirstCheckSuccessful() {
        val prefs = FakeSharedPreferences()
        assertEquals(0L, UpdateChecker.applyFeedJson("{}", "0.13.0", 1000L, prefs).checkedAtMs)
        assertEquals(0L, UpdateChecker.restoreCached(prefs, "0.13.0").checkedAtMs)
    }

    @Test fun googlePlayBuildsNeverLookForGithubApks() {
        assertTrue(UpdateChecker.looksForBuilds(forPlayBuild = false, installerPkg = null))
        assertTrue(UpdateChecker.looksForBuilds(forPlayBuild = false, installerPkg = "com.google.android.packageinstaller"))
        assertFalse(UpdateChecker.looksForBuilds(forPlayBuild = true, installerPkg = null))
        assertFalse(UpdateChecker.looksForBuilds(forPlayBuild = false, installerPkg = UpdateChecker.PLAY_STORE_PACKAGE))
        assertFalse(UpdateChecker.looksForBuilds(forPlayBuild = true, installerPkg = UpdateChecker.PLAY_STORE_PACKAGE))

        val prefs = FakeSharedPreferences()
        val state = runBlocking {
            UpdateChecker.checkForBuild(prefs, "0.14.0", force = true, enabled = false)
        }
        assertNull(state.latest)
        assertEquals(0L, state.checkedAtMs)
        assertFalse(state.checking)
    }

    @Test fun diagnosticAppLineDistinguishesGooglePlayFromGithubApk() {
        assertEquals(
            "Ommesh 0.14.0 · android · ru",
            DiagnosticReport.appLine("0.14.0", "ru", forPlay = false, installerPkg = null)
        )
        assertEquals(
            "Ommesh 0.14.0 · android (play) · ru",
            DiagnosticReport.appLine("0.14.0", "ru", forPlay = true, installerPkg = null)
        )
        assertEquals(
            "Ommesh 0.14.0 · android (play) · en",
            DiagnosticReport.appLine("0.14.0", "en", forPlay = false, installerPkg = UpdateChecker.PLAY_STORE_PACKAGE)
        )
    }
}
