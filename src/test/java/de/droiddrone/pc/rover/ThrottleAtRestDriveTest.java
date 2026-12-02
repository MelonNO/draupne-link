package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4: the PC's own gates judge the throttle as the Pi does now (RoverRules.throttleAtRest), so the OSD says why
 * BEFORE anything is asked: "release the trigger" (pad), "throttle to stop" (radio); a radio's throttle stick resting at
 * 1530 - 1550 never arms, never asks MANUAL / SPEED.
 */
class ThrottleAtRestDriveTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    long now = 30_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 900);
    final RadioMapper radio = new RadioMapper();
    static final RadioControls TX16S = RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+;speed=b3+;device=TX16S");

    static Joystick.State tx(float throttle, boolean arm) {
        float[] a = new float[8];
        a[2] = throttle;
        a[4] = arm ? 1f : -1f;
        return new Joystick.State(a, new boolean[8]);
    }

    short[] radioPoll(Joystick.State s, long ms) {
        short[] f = null;
        for (long end = now + ms; now < end; now += 4) {
            if (now % 200 < 4) drive.onRoverState(DriveModeTest.state(armedNow, false, true));
            f = drive.radioTick(radio.next(s, TX16S));
        }
        return f;
    }

    boolean armedNow;

    @Test
    void aRadioThrottleRestingAt1540NeverArms() {
        drive.source("Radio");
        drive.onRoverState(DriveModeTest.state(false, false, true));
        radioPoll(tx(0f, false), 100); // seen at the centre: trusted
        radioPoll(tx(0.08f, false), 100); // the stick left resting a little up (1540 raw)
        radioPoll(tx(0.08f, true), 100); // ARM flipped on
        assertFalse(drive.armOn(), "never armed with the throttle not at rest");
        assertEquals("ARM refused: throttle to stop", drive.note(now));
        assertTrue(port.events.contains("Radio: ARM refused - throttle to stop."), port.events.toString());
    }

    @Test
    void aRadioFrameResting1540AsksNoStickMode() {
        drive.source("Radio");
        port.mode = RoverRules.MODE_MANUAL;
        drive.onRoverState(DriveModeTest.state(true, false, true));
        short[] f = drive.centredFrame();
        f[3] = 1540;
        drive.radioSticks(f); // the radio through the session's own mapping
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: throttle to stop", drive.modeRefusal(now));
        assertTrue(port.asked.isEmpty());
    }

    @Test
    void aPadTriggerHeldLightlySaysReleaseTheTrigger() {
        PadMapper m = new PadMapper();
        drive.onRoverState(DriveModeTest.state(false, false, true));
        for (long end = now + 100; now < end; now += 4) drive.tick(m.next(PadState.rest(), now));
        for (long end = now + 1200; now < end; now += 4) drive.tick(m.next(PadState.rest().with(RIGHT_TRIGGER, -0.8f).press(MENU, true), now));
        assertFalse(drive.armOn());
        assertEquals("ARM refused: release the trigger", drive.note(now));
    }

    /** Round 6: the Pi ends a self-driving action on the driver's throttle (builder H's rule) - the PC says CANCELLED. */
    @Test
    void theThrottleEndingASelfDrivingActionSaysCancelled() {
        PadMapper m = new PadMapper();
        drive.onRoverState(DriveModeTest.state(true, false, true));
        port.mode = RoverRules.MODE_GUIDED;
        for (long end = now + 100; now < end; now += 4) drive.tick(m.next(PadState.rest(), now));
        assertNull(drive.note(now));
        drive.tick(m.next(PadState.rest().with(RIGHT_TRIGGER, 0f), now)); // the driver presses the trigger
        now += 4;
        port.mode = RoverRules.MODE_HOLD; // the Pi puts it in HOLD
        drive.tick(m.next(PadState.rest().with(RIGHT_TRIGGER, 0f), now));
        assertEquals("CANCELLED", drive.note(now));
        assertTrue(port.events.contains("Pad: the throttle ended the self-driving (HOLD)."), port.events.toString());
        assertEquals(0, port.stops, "nothing sent by the PC for it");
    }
}
