package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work, the review round (2026-12-02): A2 a quick resume and a new lead's start keep a ground vehicle's centre
 * rule; A3 the kind changing while live stops the sticks; A4 no ARM latch on a ground vehicle; A6 no BEEPER in a rover's
 * frame. Each with its drone twin: drones as before.
 */
class RcSessionRoverReviewTest {
    static final int ARM = 4;
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    private final RcMapper eight = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});

    private static Joystick.State radio(float steering, float throttle, boolean arm) {
        return new Joystick.State(new float[]{steering, 0, 0, throttle, arm ? 1f : -1f, -1f, -1f, -1f}, new boolean[0]);
    }

    private RcSession session(ArduVehicle[] vehicle, boolean[] armed, boolean[] disarmed) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
        s.setVehicle(() -> vehicle[0]);
        s.setArduArmGate(ARM, () -> true);
        return s;
    }

    private void tick(RcSession s, Joystick.State r) {
        now[0] += 20;
        s.onInput(r);
    }

    /** A2: the pad gone and back within RESUME_WINDOW_MS with the throttle held back: a rover waits for the centre. */
    @Test
    void aQuickResumeOfARoverWaitsForTheCentre() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{true}, new boolean[]{false});
        tick(s, radio(0f, 0f, true));
        assertTrue(s.isRcEnabled());
        tick(s, null); // the pad gone
        assertFalse(s.isRcEnabled());
        tick(s, radio(0f, -1f, true)); // back 20 ms later, full reverse
        assertFalse(s.isRcEnabled(), "no quick resume out of the centre on a rover");
        tick(s, radio(0.8f, 0f, true));
        assertFalse(s.isRcEnabled(), "steering out");
        tick(s, radio(0f, 0f, true));
        assertTrue(s.isRcEnabled(), "centred: live");
    }

    /** A2's drone twin: a blip resumes at once, whatever the throttle (as before). */
    @Test
    void aQuickResumeOfADroneIsAsBefore() {
        ArduVehicle[] v = {ArduVehicle.COPTER};
        RcSession s = session(v, new boolean[]{true}, new boolean[]{false});
        tick(s, radio(0f, 0.4f, true));
        assertTrue(s.isRcEnabled(), "armed: live as it is");
        tick(s, null);
        tick(s, radio(0f, 0.6f, true));
        assertTrue(s.isRcEnabled(), "resumed at once");
        assertTrue(events.stream().anyMatch(e -> e.startsWith("Joystick back after")), events.toString());
    }

    /** A2: a group's new lead (handed over, its state not said yet): a rover's sticks start centred only. */
    @Test
    void aRoverHandedOverStartsCentredOnly() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{false});
        s.handedOver();
        tick(s, radio(0f, -1f, true));
        assertFalse(s.isRcEnabled(), "not as the new lead in full reverse");
        tick(s, radio(0f, 0f, true));
        assertTrue(s.isRcEnabled());
        assertTrue(events.contains("New lead - sticks live."), events.toString());

        v[0] = ArduVehicle.COPTER; // the drone twin: at once, as it is
        RcSession c = session(v, new boolean[]{false}, new boolean[]{false});
        c.handedOver();
        tick(c, radio(0f, 0.5f, true));
        assertTrue(c.isRcEnabled());
    }

    /** A3: COPTER (no hint at connect) to ROVER (its FC said type 10) while live: stopped, then the centre rule. */
    @Test
    void theKindChangingWhileLiveStopsTheSticks() {
        ArduVehicle[] v = {ArduVehicle.COPTER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        tick(s, radio(0f, -1f, false)); // a copter's start: throttle at the bottom
        assertTrue(s.isRcEnabled());
        v[0] = ArduVehicle.ROVER;
        tick(s, radio(0f, -1f, false));
        assertFalse(s.isRcEnabled(), "the same frame is full reverse on a rover");
        assertTrue(events.stream().anyMatch(e -> e.startsWith("Vehicle kind changed")), events.toString());
        for (int i = 0; i < 120; i++) tick(s, radio(0f, -1f, false)); // past the quick resume window too
        assertFalse(s.isRcEnabled());
        tick(s, radio(0f, 0f, false));
        assertTrue(s.isRcEnabled(), "centred: live under the rover's rule");
    }

    /** A3's drone twin: the kind never changes - nothing stops. */
    @Test
    void aDronesKindNeverChangesNothingStops() {
        ArduVehicle[] v = {ArduVehicle.COPTER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        tick(s, radio(0f, -1f, false));
        for (int i = 0; i < 50; i++) {
            tick(s, radio(0f, i % 2 == 0 ? -1f : 0.5f, false));
            assertTrue(s.isRcEnabled());
        }
    }

    /**
     * A4: an armed rover taken over with the pad's ARM off: no latch - ARM goes out low as the pad has it (the Pi's own
     * rules decide). The drone twin keeps the latch: ARM low to a drone in the air would disarm it in flight.
     */
    @Test
    void anArmedRoverIsNeverLatchedADroneIs() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{true}, new boolean[]{false});
        tick(s, radio(0f, 0f, false));
        assertTrue(s.isRcEnabled());
        assertEquals(1000, s.lastSent()[ARM], "ARM as the pad has it: low");
        assertNull(s.armLatchWhy());
        assertFalse(events.contains(RcSession.ARM_KEPT_LOG), events.toString());

        v[0] = ArduVehicle.COPTER;
        RcSession c = session(v, new boolean[]{true}, new boolean[]{false});
        tick(c, radio(0f, 0f, false));
        assertTrue(c.isRcEnabled());
        assertEquals(2000, c.lastSent()[ARM], "a drone's ARM kept on");
        assertEquals(RcSession.ARM_LATCH, c.armLatchWhy());
    }

    /**
     * A6: ArduPilot's BEEPER set up on AUX1 (the drone's ARM on AUX3): on a rover AUX1 is its ARM (frame index 4). The
     * BEEPER never writes into a rover's frame - pressed, it says so; a drone's still beeps.
     */
    @Test
    void theBeeperNeverWritesIntoARoversFrame() {
        RcMapper sticksOnly = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3"});
        for (ArduVehicle kind : new ArduVehicle[]{ArduVehicle.ROVER, ArduVehicle.COPTER}) {
            events.clear();
            RcSession s = new RcSession(new RcSessionTest.NoLink().link, sticksOnly, events::add,
                    new RcSession.Inputs(() -> now[0], () -> true, () -> false, () -> true, null));
            s.setVehicle(() -> kind);
            s.setArduArmGate(6, () -> true); // the drone's ARM on AUX3
            s.setArduBeeper(1); // its Lost Copter Sound on AUX1
            short[] pad = kind.ground() ? new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1000, 1500}
                    : new short[]{1500, 1500, 1500, 1000, 1000, 1500, 1000, 1500};
            now[0] += 20;
            s.onStandIn(pad);
            assertTrue(s.isRcEnabled(), kind + " live");
            s.setBeeper(true);
            for (int i = 0; i < 5; i++) {
                now[0] += 20;
                s.onStandIn(pad);
            }
            if (kind.ground()) {
                assertEquals(1000, s.lastSent()[ARM], "the rover's ARM channel untouched by the BEEPER");
                assertFalse(s.isBeeping());
                assertTrue(events.stream().anyMatch(e -> e.startsWith("BEEPER: not on a rover")), events.toString());
                assertNotNull(s.beeperOff());
            } else {
                assertEquals(2000, s.lastSent()[ARM], "a drone's BEEPER on AUX1, as before");
                assertTrue(s.isBeeping());
            }
            s.setBeeper(false);
        }
    }
}
