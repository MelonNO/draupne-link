package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static java.awt.event.KeyEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The keyboard as a controller: W/S, A/D, arrows, Space, Enter as the pad's reading; neutral the moment a key is let go
 * or in doubt; only while KEYS is on; never while a pad or a radio is there, and never handed to by itself.
 */
class KeyDriveTest {
    long now = 100_000;
    final KeyDrive keys = new KeyDrive();

    @Test
    void offTheKeysDoNothing() {
        keys.press(VK_W, now);
        assertFalse(keys.anyDown());
        PadReading r = keys.reading(now + 1000);
        assertEquals(1500, r.throttleUs());
        assertEquals(1500, r.steeringUs());
    }

    @Test
    void wRampsUpAndIsNeutralTheMomentItIsLetGo() {
        keys.on(true, now);
        keys.press(VK_W, now);
        assertEquals(1500, keys.reading(now).throttleUs(), "nothing at the press itself");
        assertFalse(keys.reading(now).triggersReleased());
        assertEquals(1750, keys.reading(now + KeyDrive.THROTTLE_RAMP_MS / 2).throttleUs());
        assertEquals(2000, keys.reading(now + KeyDrive.THROTTLE_RAMP_MS).throttleUs());
        assertEquals(2000, keys.reading(now + 10_000).throttleUs());
        keys.press(VK_W, now + 5000); // Windows' repeats of a held key: its first press counts
        assertEquals(2000, keys.reading(now + 5001).throttleUs());
        keys.release(VK_W);
        PadReading r = keys.reading(now + 5002);
        assertEquals(1500, r.throttleUs(), "let go: the centre at once");
        assertTrue(r.triggersReleased());
    }

    @Test
    void sReversesAndBothAreTheCentre() {
        keys.on(true, now);
        keys.press(VK_S, now);
        assertEquals(1000, keys.reading(now + KeyDrive.THROTTLE_RAMP_MS).throttleUs());
        keys.press(VK_W, now + 900);
        assertEquals(1500, keys.reading(now + 2000).throttleUs());
        assertFalse(keys.reading(now + 2000).triggersReleased(), "not at rest: no ARM, no GO");
    }

    @Test
    void aAndDSteer() {
        keys.on(true, now);
        keys.press(VK_D, now);
        assertEquals(2000, keys.reading(now + KeyDrive.STEER_RAMP_MS).steeringUs());
        keys.release(VK_D);
        keys.press(VK_A, now + 500);
        assertEquals(1250, keys.reading(now + 500 + KeyDrive.STEER_RAMP_MS / 2).steeringUs());
        keys.release(VK_A);
        assertEquals(1500, keys.reading(now + 1000).steeringUs());
    }

    @Test
    void theCamera() {
        keys.on(true, now);
        keys.press(VK_RIGHT, now);
        keys.press(VK_UP, now);
        PadReading r = keys.reading(now);
        assertEquals(KeyDrive.AIM_RATE, r.yawRate());
        assertEquals(KeyDrive.AIM_RATE, r.pitchRate());
        keys.release(VK_RIGHT);
        keys.release(VK_UP);
        keys.press(VK_LEFT, now);
        keys.press(VK_DOWN, now);
        keys.press(VK_PAGE_UP, now);
        r = keys.reading(now);
        assertEquals(-KeyDrive.AIM_RATE, r.yawRate());
        assertEquals(-KeyDrive.AIM_RATE, r.pitchRate());
        assertEquals(100, r.zoomRate());
        keys.press(VK_HOME, now);
        assertTrue(keys.reading(now).lookForward());
        assertFalse(keys.reading(now).lookForward(), "once per press");
    }

    @Test
    void spaceIsATapEvenBetweenTwoReadingsNeverAHoldBackspaceHolds() {
        keys.on(true, now);
        keys.reading(now);
        keys.press(VK_SPACE, now);
        keys.release(VK_SPACE); // shorter than a poll
        PadReading r = keys.reading(now + 4);
        assertTrue(r.viewPressed(), "the cancel is not missed");
        assertFalse(r.viewDown());
        assertFalse(keys.reading(now + 8).viewPressed(), "once");
        keys.press(VK_SPACE, now + 100);
        r = keys.reading(now + 2100);
        assertFalse(r.viewDown(), "round 4: Space held is no hold (no LOCK from it)");
        keys.release(VK_SPACE);
        keys.press(VK_BACK_SPACE, now + 2100);
        r = keys.reading(now + 4100);
        assertTrue(r.viewDown(), "Backspace is View");
        assertEquals(2000, r.viewHeldMs());
        keys.release(VK_BACK_SPACE);
        keys.press(VK_ENTER, now + 3000);
        r = keys.reading(now + 4000);
        assertTrue(r.menuPressed());
        assertEquals(1000, r.menuHeldMs());
    }

    @Test
    void inDoubtEverythingIsLetGo() {
        keys.on(true, now);
        keys.press(VK_W, now);
        keys.press(VK_D, now);
        keys.clear("the window lost the focus");
        PadReading r = keys.reading(now + 5000);
        assertEquals(1500, r.throttleUs());
        assertEquals(1500, r.steeringUs());
        assertEquals("the window lost the focus", keys.doubt());
        keys.press(VK_W, now + 6000);
        assertNull(keys.doubt(), "a fresh press");
        keys.on(false, now + 7000);
        assertFalse(keys.anyDown(), "KEYS off: let go");
        assertEquals(1500, keys.reading(now + 9000).throttleUs());
    }

    @Test
    void otherKeysAreNotTheRovers() {
        keys.on(true, now);
        keys.press(VK_M, now);
        keys.press(VK_P, now);
        keys.press(VK_F11, now);
        assertFalse(keys.anyDown());
        assertTrue(KeyDrive.isDriveKey(VK_S), "S is (the window's STILL never gets it while KEYS is on)");
    }

    // ------------------------------------------------------------------ through RoverDriving and DriveInput

    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 11),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);

    @Test
    void choiceRulesWithTheKeys() {
        assertEquals(RoverDriving.Use.KEYS, RoverDriving.decide(RoverDriving.Pick.AUTO, false, false, true));
        assertEquals(RoverDriving.Use.PAD, RoverDriving.decide(RoverDriving.Pick.AUTO, true, false, true), "never with a pad");
        assertEquals(RoverDriving.Use.RADIO, RoverDriving.decide(RoverDriving.Pick.AUTO, false, true, true), "never with a radio");
        assertEquals(RoverDriving.Use.RADIO, RoverDriving.decide(RoverDriving.Pick.AUTO, false, false, false), "KEYS off: as before");
        assertEquals(RoverDriving.Use.PAD, RoverDriving.decide(RoverDriving.Pick.PAD, false, false, true), "the pad picked: never the keys");
    }

    @Test
    void theKeysDriveAloneArmByEnterSpaceCancelsASelfDrivingAction() {
        pads.there = false;
        driving.keys().on(true, now);
        now += 4;
        RoverDriving.Out o = driving.poll(null, null);
        assertEquals(RoverDriving.Use.KEYS, driving.using());
        assertNotNull(o.frame());
        assertEquals(1500, o.frame()[3]);
        driving.drive().onRoverState(DriveInputTest.state(false, false));
        // Enter held a second: ARM
        driving.keys().press(VK_ENTER, now);
        for (int i = 0; i < 260; i++) {
            now += 4;
            o = driving.poll(null, null);
        }
        assertEquals(2000, o.frame()[4], "ARM by the keys");
        driving.keys().release(VK_ENTER);
        now += 4;
        driving.poll(null, null);
        // W: throttle
        driving.keys().press(VK_W, now);
        now += KeyDrive.THROTTLE_RAMP_MS;
        o = driving.poll(null, null);
        assertEquals(2000, o.frame()[3]);
        // round 4: W let go - the throttle centred at once (it stands); Space no STOP while the driver drives
        driving.keys().press(VK_SPACE, now);
        driving.keys().release(VK_SPACE);
        driving.keys().release(VK_W);
        now += 4;
        o = driving.poll(null, null);
        assertEquals(1500, o.frame()[3]);
        assertEquals(0, port.stops, "no STOP");
        port.mode = de.droiddrone.rover.RoverRules.MODE_GUIDED; // GO HERE
        driving.keys().press(VK_SPACE, now);
        driving.keys().release(VK_SPACE);
        now += 4;
        driving.poll(null, null);
        assertEquals(1, port.stops, "Space while it drives itself: cancelled (HOLD)");
    }

    @Test
    void aPadPluggedInTakesOverCentredFirstAndTheKeysNeverComeBackByThemselves() {
        pads.there = false;
        driving.keys().on(true, now);
        now += 4;
        driving.poll(null, null);
        driving.keys().press(VK_W, now);
        now += 1000;
        assertEquals(2000, driving.poll(null, null).frame()[3]);
        pads.there = true; // the pad: it drives now
        now += GamepadInput.LIST_LOST_MS;
        RoverDriving.Out o = driving.poll(null, null);
        assertEquals(RoverDriving.Use.PAD, driving.using());
        assertEquals(1500, o.frame()[3], "the keys' last word: centred");
        now += 4;
        assertNull(driving.poll(null, null).frame(), "then the gap");
        assertTrue(driving.keysBlocked());
        assertFalse(driving.keys().anyDown(), "the keys let go");
        pads.there = false; // the pad unplugged: its loss is the pad's, never the keys' turn
        for (int i = 0; i < 1000; i++) {
            now += 4;
            o = driving.poll(null, null);
            assertNotEquals(RoverDriving.Use.KEYS, driving.using());
        }
        driving.keys().on(false, now);
        driving.keys().on(true, now + 1);
        now += 4;
        // AUTO still keeps the pad that drove: the keys need a new connection or the pad back and gone
        assertNotEquals(RoverDriving.Use.KEYS, driving.using());
    }

    @Test
    void aRadioThereKeepsTheKeysOff() {
        pads.there = false;
        driving.keys().on(true, now);
        now += 4;
        assertNull(driving.poll(RoverDrivingTest.RADIO_STATE, RoverDrivingTest.RADIO), "the radio's, as before");
        assertEquals(RoverDriving.Use.RADIO, driving.using());
        assertTrue(driving.radioPresent());
        assertTrue(driving.keysBlocked());
        driving.keys().press(VK_W, now);
        assertFalse(driving.keys().anyDown() && driving.using() == RoverDriving.Use.KEYS);
        // the radio unplugged: no hand-over to the keys by itself
        now += 4;
        driving.poll(null, null);
        for (int i = 0; i < 800; i++) {
            now += 4;
            driving.poll(null, null);
        }
        assertEquals(RoverDriving.Use.RADIO, driving.using());
        // switched on again by the pilot, nothing plugged in: the keys
        driving.keys().on(false, now);
        driving.keys().on(true, now + 1);
        now += 4;
        RoverDriving.Out o = driving.poll(null, null);
        assertEquals(RoverDriving.Use.KEYS, driving.using());
        assertNotNull(o.frame());
    }

    @Test
    void keysOffCentresOnceThenNoFrames() {
        pads.there = false;
        driving.keys().on(true, now);
        now += 4;
        driving.poll(null, null);
        driving.keys().press(VK_W, now);
        now += 1000;
        assertEquals(2000, driving.poll(null, null).frame()[3]);
        driving.keys().on(false, now);
        now += 4;
        RoverDriving.Out o = driving.poll(null, null);
        assertNotNull(o);
        assertEquals(1500, o.frame()[3], "centred once");
        for (int i = 0; i < 10; i++) {
            now += 4;
            o = driving.poll(null, null);
            assertTrue(o == null || o.frame() == null, "then none: the rover's link-loss rule stops it");
        }
    }

    @Test
    void aDroneNeverHearsTheKeys() {
        port.ground = false;
        pads.there = false;
        driving.keys().on(true, now);
        driving.keys().press(VK_W, now);
        now += 1000;
        assertNull(driving.poll(null, null), "the radio's input goes on as before");
        assertTrue(port.sets.isEmpty());
        assertTrue(port.aims.isEmpty());
        assertEquals(0, port.stops);
        assertNull(driving.using());
    }
}
