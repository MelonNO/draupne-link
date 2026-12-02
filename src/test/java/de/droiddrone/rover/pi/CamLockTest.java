package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_command_long;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What the Pi's lock does with the camera's commands: PHOTO and REC (MAV_CMD_IMAGE_START_CAPTURE 2000,
 * VIDEO_START_CAPTURE 2500, VIDEO_STOP_CAPTURE 2501) cannot move the rover, so they pass while LOCKED (round 2: builder
 * L asked, the core widened LockRule by exactly these three, the pilot told); nothing next to them does (another camera
 * command, a COMMAND_INT of another number); asking the camera's state (REQUEST_MESSAGE 512) does as before.
 */
class CamLockTest {
    private static MAVLinkPacket command(int cmd, float p1) {
        msg_command_long c = new msg_command_long();
        c.command = cmd;
        c.param1 = p1;
        c.target_system = 1;
        c.target_component = 1;
        c.isMavlink2 = true;
        return c.pack();
    }

    private static MAVLinkPacket commandInt(int cmd) {
        com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int();
        c.command = cmd;
        c.target_system = 1;
        c.target_component = 1;
        c.isMavlink2 = true;
        return c.pack();
    }

    @Test
    void photoAndRecordingPassTheLockAndNothingBesideThem() {
        assertTrue(LockRule.allowedWhileLocked(command(2000, 0)), "PHOTO");
        assertTrue(LockRule.allowedWhileLocked(command(2500, 0)), "REC start");
        assertTrue(LockRule.allowedWhileLocked(command(2501, 0)), "REC stop");
        assertTrue(LockRule.allowedWhileLocked(commandInt(2000)), "PHOTO as COMMAND_INT");
        for (int other : new int[]{2001, 2002, 2003, 2004, 2502, 2503, 2010, 2011, 203, 206, 214, 1000, 183}) {
            assertFalse(LockRule.allowedWhileLocked(command(other, 0)), "command " + other + " while locked");
            assertFalse(LockRule.allowedWhileLocked(commandInt(other)), "COMMAND_INT " + other + " while locked");
        }
        assertTrue(LockRule.allowedWhileLocked(command(512, 260)), "the camera's state (CAMERA_SETTINGS) is asked locked too");
        assertTrue(LockRule.allowedWhileLocked(command(512, 259)), "and its model");
        assertFalse(LockRule.neverAllowed(command(2000, 0)), "unlocked they go");
    }
}
