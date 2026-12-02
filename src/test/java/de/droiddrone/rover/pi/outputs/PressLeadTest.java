package de.droiddrone.rover.pi.outputs;

import static de.droiddrone.rover.RoverWire.FRONT_DIFF;
import static de.droiddrone.rover.RoverWire.GEAR;
import static de.droiddrone.rover.RoverWire.LIGHTS;
import static de.droiddrone.rover.RoverWire.REAR_DIFF;
import static de.droiddrone.rover.RoverWire.RESULT_DONE;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_SPEED;
import static de.droiddrone.rover.RoverWire.RESULT_WORKING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The owner's rule: no diff lock or gear change under drive. A press only after the throttle sent has been neutral
 * for the lead time and the Pixhawk's throttle output has come back to trim; never in a frame that carries throttle,
 * whichever order the frame builder asks the gate and the aux channels in, and whatever thread makes the request.
 */
class PressLeadTest {
    private static final int LEAD = OutputsConfig.defaults().pressLeadMs;

    /** The rover's settings with the throttle output (output 2 in the simulation) known. */
    static OutputsConfig withThrottleReadBack() {
        OutputsConfig c = OutputsConfig.defaults();
        c.throttleOutputs = new int[] { RoverOutputsSim.THROTTLE_OUT };
        return c;
    }

    /** Every frame that reaches the Pixhawk with a channel pressed: it and every frame of the lead before it neutral. */
    static void assertNoPressUnderThrottle(RoverOutputsSim s, int leadMs) {
        for (int i = 0; i < s.frames.size(); i++) {
            if (!s.frameDelivered.get(i)) continue;
            boolean pressed = false;
            for (int ch : RoverOutputsSim.TOGGLED_CH) pressed |= s.frames.get(i)[ch] > 1600;
            if (!pressed) continue;
            long ft = s.frameTimes.get(i);
            for (int k = i; k >= 0 && s.frameTimes.get(k) >= ft - leadMs; k--) {
                if (!s.frameDelivered.get(k)) continue;
                assertEquals(1500, s.frames.get(k)[RoverOutputsSim.THROTTLE],
                        "throttle " + s.frames.get(k)[RoverOutputsSim.THROTTLE] + " at " + s.frameTimes.get(k) + ", " + (ft - s.frameTimes.get(k))
                                + " ms before a press frame at " + ft);
            }
        }
    }

    private static long firstFrameAtTrimFrom(RoverOutputsSim s, long fromMs) {
        for (int i = 0; i < s.frames.size(); i++) {
            if (s.frameTimes.get(i) >= fromMs && Math.abs(s.frameThrottleOut.get(i) - 1500) <= 15) return s.frameTimes.get(i);
        }
        return -1;
    }

    @ParameterizedTest
    @ValueSource(ints = { 20, 50 })
    void aRequestAtFullThrottleWaitsForTheThrottleOutputAtTrim(int hz) {
        RoverOutputsSim s = new RoverOutputsSim(withThrottleReadBack(), hz, 31);
        s.runFor(2500);
        s.armed = true;
        s.pilotThrottleUs = 2000; // stuck, wheels spinning: GPS speed 0
        s.runFor(2000);
        assertEquals(2000, s.output[RoverOutputsSim.THROTTLE_OUT]);
        long req = s.t;
        assertEquals(RESULT_WORKING, s.request(GEAR, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(GEAR, 5000));
        long press = s.presses.get(0)[0];
        long atTrim = firstFrameAtTrimFrom(s, req);
        assertTrue(atTrim > 0);
        assertTrue(press - req >= LEAD, "pressed " + (press - req) + " ms after the request");
        assertTrue(press - atTrim >= 150, "pressed " + (press - atTrim) + " ms after the throttle output came to trim");
        System.out.println("PressLeadTest: full throttle, " + hz + " Hz: press " + (press - req) + " ms after the request, output at trim "
                + (atTrim - req) + " ms after it");
        assertNoPressUnderThrottle(s, LEAD);
        assertEquals(1, s.toggleCount(6));
    }

    @ParameterizedTest
    @CsvSource({ "20, false", "50, false", "20, true", "50, true" })
    void standingStillThePressStartsPromptly(int hz, boolean auxFirst) {
        RoverOutputsSim s = new RoverOutputsSim(withThrottleReadBack(), hz, 32);
        s.auxBeforeGate = auxFirst;
        s.runFor(3000);
        long req = s.t;
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 3000));
        long delay = s.presses.get(0)[0] - req;
        System.out.println("PressLeadTest: at rest, " + hz + " Hz, aux " + (auxFirst ? "before" : "after") + " the gate: press " + delay
                + " ms after the request");
        assertTrue(delay <= 2 * (1000 / hz) + 1, "pressed " + delay + " ms after a request at rest");
    }

    @ParameterizedTest
    @CsvSource({ "20, false", "50, false", "20, true", "50, true" })
    void gateAndAuxInEitherOrderNeverMixPressAndThrottle(int hz, boolean auxFirst) {
        RoverOutputsSim s = new RoverOutputsSim(withThrottleReadBack(), hz, 33);
        s.auxBeforeGate = auxFirst;
        s.runFor(2500);
        s.armed = true;
        s.pilotThrottleUs = 1800;
        s.runFor(1500);
        // the session thread's request lands between the gate's "free" and the aux channels of the same frame
        int[] answer = new int[1];
        s.betweenGateAndAux = () -> answer[0] = s.request(FRONT_DIFF, 1);
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 5000));
        assertEquals(RESULT_WORKING, answer[0]);
        s.runFor(2000);
        s.betweenGateAndAux = () -> s.request(REAR_DIFF, 1);
        assertEquals(RESULT_DONE, s.runUntilResult(REAR_DIFF, 5000));
        assertNoPressUnderThrottle(s, LEAD);
        assertEquals(1, s.toggleCount(3));
        assertEquals(1, s.toggleCount(4));
    }

    @Test
    void aThrottleOutputThatDoesNotComeBackIsRefusedAsSpeed() {
        RoverOutputsSim s = new RoverOutputsSim(withThrottleReadBack(), 50, 34);
        s.runFor(2500);
        s.armed = true;
        s.throttleOutputHeld = 1700; // the Pixhawk drives by itself (its own speed control): wheels turning, GPS 0
        s.runFor(1500);
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_REFUSED_SPEED, s.runUntilResult(REAR_DIFF, 3000));
        assertEquals(0, s.presses.size());
    }

    @ParameterizedTest
    @ValueSource(ints = { 20, 50 })
    void unknownThrottleReadBackWaitsTheLongerLead(int hz) {
        RoverOutputsSim s = new RoverOutputsSim(OutputsConfig.defaults(), hz, 35);
        s.runFor(2500);
        s.armed = true;
        s.pilotThrottleUs = 2000;
        s.runFor(1500);
        long req = s.t;
        assertEquals(RESULT_WORKING, s.request(GEAR, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(GEAR, 5000));
        long press = s.presses.get(0)[0];
        assertTrue(press - req >= OutputsConfig.defaults().pressLeadUnknownMs, "pressed " + (press - req) + " ms after the request");
        System.out.println("PressLeadTest: full throttle, read-back unknown, " + hz + " Hz: press " + (press - req) + " ms after the request");
        assertNoPressUnderThrottle(s, OutputsConfig.defaults().pressLeadUnknownMs);
    }

    @Test
    void lightsNeitherWaitNorBlock() {
        RoverOutputsSim s = new RoverOutputsSim(withThrottleReadBack(), 50, 36);
        s.runFor(2500);
        s.armed = true;
        s.pilotThrottleUs = 1800;
        s.runFor(1000);
        int from = s.frames.size();
        long req = s.t;
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(LIGHTS, 2000));
        assertTrue(s.t - req < 600, "lights done in " + (s.t - req) + " ms");
        for (int i = from; i < s.frames.size(); i++) assertEquals(1800, s.frames.get(i)[RoverOutputsSim.THROTTLE], "throttle passes");
    }
}
