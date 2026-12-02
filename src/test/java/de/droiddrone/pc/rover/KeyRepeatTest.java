package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static java.awt.event.KeyEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Review R4-9: a lost key release while the window's thread runs - a held key must be refreshed by Windows' auto-repeat
 * (only the key pressed last repeats) or every key is let go after NO_REPEAT_MS.
 */
class KeyRepeatTest {
    long now = 1_000_000;
    final KeyDrive keys = new KeyDrive();

    /** The window runs (its timer stamps) for ms, with Windows repeating this key (or none: 0) as it does. */
    void run(long ms, int repeating, long pressedAt) {
        for (long end = now + ms; now < end; now += 33) {
            keys.alive(now);
            if (repeating != 0 && now - pressedAt >= 500) keys.press(repeating, now); // after the repeat delay
        }
        keys.alive(now);
    }

    @Test
    void heldAndRepeatingItDrivesOn() {
        keys.on(true, now);
        long at = now;
        keys.press(VK_W, now);
        run(10_000, VK_W, at);
        assertEquals(2000, keys.reading(now).throttleUs());
    }

    @Test
    void aLostReleaseLetsGoAfterTheMargin() {
        keys.on(true, now);
        keys.press(VK_W, now);
        long at = now;
        run(800, VK_W, at); // held, repeating
        // the release is lost: no more events at all, the window runs on
        long lastEvent = now - (now - at - 500) % 33; // about now
        run(KeyDrive.NO_REPEAT_MS - 100, 0, 0);
        assertEquals(2000, keys.reading(now).throttleUs(), "within the margin");
        run(300, 0, 0);
        PadReading r = keys.reading(now);
        assertEquals(1500, r.throttleUs(), "no repeat: let go");
        assertEquals(KeyDrive.NO_REPEAT, keys.doubt());
        assertTrue(now - lastEvent > KeyDrive.NO_REPEAT_MS);
    }

    @Test
    void theKeyHeldUnderAnotherThatWasLetGoIsLetGoToo() {
        keys.on(true, now);
        keys.press(VK_W, now);
        long w = now;
        run(1000, VK_W, w);
        keys.press(VK_A, now); // A pressed: now A repeats, W does not
        long a = now;
        run(1000, VK_A, a);
        assertEquals(2000, keys.reading(now).throttleUs(), "A's repeats keep W");
        keys.release(VK_A); // Windows does not start W repeating again
        run(KeyDrive.NO_REPEAT_MS + 100, 0, 0);
        assertEquals(1500, keys.reading(now).throttleUs(), "W let go: pressed again, it drives");
        keys.press(VK_W, now);
        long w2 = now;
        run(2000, VK_W, w2);
        assertEquals(2000, keys.reading(now).throttleUs());
    }

    @Test
    void notWatchedNothingJudged() {
        KeyDrive k = new KeyDrive();
        k.on(true, 0);
        k.press(VK_W, 0);
        assertEquals(2000, k.reading(10_000).throttleUs(), "no window timer (tests, a bench): as before");
    }
}
