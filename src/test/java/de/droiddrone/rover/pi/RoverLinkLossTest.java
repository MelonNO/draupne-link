package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;

import org.junit.jupiter.api.Test;

/** The Pi's own rule when the pilot's frames stop, tick by tick. */
class RoverLinkLossTest {
    static final int MANUAL = RoverRules.MODE_MANUAL, HOLD = RoverRules.MODE_HOLD, RTL = RoverRules.MODE_RTL;

    @Test
    void holdAfterTheLimitAskedAgainUntilShownNeverBefore() {
        RoverLinkLoss r = new RoverLinkLoss();
        long t0 = 10_000;
        assertFalse(r.tick(t0 + 999, t0, true, MANUAL));
        assertFalse(r.active());
        assertTrue(r.tick(t0 + 1000, t0, true, MANUAL), "HOLD at LINK_LOST_MS");
        assertTrue(r.active());
        assertFalse(r.tick(t0 + 1020, t0, true, MANUAL), "asked once");
        assertFalse(r.tick(t0 + 1000 + RoverLinkLoss.RETRY_MS - 1, t0, true, MANUAL));
        assertTrue(r.tick(t0 + 1000 + RoverLinkLoss.RETRY_MS, t0, true, MANUAL), "not shown: asked again");
        assertFalse(r.tick(t0 + 4000, t0, true, HOLD));
        assertFalse(r.tick(t0 + 9000, t0, true, HOLD), "shown: nothing more");
        assertEquals(2, r.asks());
        assertTrue(r.latched());
    }

    @Test
    void framesBackTheModeStaysTheRulesUntilThePilotPicks() {
        RoverLinkLoss r = new RoverLinkLoss();
        assertTrue(r.tick(2000, 1000, true, MANUAL));
        r.tick(2100, 1000, true, HOLD);
        assertFalse(r.tick(2200, 2150, true, HOLD), "a frame again");
        assertFalse(r.active());
        assertTrue(r.latched(), "still HOLD, the pilot hasn't picked a mode");
        r.pilotPickedMode();
        assertFalse(r.latched());
        assertFalse(r.tick(2300, 2250, true, MANUAL));
    }

    @Test
    void nothingWhileDisarmedOrBeforeAnyFrame() {
        RoverLinkLoss r = new RoverLinkLoss();
        assertFalse(r.tick(50_000, 0, true, MANUAL), "no frame since start: a radio's rover");
        assertFalse(r.active());
        assertFalse(r.tick(50_000, 1000, false, MANUAL), "disarmed");
        assertTrue(r.active(), "neutral all the same");
        assertTrue(r.tick(50_020, 1000, true, MANUAL), "armed while lost: HOLD");
    }

    @Test
    void ardupilotsOwnChoiceAfterHoldIsNotFought() {
        RoverLinkLoss r = new RoverLinkLoss();
        assertTrue(r.tick(2000, 1000, true, MANUAL));
        assertFalse(r.tick(2100, 1000, true, HOLD));
        assertFalse(r.tick(3000, 1000, true, RTL), "its failsafe's RTL");
        assertFalse(r.tick(9000, 1000, true, RTL));
        assertEquals(1, r.asks());
    }
}
