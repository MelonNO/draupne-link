package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-79, the pilot: "make it autolaunch if able then move to the guided point, if not marked as safe to
 * autolaunch tell the user that"): GUIDED POINT HERE for the drone flown here on the ground - what the point waiting for
 * its AUTOLAUNCH does, and the words when it isn't marked. Before Q-79 none of it was there (the point went to the
 * disarmed drone).
 */
class GuidedPointLaunchTest {
    @Test
    void thePointGoesOnceUpAndIsDroppedWhenTheLaunchIsOver() {
        assertEquals(GuidedPoint.LaunchStep.SEND, GuidedPoint.launchStep(true, true, 10_000), "up and holding: the point goes");
        assertEquals(GuidedPoint.LaunchStep.WAIT, GuidedPoint.launchStep(true, false, 10_000), "on its way up: waits");
        assertEquals(GuidedPoint.LaunchStep.NOT_LAUNCHED, GuidedPoint.launchStep(false, false, 1000),
                "its launch refused, cancelled or never started: dropped");
        assertEquals(GuidedPoint.LaunchStep.TOO_LONG, GuidedPoint.launchStep(true, false, GuidedPoint.LAUNCH_WAIT_MS + 1),
                "never up in time: dropped");
        assertEquals(GuidedPoint.LaunchStep.WAIT, GuidedPoint.launchStep(true, false, GuidedPoint.LAUNCH_WAIT_MS));
    }

    @Test
    void notMarkedIsSaidInShortWords() {
        assertEquals("GUIDED POINT: MobileBravo not marked SAFE TO AUTOLAUNCH - not launched.",
                "GUIDED POINT: MobileBravo" + GuidedPoint.NOT_MARKED + ".");
    }
}
