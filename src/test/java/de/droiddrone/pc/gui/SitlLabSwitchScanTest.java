package de.droiddrone.pc.gui;

import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 3 Dec, the bench's freeze dumps: the window asks "does the lab run?" on its own thread every 160 ms (round 4: the
 * DEVELOPER button shows while it does), and the answer read every process's command there - 40 to 50 ms each time on
 * an idle PC, over 500 ms under load: a third of the window's thread, for drones and rovers alike. The reading belongs
 * on a thread of its own; the window gets the last answer.
 */
class SitlLabSwitchScanTest {
    @Test
    void theProcessesAreNeverReadOnTheAskingThread() throws Exception {
        Set<Thread> ranOn = ConcurrentHashMap.newKeySet();
        AtomicInteger scans = new AtomicInteger();
        AtomicBoolean sitl = new AtomicBoolean();
        SitlLabSwitch lab = new SitlLabSwitch(line -> { }, () -> {
            ranOn.add(Thread.currentThread());
            scans.incrementAndGet();
            return sitl.get();
        });
        for (int i = 0; i < 50; i++) assertFalse(lab.running(), "no lab: not running");
        assertFalse(ranOn.contains(Thread.currentThread()), "the asking thread read every process");
        Waits.waitFor(() -> scans.get() >= 1, 5000, "the first reading on its own thread");
        assertTrue(scans.get() <= 2, "50 questions at once are one reading, not 50: " + scans.get());
        sitl.set(true); // a lab's SITL drone starts: the answer follows within the reading's interval
        Waits.waitFor(lab::running, SitlLabSwitch.SCAN_EVERY_MS + 5000, "the lab seen at the next reading");
        assertFalse(ranOn.contains(Thread.currentThread()), "the asking thread read every process");
    }

    @Test
    void aReadingThatFailsKeepsTheLastAnswerAndIsTriedAgain() throws Exception {
        AtomicInteger scans = new AtomicInteger();
        SitlLabSwitch lab = new SitlLabSwitch(line -> { }, () -> {
            if (scans.incrementAndGet() == 1) throw new IllegalStateException("no process list");
            return true;
        });
        assertFalse(lab.running());
        Waits.waitFor(lab::running, SitlLabSwitch.SCAN_EVERY_MS + 5000, "tried again after the failed reading");
    }
}
