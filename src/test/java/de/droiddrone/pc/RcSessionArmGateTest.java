package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11-25: an ArduPilot drone's ARM rule (ArmThrottleGate) as the session applies it - no Betaflight ARM
 * switch known, so the start rule is the throttle alone and the gate is all that keeps ARM from going out.
 */
class RcSessionArmGateTest {
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    /** AUX1 ARM (4), AUX3 PREARM (6). */
    private final RcMapper seven = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6"});
    private final RcMapper five = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4"});

    private static Joystick.State radio(float throttle, boolean arm, boolean prearm) {
        return new Joystick.State(new float[]{0, 0, 0, throttle, arm ? 1f : -1f, -1f, prearm ? 1f : -1f}, new boolean[0]);
    }

    private RcSession session(RcMapper mapper, boolean[] armed, boolean[] disarmed) {
        return new RcSession(new RcSessionTest.NoLink().link, mapper, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
    }

    /** S5: connected with the radio's ARM already on - ArduPilot arms on the LOW to HIGH change; Betaflight refuses. */
    @Test
    void armAlreadyOnAtConnectIsHeldOffUntilTurnedOff() {
        RcSession s = session(five, new boolean[]{false}, new boolean[]{true});
        s.setArduArmGate(4, () -> true);
        s.onInput(radio(-1f, true, false)); // throttle at the bottom, ARM on, the drone on the ground
        assertTrue(s.isRcEnabled(), "sticks live: throttle low, no Betaflight ARM switch known");
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4], "ARM goes out OFF: the drone doesn't arm at connect");
        assertEquals(RcSession.ARM_HELD_SWITCH, s.armHeldWhy());
        s.onInput(radio(-1f, false, false)); // the pilot turns it off
        assertNull(s.armHeldWhy());
        s.onInput(radio(-1f, true, false)); // and on: arms
        assertEquals(2000, s.lastSent()[4]);
    }

    /** S6: held, then two heartbeats lost (DISARMED no longer fresh): ARM must not go out with the throttle up. */
    @Test
    void aTelemetryGapDoesNotLetAHeldArmThrough() {
        boolean[] armed = {false}, disarmed = {true};
        RcSession s = session(five, armed, disarmed);
        s.setArduArmGate(4, () -> true);
        s.onInput(radio(-1f, false, false)); // live: throttle low, ARM off
        s.onInput(radio(0f, false, false)); // throttle up
        s.onInput(radio(0f, true, false)); // ARM on with the throttle up: held
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4]);
        disarmed[0] = false; // 2 s without a heartbeat: neither armed nor disarmed known
        now[0] += 2500;
        s.onInput(radio(0f, true, false));
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4], "still held: a gap is not the FC armed");
        assertEquals(RcSession.ARM_HELD, s.armHeldWhy());
        armed[0] = true; // the FC says ARMED (armed another way): the switch is let through, as the drone has it
        now[0] += 100;
        s.onInput(radio(0f, true, false));
        assertEquals(2000, s.lastSent()[4]);
        assertNull(s.armHeldWhy());
    }

    /** S7: the radio's mapping carries PREARM: needed from the first ARM, not only once seen on. */
    @Test
    void prearmIsNeededFromTheFirstArmWhenTheRadioCarriesIt() {
        RcSession s = session(seven, new boolean[]{false}, new boolean[]{true});
        s.setArduArmGate(4, 6, () -> true);
        s.onInput(radio(-1f, false, false)); // ARM off, PREARM off (never on yet)
        s.onInput(radio(-1f, true, false)); // ARM on without PREARM
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4], "held: PREARM off");
        assertEquals(RcSession.ARM_HELD_PREARM, s.armHeldWhy());
        s.onInput(radio(-1f, false, true)); // ARM off, PREARM on
        s.onInput(radio(-1f, true, true)); // ARM: arms
        assertEquals(2000, s.lastSent()[4]);
    }

    /** S7: a radio whose mapping doesn't carry PREARM's channel can't turn it on: ARM as ever. */
    @Test
    void noPrearmNeededWhenTheRadioDoesNotCarryIt() {
        RcSession s = session(five, new boolean[]{false}, new boolean[]{true});
        s.setArduArmGate(4, 6, () -> true);
        s.onInput(radio(-1f, false, false));
        s.onInput(radio(-1f, true, false));
        assertEquals(2000, s.lastSent()[4]);
        assertNull(s.armHeldWhy());
    }
}
