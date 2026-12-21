package dev.cm4ker.meshnet.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSettingsTest {
    @Test fun android7OnlyOpensAppDetails() {
        var opened = false
        assertTrue(MessageNotifier.openAppSettings(null) { opened = true })
        assertTrue(opened)
    }

    @Test fun workingNotificationsPageEndsTheRequest() {
        assertTrue(MessageNotifier.openAppSettings({}) { error("opened a second page") })
    }

    @Test fun blockedPagesFallBackOnceAndCanReportFailure() {
        val refused: () -> Unit = { throw SecurityException() }
        assertTrue(MessageNotifier.openAppSettings(refused) {})
        assertFalse(MessageNotifier.openAppSettings(refused, refused))
        assertFalse(MessageNotifier.openAppSettings(null, refused))
    }
}
