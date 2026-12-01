package de.droiddrone.pc;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): a take-over in GUIDED hands a rover back to HOLD with ArduRover's numbers - a rover in HOLD
 * (Copter's GUIDED number) is left as it is. And a ground vehicle is never sent home (no RTL yet).
 */
class GuidedHandBackRoverTest {
    @Test
    void aRoverInGuidedIsHandedBackToHold() {
        GuidedHandBack g = new GuidedHandBack(ArduVehicle.ROVER);
        assertEquals(RoverRules.MODE_HOLD, g.sendMode());
        assertEquals(GuidedHandBack.Act.SEND, g.step(true, RoverRules.MODE_GUIDED, false, 0));
        assertEquals(GuidedHandBack.Act.TAKEN, g.step(true, RoverRules.MODE_HOLD, false, 200));
    }

    @Test
    void aRoverInHoldIsLeftAsItIs() {
        GuidedHandBack g = new GuidedHandBack(ArduVehicle.ROVER);
        assertEquals(GuidedHandBack.Act.NONE, g.step(true, RoverRules.MODE_HOLD, false, 0), "HOLD is Copter's GUIDED number");
        assertEquals(GuidedHandBack.Act.NONE, g.step(true, RoverRules.MODE_HOLD, false, 6000));
        assertNull(g.why());
    }

    @Test
    void aCopterIsAsBefore() {
        GuidedHandBack g = new GuidedHandBack();
        assertEquals(ArduModes.POSHOLD, g.sendMode());
        assertEquals(GuidedHandBack.Act.SEND, g.step(true, ArduModes.GUIDED, false, 0));
        assertEquals(GuidedHandBack.Act.TAKEN, g.step(true, ArduModes.POSHOLD, false, 200));
        assertEquals(ArduModes.POSHOLD, new GuidedHandBack(null).sendMode());
    }

    @Test
    void aRoverIsNeverSentHome() throws Exception {
        ControlLink l = new RcSessionTest.NoLink().link;
        l.setRoverNamed(true);
        assertFalse(SendHome.answersArmed(l, MonoClock.ms()));
    }
}
