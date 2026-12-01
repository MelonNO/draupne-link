package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The lab, 2026-11-25 (call-reserve scene): a reserve called a second after it took DEEP SLEEP. Its last fleet report,
 * from before it slept, counted as "heard awake" - the call was done, and its next check-in was answered "sleep on": it
 * woke a check-in (a minute) late. Only a report that came after the call says it is awake. Names made up.
 */
class LaunchWakeRaceTest {
    @Test
    void aReportFromBeforeTheCallDoesNotEndIt() {
        LaunchWake w = new LaunchWake();
        assertTrue(w.call("MobileBravo", 10_000));
        w.reportHeard("MobileBravo", 1_800, 10_600); // its last report came at 8 800: before the call, as it went to sleep
        assertTrue(w.wanted("MobileBravo", 70_000), "woken at its next check-in");
        w.reportHeard("MobileBravo", 300, 70_000); // a report since the call, but before its wake: still asleep for it
        assertTrue(w.wanted("MobileBravo", 70_000));
        assertTrue(w.answered("MobileBravo", 70_100)); // its check-in: "wake"
        w.reportHeard("MobileBravo", 300, 71_000); // a report since its wake: awake
        assertFalse(w.wanted("MobileBravo", 71_000));
    }

    @Test
    void neverHeardIsNoWaking() {
        LaunchWake w = new LaunchWake();
        w.call("MobileBravo", 10_000);
        w.reportHeard("MobileBravo", Long.MAX_VALUE, 11_000);
        w.reportHeard("Other", 0, 11_000);
        w.reportHeard(null, 0, 11_000);
        assertTrue(w.wanted("MobileBravo", 11_000));
    }
}
