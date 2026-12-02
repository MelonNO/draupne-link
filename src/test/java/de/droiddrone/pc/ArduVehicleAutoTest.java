package de.droiddrone.pc;

import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 2: the self-driving controls' own gate (autoCommandAllowed) beside the mode bar's (commandAllowed, still
 * MANUAL and HOLD only) - HOLD, the four self-driving modes, START, PAUSE, CONTINUE and a place to drive to; never a
 * stick mode, never a Copter number's meaning, never to a copter. The tunnel stays as strict as before.
 */
class ArduVehicleAutoTest {
    private static final ArduVehicle R = ArduVehicle.ROVER, C = ArduVehicle.COPTER;

    @Test
    void aRoversSelfDrivingCommands() {
        for (int m = 0; m <= 255; m++) {
            boolean ok = m == RoverRules.MODE_HOLD || m == RoverRules.MODE_GUIDED || m == RoverRules.MODE_AUTO
                    || m == RoverRules.MODE_RTL || m == RoverRules.MODE_SMART_RTL;
            assertEquals(ok, R.autoCommandAllowed(FcCommand.mode(m)), "mode " + m + " (" + RoverRules.modeName(m) + ")");
        }
        assertFalse(R.autoCommandAllowed(FcCommand.mode(RoverRules.MODE_MANUAL)), "MANUAL is the mode bar's GO");
        assertFalse(R.autoCommandAllowed(FcCommand.mode(RoverRules.MODE_ACRO)));
        assertTrue(R.autoCommandAllowed(FcCommand.simple(FcCommand.MISSION_START)));
        assertTrue(R.autoCommandAllowed(FcCommand.simple(FcCommand.PAUSE)));
        assertTrue(R.autoCommandAllowed(FcCommand.simple(FcCommand.CONTINUE)));
        assertTrue(R.autoCommandAllowed(FcCommand.goLook(59.9, 10.7)));
        assertFalse(R.autoCommandAllowed(FcCommand.simple(FcCommand.BARO_CAL)), "a rover has no barometer to calibrate here");
        assertFalse(R.autoCommandAllowed(null));
        assertFalse(R.autoCommandAllowed(new byte[]{1, 2}));
    }

    @Test
    void neverForACopter() {
        for (int m = 0; m <= 30; m++) assertFalse(C.autoCommandAllowed(FcCommand.mode(m)));
        assertFalse(C.autoCommandAllowed(FcCommand.simple(FcCommand.MISSION_START)));
        assertFalse(C.autoCommandAllowed(FcCommand.goLook(59.9, 10.7)));
    }

    @Test
    void theModeBarsGateAndTheTunnelAreUnchanged() {
        assertFalse(R.commandAllowed(FcCommand.mode(RoverRules.MODE_GUIDED)));
        assertFalse(R.commandAllowed(FcCommand.simple(FcCommand.MISSION_START)));
        assertFalse(R.commandAllowed(FcCommand.goLook(59.9, 10.7)));
        assertFalse(R.modeAllowed(RoverRules.MODE_AUTO), "the tunnel's DO_SET_MODE judge");
    }
}
