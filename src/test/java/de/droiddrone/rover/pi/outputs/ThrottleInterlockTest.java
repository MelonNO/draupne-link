package de.droiddrone.rover.pi.outputs;

import static de.droiddrone.rover.RoverWire.FRONT_DIFF;
import static de.droiddrone.rover.RoverWire.GEAR;
import static de.droiddrone.rover.RoverWire.LIGHTS;
import static de.droiddrone.rover.RoverWire.REAR_DIFF;
import static de.droiddrone.rover.RoverWire.RESULT_DONE;
import static de.droiddrone.rover.RoverWire.RESULT_WORKING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.outputs.ThrottleInterlock.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ThrottleInterlockTest {
    private static final int SETTLE = RoverRules.AUX_SETTLE_MS;
    private static final int[] ALL_OFF = { 1500, 1500, 1100, 1100, 1100, 1100 };

    private static SwitchedOutputs outputs() {
        return new SwitchedOutputs(OutputsConfig.defaults(), null);
    }

    /** Feeds the same reading every 250 ms from {@code from} to {@code to}. */
    private static void feed(SwitchedOutputs so, int[] us, long from, long to) {
        for (long t = from; t <= to; t += 250) so.onServoOutput(us, t);
    }

    @Test
    void blockedAtStartUpUntilReadingsArriveAndSettle() {
        SwitchedOutputs so = outputs();
        ThrottleInterlock il = new ThrottleInterlock(so);
        assertEquals(Reason.NO_READING, il.check(0).reason());
        assertEquals(Reason.NO_READING, il.check(60_000).reason());
        assertEquals(RoverRules.NEUTRAL_US, il.throttleUs(1900, 60_000));
        so.onServoOutput(ALL_OFF, 1000);
        // the first reading is a change: the outputs may have moved while nobody looked
        ThrottleInterlock.Verdict v = il.check(1000);
        assertEquals(Reason.SETTLING, v.reason());
        assertEquals(SETTLE, v.waitMs());
        feed(so, ALL_OFF, 1250, 2500);
        assertFalse(il.throttleAllowed(1000 + SETTLE - 1));
        assertTrue(il.throttleAllowed(1000 + SETTLE));
        assertEquals(1900, il.throttleUs(1900, 1000 + SETTLE));
        assertEquals("throttle free", il.check(1000 + SETTLE).toString());
    }

    @Test
    void blockedWhileAnyOfTheThreeIsBetweenOrUnknown() {
        for (int item : new int[] { FRONT_DIFF, REAR_DIFF, GEAR }) {
            int out = item == GEAR ? 5 : item + 2; // index into outputs 1..6
            for (int bad : new int[] { 1500, 1126, 1874, 0 }) {
                SwitchedOutputs so = outputs();
                ThrottleInterlock il = new ThrottleInterlock(so);
                feed(so, ALL_OFF, 0, 2000);
                assertTrue(il.throttleAllowed(2000));
                int[] us = ALL_OFF.clone();
                us[out] = bad;
                so.onServoOutput(us, 2100);
                ThrottleInterlock.Verdict v = il.check(2100);
                assertEquals(bad == 0 ? Reason.UNKNOWN : Reason.BETWEEN, v.reason(), "item " + item + " at " + bad);
                assertEquals(item, v.item());
                // back at the end: still held for the settle time after that change
                so.onServoOutput(ALL_OFF, 2350);
                assertEquals(Reason.SETTLING, il.check(2350).reason());
                assertFalse(il.throttleAllowed(2350 + SETTLE - 1));
                feed(so, ALL_OFF, 2600, 2350 + SETTLE);
                assertTrue(il.throttleAllowed(2350 + SETTLE));
            }
        }
    }

    @Test
    void blockedWhenTheReadingIsStale() {
        SwitchedOutputs so = outputs();
        ThrottleInterlock il = new ThrottleInterlock(so);
        feed(so, ALL_OFF, 0, 2000);
        assertTrue(il.throttleAllowed(4000));
        assertEquals(Reason.STALE, il.check(4001).reason());
        // readings back: the outputs were unseen, so they settle again
        so.onServoOutput(ALL_OFF, 5000);
        assertEquals(Reason.SETTLING, il.check(5000).reason());
        feed(so, ALL_OFF, 5250, 6500);
        assertTrue(il.throttleAllowed(6500));
    }

    @Test
    void aChangeAtAnEndIsSettledToo() {
        SwitchedOutputs so = outputs();
        ThrottleInterlock il = new ThrottleInterlock(so);
        feed(so, ALL_OFF, 0, 2000);
        int[] on = ALL_OFF.clone();
        on[2] = 1900; // front diff flipped by something else (the Pixhawk's own script, a reboot...)
        so.onServoOutput(on, 2250);
        assertEquals(Reason.SETTLING, il.check(2250).reason());
        feed(so, on, 2500, 3750);
        assertTrue(il.throttleAllowed(3750));
        so.onServoOutput(on, 3760); // the same again is no change
        assertTrue(il.throttleAllowed(3760));
    }

    @Test
    void lightsNeverBlock() {
        SwitchedOutputs so = outputs();
        ThrottleInterlock il = new ThrottleInterlock(so);
        feed(so, ALL_OFF, 0, 2000);
        assertEquals(RESULT_WORKING, so.request(LIGHTS, 1, 5, true, true, true, 2000));
        int[] lit = ALL_OFF.clone();
        for (int us : new int[] { 0, 1500, 1900 }) {
            lit[4] = us;
            so.onServoOutput(lit, 2100);
            assertTrue(il.throttleAllowed(2100), "lights at " + us);
        }
        assertEquals(RESULT_DONE, so.result(LIGHTS));
    }

    @ParameterizedTest
    @ValueSource(ints = { 20, 50 })
    void blockedDuringAPressAndForTheSettleTimeAfterTheChange(int hz) {
        RoverOutputsSim s = new RoverOutputsSim(hz, 7);
        s.runFor(2500);
        assertTrue(s.lock.throttleAllowed(s.t));
        long req = s.t;
        assertEquals(RESULT_WORKING, s.request(GEAR, 1));
        assertEquals(Reason.CHANGING, s.lock.check(s.t).reason(), "held from the request on");
        assertEquals(GEAR, s.lock.check(s.t).item());
        assertEquals(RESULT_DONE, s.runUntilResult(GEAR, 3000));
        // the reading that showed the change came at most one report period + delay after the flip
        long flip = s.toggles.get(0)[0];
        long seen = s.t; // DONE is decided on the reading that shows the new end
        assertTrue(seen - flip <= s.servoPeriodMs + s.servoDelayMs + 10, "seen " + (seen - flip) + " ms after the flip");
        s.runFor(4000);
        // every frame from the request until the settle time after the change was seen: throttle held
        for (int i = 0; i < s.frameTimes.size(); i++) {
            long ft = s.frameTimes.get(i);
            if (ft >= req && ft < seen + SETTLE) assertFalse(s.frameAllowed.get(i), "frame at " + ft);
            if (ft >= seen + SETTLE) assertTrue(s.frameAllowed.get(i), "frame at " + ft);
        }
        assertTrue(s.lock.throttleAllowed(s.t));
    }

    @Test
    void heldWhileALostPressIsBeingVerifiedAndRetried() {
        RoverOutputsSim s = new RoverOutputsSim(50, 9);
        s.runFor(2500);
        s.losePresses[3] = 1;
        long req = s.t;
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 5000));
        long done = s.t;
        s.runFor(3000);
        for (int i = 0; i < s.frameTimes.size(); i++) {
            long ft = s.frameTimes.get(i);
            if (ft >= req && ft < done + SETTLE) assertFalse(s.frameAllowed.get(i), "frame at " + ft);
        }
        assertTrue(s.lock.throttleAllowed(s.t));
    }
}
