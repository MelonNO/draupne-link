package de.droiddrone.pc;

import com.MAVLink.common.msg_command_int;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_set_mode;
import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcInfo;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): modes by meaning. A copter keeps exactly the numbers the app sent before; a rover gets
 * ArduRover's, and nothing of Copter's goes to it.
 */
class ArduVehicleTest {
    private static FcInfo ardu(int mavType) {
        return new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, mavType);
    }

    @Test
    void theCopterNumbersAreTodays() {
        ArduVehicle c = ArduVehicle.COPTER;
        assertEquals(5, c.stopMode(), "LOITER");
        assertEquals(6, c.homeMode(), "RTL");
        assertEquals(21, c.smartHomeMode(), "SMART RTL");
        assertEquals(4, c.guidedMode(), "GUIDED");
        assertEquals(3, c.autoMode(), "AUTO");
        assertEquals(0, c.manualMode(), "STABILIZE");
        assertEquals(1, c.acroMode(), "ACRO");
        assertEquals(16, c.handBackMode(), "POS HOLD");
        assertEquals(9, c.landMode(), "LAND");
        assertEquals("RTL", c.modeName(6));
        assertEquals("POS HOLD", c.modeName(16));
        assertTrue(c.isReturn(ArduModes.LAND) && c.isReturn(ArduModes.RTL) && !c.isReturn(ArduModes.LOITER));
        assertFalse(c.ground());
    }

    @Test
    void theRoverNumbersAreArduRovers() {
        ArduVehicle r = ArduVehicle.ROVER;
        assertEquals(4, r.stopMode(), "HOLD");
        assertEquals(11, r.homeMode(), "RTL");
        assertEquals(12, r.smartHomeMode(), "SMART RTL");
        assertEquals(15, r.guidedMode(), "GUIDED");
        assertEquals(10, r.autoMode(), "AUTO");
        assertEquals(0, r.manualMode(), "MANUAL");
        assertEquals(1, r.acroMode(), "ACRO");
        assertEquals(4, r.handBackMode(), "HOLD");
        assertEquals(-1, r.landMode(), "a rover can't land");
        assertEquals("HOLD", r.modeName(4));
        assertEquals("FOLLOW", r.modeName(6), "Copter's RTL number is FOLLOW on a rover");
        assertEquals("MANUAL", r.modeName(0));
        assertTrue(r.isReturn(11) && r.isReturn(12) && !r.isReturn(6));
        assertTrue(r.ground());
    }

    @Test
    void modeNamesFollowTheMavType() {
        assertEquals("HOLD", ArduModes.name(4, RoverRules.MAV_TYPE_GROUND_ROVER));
        assertEquals("HOME", ArduModes.name(11, RoverRules.MAV_TYPE_SURFACE_BOAT));
        assertEquals("GUIDED", ArduModes.name(4, 2), "a quad's as before");
        assertEquals("RTL", ArduModes.name(6, 0), "type not said: a copter, as before");
    }

    @Test
    void aRoverTakesOnlyItsDrivenAndHoldingModesByCommand() {
        ArduVehicle r = ArduVehicle.ROVER;
        for (int m = 0; m <= 255; m++) {
            boolean ok = m == RoverRules.MODE_MANUAL || m == RoverRules.MODE_HOLD; // review A7: the Pi's two
            assertEquals(ok, r.commandAllowed(FcCommand.mode(m)), "mode " + m + " (" + RoverRules.modeName(m) + ")");
        }
        for (int copter : new int[]{ArduModes.RTL, ArduModes.LAND, ArduModes.POSHOLD, ArduModes.SMART_RTL, ArduModes.BRAKE,
                ArduModes.ALT_HOLD, ArduModes.AUTO_RTL, ArduModes.FOLLOW}) {
            assertFalse(r.commandAllowed(FcCommand.mode(copter)), "Copter's " + ArduModes.name(copter, 2) + " to a rover");
        }
        for (int notYet : new int[]{RoverRules.MODE_RTL, RoverRules.MODE_SMART_RTL, RoverRules.MODE_GUIDED, RoverRules.MODE_AUTO}) {
            assertFalse(r.commandAllowed(FcCommand.mode(notYet)), "not rover-correct yet: " + RoverRules.modeName(notYet));
        }
        assertFalse(r.commandAllowed(FcCommand.simple(FcCommand.MISSION_START)), "START is Copter's AUTO on the phone");
        assertFalse(r.commandAllowed(FcCommand.simple(FcCommand.PAUSE)), "PAUSE is Copter's LOITER");
        assertFalse(r.commandAllowed(FcCommand.simple(FcCommand.CONTINUE)));
        assertFalse(r.commandAllowed(FcCommand.goLook(60, 10)));
        assertTrue(r.commandAllowed(FcCommand.simple(FcCommand.BARO_CAL)));
        assertFalse(r.commandAllowed(null));
        assertFalse(r.commandAllowed(new byte[]{1, 2}), "garbage");
    }

    @Test
    void aCopterTakesEverythingAsBefore() {
        ArduVehicle c = ArduVehicle.COPTER;
        for (int m = 0; m <= 28; m++) assertTrue(c.commandAllowed(FcCommand.mode(m)));
        assertTrue(c.commandAllowed(FcCommand.simple(FcCommand.MISSION_START)));
        assertTrue(c.commandAllowed(FcCommand.goLook(60, 10)));
        assertTrue(c.tunnelAllowed(new byte[]{1, 2, 3}), "the tunnel as before");
    }

    @Test
    void theVehicleComesFromTheFcThenTheHint() {
        assertEquals(ArduVehicle.ROVER, ArduVehicle.resolve(ardu(10), false), "MAV_TYPE rover");
        assertEquals(ArduVehicle.ROVER, ArduVehicle.resolve(ardu(11), true), "a boat");
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(ardu(2), false), "a quad");
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(ardu(2), true), "the FC's word wins over a hint");
        assertNull(ArduVehicle.resolve(ardu(0), true), "a rover's link, the type not said");
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(ardu(0), false), "a drone's, as before");
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(null, false), "nothing known on a drone's link: as before");
        assertNull(ArduVehicle.resolve(null, true), "nothing known on a rover's link: not known");
        FcInfo bf = new FcInfo(FcInfo.FC_VARIANT_BETAFLIGHT, 4, 5, 1, 0, 1, 46, 0);
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(bf, false));
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(bf, true), "Betaflight's word wins over a hint");
        assertEquals(ArduVehicle.ROVER, ArduVehicle.ofMavType(10));
        assertEquals(ArduVehicle.COPTER, ArduVehicle.ofMavType(2));
    }

    @Test
    void safeSticksByKind() {
        short[] bottom = {1500, 1500, 1500, 1000};
        short[] centred = {1540, 1200, 1800, 1500}; // pitch and yaw do not count on a rover; round 4: the throttle at rest
        short[] steered = {1600, 1500, 1500, 1500};
        assertTrue(ArduVehicle.sticksSafe(bottom, false, 1050), "a copter: throttle at the bottom");
        assertFalse(ArduVehicle.sticksSafe(centred, false, 1050));
        assertFalse(ArduVehicle.sticksSafe(bottom, true, 1050), "a rover: throttle low is full reverse");
        assertTrue(ArduVehicle.sticksSafe(centred, true, 1050));
        assertFalse(ArduVehicle.sticksSafe(steered, true, 1050), "steering out of the centre");
        assertFalse(ArduVehicle.sticksSafe(new short[]{1500, 1500, 1500}, true, 1050), "no throttle channel");
        assertEquals(1500, ArduVehicle.restingThrottle(true));
        assertEquals(1000, ArduVehicle.restingThrottle(false));
        assertEquals(0, ArduVehicle.STEERING_INDEX);
        assertEquals(3, ArduVehicle.THROTTLE_INDEX);
    }

    private static byte[] frames(com.MAVLink.MAVLinkPacket... packets) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (com.MAVLink.MAVLinkPacket p : packets) out.writeBytes(p.encodePacket());
        return out.toByteArray();
    }

    private static com.MAVLink.MAVLinkPacket commandLong(int command, boolean v2) {
        return commandLong(command, 0, v2);
    }

    private static com.MAVLink.MAVLinkPacket commandLong(int command, float p2, boolean v2) {
        return new msg_command_long(1, p2, 0, 0, 0, 0, 0, command, (short) 1, (short) 1, (short) 0, 255, 190, v2).pack();
    }

    @Test
    void theTunnelToARoverCarriesNothingThatMovesIt() {
        ArduVehicle r = ArduVehicle.ROVER;
        com.MAVLink.MAVLinkPacket params = new msg_param_request_read((short) -1, (short) 1, (short) 1, new byte[16], 255, 190, true).pack();
        assertTrue(r.tunnelAllowed(frames(params)), "parameters go through");
        assertTrue(r.tunnelAllowed(frames(commandLong(512, true))), "REQUEST_MESSAGE goes through");
        for (boolean v2 : new boolean[]{true, false}) {
            for (int c : new int[]{192, 22, 21, 20, 300, 193, 400, 209, 183}) {
                assertFalse(r.tunnelAllowed(frames(params, commandLong(c, v2))), "MAV_CMD " + c + (v2 ? " v2" : " v1"));
            }
            // DO_SET_MODE by its mode: Copter's RTL (FOLLOW here) and the rover's own RTL refused, HOLD and STEERING through
            assertFalse(r.tunnelAllowed(frames(commandLong(176, ArduModes.RTL, v2))), "DO_SET_MODE 6" + (v2 ? " v2" : " v1"));
            assertFalse(r.tunnelAllowed(frames(commandLong(176, RoverRules.MODE_RTL, v2))));
            assertTrue(r.tunnelAllowed(frames(commandLong(176, RoverRules.MODE_HOLD, v2))));
            assertFalse(r.tunnelAllowed(frames(commandLong(176, RoverRules.MODE_STEERING, v2))), "review A7: MANUAL and HOLD only");
            assertTrue(r.tunnelAllowed(frames(commandLong(176, RoverRules.MODE_MANUAL, v2))));
        }
        msg_command_int ci = new msg_command_int();
        ci.command = 192; // DO_REPOSITION: GUIDED POINT, GO LOOK
        ci.isMavlink2 = true;
        assertFalse(r.tunnelAllowed(frames(ci.pack())));
        msg_set_mode sm = new msg_set_mode();
        sm.custom_mode = 6;
        sm.isMavlink2 = true;
        assertFalse(r.tunnelAllowed(frames(sm.pack())), "SET_MODE to FOLLOW");
        sm.custom_mode = RoverRules.MODE_HOLD;
        assertTrue(r.tunnelAllowed(frames(sm.pack())), "SET_MODE to HOLD");
        msg_set_position_target_global_int pt = new msg_set_position_target_global_int();
        pt.isMavlink2 = true;
        assertFalse(r.tunnelAllowed(frames(pt.pack())), "a position target");
        assertFalse(r.tunnelAllowed(new byte[]{0x55, 1, 2}), "unreadable");
        byte[] cut = frames(params);
        assertFalse(r.tunnelAllowed(java.util.Arrays.copyOf(cut, cut.length - 3)), "a frame cut short");
        assertFalse(r.tunnelAllowed(null));
    }
}
