package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): ArmThrottleGateTest's twin for a ground vehicle. Throttle at the bottom is FULL REVERSE on a
 * rover: ARM reaches it only when turned on with the steering (frame index 0) and the throttle (index 3) centred.
 */
class ArmThrottleGateRoverTest {
    private static final int ARM = 4, THR = 3, BOTTOM = 1050;

    private static short[] frame(int steering, int throttle, int arm) {
        return new short[]{(short) steering, 1500, 1500, (short) throttle, (short) arm, 1000, 1000, 1000};
    }

    private static boolean apply(ArmThrottleGate g, short[] f, boolean disarmed, boolean armed) {
        return g.apply(f, THR, BOTTOM, disarmed, armed, false, true);
    }

    @Test
    void armTurnedOnCentredGoesThrough() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        assertFalse(apply(g, frame(1500, 1500, 1000), true, false));
        short[] f = frame(1520, 1500, 2000); // the steering within its band, the throttle at rest (round 4)
        assertFalse(apply(g, f, true, false));
        assertEquals(2000, f[ARM], "ARM as the radio has it");
        assertFalse(g.held());
    }

    @Test
    void armTurnedOnWithTheThrottleAtTheBottomIsHeld() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        apply(g, frame(1500, 1000, 1000), true, false);
        short[] f = frame(1500, 1000, 2000); // a copter's safe stick: full reverse on a rover
        assertTrue(apply(g, f, true, false), "said once");
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "goes out as OFF");
        assertTrue(g.heldForSticks());
        f = frame(1500, 1500, 2000); // centred now, the switch still on: still held
        assertFalse(apply(g, f, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        apply(g, frame(1500, 1500, 1000), true, false); // off
        f = frame(1500, 1500, 2000); // on again, centred
        apply(g, f, true, false);
        assertEquals(2000, f[ARM], "arms now");
        assertFalse(g.held());
    }

    @Test
    void armTurnedOnWithTheSteeringOutIsHeld() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        apply(g, frame(1500, 1500, 1000), true, false);
        short[] f = frame(1900, 1500, 2000);
        assertTrue(apply(g, f, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        assertTrue(g.heldForSticks());
    }

    @Test
    void fullThrottleForwardIsHeldToo() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        apply(g, frame(1500, 1500, 1000), true, false);
        short[] f = frame(1500, 2000, 2000);
        assertTrue(apply(g, f, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
    }

    @Test
    void anArmedRoverIsNeverHeld() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        short[] f = frame(1800, 1900, 2000); // driving, ARMED
        assertFalse(apply(g, f, false, true));
        assertEquals(2000, f[ARM]);
    }

    @Test
    void armOnWhileTheStateIsUnknownWaitsThenIsJudgedCentred() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        apply(g, frame(1500, 1500, 1000), true, false);
        short[] f = frame(1500, 1000, 2000); // turned on while the FC's state is unknown, throttle at the bottom
        apply(g, f, false, false);
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "held for the FC's word");
        assertTrue(g.waitingForFc());
        f = frame(1500, 1500, 2000); // centred since, the FC says DISARMED: judged by every frame since the flip
        assertTrue(apply(g, f, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        assertTrue(g.heldForSticks());
    }

    @Test
    void theCopterRuleIsUnchangedByTheNewArgument() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1000, 1000), THR, BOTTOM, true, false, false, false);
        short[] f = frame(1500, 1000, 2000);
        assertFalse(g.apply(f, THR, BOTTOM, true, false, false, false), "a copter: throttle at the bottom arms");
        assertEquals(2000, f[ARM]);
        assertFalse(g.heldForSticks());
    }
}
