package de.droiddrone.pc.launch;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot's screenshot: "LAUNCH FAILED: MobileMike: NOT LAUNCHED - LOW BATTERY" every 10 s and the
 * mini-view's picture stuck - the failed call stays in the queue's list and was taken up again after its 10 s.
 */
class MiniViewsOnceTest {
    @Test
    void aFailedLaunchIsShownAndSaidOnce() {
        ReserveQueue.Call c = new ReserveQueue.Call(7, "MobileMike", 1, 61.18, 11.37, 60, 0, 60_000);
        LaunchWire.Status s = new LaunchWire.Status();
        s.callId = 7;
        s.state = LaunchSequence.NOT_LAUNCHED;
        s.reason = 0;
        s.connected = true;
        c.status = s;
        MiniViews v = new MiniViews();
        assertEquals(1, v.views(0, List.of(c), 40).size(), "its failure shown");
        assertTrue(v.takeAlerts().isEmpty());
        assertEquals(1, v.views(MiniViews.FAILED_MS - 1, List.of(c), 40).size());
        assertEquals(0, v.views(MiniViews.FAILED_MS + 1, List.of(c), 40).size(), "gone after its time");
        assertEquals(1, v.takeAlerts().size(), "then said once");
        for (long t = MiniViews.FAILED_MS + 2; t < 10 * MiniViews.FAILED_MS; t += 1000) {
            assertEquals(0, v.views(t, List.of(c), 40).size(), "never shown again (the picture stuck)");
        }
        assertTrue(v.takeAlerts().isEmpty(), "never said again");
        // the same drone's next call fails: that one is shown
        ReserveQueue.Call c2 = new ReserveQueue.Call(8, "MobileMike", 2, 61.18, 11.37, 60, 0, 60_000);
        LaunchWire.Status s2 = new LaunchWire.Status();
        s2.callId = 8;
        s2.state = LaunchSequence.LAUNCH_FAILED;
        s2.connected = true;
        c2.status = s2;
        assertEquals(1, v.views(20 * MiniViews.FAILED_MS, List.of(c, c2), 40).size());
    }
}
