package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "when pressing standby while flying ... it should just keep the drone loitering if in the air",
 * and a drone sent off on a route "should then be possible to dissconnect from". The pilot's clean Disconnect leaves an
 * armed ArduPilot drone to what it does; a link lost without a word keeps ArduLinkLossRule's brake and return.
 * The phone's ArduLinkLoss: while {@link UnattendedHold#on()} the rule isn't asked.
 * <p>
 * Q-2 (2026-11-25, the pilot): LOITER asked until ArduPilot takes it, ALT_HOLD as the last resort; home (RTL) after 10
 * minutes or at the low battery warning, whichever comes first.
 */
class UnattendedHoldTest {
    static final int LOITER = ArduLinkLossRule.MODE_LOITER, AUTO = UnattendedHold.MODE_AUTO, STABILIZE = 0, RTL = ArduLinkLossRule.MODE_RTL,
            ALT_HOLD = ArduLinkLossRule.MODE_ALT_HOLD, LAND = ArduLinkLossRule.MODE_LAND;
    static final long TEN_MIN = UnattendedHold.HOME_AFTER_MS;

    /** What the phone's thread does each tick: the hold first; while it is on, the rule stands aside. */
    private static int tick(UnattendedHold hold, ArduLinkLossRule rule, long now, long pcHeardAt, boolean armed, int mode,
                            boolean inSession) {
        if (hold.on()) {
            int m = hold.tick(now, armed, mode, true, inSession, false);
            if (hold.on()) return m;
        }
        int a = rule.tick(now, pcHeardAt, armed, mode, true, false);
        return a == ArduLinkLossRule.NONE ? UnattendedHold.NONE : -a; // the rule's actions negative, to tell them apart
    }

    @Test
    void standbyWhileArmedHoldsInLoiterWithoutAReturnPastTwentySeconds() {
        UnattendedHold hold = new UnattendedHold();
        ArduLinkLossRule rule = new ArduLinkLossRule();
        long left = 1000;
        hold.pilotLeft(true, left); // STANDBY while armed: the PC's Disconnect
        for (long t = left; t < left + 60_000; t += 100) {
            boolean inSession = t < left + 4000; // the left session counts up 4 s more
            int out = tick(hold, rule, t, left, true, LOITER, inSession);
            assertEquals(UnattendedHold.NONE, out, "at " + (t - left) + " ms: nothing - no brake, no return");
            assertTrue(hold.on());
        }
        assertFalse(hold.home());
        assertEquals(TEN_MIN - 60_000, hold.homeInMs(left + 60_000), "home in 9 minutes");
    }

    @Test
    void aRouteFliesOnAfterADeliberateDisconnect() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        for (int i = 0; i < 600; i++) {
            assertEquals(UnattendedHold.NONE, hold.tick(i * 100L, true, AUTO, true, i < 40, false), "AUTO left as it is");
        }
        assertTrue(hold.on());
    }

    /** Q-2: before, LOITER was asked once - lost or refused, the drone stayed in STABILIZE with centred sticks. */
    @Test
    void handsOnModesAreAskedLoiterUntilArduPilotTakesItThenAltHoldAsTheLastResort() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        assertEquals(LOITER, hold.tick(0, true, STABILIZE, true, false, false), "STABILIZE: LOITER where it is");
        assertEquals(UnattendedHold.NONE, hold.tick(100, true, STABILIZE, true, false, false), "its heartbeat has a second to show it");
        assertEquals(LOITER, hold.tick(UnattendedHold.RETRY_MS, true, STABILIZE, true, false, false), "not shown: asked again");
        assertEquals(LOITER, hold.tick(2 * UnattendedHold.RETRY_MS, true, STABILIZE, true, false, false), "and again");
        assertEquals(ALT_HOLD, hold.tick(3 * UnattendedHold.RETRY_MS, true, STABILIZE, true, false, false),
                "refused " + UnattendedHold.MAX_TRIES + " times: ALT_HOLD, the last resort");
        assertEquals(UnattendedHold.NONE, hold.tick(3 * UnattendedHold.RETRY_MS + 100, true, ALT_HOLD, true, false, false), "taken");

        UnattendedHold taken = new UnattendedHold();
        taken.pilotLeft(true, 0);
        assertEquals(LOITER, taken.tick(0, true, STABILIZE, true, false, false));
        for (long t = 1000; t < 60_000; t += 100) {
            assertEquals(UnattendedHold.NONE, taken.tick(t, true, LOITER, true, false, false), "LOITER shows: nothing more");
        }

        UnattendedHold noGps = new UnattendedHold();
        noGps.pilotLeft(true, 0);
        assertEquals(ALT_HOLD, noGps.tick(0, true, 1 /* ACRO */, false, false, false), "no GNSS: ALT_HOLD");
    }

    /** Q-2: home after 10 minutes - RTL, asked again while it doesn't show, nothing more once it does. */
    @Test
    void sentHomeAfterTenMinutes() {
        UnattendedHold hold = new UnattendedHold();
        long left = 5000;
        hold.pilotLeft(true, left);
        assertEquals(UnattendedHold.NONE, hold.tick(left + TEN_MIN - 100, true, LOITER, true, false, false), "not yet");
        assertEquals(RTL, hold.tick(left + TEN_MIN, true, LOITER, true, false, false), "10 minutes: home");
        assertTrue(hold.home());
        assertEquals(0, hold.homeInMs(left + TEN_MIN));
        assertEquals(UnattendedHold.NONE, hold.tick(left + TEN_MIN + 500, true, LOITER, true, false, false));
        assertEquals(RTL, hold.tick(left + TEN_MIN + UnattendedHold.RETRY_MS, true, LOITER, true, false, false), "not shown: again");
        for (long t = left + TEN_MIN + 2000; t < left + TEN_MIN + 60_000; t += 100) {
            assertEquals(UnattendedHold.NONE, hold.tick(t, true, RTL, true, false, false), "RTL shows: on its way");
        }
        assertEquals(UnattendedHold.NONE, hold.tick(left + TEN_MIN + 61_000, true, LAND, true, false, false), "RTL's landing: its own");
        assertTrue(hold.on());
        hold.tick(left + TEN_MIN + 90_000, false, LAND, true, false, false);
        assertFalse(hold.on(), "landed and disarmed: over");
    }

    /** Q-2: home at the low battery warning, whichever comes first - not at one sag under load. */
    @Test
    void sentHomeAtTheLowBatteryWarning() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        assertEquals(UnattendedHold.NONE, hold.tick(60_000, true, LOITER, true, false, true), "low for a moment");
        assertEquals(UnattendedHold.NONE, hold.tick(61_000, true, LOITER, true, false, false), "a sag: back up");
        assertEquals(UnattendedHold.NONE, hold.tick(62_000, true, LOITER, true, false, true));
        assertEquals(UnattendedHold.NONE, hold.tick(63_000, true, LOITER, true, false, true));
        assertEquals(RTL, hold.tick(62_000 + UnattendedHold.LOW_BATTERY_MS, true, LOITER, true, false, true), "low 2 s on end: home");
        assertTrue(hold.home());
        assertEquals(UnattendedHold.NONE, hold.tick(65_000, true, RTL, true, false, false), "home it goes, whatever the battery reads now");
    }

    /** ArduPilot's own way home or down (its battery failsafe) is never overridden. */
    @Test
    void aWayHomeOrDownArduPilotChoseIsLeftAlone() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        assertEquals(UnattendedHold.NONE, hold.tick(1000, true, LAND, true, false, false), "LAND by itself: left");
        assertEquals(UnattendedHold.NONE, hold.tick(TEN_MIN, true, LAND, true, false, false), "and not sent home over it");
        assertEquals(UnattendedHold.NONE, hold.tick(TEN_MIN + 5000, true, LOITER, true, false, false), "nor later");
        assertTrue(hold.home());
    }

    /** As the pilot decided it: an unattended drone goes home after 10 minutes - also one flying a route in AUTO. */
    @Test
    void aRouteInAutoIsSentHomeAtTenMinutesToo() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        assertEquals(UnattendedHold.NONE, hold.tick(TEN_MIN - 1, true, AUTO, true, false, false));
        assertEquals(RTL, hold.tick(TEN_MIN, true, AUTO, true, false, false));
    }

    @Test
    void aSilenceWithoutAWordStillBrakesAtOneSecondAndReturnsAtTwenty() {
        UnattendedHold hold = new UnattendedHold(); // no Disconnect said
        ArduLinkLossRule rule = new ArduLinkLossRule();
        long heard = 1000;
        assertEquals(UnattendedHold.NONE, tick(hold, rule, heard + 500, heard, true, STABILIZE, true));
        assertEquals(-ArduLinkLossRule.BRAKE, tick(hold, rule, heard + ArduLinkLossRule.BRAKE_AFTER_MS + 50, heard, true, STABILIZE, false));
        int home = UnattendedHold.NONE;
        for (long t = heard + 1200; t <= heard + ArduLinkLossRule.HOME_AFTER_MS + 200 && home == UnattendedHold.NONE; t += 100) {
            home = tick(hold, rule, t, heard, true, LOITER, false);
        }
        assertEquals(-ArduLinkLossRule.SMART_RTL, home, "home at 20 s, as before");
    }

    @Test
    void disarmingOrAPilotBackEndsIt() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        hold.tick(100, true, LOITER, true, false, false);
        hold.tick(200, false, LOITER, true, false, false);
        assertFalse(hold.on(), "disarmed: over");
        assertEquals(-1, hold.homeInMs(300));

        hold.pilotLeft(true, 1000);
        hold.tick(1100, true, LOITER, true, true, false); // the left session still counts up: still held
        assertTrue(hold.on());
        hold.tick(1200, true, LOITER, true, false, false); // it ended
        hold.tick(1300, true, LOITER, true, true, false); // a new one up: a pilot back
        assertFalse(hold.on(), "a pilot's session after the left one: attended again");

        hold.pilotLeft(true, 2000);
        hold.pilotBack(); // a new session within the 4 s (the phone's newSession)
        assertFalse(hold.on());

        hold.pilotLeft(false, 3000);
        assertFalse(hold.on(), "a Disconnect while disarmed starts nothing");
    }

    /**
     * S12 (review 2026-11-25): the left session ends and the pilot's next Connect is taken between two ticks (the
     * phone's thread asks ten times a second): the hold never sees the session down and stays on - in the new session,
     * centred sticks over the pilot's. Only the caller's pilotBack() at that Connect ends it, which Udp's no-session
     * Connect path now calls as newSession() does.
     */
    @Test
    void aSessionBackBetweenTwoTicksNeedsPilotBack() {
        UnattendedHold hold = new UnattendedHold();
        hold.pilotLeft(true, 0);
        for (int i = 0; i < 100; i++) hold.tick(i * 40L, true, LOITER, true, true, false); // 4 s of the left session, then the new one at once
        assertTrue(hold.on(), "the hold can't tell the new session from the old by itself");
        hold.pilotBack(); // Udp: a Connect taken
        assertFalse(hold.on());
        assertEquals(UnattendedHold.NONE, hold.tick(5000, true, ArduLinkLossRule.MODE_LOITER, true, true, false));
    }

    // ---- Q-29 (2026-11-25, the pilot: "Q-2's hold: LOITER until taken, home after 10 min or at low battery"): a follower
    // the group lets go (DISBAND) is held the same way - before, the link-loss rule's LOITER, then Smart RTL at 20 s

    static final int GUIDED = UnattendedHold.MODE_GUIDED;
    static final long LET_GO = UnattendedHold.LET_GO_LOITER_MS;

    /** The group's GUIDED is no hold of its own: LOITER 1 s after the letting go (the hand-over's pilot comes within it). */
    @Test
    void aFollowerLetGoInTheGroupsGuidedIsAskedLoiterAfterOneSecond() {
        UnattendedHold hold = new UnattendedHold();
        long letGo = 1000;
        hold.groupLetGo(true, letGo);
        assertTrue(hold.on() && hold.fromGroup());
        for (long t = letGo; t < letGo + LET_GO; t += 100) {
            assertEquals(UnattendedHold.NONE, hold.tick(t, true, GUIDED, true, false, false), "the hand-over's second: as it flies");
        }
        assertEquals(LOITER, hold.tick(letGo + LET_GO, true, GUIDED, true, false, false), "then LOITER where it is");
        assertEquals(UnattendedHold.NONE, hold.tick(letGo + LET_GO + 100, true, GUIDED, true, false, false), "its heartbeat has a second");
        assertEquals(LOITER, hold.tick(letGo + LET_GO + UnattendedHold.RETRY_MS, true, GUIDED, true, false, false), "not shown: again");
        for (long t = letGo + 4000; t < letGo + 60_000; t += 100) {
            assertEquals(UnattendedHold.NONE, hold.tick(t, true, LOITER, true, false, false), "LOITER taken: held");
        }
        assertEquals(UnattendedHold.NONE, hold.tick(letGo + 61_000, true, GUIDED, true, false, false),
                "a GUIDED after that (the PC's step aside): left alone, as any hold");
        assertEquals(UnattendedHold.NONE, hold.tick(letGo + 65_000, true, GUIDED, true, false, false));
        assertFalse(hold.home());

        UnattendedHold left = new UnattendedHold(); // Q-2 as it was: the pilot's own GUIDED (GO LOOK) is a hold of its own
        left.pilotLeft(true, 0);
        assertFalse(left.fromGroup());
        assertEquals(UnattendedHold.NONE, left.tick(5000, true, GUIDED, true, false, false));
    }

    /** No Smart RTL at 20 s: held until 10 minutes, then RTL - or at the low battery warning, whichever comes first. */
    @Test
    void aFollowerLetGoIsSentHomeAfterTenMinutesOrAtLowBattery() {
        UnattendedHold hold = new UnattendedHold();
        hold.groupLetGo(true, 0);
        assertEquals(LOITER, hold.tick(LET_GO, true, GUIDED, true, false, false));
        for (long t = 2000; t < TEN_MIN; t += 1000) {
            assertEquals(UnattendedHold.NONE, hold.tick(t, true, LOITER, true, false, false), "held at " + t / 1000 + " s");
        }
        assertEquals(RTL, hold.tick(TEN_MIN, true, LOITER, true, false, false), "10 minutes: home");
        assertTrue(hold.home());

        UnattendedHold low = new UnattendedHold();
        low.groupLetGo(true, 0);
        assertEquals(UnattendedHold.NONE, low.tick(30_000, true, LOITER, true, false, true), "low for a moment");
        assertEquals(RTL, low.tick(30_000 + UnattendedHold.LOW_BATTERY_MS, true, LOITER, true, false, true), "low 2 s on end: home");
    }

    /** As Q-2: a pilot's session ends it; let go on the ground starts nothing; its FC's own LAND or RTL is kept. */
    @Test
    void aPilotTakesOverAFollowerLetGoAsBefore() {
        UnattendedHold hold = new UnattendedHold();
        hold.groupLetGo(true, 0);
        hold.tick(100, true, GUIDED, true, false, false); // a follower flies without a session
        assertEquals(UnattendedHold.NONE, hold.tick(200, true, GUIDED, true, true, false), "a pilot's session (the hand-over's)");
        assertFalse(hold.on(), "attended again");

        hold.groupLetGo(false, 1000);
        assertFalse(hold.on(), "let go on the ground: nothing to hold");

        UnattendedHold down = new UnattendedHold();
        down.groupLetGo(true, 0);
        assertEquals(UnattendedHold.NONE, down.tick(2000, true, LAND, true, false, false), "its FC's LAND (the lane's end, its battery): kept");
        assertEquals(UnattendedHold.NONE, down.tick(3000, true, RTL, true, false, false), "its exit's RTL: kept");
        assertTrue(down.on());
    }
}
