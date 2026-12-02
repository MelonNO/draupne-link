package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.RoverLinkLoss.Ask;

import org.junit.jupiter.api.Test;

/** The link-loss drive back, tick by tick (RoverLinkLoss.step): every phase, every way out. */
class RoverDriveBackTest {
    static final int MANUAL = RoverRules.MODE_MANUAL, HOLD = RoverRules.MODE_HOLD, AUTO = RoverRules.MODE_AUTO,
            RTL = RoverRules.MODE_RTL, SRTL = RoverRules.MODE_SMART_RTL, GUIDED = RoverRules.MODE_GUIDED;
    static final long LAST = 10_000, LOST = LAST + RoverRules.LINK_LOST_MS;

    private static Ask step(RoverLinkLoss r, long now, int mode, int wait, boolean can) {
        return r.step(now, LAST, true, mode, wait, false, () -> can, false);
    }

    /** Lost, HOLD asked and shown at LOST + 100: the wait counts from there. */
    private static RoverLinkLoss heldAt(int wait) {
        RoverLinkLoss r = new RoverLinkLoss();
        assertEquals(Ask.NONE, step(r, LOST - 1, MANUAL, wait, true));
        assertEquals(Ask.HOLD, step(r, LOST, MANUAL, wait, true), "HOLD at 1 s as today");
        assertEquals(Ask.NONE, step(r, LOST + 100, HOLD, wait, true));
        return r;
    }

    @Test
    void waitThenSmartRtlThenTheEnd() {
        RoverLinkLoss r = heldAt(30);
        assertEquals(RoverDriveWire.PHASE_WAITING, r.phase());
        assertEquals(30, r.leftS(LOST + 100));
        assertEquals(1, r.leftS(LOST + 100 + 29_500));
        assertTrue(r.driveBackPending(), "the Pi's own disarm waits");
        assertEquals(Ask.NONE, step(r, LOST + 100 + 29_999, HOLD, 30, true));
        assertEquals(Ask.SMART_RTL, step(r, LOST + 100 + 30_000, HOLD, 30, true), "after the wait: back along its track");
        assertEquals(RoverDriveWire.PHASE_DRIVING_BACK, r.phase());
        assertEquals(0, r.leftS(LOST + 100 + 30_000));
        assertEquals(Ask.NONE, step(r, LOST + 100 + 30_200, SRTL, 30, true));
        assertTrue(r.driveBackPending());
        assertEquals(Ask.NONE, r.step(LOST + 100 + 90_000, LAST, true, SRTL, 30, false, () -> true, false), "driving");
        assertEquals(Ask.HOLD, r.step(LOST + 100 + 95_000, LAST, true, SRTL, 30, false, () -> true, true), "arrived: HOLD");
        assertEquals(RoverDriveWire.PHASE_BACK, r.phase());
        assertEquals(LOST + 100 + 95_000, r.backAt());
        assertFalse(r.driveBackPending());
        assertEquals(Ask.NONE, step(r, LOST + 100 + 95_100, HOLD, 30, true));
        assertEquals(Ask.NONE, step(r, LOST + 100 + 200_000, HOLD, 30, true), "it stays");
        assertEquals(1, r.drivesBack());
    }

    @Test
    void smartRtlRefusedThenRtlRefusedThenHolding() {
        RoverLinkLoss r = heldAt(5);
        long t = LOST + 100 + 5000;
        assertEquals(Ask.SMART_RTL, step(r, t, HOLD, 5, true));
        assertEquals(Ask.NONE, step(r, t + RoverLinkLoss.BACK_SHOWN_MS - 1, HOLD, 5, true));
        assertEquals(Ask.RTL, step(r, t + RoverLinkLoss.BACK_SHOWN_MS, HOLD, 5, true), "no track kept: straight home");
        assertEquals(Ask.NONE, step(r, t + 2 * RoverLinkLoss.BACK_SHOWN_MS - 1, HOLD, 5, true));
        assertEquals(Ask.NONE, step(r, t + 2 * RoverLinkLoss.BACK_SHOWN_MS, HOLD, 5, true), "RTL refused too: it is in HOLD already");
        assertEquals(RoverDriveWire.PHASE_HOLDING, r.phase());
        assertEquals(Ask.NONE, step(r, t + 100_000, HOLD, 5, true), "and stays");
    }

    @Test
    void rtlShownAfterSmartRtlRefused() {
        RoverLinkLoss r = heldAt(5);
        long t = LOST + 100 + 5000;
        assertEquals(Ask.SMART_RTL, step(r, t, HOLD, 5, true));
        assertEquals(Ask.RTL, step(r, t + RoverLinkLoss.BACK_SHOWN_MS, HOLD, 5, true));
        assertEquals(Ask.NONE, step(r, t + RoverLinkLoss.BACK_SHOWN_MS + 200, RTL, 5, true));
        assertEquals(RoverDriveWire.PHASE_DRIVING_BACK, r.phase());
        // ArduRover ends it by itself in HOLD: back
        assertEquals(Ask.NONE, step(r, t + 60_000, HOLD, 5, true));
        assertEquals(RoverDriveWire.PHASE_BACK, r.phase());
    }

    @Test
    void itCannotNoPositionOrADiffBetweenItHoldsForTheRestOfThisLoss() {
        RoverLinkLoss r = heldAt(5);
        long t = LOST + 100 + 5000;
        assertEquals(Ask.NONE, step(r, t, HOLD, 5, false));
        assertEquals(RoverDriveWire.PHASE_HOLDING, r.phase());
        assertEquals(Ask.NONE, step(r, t + 60_000, HOLD, 5, true), "the GPS back later: still holding");
        assertEquals(0, r.drivesBack());
        assertFalse(r.driveBackPending());
    }

    @Test
    void neverWhenTheWaitIsNever() {
        RoverLinkLoss r = heldAt(RoverDriveWire.WAIT_NEVER);
        assertEquals(RoverDriveWire.PHASE_HOLDING, r.phase());
        assertFalse(r.driveBackPending());
        assertEquals(Ask.NONE, step(r, LOST + 3_600_000, HOLD, RoverDriveWire.WAIT_NEVER, true));
        assertEquals(0, r.drivesBack());
    }

    @Test
    void theLinkBackWhileWaitingItStaysInHold() {
        RoverLinkLoss r = heldAt(30);
        assertEquals(Ask.NONE, r.step(LOST + 5000, LOST + 4990, true, HOLD, 30, false, () -> true, false), "frames back: HOLD already");
        assertEquals(RoverDriveWire.PHASE_NONE, r.phase());
        assertFalse(r.active());
        assertTrue(r.latched(), "the pilot picks the next mode");
        assertEquals(Ask.NONE, r.step(LOST + 60_000, LOST + 59_990, true, HOLD, 30, false, () -> true, false), "never drives back now");
        assertEquals(0, r.drivesBack());
    }

    @Test
    void theLinkBackWhileDrivingBackHoldUntilShownOrThePilotPicks() {
        RoverLinkLoss r = heldAt(5);
        long t = LOST + 100 + 5000;
        assertEquals(Ask.SMART_RTL, step(r, t, HOLD, 5, true));
        assertEquals(Ask.NONE, step(r, t + 200, SRTL, 5, true));
        long back = t + 10_000;
        assertEquals(Ask.HOLD, r.step(back, back - 10, true, SRTL, 5, false, () -> true, false), "frames back: HOLD");
        assertEquals(Ask.NONE, r.step(back + 100, back + 90, true, SRTL, 5, false, () -> true, false));
        assertEquals(Ask.HOLD, r.step(back + RoverLinkLoss.RETRY_MS, back + RoverLinkLoss.RETRY_MS - 10, true, SRTL, 5, false, () -> true, false),
                "asked again until shown");
        assertEquals(Ask.NONE, r.step(back + 2000, back + 1990, true, HOLD, 5, false, () -> true, false), "shown");
        assertEquals(Ask.NONE, r.step(back + 3000, back + 2990, true, MANUAL, 5, false, () -> true, false), "the pilot drives on");
        // a second time, the pilot picks a mode before HOLD shows: no more HOLD asked
        RoverLinkLoss q = heldAt(5);
        assertEquals(Ask.SMART_RTL, step(q, t, HOLD, 5, true));
        assertEquals(Ask.NONE, step(q, t + 200, SRTL, 5, true));
        assertEquals(Ask.HOLD, q.step(back, back - 10, true, SRTL, 5, false, () -> true, false));
        q.pilotPickedMode();
        assertEquals(Ask.NONE, q.step(back + RoverLinkLoss.RETRY_MS, back + RoverLinkLoss.RETRY_MS - 10, true, SRTL, 5, false, () -> true, false));
    }

    @Test
    void aRouteGoesOnWithoutTheLinkThenTheRuleFromItsEnd() {
        RoverLinkLoss r = new RoverLinkLoss();
        assertEquals(Ask.NONE, r.step(LOST, LAST, true, AUTO, 5, true, () -> true, false), "no HOLD: the route goes on");
        assertEquals(RoverDriveWire.PHASE_CONTINUING, r.phase());
        assertTrue(r.active(), "neutral sticks all the same");
        assertTrue(r.driveBackPending());
        assertEquals(Ask.NONE, r.step(LOST + 60_000, LAST, true, AUTO, 5, true, () -> true, false));
        // the route ends: ArduRover holds; "continue" is over (RoverDrive.watch): the wait from here, then back
        long end = LOST + 90_000;
        assertEquals(Ask.NONE, r.step(end, LAST, true, HOLD, 5, false, () -> true, false));
        assertEquals(RoverDriveWire.PHASE_WAITING, r.phase());
        assertEquals(Ask.SMART_RTL, r.step(end + 5000, LAST, true, HOLD, 5, false, () -> true, false));
        // not ticked: AUTO is stopped as any mode
        RoverLinkLoss q = new RoverLinkLoss();
        assertEquals(Ask.HOLD, q.step(LOST, LAST, true, AUTO, 5, false, () -> true, false));
        // ticked, but GUIDED (not a route): HOLD
        RoverLinkLoss g = new RoverLinkLoss();
        assertEquals(Ask.HOLD, g.step(LOST, LAST, true, GUIDED, 5, true, () -> true, false));
    }

    @Test
    void ardupilotsOwnChoiceWhileWaitingIsNotFought() {
        RoverLinkLoss r = heldAt(30);
        assertEquals(Ask.NONE, step(r, LOST + 5000, RTL, 30, true), "its own failsafe's choice");
        assertEquals(Ask.NONE, step(r, LOST + 100 + 30_000, RTL, 30, true), "no drive back of the Pi's on top");
        assertEquals(0, r.drivesBack());
    }

    @Test
    void disarmedNothing() {
        RoverLinkLoss r = new RoverLinkLoss();
        assertEquals(Ask.NONE, r.step(LOST, LAST, false, HOLD, 5, false, () -> true, false));
        assertEquals(RoverDriveWire.PHASE_NONE, r.phase());
        assertFalse(r.driveBackPending());
    }
}
