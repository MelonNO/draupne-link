package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): RcSession for a ground vehicle. Throttle at the bottom is FULL REVERSE on a rover: the sticks
 * start, and ARM reaches it, only with the steering (frame index 0) and the throttle (index 3) centred. While a rover's
 * link hasn't said what its FC is, nothing goes out. And none of Copter's modes by command.
 */
class RcSessionRoverTest {
    /** AUX1 ARM (4), AUX2 the mode switch (5), AUX4 GPS RESCUE (7). */
    static final int ARM = 4, MODE = 5, RESCUE = 7;
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    private final List<Integer> modes = new ArrayList<>();
    private final RcMapper eight = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});

    /** steering and throttle -1 .. 1 (1000 .. 2000; 0 = 1500 centred), ARM, the mode switch (-1 .. 1), GPS RESCUE. */
    private static Joystick.State radio(float steering, float throttle, boolean arm, float modeSwitch, boolean rescue) {
        return new Joystick.State(new float[]{steering, 0, 0, throttle, arm ? 1f : -1f, modeSwitch, -1f, rescue ? 1f : -1f},
                new boolean[0]);
    }

    private static Joystick.State radio(float steering, float throttle, boolean arm) {
        return radio(steering, throttle, arm, -1f, false);
    }

    private RcSession session(ArduVehicle[] vehicle, boolean[] armed, boolean[] disarmed) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
        s.setVehicle(() -> vehicle[0]);
        s.setArduArmGate(ARM, () -> true);
        s.setModeSwitchIndex(MODE);
        s.setArduRescue(RESCUE, MODE, modes::add);
        s.setModeCommand(modes::add);
        s.setModeKeptFcMode(() -> 0);
        return s;
    }

    private void tick(RcSession s, Joystick.State r) {
        now[0] += 20;
        s.onInput(r);
    }

    /** A copter's safe stick - throttle at the bottom - never starts a rover's sticks; the centre does. */
    @Test
    void throttleAtTheBottomNeverGoesLiveOnARover() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        for (int i = 0; i < 100; i++) {
            tick(s, radio(0f, -1f, false)); // throttle at 1000: full reverse
            assertFalse(s.isRcEnabled(), "live with the throttle at full reverse");
        }
        assertNull(s.lastSent());
        assertEquals("CENTRE STICKS", s.waitingFor());
        tick(s, radio(0.5f, 0f, false)); // throttle centred, steering out
        assertFalse(s.isRcEnabled(), "steering out of the centre");
        tick(s, radio(0f, 0f, false));
        assertTrue(s.isRcEnabled(), "centred: live");
        assertTrue(events.contains("Sticks centred - RC output enabled."), events.toString());
        assertEquals(1500, s.lastSent()[3]);
    }

    /** ARM turned on with the throttle at 1000 (live already): held OFF and the pilot told; centred, it arms. */
    @Test
    void armWithTheThrottleAtTheBottomIsHeldOnARover() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        tick(s, radio(0f, 0f, false));
        assertTrue(s.isRcEnabled());
        tick(s, radio(0f, -1f, false)); // the stick pulled back: reverse, disarmed
        tick(s, radio(0f, -1f, true)); // ARM on in full reverse
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[ARM], "ARM goes out OFF");
        assertEquals(RcSession.ARM_HELD_CENTRE, s.armHeldWhy());
        assertEquals(RcSession.ARM_HELD_CENTRE, s.osdWhy());
        assertTrue(events.contains("ARM refused: sticks not centred. ARM off, centre the sticks, then ARM."), events.toString());
        tick(s, radio(0f, 0f, true)); // centred, the switch still on: still held
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[ARM]);
        tick(s, radio(0f, 0f, false));
        tick(s, radio(0f, 0f, true));
        assertEquals(2000, s.lastSent()[ARM], "centred: it arms");
        assertNull(s.armHeldWhy());
    }

    /** The copter twin: the same frames on a copter go live at the bottom, as before (nothing changed for drones). */
    @Test
    void aCopterStillStartsAtTheBottom() {
        ArduVehicle[] v = {ArduVehicle.COPTER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        tick(s, radio(0f, 0f, false));
        assertFalse(s.isRcEnabled(), "a copter at half throttle: not live");
        assertEquals("THROTTLE DOWN", s.waitingFor());
        tick(s, radio(0f, -1f, false));
        assertTrue(s.isRcEnabled());
        tick(s, radio(0f, -1f, true));
        assertEquals(2000, s.lastSent()[ARM], "a copter arms with the throttle at the bottom");
    }

    /** A rover's link whose FC isn't known: nothing goes out, centred or not; once it is, the centre rule. */
    @Test
    void nothingGoesOutWhileTheVehicleIsNotKnown() {
        ArduVehicle[] v = {null};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        for (int i = 0; i < 300; i++) {
            tick(s, radio(0f, i % 2 == 0 ? 0f : -1f, false));
            assertFalse(s.isRcEnabled(), "live with the vehicle not known");
        }
        assertNull(s.lastSent());
        assertEquals("READING FC", s.waitingFor());
        v[0] = ArduVehicle.ROVER;
        tick(s, radio(0f, -1f, false));
        assertFalse(s.isRcEnabled(), "known a rover: not at full reverse");
        tick(s, radio(0f, 0f, false));
        assertTrue(s.isRcEnabled());
        v[0] = null; // not known any more (a new FC): stopped - the Pi holds the rover
        tick(s, radio(0f, 0f, false));
        assertFalse(s.isRcEnabled());
        assertTrue(events.contains("Vehicle kind not known - RC output off until it is."), events.toString());
    }

    /** Not even an armed vehicle's sticks while it isn't known which stick is safe. */
    @Test
    void anArmedVehicleNotKnownGetsNoSticksEither() {
        ArduVehicle[] v = {null};
        boolean[] armed = {true};
        RcSession s = session(v, armed, new boolean[]{false});
        for (int i = 0; i < 50; i++) tick(s, radio(0f, 0f, true));
        assertFalse(s.isRcEnabled());
        v[0] = ArduVehicle.ROVER;
        tick(s, radio(0f, 0f, true));
        assertTrue(s.isRcEnabled(), "known: an armed rover's sticks live at once, as they are");
        assertEquals(2000, s.lastSent()[ARM]);
    }

    /** An armed rover taken over: live only once the sticks are centred (a copter's go live at once, as they are). */
    @Test
    void anArmedRoverTakenOverWaitsForTheCentre() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{true}, new boolean[]{false});
        for (int i = 0; i < 20; i++) tick(s, radio(0f, -1f, true)); // the stick held back: full reverse
        assertFalse(s.isRcEnabled(), "not live in full reverse");
        assertEquals("CENTRE STICKS", s.waitingFor());
        tick(s, radio(0.6f, 0f, true));
        assertFalse(s.isRcEnabled(), "steering out");
        tick(s, radio(0f, 0f, true));
        assertTrue(s.isRcEnabled(), "centred: live");
        assertEquals(2000, s.lastSent()[ARM], "ARM as the radio has it");
        tick(s, radio(0f, -1f, true));
        assertTrue(s.isRcEnabled(), "then the pilot drives");

        v[0] = ArduVehicle.COPTER; // the copter twin: live at once, as it is
        RcSession c = session(v, new boolean[]{true}, new boolean[]{false});
        tick(c, radio(0f, 0.5f, true));
        assertTrue(c.isRcEnabled());
    }

    /**
     * The pad at rest (DriveInput's frame: every stick and AUX centred, ARM off) on a disarmed rover: exactly what goes
     * out before ARM - steering 1500, throttle 1500, ARM 1000, the rest as the pad has it.
     */
    @Test
    void theIdlePadGoesOutCentredBeforeArm() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        RcSession s = session(v, new boolean[]{false}, new boolean[]{true});
        short[] idlePad = {1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
        now[0] += 20;
        s.onStandIn(idlePad);
        assertTrue(s.isRcEnabled(), "centred: live at once");
        assertArrayEquals(idlePad, s.lastSent(), "sent as it is");
        assertEquals(1500, s.lastSent()[0], "steering");
        assertEquals(1500, s.lastSent()[3], "throttle");
        assertEquals(1000, s.lastSent()[ARM], "ARM off");
        assertNull(s.osdWhy());
    }

    /** The idle sticks of a ground vehicle rest in the centre: throttle 1500, steering 1500. */
    @Test
    void idleSticksOfARoverAreCentred() {
        short[] radio = {1200, 1800, 1300, 1000, 2000, 1500, 2000, 1000};
        ArmSwitch armUp = new ArmSwitch(4, List.of(new int[]{1700, 2100}));
        short[] idle = RcSession.idleSticks(radio, armUp, true);
        assertNotNull(idle);
        assertEquals(1500, idle[0], "steering");
        assertEquals(1500, idle[3], "throttle: the centre, not full reverse");
        assertFalse(armUp.on(idle));
        short[] copter = RcSession.idleSticks(radio, armUp, false);
        assertEquals(1000, copter[3], "a copter's at the bottom, as before");
        assertArrayEquals(RcSession.idleSticks(radio, armUp), copter);
    }

    /** No Copter mode by command for a rover: GPS RESCUE, the mode switch, the pilot's mode for the fleet. */
    @Test
    void noCopterModeGoesToARover() {
        ArduVehicle[] v = {ArduVehicle.ROVER};
        boolean[] armed = {true};
        RcSession s = session(v, armed, new boolean[]{false});
        tick(s, radio(0f, 0f, true, -1f, false)); // taken over driving
        assertTrue(s.isRcEnabled());
        assertNull(s.modeKeptWhy(), "no mode kept on a rover");
        assertEquals(1000, s.lastSent()[MODE], "the mode channel as the radio has it - no ignore");
        for (int i = 0; i < 40; i++) tick(s, radio(0f, 0f, true, 1f, false)); // the mode switch moved and left there
        assertEquals(2000, s.lastSent()[MODE], "at once, as the radio has it");
        for (int i = 0; i < 40; i++) tick(s, radio(0f, 0f, true, 1f, true)); // GPS RESCUE flipped on
        for (int i = 0; i < 40; i++) tick(s, radio(0f, 0f, true, 1f, false)); // and off
        assertEquals(List.of(), modes, "no mode by command");
        assertEquals(-1, s.pilotModeNow(), "no Copter number for the fleet");
    }

    /** The copter twin: GPS RESCUE on an armed copter sends RTL, as before. */
    @Test
    void aCopterStillGetsRtlFromGpsRescue() {
        ArduVehicle[] v = {ArduVehicle.COPTER};
        RcSession s = session(v, new boolean[]{true}, new boolean[]{false});
        tick(s, radio(0f, 0f, true, -1f, false));
        for (int i = 0; i < 40; i++) tick(s, radio(0f, 0f, true, -1f, true));
        assertTrue(modes.contains(ArduModes.RTL), modes.toString());
        assertEquals(ArduModes.RTL, s.pilotModeNow());
    }

    /** The app's sessions read the kind from the link: a drone's link with nothing known is a copter, as before. */
    @Test
    void theLinkSaysWhatItIs() throws Exception {
        ControlLink l = new RcSessionTest.NoLink().link;
        assertEquals(ArduVehicle.COPTER, l.vehicle(), "nothing known, no rover hint: as before");
        assertFalse(l.roverHint());
        l.setRoverNamed(true);
        assertTrue(l.roverHint());
        assertNull(l.vehicle(), "a rover's link, its FC not known yet");
        assertEquals(ArduVehicle.ROVER, l.vehicleForCommands(), "commands judged by a rover's rules meanwhile");
        assertFalse(l.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.RTL)));
        assertFalse(l.sendMissionBlock(new byte[]{1, 2, 3}));
        RcSession s = new RcSession(l, eight, events::add, (ArmSwitch) null);
        tick(s, radio(0f, 0f, false));
        assertFalse(s.isRcEnabled(), "the app's session: not known, nothing goes out");
        assertNull(s.vehicleNow());
    }
}
