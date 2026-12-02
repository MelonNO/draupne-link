package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SPEED (ACRO) through the throttle channel's real range and dead zone: full stick asks exactly the hand limit's share (review 3, 9). */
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

    @Test
    void fullStickAsksTheShareThroughTheRealRange() throws Exception {
        for (int hand : new int[]{50, 250}) {
            rover = new FakeArduRover();
            rover.heartbeatMs = 100_000;
            rover.mode = RoverRules.MODE_ACRO;
            rover.armed = true;
            rover.params.put("RC2_MIN", 1101f);
            rover.params.put("RC2_MAX", 1901f);
            rover.params.put("RC2_TRIM", 1500f);
            rover.params.put("RC2_DZ", 30f);
            RoverLock lock = new RoverLock(state);
            lock.set(false);
            fc = new FcLink(rover, lock).start();
            RoverSticks sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
            sticks.limitPct(100);
            double top = 25 / 3.6 * 1.2; // ArduRover's top speed a little above 25 km/h
            sticks.speedLimit(() -> hand, () -> 0, () -> true, () -> top);
            Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
            rover.heartbeat();
            Waits.waitFor(() -> fc.armed() && fc.mode() == RoverRules.MODE_ACRO, 3000, "armed in SPEED");
            long t = FcLink.now();
            sticks.manualGranted(t);
            int out = 0;
            for (int i = 0; i < 40; i++) { // until the range is read
                short[] f = {1500, 1500, 1500, (short) 2000, 1000, 1500, 1500, 1500};
                sticks.frame(f, f.length, t + 20L * i);
                Thread.sleep(25);
                synchronized (sticks) {
                    out = sticks.fields(t + 20L * i)[1];
                }
                if (out != 1500) break;
            }
            double asked = input(out, 1101, 1901, 1500, 30) * top;
            double want = hand / 36.0 * RoverDrive.CRUISE_SHARE;
            assertEquals(want, asked, 0.03 * top, "hand limit " + hand / 10.0 + " km/h: full stick " + out + " us asks " + asked + " m/s");
            fc.close();
            rover.close();
        }
        fc = null;
        rover = null;
    }
}
