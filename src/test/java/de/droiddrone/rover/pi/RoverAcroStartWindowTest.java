package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SPEED's start-up window: until the throttle channel's whole range is read - RC2_MIN, MAX, TRIM AND its dead zone RC2_DZ
 * - no throttle in SPEED, never a share computed on a guessed dead zone of 0 (it asked 5 % less: RoverAcroRangeTest's
 * one failure under load).
 */
class RoverAcroStartWindowTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private FcLink fc;

    @AfterEach
    void down() {
        if (fc != null) fc.close();
        if (rover != null) rover.close();
    }

    @Test
    void noThrottleInSpeedUntilTheDeadZoneIsReadToo() throws Exception {
        rover = new FakeArduRover();
        rover.heartbeatMs = 100_000;
        rover.mode = RoverRules.MODE_ACRO;
        rover.armed = true;
        rover.params.put("RC2_MIN", 1101f);
        rover.params.put("RC2_MAX", 1901f);
        rover.params.put("RC2_TRIM", 1500f); // RC2_DZ not answered yet
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(rover, lock).start();
        RoverSticks sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        sticks.limitPct(100);
        sticks.speedLimit(() -> 250, () -> 0, () -> true, () -> 25 / 3.6 * 1.2);
        Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
        rover.heartbeat();
        Waits.waitFor(() -> fc.armed() && fc.mode() == RoverRules.MODE_ACRO, 3000, "armed in SPEED");
        long t = FcLink.now();
        sticks.manualGranted(t);
        short[] f = {1500, 1500, 1500, (short) 2000, 1000, 1500, 1500, 1500};
        for (int i = 0; i < 30; i++) {
            sticks.frame(f, f.length, t + 20L * i);
            Thread.sleep(25);
            synchronized (sticks) {
                assertEquals(1500, sticks.fields(t + 20L * i)[1], "RC2_DZ not read: no throttle in SPEED");
            }
        }
        rover.params.put("RC2_DZ", 30f); // now it answers (FcLink asks again every second)
        int out = 1500;
        for (int i = 30; i < 150 && out == 1500; i++) {
            sticks.frame(f, f.length, t + 20L * i);
            Thread.sleep(25);
            synchronized (sticks) {
                out = sticks.fields(t + 20L * i)[1];
            }
        }
        double asked = RoverAcroRangeTest.input(out, 1101, 1901, 1500, 30) * 25 / 3.6 * 1.2;
        // within a percent of the stick (acroPct is whole percent, floored: never more)
        assertEquals(25 / 3.6 * RoverDrive.CRUISE_SHARE, asked, 0.01 * 25 / 3.6 * 1.2, "the share through the real dead zone: " + out + " us");
        assertTrue(asked <= 25 / 3.6 * RoverDrive.CRUISE_SHARE + 1e-6, "never above the share");
    }
}
