package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static java.awt.event.KeyEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The keys while the window is frozen: a key's release comes on the window's thread and the frames go from another, so
 * a frozen window must never leave the rover driving on the last key held. The keys count only while the window's
 * thread has proved itself alive within {@link KeyDrive#ALIVE_MS}; staler, every key is let go.
 */
class KeyDriveStallTest {
    long now = 500_000;
    final KeyDrive keys = new KeyDrive();

    /** The window's timer, as it stamps while its thread runs. */
    void windowRunsFor(long ms) {
        for (long end = now + ms; now < end; now += 50) keys.alive(now);
        keys.alive(now);
    }

    @Test
    void aFrozenWindowLetsEveryKeyGo() {
        keys.on(true, now);
        keys.press(VK_W, now);
        keys.press(VK_D, now);
        windowRunsFor(1000);
        PadReading r = keys.reading(now);
        assertEquals(2000, r.throttleUs(), "W held, the window alive: full");
        assertEquals(2000, r.steeringUs());
        // the window's thread stalls (no stamp, no release can come): 0.8 s as seen on this PC
        now += KeyDrive.ALIVE_MS;
        assertEquals(2000, keys.reading(now).throttleUs(), "within the margin: as held");
        now += 1;
        r = keys.reading(now);
        assertEquals(1500, r.throttleUs(), "stalled: neutral");
        assertEquals(1500, r.steeringUs());
        assertTrue(r.triggersReleased());
        assertFalse(keys.anyDown());
        assertEquals(KeyDrive.STALLED, keys.doubt());
        now += 600;
        assertEquals(1500, keys.reading(now).throttleUs());
    }

    @Test
    void afterTheStallAKeyStillHeldCountsOnlyOncePressedAgain() {
        keys.on(true, now);
        keys.press(VK_W, now);
        windowRunsFor(500);
        now += 800; // frozen
        assertEquals(1500, keys.reading(now).throttleUs());
        // the window wakes: its queued events come - Windows' repeats of the held W
        keys.alive(now);
        keys.press(VK_W, now);
        keys.press(VK_W, now + 30);
        windowRunsFor(1000);
        assertEquals(1500, keys.reading(now).throttleUs(), "a repeat from before the stall is no fresh press");
        keys.release(VK_W);
        keys.press(VK_W, now);
        windowRunsFor(1000);
        assertEquals(2000, keys.reading(now).throttleUs(), "let go and pressed again: it drives");
    }

    @Test
    void aStallReleasedDuringItEndsReleased() {
        keys.on(true, now);
        keys.press(VK_S, now);
        windowRunsFor(500);
        now += 800;
        keys.reading(now);
        keys.alive(now); // the queued events: repeats, then the release
        keys.press(VK_S, now);
        keys.release(VK_S);
        windowRunsFor(200);
        assertEquals(1500, keys.reading(now).throttleUs());
        keys.press(VK_S, now);
        windowRunsFor(1000);
        assertEquals(1000, keys.reading(now).throttleUs(), "the next press drives");
    }

    @Test
    void aNormalPressHasNoAddedDelay() {
        keys.on(true, now);
        windowRunsFor(100);
        now += 200; // the timer's last stamp 200 ms ago
        keys.press(VK_W, now); // the press itself is the window's thread alive
        now += KeyDrive.THROTTLE_RAMP_MS;
        // no stamp since the press: still counts, the press is newer than ALIVE_MS ago? (ramp 800 > 250) - stamps go on
        keys.alive(now - 10);
        assertEquals(2000, keys.reading(now).throttleUs());
        // and at the very press: counted at once (the ramp starts there, nothing waits for a timer)
        KeyDrive k = new KeyDrive();
        k.on(true, 0);
        k.press(VK_D, 1000);
        assertEquals(1500 + Math.round(500 * 100 / (float) KeyDrive.STEER_RAMP_MS), k.reading(1100).steeringUs());
    }

    @Test
    void keysOnWithoutAStampAreAlive() {
        keys.on(true, now); // switched on on the window's thread: alive now
        keys.press(VK_W, now + 10);
        assertEquals(1500 + Math.round(500 * 100 / (float) KeyDrive.THROTTLE_RAMP_MS), keys.reading(now + 110).throttleUs());
    }

    @Test
    void throughTheDrivingTheFrameGoesNeutralWhenTheWindowFreezes() {
        RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
        pads.there = false;
        DriveInputTest.FakePort port = new DriveInputTest.FakePort();
        RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 5),
                new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
        d.keys().on(true, now);
        d.keys().alive(now);
        now += 4;
        d.poll(null, null);
        d.keys().press(VK_W, now);
        short[] f = null;
        for (int i = 0; i < 250; i++) { // a second, the window stamping every 50 ms
            now += 4;
            if (i % 12 == 0) d.keys().alive(now);
            f = d.poll(null, null).frame();
        }
        assertEquals(2000, f[3]);
        long frozenAt = now;
        while (now - frozenAt <= KeyDrive.ALIVE_MS + 8) { // frozen: no stamp, no release
            now += 4;
            f = d.poll(null, null).frame();
        }
        assertEquals(1500, f[3], "neutral within ALIVE_MS (+ one poll) of the freeze");
        assertEquals(KeyDrive.STALLED, d.keys().doubt());
    }
}
