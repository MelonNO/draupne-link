package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadState.*;
import static java.awt.event.KeyEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4 (the pilot: "Dont use stop, its either dissarmed or not giving any throttle"): Menu, held 1 s, arms AND
 * disarms - a LOCKED rover is unlocked by the first hold and armed by the next; after the ARM the driver's stick mode is
 * asked (no GO); one act a press. View: held 2 s on a disarmed rover LOCK; a tap only cancels a self-driving action;
 * nothing else. No trigger step. The keys the same ladder (Enter, Backspace).
 */
class PadLadderTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    long now = 20_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 700);
    final PadMapper mapper = new PadMapper();
    RoverWire.State says;

    void says(boolean armed, boolean locked) {
        says = DriveModeTest.state(armed, locked, true);
        drive.onRoverState(says);
    }

    short[] hold(PadState s, long ms) {
        short[] f = null;
        for (long end = now + ms; now < end; now += 4) {
            if (says != null && now % 200 < 4) drive.onRoverState(says);
            f = drive.tick(mapper.next(s, now));
        }
        return f;
    }

    boolean asked(int item, int value) {
        return port.sets.stream().anyMatch(x -> x.item == item && x.value == value);
    }

    @Test
    void theWholeLadderUpAndDown() {
        port.mode = RoverRules.MODE_HOLD;
        says(false, true); // LOCKED
        hold(PadState.rest(), 100);
        hold(PadState.rest().press(MENU, true), 1100);
        assertTrue(asked(RoverWire.SET_LOCK, 0), "Menu on a locked rover: UNLOCK");
        assertFalse(drive.armOn(), "one act a press: no ARM with it");
        hold(PadState.rest(), 100);
        says(false, false); // unlocked
        hold(PadState.rest().press(MENU, true), 1100);
        assertTrue(drive.armOn(), "then ARM");
        hold(PadState.rest(), 50);
        says(true, false);
        hold(PadState.rest(), 50);
        assertEquals(java.util.List.of(RoverRules.MODE_MANUAL), port.asked, "the driver's stick mode asked after the ARM");
        assertEquals(0, port.gos, "no GO");
        port.mode = RoverRules.MODE_MANUAL;
        hold(PadState.rest().press(VIEW, true), 50);
        hold(PadState.rest(), 50);
        assertEquals(0, port.stops, "View's tap while the driver drives: nothing (no STOP)");
        hold(PadState.rest().press(VIEW, true), 2100);
        assertFalse(asked(RoverWire.SET_DISARM, 1), "View held 2 s, armed: nothing (only Menu disarms)");
        assertFalse(asked(RoverWire.SET_LOCK, 1));
        hold(PadState.rest(), 50);
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.5f).press(MENU, true), 1100);
        assertTrue(asked(RoverWire.SET_DISARM, 1), "Menu held 1 s, armed: DISARM - whatever the sticks do");
        assertFalse(drive.armOn());
        says(false, false); // disarmed - Menu still held
        hold(PadState.rest().press(MENU, true), 1100);
        assertFalse(drive.armOn(), "one act a press: a DISARM never runs on into an ARM");
        hold(PadState.rest(), 100);
        hold(PadState.rest().press(VIEW, true), 2100);
        assertTrue(asked(RoverWire.SET_LOCK, 1), "View held 2 s, disarmed: LOCK");
        assertEquals(0, port.stops, "never a STOP from the pad");
    }

    @Test
    void viewsTapCancelsASelfDrivingActionAndNothingElse() {
        says(true, false);
        port.mode = RoverRules.MODE_GUIDED; // GO HERE
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(VIEW, true), 50);
        assertEquals(1, port.stops, "View's tap while it drives itself: HOLD");
        assertTrue(port.events.contains("Pad: self-driving cancelled (HOLD)."), port.events.toString());
        port.mode = RoverRules.MODE_HOLD;
        hold(PadState.rest(), 400);
        hold(PadState.rest().press(VIEW, true), 50);
        hold(PadState.rest(), 50);
        assertEquals(1, port.stops, "in HOLD: nothing");
        port.mode = RoverRules.MODE_ACRO;
        hold(PadState.rest().press(VIEW, true), 50);
        assertEquals(1, port.stops, "in SPEED: nothing");
    }

    @Test
    void armRefusedWithATriggerReallyPressedOrTheSteeringOffNotForAnUntrustedOne() {
        says(false, false);
        hold(PadState.rest(), 100);
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.3f).press(MENU, true), 1100);
        assertFalse(drive.armOn());
        assertEquals("ARM refused: release the trigger", drive.note(now));
        assertTrue(port.events.contains("Pad: ARM refused - release the trigger."));
        hold(PadState.rest(), 100);
        hold(PadState.rest().with(LEFT_X, 0.5f).press(MENU, true), 1100);
        assertFalse(drive.armOn());
        assertEquals("ARM refused: centre steering", drive.note(now));
        PadMapper fresh = new PadMapper(); // a pad whose driver says 0 (47 %) before its first real reading
        mapper.lost();
        hold(PadState.rest().with(LEFT_TRIGGER, 0f).with(RIGHT_TRIGGER, 0f), 100);
        short[] f = hold(PadState.rest().with(LEFT_TRIGGER, 0f).with(RIGHT_TRIGGER, 0f).press(MENU, true), 1100);
        assertTrue(drive.armOn(), "no trigger step");
        assertEquals(1500, f[3], "and no throttle from it");
        assertNotNull(fresh);
    }

    @Test
    void theHoldRingKnowsWhatItWillDo() {
        says(false, true);
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(MENU, true), 500);
        DriveInput.Hold h = drive.hold();
        assertEquals("UNLOCK", h.what());
        assertEquals(0.5f, h.fraction(), 0.02f);
        hold(PadState.rest(), 50);
        assertNull(drive.hold());
        says(false, false);
        hold(PadState.rest().press(VIEW, true), 1000);
        assertEquals("LOCK", drive.hold().what());
        assertEquals(0.5f, drive.hold().fraction(), 0.02f);
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(MENU, true), 500);
        assertEquals("ARM", drive.hold().what());
        hold(PadState.rest(), 50);
        says(true, false);
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(VIEW, true), 1000);
        assertNull(drive.hold(), "armed: View holds nothing");
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(MENU, true), 500);
        assertEquals("DISARM", drive.hold().what());
    }

    @Test
    void theKeysHaveTheSameLadder() {
        says(false, true);
        KeyDrive keys = new KeyDrive();
        keys.on(true, now);
        drive.source("Keys");
        keys.press(VK_ENTER, now);
        for (long end = now + 1100; now < end; now += 4) drive.tick(keys.reading(now));
        assertTrue(asked(RoverWire.SET_LOCK, 0), "Enter held: UNLOCK");
        keys.release(VK_ENTER);
        says(false, false);
        keys.press(VK_BACK_SPACE, now);
        for (long end = now + 2100; now < end; now += 4) {
            if (now % 200 < 4) drive.onRoverState(says);
            drive.tick(keys.reading(now));
        }
        assertEquals(0, port.stops, "Backspace: no STOP");
        assertTrue(asked(RoverWire.SET_LOCK, 1), "Backspace held 2 s, disarmed: LOCK");
        keys.release(VK_BACK_SPACE);
        drive.tick(keys.reading(now));
        says(false, false);
        keys.press(VK_SPACE, now);
        for (long end = now + 2100; now < end; now += 4) {
            drive.tick(keys.reading(now));
            assertNull(drive.hold(), "Space held: no hold, never a LOCK (it only cancels a self-driving action)");
        }
        keys.release(VK_SPACE);
        says(true, false);
        port.mode = RoverRules.MODE_AUTO;
        keys.press(VK_SPACE, now);
        drive.tick(keys.reading(now));
        assertEquals(1, port.stops, "Space while it drives a route: cancelled (HOLD)");
        keys.release(VK_SPACE);
        port.mode = RoverRules.MODE_MANUAL;
        keys.press(VK_ENTER, now);
        for (long end = now + 1100; now < end; now += 4) {
            if (now % 200 < 4) drive.onRoverState(says);
            drive.tick(keys.reading(now));
        }
        assertTrue(asked(RoverWire.SET_DISARM, 1), "Enter held, armed: DISARM");
    }
}
