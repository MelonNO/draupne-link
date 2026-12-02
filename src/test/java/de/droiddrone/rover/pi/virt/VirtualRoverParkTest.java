package de.droiddrone.rover.pi.virt;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.pi.PiPart;
import de.droiddrone.rover.pi.park.ParkPart;
import de.droiddrone.testing.Waits;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A virtual rover's parked parts, joined once by RoverPi: DEEP SLEEP runs nothing on this PC; SWEEP turns its camera. */
class VirtualRoverParkTest {
    private VirtualRover rover;

    @AfterEach
    void down() {
        if (rover != null) rover.close();
    }

    private void up() throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.unlocked = true;
        o.camera = true;
        o.cameraWidth = 160;
        o.cameraHeight = 90;
        rover = VirtualRover.start(o);
        Waits.waitFor(() -> rover.pi().fcLink().disarmedKnown(), 8000, "the Pixhawk known DISARMED");
    }

    private ParkPart park() {
        ParkPart found = null;
        int n = 0;
        for (PiPart p : rover.pi().parts()) {
            if (p instanceof ParkPart k) {
                found = k;
                n++;
            }
        }
        assertEquals(1, n, "N's park part joined once (by RoverPi, not by the virtual camera too)");
        return found;
    }

    @Test
    void deepSleepRunsNothingAndLeavesTheVirtualRoverAwake() throws Exception {
        up();
        ParkPart p = park();
        assertTrue(p.deepSleep().request(1), "taken: known DISARMED");
        Waits.waitFor(() -> !p.deepSleep().sleeping(), 10_000, "after the countdown: no halt run, awake again");
        assertTrue(rover.pi().fcLink().alive(), "the Pi program runs on");
        assertTrue(rover.pi().link().localPort() > 0);
    }

    @Test
    void sweepsLookTurnsTheVirtualCamera() throws Exception {
        up();
        park();
        // the Pi's own look-forward at the Pixhawk's link-up comes first (it would undo an earlier look)
        Waits.waitFor(() -> rover.pi().gimbal().hasGimbal() && rover.pi().gimbal().fcLinkUps() >= 1, 8000, "the gimbal read, its link-up look sent");
        Thread.sleep(300);
        long end = System.currentTimeMillis() + 5000;
        boolean asked = false;
        while (!asked && System.currentTimeMillis() < end) { // the mount's limits read first
            asked = rover.pi().gimbal().lookAt(40, -10);
            if (!asked) Thread.sleep(100);
        }
        assertTrue(asked, "lookAt taken");
        Waits.waitFor(() -> Math.abs(rover.fc().snapshot().gimbalYawDeg() - 40) < 1 && Math.abs(rover.fc().snapshot().gimbalPitchDeg() + 10) < 1,
                5000, "the made-up gimbal at 40 / -10");
        Waits.waitFor(() -> Math.abs(rover.pi().gimbal().getYawCd() - 4000) < 150, 3000, "and the Pi reads it back");
    }
}
