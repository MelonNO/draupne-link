package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadState.*;
import static java.awt.event.KeyEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3 (B): Menu, held 1 s, is the one "more live" button - LOCKED -> UNLOCK, disarmed -> ARM (then GO by itself),
 * armed in HOLD -> GO; View the one "more safe" - tap STOP, held 2 s armed DISARM, held 2 s disarmed LOCK; one act a
 * press; no trigger step; the keys the same ladder (Enter, Backspace).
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
        assertEquals(1, port.gos, "GO by itself after the ARM");
        port.mode = RoverRules.MODE_MANUAL;
        hold(PadState.rest().press(VIEW, true), 50);
        assertEquals(1, port.stops, "View tap: STOP");
        hold(PadState.rest(), 50);
        port.mode = RoverRules.MODE_HOLD;
        hold(PadState.rest(), 1000);
        hold(PadState.rest().press(MENU, true), 1100);
        assertEquals(2, port.gos, "armed in HOLD: Menu is GO");
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(VIEW, true), 2100);
        assertTrue(asked(RoverWire.SET_DISARM, 1), "View held 2 s, armed: DISARM");
        assertFalse(asked(RoverWire.SET_LOCK, 1));
        says(false, false); // disarmed - View still held
        hold(PadState.rest().press(VIEW, true), 2100);
        assertFalse(asked(RoverWire.SET_LOCK, 1), "one act a press: a DISARM never runs on into a LOCK");
        hold(PadState.rest(), 100);
        hold(PadState.rest().press(VIEW, true), 2100);
        assertTrue(asked(RoverWire.SET_LOCK, 1), "View held 2 s, disarmed: LOCK");
    }

    @Test
    void armRefusedWithATriggerReallyPressedOrTheSteeringOffNotForAnUntrustedOne() {
        says(false, false);
        hold(PadState.rest(), 100);
        hold(PadState.rest().with(RIGHT_TRIGGER, 0.3f).press(MENU, true), 1100);
        assertFalse(drive.armOn());
        assertEquals("ARM refused: release triggers", drive.note(now));
        assertTrue(port.events.contains("Pad: ARM refused - release triggers."));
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
        says(true, false);
        hold(PadState.rest(), 50);
        hold(PadState.rest().press(VIEW, true), 500);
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
        assertTrue(port.stops >= 1, "Backspace: STOP on the press");
        assertTrue(asked(RoverWire.SET_LOCK, 1), "Backspace held 2 s, disarmed: LOCK");
    }

    @Test
    void keysMOpensTheMenuArrowsAndEnterWorkInIt() {
        PadMenu menu = new PadMenu();
        int[] turned = {0};
        menu.add(new PadMenu.Item() {
            public String section() {
                return "DRIVING";
            }

            public String label() {
                return "X";
            }

            public String value() {
                return "" + turned[0];
            }

            public boolean right() {
                turned[0]++;
                return true;
            }
        });
        KeyDrive keys = new KeyDrive();
        keys.on(true, 0);
        assertTrue(de.droiddrone.pc.gui.RoverPanelKeysAccess.key(keys, menu, VK_M));
        assertTrue(menu.isOpen());
        assertTrue(de.droiddrone.pc.gui.RoverPanelKeysAccess.key(keys, menu, VK_RIGHT));
        assertEquals(1, turned[0]);
        assertFalse(keys.anyDown(), "the arrow went to the menu, not the camera");
        assertTrue(de.droiddrone.pc.gui.RoverPanelKeysAccess.key(keys, menu, VK_M));
        assertFalse(menu.isOpen());
        assertTrue(de.droiddrone.pc.gui.RoverPanelKeysAccess.key(keys, menu, VK_RIGHT));
        assertTrue(keys.anyDown(), "closed: the arrow aims again");
    }
}
