package de.droiddrone.pc;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4 (the coordinator, after the stand pass): the PC's arming gates for a ground vehicle judge the throttle by
 * RoverRules.throttleAtRest - inside the Pixhawk's dead zone (5 us when the PC does not know it) - not by the 50 us
 * centre band: a lightly held trigger or a radio's throttle stick resting at 1530 - 1550 still drives a rover. The
 * steering keeps the centre band. A copter's gate is as before.
 */
class ThrottleAtRestGatesTest {
    private static final int ARM = 4, THR = 3, BOTTOM = 1050;

    private static short[] frame(int steering, int throttle, int arm) {
        return new short[]{(short) steering, 1500, 1500, (short) throttle, (short) arm, 1000, 1000, 1000};
    }

    @Test
    void theSafeSticksOfAGroundVehicleNeedTheThrottleReallyAtRest() {
        assertTrue(ArduVehicle.sticksSafe(frame(1500, 1500, 1000), true, 0));
        assertTrue(ArduVehicle.sticksSafe(frame(1540, 1503, 1000), true, 0), "steering in its band, throttle inside 5 us");
        for (int t : new int[]{1530, 1540, 1550, 1470, 1460})
            assertFalse(ArduVehicle.sticksSafe(frame(1500, t, 1000), true, 0), "throttle " + t + " drives a rover");
        assertTrue(ArduVehicle.sticksSafe(frame(1500, 1000, 1000), false, BOTTOM), "a copter as before");
    }

    @Test
    void anArmTurnedOnWithTheThrottleResting1540IsHeld() {
        ArmThrottleGate g = new ArmThrottleGate(ARM);
        g.apply(frame(1500, 1540, 1000), THR, BOTTOM, true, false, false, true);
        short[] f = frame(1500, 1540, 2000); // a TX16S throttle resting a little up
        assertTrue(g.apply(f, THR, BOTTOM, true, false, false, true), "said once");
        assertEquals(ArmThrottleGate.OFF_US, f[ARM], "goes out as OFF");
        assertTrue(g.heldForSticks());
        assertTrue(RoverRules.throttleAtRest(1500, -1) && !RoverRules.throttleAtRest(1506, -1));
    }
}
