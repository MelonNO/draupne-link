package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.awt.event.KeyEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The keyboard's real state (Windows' GetAsyncKeyState) asked each poll for the keys held: a lost release is caught
 * at once, W held while A is tapped drives on; a query that fails falls back to the repeat rule. Fed by hand here.
 */
class KeyRealStateTest {
    long now = 2_000_000;
    final KeyDrive keys = new KeyDrive();
    /** What the operating system says is down. */
    final Set<Integer> physical = new HashSet<>();
    final List<String> log = new CopyOnWriteArrayList<>();
    boolean fail;
    final KeyState real = code -> {
        if (fail) throw new IllegalStateException("gone");
        return physical.contains(code);
    };

    void run(long ms) { // the window's timer stamps; no key events (no repeats)
        for (long end = now + ms; now < end; now += 33) keys.alive(now);
        keys.alive(now);
    }

    void press(int k) {
        physical.add(k);
        keys.press(k, now);
    }

    void release(int k) {
        physical.remove(k);
        keys.release(k);
    }

    @Test
    void wHeldWhileATappedDrivesOn() {
        keys.on(true, now);
        keys.realState(real, log::add);
        press(VK_W);
        run(1000);
        press(VK_A);
        run(300);
        release(VK_A); // Windows stops repeating; W is still held
        run(5000);
        PadReading r = keys.reading(now);
        assertEquals(2000, r.throttleUs(), "W drives on: the real state says it is down");
        assertEquals(1500, r.steeringUs());
        assertTrue(log.isEmpty());
    }

    @Test
    void aReleaseJavaNeverSawIsCaughtWithinOnePoll() {
        keys.on(true, now);
        keys.realState(real, log::add);
        press(VK_W);
        run(1000);
        assertEquals(2000, keys.reading(now).throttleUs());
        physical.remove(VK_W); // let go - the event lost
        now += 4;
        assertEquals(1500, keys.reading(now).throttleUs(), "the next poll");
        assertFalse(keys.anyDown());
        physical.add(VK_W); // held again without a press event: never set down from the query
        now += 4;
        assertEquals(1500, keys.reading(now).throttleUs());
    }

    @Test
    void aQueryThatThrowsFallsBackToTheRepeatRule() {
        keys.on(true, now);
        keys.realState(real, log::add);
        press(VK_W);
        run(1000);
        fail = true;
        assertEquals(2000, keys.reading(now).throttleUs(), "held as it was");
        assertFalse(keys.realStateUsed());
        assertEquals(1, log.size(), "said once: " + log);
        run(KeyDrive.NO_REPEAT_MS + 100); // no repeats: the fall-back lets go
        assertEquals(1500, keys.reading(now).throttleUs());
        assertEquals(KeyDrive.NO_REPEAT, keys.doubt());
        assertEquals(1, log.size());
    }

    @Test
    void theStalledWindowRuleStays() {
        keys.on(true, now);
        keys.realState(real, log::add);
        press(VK_W);
        run(500);
        now += KeyDrive.ALIVE_MS + 1; // frozen window: the real state still says down
        assertEquals(1500, keys.reading(now).throttleUs(), "a frozen window lets go whatever the keyboard says");
        assertEquals(KeyDrive.STALLED, keys.doubt());
    }

    @Test
    void windowsCodes() {
        assertEquals(0x0D, KeyState.Win.vk(VK_ENTER));
        for (int k : new int[]{VK_W, VK_S, VK_A, VK_D, VK_LEFT, VK_RIGHT, VK_UP, VK_DOWN, VK_SPACE, VK_PAGE_UP, VK_PAGE_DOWN, VK_HOME})
            assertEquals(k, KeyState.Win.vk(k), "the same number in Windows");
    }

    /** The real query on this PC (Windows only): its cost per poll, never blocking. Nothing is pressed. */
    @Test
    void theRealQueryCostsMicroseconds() {
        KeyState k = KeyState.system(log::add);
        org.junit.jupiter.api.Assumptions.assumeTrue(k != null, "no native key state here: " + log);
        int[] codes = KeyDrive.KEYS;
        for (int i = 0; i < 2000; i++) for (int c : codes) k.down(c); // warm up
        int polls = 20_000;
        long worst = 0, t0 = System.nanoTime();
        for (int i = 0; i < polls; i++) {
            long a = System.nanoTime();
            for (int j = 0; j < 4; j++) k.down(codes[j]); // a poll with four keys held (W, S, A, D)
            worst = Math.max(worst, System.nanoTime() - a);
        }
        double meanUs = (System.nanoTime() - t0) / 1000.0 / polls;
        System.out.printf(java.util.Locale.ROOT, "KEYSTATE: four keys per poll: mean %.2f us, worst %.1f us over %d polls%n",
                meanUs, worst / 1000.0, polls);
        assertTrue(meanUs < 50, "mean " + meanUs + " us");
    }
}
