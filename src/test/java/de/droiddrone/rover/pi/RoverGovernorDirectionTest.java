package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The governor judges FORWARD speed only; a brake while rolling backwards is never cut; GPS gone: the gain back over ~1 s (review 3, 5). */
class RoverGovernorDirectionTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private FcLink fc;
    private RoverSticks sticks;
    private volatile double forward = 0;
    private volatile boolean gps = true;

    @BeforeEach
    void up() throws Exception {
        rover = new FakeArduRover();
        rover.heartbeatMs = 100_000;
        rover.mode = RoverRules.MODE_MANUAL;
        rover.armed = true;
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(rover, lock).start();
        sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        sticks.limitPct(100);
        sticks.speedLimit(() -> 100, () -> Math.abs(forward), () -> gps, () -> Double.NaN, () -> forward);
        Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
        rover.heartbeat();
        Waits.waitFor(() -> fc.armed() && fc.mode() == RoverRules.MODE_MANUAL, 3000, "armed in MANUAL");
    }

    @AfterEach
    void down() {
        fc.close();
        rover.close();
    }

    private int throttle(long t, int stick) {
        short[] f = {1500, 1500, 1500, (short) stick, 1000, 1500, 1500, 1500};
        sticks.frame(f, f.length, t);
        synchronized (sticks) {
            return sticks.fields(t)[1];
        }
    }

    @Test
    void backwardsNoGovernorAndTheBrakeStays() {
        long t = FcLink.now();
        forward = -3.5; // rolling backwards fast
        for (int i = 0; i < 100; i++) assertEquals(1800, throttle(t + 20L * i, 1800), "forward throttle while rolling back: a brake");
        assertFalse(sticks.governing());
    }

    @Test
    void forwardsOverTheLimitEasedThenTheGpsGoesTheGainBackOverASecond() {
        long t = FcLink.now();
        forward = 3.5;
        int th = 2000;
        for (int i = 0; i < 50; i++) th = throttle(t + 20L * i, 2000);
        assertTrue(th < 1900, "eased: " + th);
        double g0 = sticks.governorGain();
        gps = false;
        int first = throttle(t + 1020, 2000);
        assertTrue(first < 1990, "not back in one frame: " + first);
        int last = first;
        for (int i = 2; i <= 60; i++) last = throttle(t + 1000 + 20L * i, 2000);
        assertEquals(2000, last, "all of it after about a second (gain was " + g0 + ")");
        // the stick at neutral: the gain back to 1 at once
        gps = true;
        for (int i = 0; i < 50; i++) throttle(t + 3000 + 20L * i, 2000);
        assertTrue(sticks.governorGain() < 1);
        throttle(t + 4100, 1500);
        assertEquals(1.0, sticks.governorGain(), 1e-9);
    }
}
