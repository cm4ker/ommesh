package dev.cm4ker.meshnet;

import static org.junit.Assert.*;

import org.junit.Test;

public class NotificationSettingsTest {
    @Test
    public void android7OnlyOpensAppDetails() {
        StringBuilder opened = new StringBuilder();
        assertTrue(NoticesPlugin.openAppSettings(null, () -> opened.append("details")));
        assertEquals("details", opened.toString());
    }

    @Test
    public void workingNotificationsPageEndsTheRequest() {
        assertTrue(NoticesPlugin.openAppSettings(() -> {}, () -> fail("opened a second page")));
    }

    @Test
    public void blockedPagesFallBackOnceAndCanReportFailure() {
        Runnable refused = () -> { throw new SecurityException(); };
        assertTrue(NoticesPlugin.openAppSettings(refused, () -> {}));
        assertFalse(NoticesPlugin.openAppSettings(refused, refused));
        assertFalse(NoticesPlugin.openAppSettings(null, refused));
    }
}
