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
 * - no throttle in SPEED, never a share computed on a guessed dead zone of 0.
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
        rover = RoverAcroRangeTest.acroRover();
        rover.params.remove("RC2_DZ"); // not answered yet
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(rover, lock).start();
        RoverSticks sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        sticks.limitPct(100);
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
        int out = RoverAcroRangeTest.fullStick(sticks, t + 1000, 2000);
        assertEquals(1.0, RoverAcroRangeTest.input(out, 1101, 1901, 1500, 30), 0.005, "the whole range through the real dead zone: " + out + " us");
    }
}
