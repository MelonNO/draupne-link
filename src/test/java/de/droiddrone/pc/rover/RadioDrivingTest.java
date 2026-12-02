package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.RadioControlsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The TX16S driving a rover by the pilot's assignment: its ARM switch, its MANUAL / SPEED switch, throttle centre-stop,
 * and a lost radio - one centred frame, then none, so the rover's own link-loss rule stops it.
 */
class RadioDrivingTest {
    static final Joystick.Info TX16S = new Joystick.Info(2, "EdgeTX Radiomaster TX16S Joystick", "tx-guid");
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 70_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 21),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    /** At rest: steering centred, throttle at the centre, ARM off (axis 4 at -1), MANUAL (button 3 up). */
    Joystick.State radio = tx16s(0, 0, 0, 0, -1f);
    /** What the rover says, five times a second as it would. */
    RoverWire.State roverSays = DriveModeTest.state(false, false, true);
    long saidAt;

    @BeforeEach
    void setUp() {
        pads.there = false;
        RoverSettings s = RoverSettings.inMemory();
        s.radio(C);
        driving.settings(s);
        port.mode = RoverRules.MODE_HOLD;
        driving.drive().onRoverState(roverSays);
    }

    void says(RoverWire.State s) {
        roverSays = s;
        driving.drive().onRoverState(s);
        saidAt = now;
    }

    RoverDriving.Out poll() {
        now += 4;
        if (now - saidAt >= 200) says(roverSays);
        return driving.poll(radio, radio == null ? null : TX16S);
    }

    RoverDriving.Out pollFor(long ms) {
        RoverDriving.Out o = null;
        for (long end = now + ms; now < end; ) o = poll();
        return o;
    }

    @Test
    void theRadiosOwnMappingDrives() {
        RoverDriving.Out o = poll();
        assertNotNull(o, "the rover's mapping, not the drone's");
        assertNotNull(o.frame());
        assertEquals(RoverDriving.Use.RADIO, driving.using());
        assertEquals(1500, o.frame()[3]);
        assertEquals(1000, o.frame()[4], "ARM off");
        radio = with(radio, 2, 0.5f);
        assertEquals(PadMapper.toUs(PadMapper.dead(0.5f, RadioMapper.THROTTLE_CENTRE)), poll().frame()[3], "the throttle stick up half: forward");
        assertTrue(poll().frame()[3] > 1700);
        radio = with(radio, 2, -1f);
        assertEquals(1000, poll().frame()[3], "down: reverse");
        assertEquals("Radio", driving.drive().source());
    }

    @Test
    void aRadioFoundWithTheThrottleDownDrivesNothingUntilCentred() {
        radio = tx16s(0, 0, -1f, 0, -1f);
        assertEquals(1500, poll().frame()[3]);
        assertFalse(driving.drive().triggersUsable());
        radio = with(radio, 4, 1f); // ARM flipped (after being seen off) - the throttle never seen at the centre
        poll();
        assertFalse(driving.drive().armOn());
        assertEquals("ARM refused: " + DriveInput.RADIO_THROTTLE_FIRST, driving.drive().note(now));
    }

    @Test
    void armSwitchArmsCentredThenGoesInItsModeAndOffDisarms() {
        poll();
        radio = with(radio, 4, 1f); // ARM on
        RoverDriving.Out o = poll();
        assertTrue(driving.drive().armOn());
        assertEquals(2000, o.frame()[4]);
        says(DriveModeTest.state(true, false, true)); // the rover says ARMED
        poll();
        assertEquals(java.util.List.of(RoverRules.MODE_MANUAL), port.asked, "round 4: the switch's mode asked (MANUAL), no GO");
        assertEquals(0, port.gos);
        port.mode = RoverRules.MODE_MANUAL;
        pollFor(100);
        radio = with(radio, 4, -1f); // ARM off: DISARM
        o = poll();
        assertEquals(1000, o.frame()[4]);
        assertTrue(port.sets.stream().anyMatch(x -> x.item == RoverWire.SET_DISARM), "SET_DISARM asked");
    }

    @Test
    void theSpeedSwitchGoesInSpeed() {
        radio = button(radio, 3, true); // the switch at SPEED from the start
        poll();
        radio = with(radio, 4, 1f);
        poll();
        says(DriveModeTest.state(true, false, true));
        poll();
        assertEquals(0, port.gos);
        assertEquals(java.util.List.of(RoverRules.MODE_ACRO), port.asked, "GO in SPEED");
    }

    @Test
    void anArmSwitchFoundOnMustGoOffFirstAndOffCentreIsRefused() {
        radio = with(radio, 4, 1f); // on when the radio appears
        poll();
        assertFalse(driving.drive().armOn());
        assertEquals("ARM refused: switch ARM off first", driving.drive().note(now));
        radio = with(radio, 4, -1f);
        poll();
        radio = with(with(radio, 2, 0.3f), 4, 1f); // throttle on while flipping
        poll();
        assertFalse(driving.drive().armOn());
        assertEquals("ARM refused: throttle to stop", driving.drive().note(now));
        radio = with(radio, 2, 0f);
        pollFor(100);
        assertFalse(driving.drive().armOn(), "centred later: still needs a new flip");
        radio = with(radio, 4, -1f);
        poll();
        radio = with(radio, 4, 1f);
        poll();
        assertTrue(driving.drive().armOn());
    }

    @Test
    void theModeSwitchWhileDrivingAndFromAStop() {
        poll();
        radio = with(radio, 4, 1f);
        poll();
        says(DriveModeTest.state(true, false, true));
        poll(); // MANUAL asked (round 4: no GO)
        port.mode = RoverRules.MODE_MANUAL;
        pollFor(1200);
        radio = button(radio, 3, true); // SPEED
        poll();
        assertEquals(java.util.List.of(RoverRules.MODE_MANUAL, RoverRules.MODE_ACRO), port.asked);
        port.mode = RoverRules.MODE_ACRO;
        pollFor(100);
        radio = with(button(radio, 3, false), 2, 0.4f); // MANUAL with the throttle on: refused
        poll();
        assertEquals(2, port.asked.size());
        assertEquals("MANUAL: throttle to stop", driving.drive().modeRefusal(now));
        // the map's STOP (HOLD), then the switch asks its mode from HOLD (round 4: no GO, just the mode)
        radio = with(radio, 2, 0f);
        driving.drive().stop("Map");
        port.mode = RoverRules.MODE_HOLD;
        pollFor(1200);
        radio = button(radio, 3, true);
        poll();
        assertEquals(java.util.List.of(RoverRules.MODE_MANUAL, RoverRules.MODE_ACRO, RoverRules.MODE_ACRO), port.asked, "from HOLD: SPEED asked");
        radio = button(radio, 3, false);
        int gos = port.gos;
        poll();
        assertEquals(RoverRules.MODE_MANUAL, port.asked.get(port.asked.size() - 1), "from HOLD into MANUAL: MANUAL asked");
        assertEquals(gos, port.gos, "no GO");
    }

    @Test
    void aLostRadioCentresOnceThenNoFrames() {
        poll();
        radio = with(radio, 2, 0.6f);
        assertEquals(PadMapper.toUs(PadMapper.dead(0.6f, RadioMapper.THROTTLE_CENTRE)), poll().frame()[3]);
        radio = null; // unplugged
        RoverDriving.Out o = poll();
        assertNotNull(o);
        assertEquals(1500, o.frame()[3], "centred at once");
        for (int i = 0; i < 1000; i++) {
            o = poll();
            assertTrue(o == null || o.frame() == null, "then no frames: the rover's link-loss rule stops it");
        }
        radio = tx16s(0, 0, 1f, 0, -1f); // back with the throttle up
        o = poll();
        assertEquals(1500, o.frame()[3], "the throttle trusted again only at the centre");
    }

    @Test
    void anotherDeviceOrNoAssignmentIsAsBefore() {
        Joystick.Info other = new Joystick.Info(4, "Some other joystick", "x");
        now += 4;
        assertNull(driving.poll(radio, other), "not the radio it was assigned on: the radio's way as before");
        RoverSettings none = RoverSettings.inMemory();
        driving.settings(none);
        now += 4;
        assertNull(driving.poll(radio, TX16S), "no assignment: as before");
    }

    @Test
    void whileLearningNoFrames() {
        poll();
        driving.learning(true);
        radio = with(with(radio, 2, 1f), 4, 1f);
        assertEquals(1500, poll().frame()[3], "R4-5: a centred frame first");
        for (int i = 0; i < 100; i++) assertNull(poll().frame());
        assertFalse(driving.drive().armOn());
        assertSame(radio, driving.radioState(), "CONTROLS sees the radio");
        assertEquals(TX16S, driving.radioDevice());
    }
}
