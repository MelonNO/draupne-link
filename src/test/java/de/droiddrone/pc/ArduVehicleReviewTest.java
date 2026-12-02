package de.droiddrone.pc;

import com.MAVLink.common.msg_command_int;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_param_ext_set;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_set_mode;
import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work, the review round A7 (2026-12-02): the PC's rover filter mirrors the Pi's whitelist. Modes by command:
 * MANUAL and HOLD only. The tunnel: read-type commands (SET_MESSAGE_INTERVAL, REQUEST_MESSAGE, REQUEST_PROTOCOL_VERSION,
 * REQUEST_AUTOPILOT_CAPABILITIES, GET_HOME_POSITION) and DO_SET_MODE to MANUAL / HOLD with a whole-number mode; a
 * parameter written only while DISARMED and never one of the link's, the sticks', the modes' or the failsafes'.
 */
class ArduVehicleReviewTest {
    private static final ArduVehicle R = ArduVehicle.ROVER;

    private static byte[] cmd(int command, float p2) {
        return new msg_command_long(0, p2, 0, 0, 0, 0, 0, command, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket();
    }

    private static byte[] paramSet(String name, boolean v2) {
        msg_param_set p = new msg_param_set();
        p.setParam_Id(name);
        p.param_value = 1;
        p.target_system = 1;
        p.target_component = 1;
        p.param_type = 9;
        p.isMavlink2 = v2;
        return p.pack().encodePacket();
    }

    @Test
    void modesByCommandAreManualAndHoldOnly() {
        for (int m = 0; m <= 255; m++) {
            assertEquals(m == RoverRules.MODE_MANUAL || m == RoverRules.MODE_HOLD, R.commandAllowed(FcCommand.mode(m)), "mode " + m);
        }
    }

    @Test
    void theTunnelPassesReadCommandsAndManualOrHoldOnly() {
        for (int c : new int[]{511, 512, 519, 520, 410}) assertNull(R.tunnelRefusal(cmd(c, 0), false), "read command " + c);
        for (int c : new int[]{218, 207, 181, 182, 187, 194, 180, 183, 400, 192, 22, 1234}) {
            assertNotNull(R.tunnelRefusal(cmd(c, 0), true), "MAV_CMD " + c);
        }
        assertNull(R.tunnelRefusal(cmd(176, RoverRules.MODE_HOLD), false));
        assertNull(R.tunnelRefusal(cmd(176, RoverRules.MODE_MANUAL), false));
        for (int m : new int[]{RoverRules.MODE_LOITER, RoverRules.MODE_ACRO, RoverRules.MODE_STEERING, RoverRules.MODE_RTL, 6}) {
            assertNotNull(R.tunnelRefusal(cmd(176, m), true), "DO_SET_MODE " + m);
        }
        assertNotNull(R.tunnelRefusal(cmd(176, 4.4f), true), "a mode that is no whole number");
        msg_command_int ci = new msg_command_int();
        ci.command = 218; // DO_AUX_FUNCTION
        ci.isMavlink2 = true;
        assertNotNull(R.tunnelRefusal(ci.pack().encodePacket(), true));
        msg_set_mode sm = new msg_set_mode();
        sm.custom_mode = RoverRules.MODE_LOITER;
        sm.isMavlink2 = true;
        assertNotNull(R.tunnelRefusal(sm.pack().encodePacket(), true), "SET_MODE LOITER");
        sm.custom_mode = RoverRules.MODE_HOLD;
        assertNull(R.tunnelRefusal(sm.pack().encodePacket(), false), "SET_MODE HOLD");
    }

    @Test
    void parametersOnlyDisarmedAndNeverTheProtectedOnes() {
        for (boolean v2 : new boolean[]{true, false}) {
            assertNotNull(R.tunnelRefusal(paramSet("CRUISE_SPEED", v2), false), "not known disarmed");
            assertNull(R.tunnelRefusal(paramSet("CRUISE_SPEED", v2), true), "disarmed: an ordinary one goes");
            for (String p : new String[]{"RCMAP_THROTTLE", "RC3_TRIM", "RC12_OPTION", "MODE_CH", "MODE1", "MODE6", "INITIAL_MODE",
                    "FS_ACTION", "FS_TIMEOUT", "RC_FS_TIMEOUT", "RC_OVERRIDE_TIME", "RC_OPTIONS", "ARMING_CHECK", "ARMING_RUDDER",
                    "MAV_GCS_SYSID", "MAV_GCS_SYSID_HI", "MAV_SYSID", "SERVO1_FUNCTION", "SERVO13_FUNCTION", "BATT_FS_LOW_ACT",
                    "BRD_SAFETY_DEFLT", "SCR_ENABLE", "FENCE_ENABLE"}) {
                assertNotNull(R.tunnelRefusal(paramSet(p, v2), true), p + " is never written through the tunnel");
            }
        }
        assertNull(R.tunnelRefusal(paramSet("SERVO1_TRIM", true), true), "a servo's trim is not its function");
        msg_param_ext_set ext = new msg_param_ext_set();
        ext.setParam_Id("RCMAP_ROLL");
        ext.isMavlink2 = true;
        assertNotNull(R.tunnelRefusal(ext.pack().encodePacket(), true));
        ext.setParam_Id("CRUISE_SPEED");
        assertNull(R.tunnelRefusal(ext.pack().encodePacket(), true));
        assertNotNull(R.tunnelRefusal(ext.pack().encodePacket(), false));
        assertNotNull(R.tunnelRefusal(cmd(180, 0), true), "DO_SET_PARAMETER names no parameter: never");
    }

    @Test
    void aCopterIsAsBefore() {
        ArduVehicle c = ArduVehicle.COPTER;
        assertNull(c.tunnelRefusal(cmd(218, 0), false));
        assertNull(c.tunnelRefusal(paramSet("RCMAP_THROTTLE", true), false));
        assertTrue(c.commandAllowed(FcCommand.mode(ArduModes.LOITER)));
    }
}
