package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SPEED (ACRO) through the throttle channel's real range and dead zone (review 3, 9; no hand limit since round 4): full
 * stick asks ArduRover exactly the throttle limit's share of its own range - 100 % and 40 %.
 */
class RoverAcroRangeTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private FcLink fc;

    @AfterEach
    void down() {
        if (fc != null) fc.close();
        if (rover != null) rover.close();
    }

    /** ArduPilot's throttle input from a pwm: (pwm - trim - dz) / (max - trim - dz) forwards, the same towards min. */
    static double input(int pwm, int min, int max, int trim, int dz) {
        if (pwm > trim + dz) return (pwm - trim - dz) / (double) (max - trim - dz);
        if (pwm < trim - dz) return (pwm - trim + dz) / (double) (trim - dz - min);
        return 0;
    }

    /** Full stick (forwards, or backwards) in SPEED at this throttle limit: the pwm the Pi writes once the range is read. */
    static int fullStick(RoverSticks sticks, long t, int stickUs) throws InterruptedException {
        int out = 1500;
        for (int i = 0; i < 80 && out == 1500; i++) { // until the range is read (RC2_MIN / MAX / TRIM / DZ)
            short[] f = {1500, 1500, 1500, (short) stickUs, 1000, 1500, 1500, 1500};
            sticks.frame(f, f.length, t + 20L * i);
            Thread.sleep(25);
            synchronized (sticks) {
                out = sticks.fields(t + 20L * i)[1];
            }
        }
        return out;
    }

    static FakeArduRover acroRover() {
        FakeArduRover r = new FakeArduRover();
        r.heartbeatMs = 100_000;
        r.mode = RoverRules.MODE_ACRO;
        r.armed = true;
        r.params.put("RC2_MIN", 1101f);
        r.params.put("RC2_MAX", 1901f);
        r.params.put("RC2_TRIM", 1500f);
        r.params.put("RC2_DZ", 30f);
        return r;
    }

    @Test
    void fullStickAsksTheThrottleLimitsShareOfTheRealRange() throws Exception {
        for (int limit : new int[]{100, 40}) {
            rover = acroRover();
            RoverLock lock = new RoverLock(state);
            lock.set(false);
            fc = new FcLink(rover, lock).start();
            RoverSticks sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
            sticks.limitPct(limit);
            Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
            rover.heartbeat();
            Waits.waitFor(() -> fc.armed() && fc.mode() == RoverRules.MODE_ACRO, 3000, "armed in SPEED");
            long t = FcLink.now();
            sticks.manualGranted(t);
            int fwd = fullStick(sticks, t, 2000);
            assertEquals(limit / 100.0, input(fwd, 1101, 1901, 1500, 30), 0.005, "limit " + limit + " %: full stick " + fwd + " us");
            int back = fullStick(sticks, t + 2000, 1000);
            assertEquals(-limit / 100.0, input(back, 1101, 1901, 1500, 30), 0.005, "limit " + limit + " %: full reverse " + back + " us");
            fc.close();
            rover.close();
        }
        fc = null;
        rover = null;
    }
}
