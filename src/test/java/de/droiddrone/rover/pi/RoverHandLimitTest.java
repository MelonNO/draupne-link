package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The hand speed limit, frame by frame on a made-up clock: in MANUAL the governor eases the forward throttle off above
 * the limit by GPS speed - smoothly, never below neutral, never more than the pilot asks, never on reverse, nothing
 * without GPS; in SPEED (ACRO) the stick's travel asks at most the limit's share of ArduRover's top speed.
 */
class RoverHandLimitTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private FcLink fc;
    private RoverSticks sticks;
    private volatile double speed = 0;
    private volatile boolean gps = true;
    private volatile int hand = 100; // 10 km/h = 2.78 m/s
    private volatile double top = 16.7; // CRUISE_SPEED 5 / CRUISE_THROTTLE 30 (SITL's)

    @BeforeEach
    void up() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("RC2_MIN", 1000f); // the throttle channel's range (SPEED reads it)
        rover.params.put("RC2_MAX", 2000f);
        rover.params.put("RC2_TRIM", 1500f);
        rover.params.put("RC2_DZ", 0f);
        rover.heartbeatMs = 100_000;
        rover.mode = RoverRules.MODE_MANUAL;
        rover.armed = true;
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(rover, lock).start();
        sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        sticks.speedLimit(() -> hand, () -> speed, () -> gps, () -> top, () -> speed); // forwards at the speed
        Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
        rover.heartbeat();
        Waits.waitFor(() -> fc.armed() && fc.mode() == RoverRules.MODE_MANUAL, 3000, "armed in MANUAL");
    }

    @AfterEach
    void down() {
        fc.close();
        rover.close();
    }

    private void modeIs(int mode) throws Exception {
        rover.mode = mode;
        rover.heartbeat();
        Waits.waitFor(() -> fc.mode() == mode, 3000, "mode " + mode);
    }

    /** A pilot frame at t and the throttle the Pi builds from it. */
    private int throttle(long t, int stickThrottle) {
        short[] f = {1500, 1500, 1500, (short) stickThrottle, 1000, 1500, 1500, 1500};
        sticks.frame(f, f.length, t);
        synchronized (sticks) {
            return sticks.fields(t)[1];
        }
    }

    @Test
    void manualGovernorEasesOffSmoothlyAndComesBack() {
        long t = FcLink.now();
        speed = 2.0;
        assertEquals(2000, throttle(t, 2000), "under the limit: all of it");
        assertFalse(sticks.governing());
        // over the limit: eased off a little each frame, never under neutral
        speed = 3.5;
        int last = 2000;
        for (int i = 1; i <= 50; i++) { // 1 s at 50 frames a second
            int th = throttle(t + 20L * i, 2000);
            assertTrue(th <= last, "never more than before while over: " + th + " after " + last);
            assertTrue(last - th <= 30, "smooth: a step of " + (last - th) + " us");
            assertTrue(th >= 1500, "never below neutral");
            last = th;
        }
        assertTrue(last < 1800 && last >= 1500, "eased off in 1 s (a sudden rise is judged ahead: down to neutral): " + last);
        assertTrue(sticks.governing());
        // never more than the pilot asks: a smaller stick stays smaller
        int small = throttle(t + 1100, 1600);
        assertTrue(small <= 1600 && small >= 1500, "small " + small);
        // reverse is the pilot's
        assertEquals(1000, throttle(t + 1120, 1000), "reverse untouched");
        // back under the limit less the band: the gain recovers
        speed = 2.0;
        int th = 0;
        for (int i = 1; i <= 100; i++) th = throttle(t + 1120 + 20L * i, 2000);
        assertEquals(2000, th, "all of it again after 2 s under the limit");
        assertFalse(sticks.governing());
        // within the band (2.53..2.78): held where it is
    }

    @Test
    void noGpsNoLimitOrNotManualNoGovernor() throws Exception {
        long t = FcLink.now();
        speed = 5.0;
        gps = false;
        for (int i = 0; i < 50; i++) assertEquals(2000, throttle(t + 20L * i, 2000), "no GPS: no governor");
        assertFalse(sticks.governing());
        gps = true;
        hand = 0;
        for (int i = 50; i < 100; i++) assertEquals(2000, throttle(t + 20L * i, 2000), "no hand limit");
        assertFalse(sticks.governing());
    }

    @Test
    void speedModeTheStickAsksTheLimitsShareOfTheTopSpeed() throws Exception {
        modeIs(RoverRules.MODE_ACRO);
        long t = FcLink.now() + 1000;
        sticks.manualGranted(t); // asked by the Pi with the sticks centred
        throttle(t, 1500);
        // 2.78 m/s x CRUISE_SHARE / 16.7 m/s of the travel
        int pct = (int) Math.floor(100 * 100 / 36.0 * RoverDrive.CRUISE_SHARE / 16.7);
        assertEquals(pct, sticks.acroPct());
        int first = throttle(t + 20, 2000);
        for (int i = 0; i < 40 && first == 1500; i++) { // the throttle channel's range is read first (RC2_MIN / MAX / TRIM)
            Thread.sleep(25);
            first = throttle(t + 20, 2000);
        }
        assertEquals(1500 + pct * 5, first, "full stick: the limit's share");
        assertEquals(1500 - pct * 5, throttle(t + 40, 1000), "and in reverse");
        speed = 9; // no governor in SPEED: ArduRover holds the speed
        for (int i = 0; i < 50; i++) throttle(t + 60 + 20L * i, 2000);
        assertEquals(1500 + pct * 5, throttle(t + 2000, 2000));
        assertFalse(sticks.governing());
        // the top speed not read: no throttle in SPEED (steering stays)
        top = Double.NaN;
        assertEquals(1500, throttle(t + 2020, 2000));
        // no hand limit: the whole travel
        hand = 0;
        top = 16.7;
        assertEquals(2000, throttle(t + 2040, 2000));
    }
}
