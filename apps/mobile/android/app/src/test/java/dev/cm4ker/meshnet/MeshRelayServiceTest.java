package dev.cm4ker.meshnet;

import static org.junit.Assert.*;

import org.junit.Test;

public class MeshRelayServiceTest {
    private final MeshRelayService.NoticeState link = new MeshRelayService.NoticeState();
    private final MeshRelayService.State down = new MeshRelayService.State("A", false, false, false, null);
    private final MeshRelayService.State up = new MeshRelayService.State("A", true, false, false, null);

    @Test
    public void aRefusedStartLeavesNoNotice() {
        assertFalse(link.update(up));
        assertNull(link.current());
    }

    @Test
    public void onlyTheForegroundServiceMayRefreshTheLatestState() {
        link.requested(down);
        assertFalse(link.update(up));
        assertSame(up, link.current());
        link.promoted();
        assertTrue(link.update(down));
        assertSame(down, link.current());
        link.destroyed();
        assertFalse(link.update(up));
    }

    @Test
    public void stopOrRefusedPromotionDiscardsQueuedRefreshes() {
        link.requested(down);
        link.stop();
        assertFalse(link.update(up));
        assertNull(link.current());
        link.requested(up);
        link.promoted();
        link.stop();
        assertFalse(link.update(down));
        assertNull(link.current());
    }

    @Test
    public void aQueuedRestartSurvivesDestructionOfThePreviousService() {
        link.requested(down);
        link.promoted();
        link.stop();
        link.requested(up);
        link.destroyed();
        assertSame(up, link.current());
        assertFalse(link.update(up));
        link.promoted();
        assertTrue(link.update(down));
    }
}
