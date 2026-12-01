package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-24, the pilot: an ArduPilot drone arms only with the throttle at the bottom, as Betaflight. */
class ArmThrottleGateTest {
    private static final int ARM = 4, THR = 2, BOTTOM = 1050;

    private static short[] frame(int throttle, int arm) {
        short[] ch = {1500, 1500, (short) throttle, 1500, (short) arm, 1000, 1000, 1000};
        return ch;
    }

    @Test
    void armTurnedOnWithTheThrottleDownGoesThrough() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        short[] f = frame(1000, 1000);
        assertFalse(g.apply(f, THR, BOTTOM, true, false));
        f = frame(1000, 2000);
        assertFalse(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(2000, f[ARM], "ARM as the radio has it");
        assertFalse(g.held());
    }

    @Test
    void armTurnedOnWithTheThrottleUpIsHeldUntilTurnedOffAgain() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1000), THR, BOTTOM, true, false);
        short[] f = frame(1500, 2000);
        assertTrue(g.apply(f, THR, BOTTOM, true, false), "said once");
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "goes out as OFF");
        f = frame(1000, 2000); // the throttle down, the switch still on: still held (as Betaflight)
        assertFalse(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        g.apply(frame(1000, 1000), THR, BOTTOM, true, false); // off
        f = frame(1000, 2000); // on again, throttle down
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(2000, f[ARM], "arms now");
    }

    @Test
    void neverHoldsADroneThatMayFly() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 2000), THR, BOTTOM, false, true); // flying, ARM on
        short[] f = frame(1500, 2000); // then nothing known (a gap): left alone - the switch didn't move
        assertFalse(g.apply(f, THR, BOTTOM, false, false));
        assertEquals(2000, f[ARM]);
        // 2026-12-01 F-247: this test said ARM turned on while nothing is known was left alone - the SITL lab's arm at
        // PILOT UAV. It goes out OFF now, as before the flip, until the FC says (anArmTurnedOnWhileUnknown...)
        g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1000), THR, BOTTOM, false, false);
        f = frame(1500, 2000); // a group's new lead, handed over flying: left alone
        assertFalse(g.apply(f, THR, BOTTOM, false, false, true));
        assertEquals(2000, f[ARM]);
        assertFalse(g.waitingForFc());
        f = frame(1500, 2000); // armed: left alone
        assertFalse(g.apply(f, THR, BOTTOM, false, true));
        assertEquals(2000, f[ARM]);
        // held, then the FC says armed: let go at once (S6: a gap alone keeps it, aTelemetryGapKeepsTheHold)
        g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1000), THR, BOTTOM, true, false);
        g.apply(frame(1500, 2000), THR, BOTTOM, true, false);
        f = frame(1500, 2000);
        g.apply(f, THR, BOTTOM, false, true);
        assertEquals(2000, f[ARM]);
        assertFalse(g.held());
    }

    /** S5: the switch on from the start of a drone that has said ARMED in this session (taken over armed): not held. */
    @Test
    void armOnFromTheStartOfAnArmedDroneIsNotHeldWhenItLands() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        short[] f = frame(1500, 2000);
        g.apply(f, THR, BOTTOM, false, true); // flying, ARM on
        f = frame(1000, 2000); // landed and disarmed by itself, ARM still on
        assertFalse(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(2000, f[ARM], "ARM as the radio has it (ArduPilot needs a new LOW to HIGH to arm again)");
    }

    /** S7: the mapping says the radio carries PREARM: needed from the first ARM; says it doesn't: never. */
    @Test
    void prearmFromTheMapping() {
        ArmThrottleGate g = new ArmThrottleGate(ARM, 6, true);
        g.apply(prearm(frame(1000, 1000), false), THR, BOTTOM, true, false);
        short[] f = prearm(frame(1000, 2000), false);
        assertTrue(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        assertTrue(g.heldForPrearm());
        g = new ArmThrottleGate(ARM, 6, false);
        g.apply(prearm(frame(1000, 1000), true), THR, BOTTOM, true, false); // seen on, but not the radio's switch
        g.apply(prearm(frame(1000, 1000), false), THR, BOTTOM, true, false);
        f = prearm(frame(1000, 2000), false);
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(2000, f[ARM]);
    }

    /** 2026-11-24, the pilot: "The prearm button does nothing" - ARM gets through only with PREARM on (once the radio has shown it). */
    @Test
    void armNeedsPrearmOnceTheRadioHasIt() {
        ArmThrottleGate g = new ArmThrottleGate(ARM, 6);
        short[] f = prearm(frame(1000, 1000), false);
        g.apply(f, THR, BOTTOM, true, false);
        f = prearm(frame(1000, 2000), false);
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(2000, f[ARM], "PREARM never seen on: no such switch on this radio, ARM as ever");
        g = new ArmThrottleGate(ARM, 6);
        g.apply(prearm(frame(1000, 1000), true), THR, BOTTOM, true, false); // PREARM seen on
        g.apply(prearm(frame(1000, 1000), false), THR, BOTTOM, true, false); // and off again
        f = prearm(frame(1000, 2000), false);
        assertTrue(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "ARM without PREARM: held off");
        assertTrue(g.heldForPrearm());
        g.apply(prearm(frame(1000, 1000), true), THR, BOTTOM, true, false); // ARM off, PREARM on
        f = prearm(frame(1000, 2000), true);
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(2000, f[ARM], "PREARM on, then ARM: arms");
    }

    private static short[] prearm(short[] f, boolean on) {
        f[6] = (short) (on ? 2000 : 1000);
        return f;
    }

    /** S5 (review 2026-11-25): ARM already on at the start - ArduPilot arms on its LOW to HIGH change - is held off. */
    @Test
    void armOnFromTheFirstFrameIsHeldUntilSeenOff() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        short[] f = frame(1000, 2000); // the first frame: throttle down, ARM already on, the FC disarmed
        assertTrue(g.apply(f, THR, BOTTOM, true, false), "said once");
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "goes out as OFF");
        f = frame(1000, 2000);
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "still held");
        g.apply(frame(1000, 1000), THR, BOTTOM, true, false); // off
        f = frame(1000, 2000); // on again, throttle down
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(2000, f[ARM], "arms now");
    }

    /** S6 (review 2026-11-25): two lost heartbeats (no word either way) are not the FC armed: the hold stays. */
    @Test
    void aTelemetryGapKeepsTheHold() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1000), THR, BOTTOM, true, false);
        g.apply(frame(1500, 2000), THR, BOTTOM, true, false); // held: throttle up
        short[] f = frame(1500, 2000);
        g.apply(f, THR, BOTTOM, false, false); // DISARMED no longer fresh: nothing known
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "still held");
        assertTrue(g.held());
    }

    /**
     * 2026-12-01 F-247 (the SITL lab): ARM turned on while the FC's state is unknown went out ON, and the first DISARMED
     * let it pass unjudged ("still on as it was") - the throttle up, PREARM off. Now it goes out OFF until the FC says, and
     * the first fresh DISARMED judges it as any ARM: the throttle up at any frame since the flip holds it.
     */
    @Test
    void anArmTurnedOnWhileUnknownWithTheThrottleUpIsHeldAtTheFirstDisarmed() {
        ArmThrottleGate g = new ArmThrottleGate(ARM, 6, true);
        g.apply(prearm(frame(1000, 1000), true), THR, BOTTOM, true, false); // DISARMED, ARM off, PREARM on
        short[] f = prearm(frame(1500, 2000), true); // nothing known now: ARM on, the throttle up
        assertFalse(g.apply(f, THR, BOTTOM, false, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "OFF while the FC's state is unknown, as before the flip");
        assertTrue(g.waitingForFc());
        assertFalse(g.held(), "not judged yet");
        f = prearm(frame(1000, 2000), true); // the throttle down again, still unknown
        g.apply(f, THR, BOTTOM, false, false);
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        f = prearm(frame(1000, 2000), true); // the first fresh DISARMED: judged - the throttle was up since the flip
        assertTrue(g.apply(f, THR, BOTTOM, true, false), "said once");
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        assertTrue(g.held());
        assertFalse(g.heldForPrearm());
        assertFalse(g.heldForSwitch());
        assertFalse(g.waitingForFc());
        g.apply(prearm(frame(1000, 1000), true), THR, BOTTOM, true, false); // off, and on again: arms
        f = prearm(frame(1000, 2000), true);
        g.apply(f, THR, BOTTOM, true, false);
        assertEquals(2000, f[ARM]);
    }

    /** F-247: the same with PREARM off - a PREARM hold at the first DISARMED. */
    @Test
    void anArmTurnedOnWhileUnknownWithoutPrearmIsHeldAtTheFirstDisarmed() {
        ArmThrottleGate g = new ArmThrottleGate(ARM, 6, true);
        g.apply(prearm(frame(1000, 1000), false), THR, BOTTOM, true, false);
        short[] f = prearm(frame(1000, 2000), false); // unknown: ARM on, PREARM off, the throttle down
        g.apply(f, THR, BOTTOM, false, false);
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        f = prearm(frame(1000, 2000), false);
        assertTrue(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        assertTrue(g.heldForPrearm());
    }

    /** F-247: a clean ARM (throttle down, PREARM on) turned on while unknown: OFF until the first DISARMED, then through. */
    @Test
    void aCleanArmTurnedOnWhileUnknownGoesThroughAtTheFirstDisarmed() {
        ArmThrottleGate g = new ArmThrottleGate(ARM, 6, true);
        g.apply(prearm(frame(1000, 1000), true), THR, BOTTOM, true, false);
        short[] f = prearm(frame(1000, 2000), true);
        g.apply(f, THR, BOTTOM, false, false);
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        f = prearm(frame(1000, 2000), true);
        assertFalse(g.apply(f, THR, BOTTOM, true, false), "nothing to say");
        assertEquals(2000, f[ARM], "judged and let through: the drone sees OFF, then ON");
        assertFalse(g.held());
        assertFalse(g.waitingForFc());
    }

    /** F-247: turned on while unknown, the FC then says ARMED (armed another way, or in the air): let through. */
    @Test
    void anArmTurnedOnWhileUnknownIsLetThroughWhenTheFcSaysArmed() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1000), THR, BOTTOM, false, false);
        short[] f = frame(1500, 2000);
        g.apply(f, THR, BOTTOM, false, false);
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        f = frame(1500, 2000);
        assertFalse(g.apply(f, THR, BOTTOM, false, true));
        assertEquals(2000, f[ARM]);
        assertFalse(g.waitingForFc());
        f = frame(1000, 2000); // landed, disarmed by itself: not a new ARM (it said ARMED in this session)
        assertFalse(g.apply(f, THR, BOTTOM, true, false));
        assertEquals(2000, f[ARM]);
    }

    /** F-247 / S5: ARM on at the gate's first frame, the FC's state unknown, then DISARMED: on from the start - held. */
    @Test
    void armOnFromTheFirstFrameWhileUnknownIsHeldForTheSwitchAtTheFirstDisarmed() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        short[] f = frame(1000, 2000);
        assertFalse(g.apply(f, THR, BOTTOM, false, false));
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "before: ON - ArduPilot armed on it");
        f = frame(1000, 2000);
        assertTrue(g.apply(f, THR, BOTTOM, true, false));
        assertTrue(g.heldForSwitch());
        assertEquals(ArmThrottleGate.OFF_US, f[ARM]);
        // the same with ARMED first: a drone taken over in the air - ARM as the radio has it
        g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 2000), THR, BOTTOM, false, false);
        f = frame(1500, 2000);
        g.apply(f, THR, BOTTOM, false, true);
        assertEquals(2000, f[ARM]);
        assertFalse(g.held());
    }

    @Test
    void noGateWithoutAnAuxChannel() {
        short[] f = frame(1500, 2000);
        assertFalse(new ArmThrottleGate(2).apply(f, THR, BOTTOM, true, false));
        assertEquals(2000, f[ARM]);
    }
}
