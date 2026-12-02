package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The pilot's test (2 Dec): a refused ARM or GO goes to the log with its source and reason, once per press, for the pad,
 * the keys and the radio; the triggers' words say what to do; their release is logged once.
 */
class RefusalLogTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    long now = 10_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 600);
    final PadMapper mapper = new PadMapper();

    long count(String line) {
        return port.events.stream().filter(line::equals).count();
    }

    de.droiddrone.rover.RoverWire.State says;

    void says(de.droiddrone.rover.RoverWire.State s) {
        says = s;
        drive.onRoverState(s);
    }

    /** This pad state for ms; the rover's state again every 200 ms, as it comes. */
    void hold(PadState s, long ms) {
        for (long end = now + ms; now < end; now += 4) {
            if (says != null && now % 200 < 4) drive.onRoverState(says);
            drive.tick(mapper.next(s, now));
        }
    }

    @Test
    void untrustedTriggersSayWhatToDoOnScreenAndInTheLogOncePerPress() {
        says(DriveModeTest.state(false, false, true));
        PadState untrusted = PadState.rest().with(LEFT_TRIGGER, 0f).with(RIGHT_TRIGGER, 0f); // a driver's 0 until used
        hold(untrusted, 100);
        hold(untrusted.press(MENU, true), 1500);
        assertEquals("ARM refused: press and release both triggers once", drive.note(now));
        assertEquals(1, count("Pad: ARM refused - press and release both triggers once."), port.events.toString());
        hold(untrusted, 100);
        hold(untrusted.press(MENU, true), 500); // a second press: a second line
        assertEquals(2, count("Pad: ARM refused - press and release both triggers once."));
        hold(PadState.rest(), 200); // both released
        hold(PadState.rest(), 200);
        assertEquals(1, count("Pad: triggers seen released."));
    }

    @Test
    void otherReasonsToo() {
        says(DriveModeTest.state(false, false, true));
        hold(PadState.rest(), 100);
        hold(PadState.rest().with(LEFT_X, 0.6f).press(MENU, true), 1500);
        assertEquals(1, count("Pad: ARM refused - centre steering."), port.events.toString());
        hold(PadState.rest(), 100);
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.5f), 50);
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.5f).press(MENU, true), 1500);
        assertEquals(1, count("Pad: ARM refused - release triggers."), port.events.toString());
        // armed by the pad, then STOP: Menu with a trigger pressed is a refused GO
        hold(PadState.rest(), 100);
        hold(PadState.rest().press(MENU, true), 1100);
        says(DriveModeTest.state(true, false, true));
        port.mode = RoverRules.MODE_HOLD;
        hold(PadState.rest(), 3200); // past the ARM's own GO window
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.5f), 50);
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.5f).press(MENU, true), 1500);
        assertEquals(1, count("Pad: GO refused - centre sticks."), port.events.toString());
    }

    @Test
    void theScreensGoRefusedIsLogged() {
        says(DriveModeTest.state(false, false, true));
        assertFalse(drive.go());
        assertEquals(1, count("Screen: GO refused - not armed."), port.events.toString());
    }

    @Test
    void aPadBackSaysSo() {
        says(DriveModeTest.state(false, false, true));
        hold(PadState.rest(), 100);
        drive.tick(null); // lost
        mapper.lost();
        PadState untrusted = PadState.rest().with(LEFT_TRIGGER, 0f).with(RIGHT_TRIGGER, 0f);
        hold(untrusted, 50);
        assertEquals(DriveInput.PAD_BACK, drive.note(now));
        assertEquals(1, count("Pad: pad is back: press and release both triggers once."));
    }

    @Test
    void theKeysSayItInTheirWords() {
        says(DriveModeTest.state(false, false, true));
        KeyDrive keys = new KeyDrive();
        keys.on(true, now);
        drive.source("Keys");
        keys.press(java.awt.event.KeyEvent.VK_W, now);
        keys.press(java.awt.event.KeyEvent.VK_ENTER, now);
        for (long end = now + 1500; now < end; now += 4) drive.tick(keys.reading(now));
        assertEquals(1, count("Keys: ARM refused - let go of W and S."), port.events.toString());
    }

    @Test
    void theRadiosRefusalIsLoggedOnce() {
        says(DriveModeTest.state(false, false, true));
        drive.source("Radio");
        RadioMapper.Reading on = new RadioMapper.Reading(1500, 1500, true, true, true, 0, 0, 0, 0);
        for (int i = 0; i < 100; i++) {
            now += 4;
            drive.radioTick(on); // found on: off first
        }
        assertEquals(1, count("Radio: ARM refused - switch ARM off first."), port.events.toString());
    }
}
