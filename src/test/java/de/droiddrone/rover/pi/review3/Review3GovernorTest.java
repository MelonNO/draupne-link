package de.droiddrone.rover.pi.review3;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.FcLink;
import de.droiddrone.rover.pi.RoverLinkLoss;
import de.droiddrone.rover.pi.RoverLock;
import de.droiddrone.rover.pi.RoverSticks;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Review 3: the MANUAL hand-limit governor judges the GPS ground speed, which is a magnitude (VFR_HUD groundspeed,
 * GPS_RAW_INT vel): rolling BACKWARDS above the hand limit winds its gain down, and the gain only ever cuts throttle
 * above 1500 - which, while the rover rolls backwards, is the pilot's BRAKE (or drive up the slope). FAILS on rover-int
 * 132c2488: it proves the finding.
 */
class Review3GovernorTest {
    @TempDir
    Path state;
    private MiniPixhawk mini;
    private FcLink fc;
    private RoverSticks sticks;
    private volatile double speed = 0;

    @BeforeEach
    void up() throws Exception {
        mini = new MiniPixhawk();
        mini.mode = RoverRules.MODE_MANUAL;
        mini.armed = true;
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(mini, lock).start();
        sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        sticks.limitPct(100);
        sticks.speedLimit(() -> 100 /* 10 km/h = 2.78 m/s */, () -> speed, () -> true, () -> Double.NaN);
        Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
        Waits.waitFor(() -> fc.armed() && fc.mode() == RoverRules.MODE_MANUAL, 3000, "armed in MANUAL");
    }

    @AfterEach
    void down() {
        fc.close();
        mini.close();
    }

    /** A pilot frame at t; the throttle channel (RC2) the Pi wrote for it. */
    private int throttle(long t, int stickThrottle) {
        short[] f = {1500, 1500, 1500, (short) stickThrottle, 1000, 1500, 1500, 1500};
        sticks.frame(f, f.length, t);
        return sticks.lastSent()[1];
    }

    @Test
    void rollingBackwardsFastThePilotsForwardBrakeIsCutToNeutral() {
        long t = PiRig.now();
        // reversing (or rolling back down a slope) at 3.5 m/s, above the 2.78 m/s hand limit, the stick in reverse
        speed = 3.5;
        for (int i = 0; i < 75; i++) assertEquals(1200, throttle(t + 20L * i, 1200), "reverse is the pilot's");
        // the pilot pulls forward to brake: the rover is still rolling backwards at 3.5 m/s
        int brake = throttle(t + 20L * 76, 1800);
        assertTrue(brake >= 1750, "forward throttle while rolling backwards is braking - the governor cut it to " + brake
                + " us (gain " + sticks.governorGain() + "): the rover coasts on backwards");
    }
}
