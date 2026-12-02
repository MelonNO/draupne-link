package de.droiddrone.pc.rover.setup;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * No setup step asks a disarmed rover for a self-driving mode: measured on ArduRover 4.7.3, RTL asked while disarmed
 * raises an internal error and the Pixhawk refuses to arm until it restarts. HOLD and MANUAL are fine either way.
 */
class RoverSetupModesTest {
    @Test
    void neverASelfDrivingModeOfADisarmedRover() {
        for (int m : new int[]{RoverRules.MODE_GUIDED, RoverRules.MODE_AUTO, RoverRules.MODE_RTL, RoverRules.MODE_SMART_RTL}) {
            assertFalse(RoverSetupSteps.mayAsk(m, false), RoverRules.modeName(m) + " disarmed");
            assertTrue(RoverSetupSteps.mayAsk(m, true), RoverRules.modeName(m) + " armed");
        }
        assertTrue(RoverSetupSteps.mayAsk(RoverRules.MODE_HOLD, false));
        assertTrue(RoverSetupSteps.mayAsk(RoverRules.MODE_MANUAL, false));
    }
}
