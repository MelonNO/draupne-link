package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 F-247 (the SITL lab, lab-arming): PILOT UAV on a disarmed ArduPilot drone with the radio's ARM already on.
 * The phone sent the FC's armed word only once it had read the FC's whole config (about 4.6 s after "ArduPilot
 * detected"); the session gave up waiting after FC_READ_WAIT_MS and went live on the throttle alone, ARM on - and
 * ArduPilot armed on its first frames. The ARM gate never judged it: it holds only on a fresh DISARMED. Now the sticks
 * wait for the FC's first word while the radio's ARM is on, and an ARM turned on while the state is unknown goes out OFF
 * until it is known.
 */
class RcSessionArmStateUnknownTest {
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    /** AUX1 ARM (4), AUX2 PREARM (5). */
    private final RcMapper six = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5"});

    private static Joystick.State radio(float throttle, boolean arm, boolean prearm) {
        return new Joystick.State(new float[]{0, 0, 0, throttle, arm ? 1f : -1f, prearm ? 1f : -1f}, new boolean[0]);
    }

    /** As the app: FC_READ_WAIT_MS, no Betaflight ARM switch; ArduPilot's ARM on AUX1, PREARM on AUX2. */
    private RcSession session(boolean[] armed, boolean[] disarmed, boolean[] ardu) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, six, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null, () -> false,
                        RcSession.FC_READ_WAIT_MS));
        s.setArduArmGate(4, 5, () -> ardu[0]);
        return s;
    }

    /** One frame every 20 ms for ms: never live, and no frame with ARM on ever sent. */
    private void neverLive(RcSession s, Joystick.State radio, long ms) {
        for (long t = 0; t < ms; t += 20) {
            now[0] += 20;
            s.onInput(radio);
            assertFalse(s.isRcEnabled(), "live at " + t + " ms with the FC's state unknown: " + events);
            short[] sent = s.lastSent();
            assertTrue(sent == null || sent[4] <= ArmThrottleGate.ON_ABOVE_US, "ARM on sent at " + t + " ms");
        }
    }

    /**
     * ARM on at connect, the FC's state unknown well past FC_READ_WAIT_MS: no sticks (READING FC), never ARM on. Its
     * first word DISARMED: live, ARM held OFF and the pilot told - the switch was on from the start (F-082). Off and on
     * again: it arms. Both ways the PC may learn "ArduPilot": with the state (phone apps before pc.66), or before it.
     */
    @Test
    void armOnAtConnectNeverGoesOutBeforeTheStateIsKnown() {
        for (boolean arduFirst : new boolean[]{false, true}) {
            events.clear();
            boolean[] armed = {false}, disarmed = {false}, ardu = {arduFirst};
            RcSession s = session(armed, disarmed, ardu);
            Joystick.State armOn = radio(-1f, true, true); // throttle at the bottom, PREARM on, ARM on
            neverLive(s, armOn, RcSession.FC_READ_WAIT_MS + 2000);
            assertEquals("READING FC", s.waitingFor(), "what the sticks wait for");
            assertFalse(events.stream().anyMatch(e -> e.contains("RC output enabled")), events.toString());

            ardu[0] = true; // ArduPilot's first record: DISARMED
            disarmed[0] = true;
            now[0] += 20;
            s.onInput(armOn);
            assertTrue(s.isRcEnabled(), "live once DISARMED is known");
            assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4], "ARM held OFF: on from the start");
            assertEquals(RcSession.ARM_HELD_SWITCH, s.armHeldWhy());
            assertTrue(events.contains("ARM refused: the ARM switch was already on. ARM off, then ARM."), events.toString());

            now[0] += 20;
            s.onInput(radio(-1f, false, true)); // ARM off
            now[0] += 20;
            s.onInput(armOn); // and on: arms
            assertEquals(2000, s.lastSent()[4]);
            assertNull(s.armHeldWhy());
        }
    }

    /**
     * Taken over in the air (the app started again) with the radio's ARM on and the state late: no sticks until its
     * word - then live at once, ARM on as the radio has it: never held, never OFF. The throttle at the bottom (a stick
     * left down; POS HOLD descends): the old give-up went live on it before the state was known.
     */
    @Test
    void anArmedDroneWithItsStateLateGoesLiveWithArmOn() {
        boolean[] armed = {false}, disarmed = {false}, ardu = {false};
        RcSession s = session(armed, disarmed, ardu);
        Joystick.State flying = radio(-1f, true, true); // throttle at the bottom, ARM on
        neverLive(s, flying, RcSession.FC_READ_WAIT_MS + 2000);
        ardu[0] = true; // ARMED (two heartbeats)
        armed[0] = true;
        now[0] += 20;
        s.onInput(flying);
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[4], "ARM as the radio has it");
        assertNull(s.osdWhy());
        assertTrue(events.contains("FC armed - sticks live."), events.toString());
        assertFalse(events.stream().anyMatch(e -> e.startsWith("ARM refused")), events.toString());
        for (int i = 0; i < 50; i++) {
            now[0] += 20;
            s.onInput(flying);
            assertEquals(2000, s.lastSent()[4]);
        }
    }

    /**
     * ARM off at connect: the give-up after FC_READ_WAIT_MS as before (1.0.64: a drone that never says). Then ARM turned
     * on with the state still unknown: OFF as before the flip until the FC says - judged at its first DISARMED as any
     * ARM (here: the throttle was up since the flip: held, and the pilot told).
     */
    @Test
    void armTurnedOnAfterTheGiveUpIsHeldUntilTheStateIsKnown() {
        boolean[] armed = {false}, disarmed = {false}, ardu = {false};
        RcSession s = session(armed, disarmed, ardu);
        Joystick.State off = radio(-1f, false, true);
        for (long t = 0; t <= RcSession.FC_READ_WAIT_MS + 100; t += 20) {
            now[0] += 20;
            s.onInput(off);
        }
        assertTrue(s.isRcEnabled(), "the give-up with ARM off, as before");
        assertEquals(1000, s.lastSent()[4]);
        ardu[0] = true; // ArduPilot known (its FcInfo, say) - the state not yet
        for (int i = 0; i < 25; i++) {
            now[0] += 20;
            s.onInput(radio(i < 10 ? 0f : -1f, true, true)); // ARM on, the throttle up a moment, then down
            assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4], "OFF while the state is unknown (" + i + ")");
        }
        disarmed[0] = true;
        now[0] += 20;
        s.onInput(radio(-1f, true, true));
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[4]);
        assertEquals(RcSession.ARM_HELD, s.armHeldWhy());
        assertTrue(events.contains("ARM refused: throttle not at the bottom. ARM off, throttle down, then ARM."), events.toString());
    }
}
