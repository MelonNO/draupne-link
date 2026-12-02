package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;

/**
 * The Pi's LOCK, message by message: while it is on, only what reads the Pixhawk or keeps the link alive goes out.
 * Everything else - RC override, arming, a mode, a servo or actuator, a mission or parameter write, a guided target,
 * a calibration or reboot, and any message not named here - is refused. A list of what may pass, not of what may not:
 * a message this list has never heard of stays inside the Pi while the lock is on.
 * <p>
 * One exception that is no move: DISARM (COMPONENT_ARM_DISARM with param1 0) passes - stopping the vehicle is never
 * held back by the lock. Nothing in the Pi sends it on its own today. And the camera's PHOTO and REC
 * ({@link #CAMERA_CAPTURE}) pass: they cannot move anything.
 * <p>
 * Pure; FcLink asks it for every outgoing message at its one choke point.
 */
public final class LockRule {
    private LockRule() {}

    static final int HEARTBEAT = 0, SYSTEM_TIME = 2, PARAM_REQUEST_READ = 20, PARAM_REQUEST_LIST = 21,
            MISSION_REQUEST = 40, MISSION_REQUEST_LIST = 43, MISSION_ACK = 47, MISSION_REQUEST_INT = 51,
            REQUEST_DATA_STREAM = 66, COMMAND_INT = 75, COMMAND_LONG = 76, TIMESYNC = 111, LOG_REQUEST_LIST = 117,
            LOG_REQUEST_DATA = 119, LOG_REQUEST_END = 122;

    /** COMMAND_LONG / COMMAND_INT that only ask for data. */
    static final int[] READ_COMMANDS = {
            511, // SET_MESSAGE_INTERVAL
            512, // REQUEST_MESSAGE
            519, // REQUEST_PROTOCOL_VERSION
            520, // REQUEST_AUTOPILOT_CAPABILITIES
            410, // GET_HOME_POSITION
    };
    static final int COMPONENT_ARM_DISARM = 400, SET_CAMERA_ZOOM = 531, GIMBAL_MANAGER_SET_PITCHYAW = 287;

    /**
     * The camera's PHOTO and REC (IMAGE_START_CAPTURE, VIDEO_START_CAPTURE, VIDEO_STOP_CAPTURE): they cannot move the
     * rover, so they pass while locked (round 2, builder L asked; the pilot was told). Exactly these three, nothing beside.
     */
    static final int[] CAMERA_CAPTURE = {2000, 2500, 2501};

    /** Whether this message may go to the Pixhawk while the lock is on. */
    public static boolean allowedWhileLocked(MAVLinkPacket p) {
        if (p == null) return false;
        switch (p.msgid) {
            case HEARTBEAT:
            case SYSTEM_TIME:
            case PARAM_REQUEST_READ:
            case PARAM_REQUEST_LIST:
            case MISSION_REQUEST:
            case MISSION_REQUEST_LIST:
            case MISSION_REQUEST_INT:
            case MISSION_ACK:
            case REQUEST_DATA_STREAM:
            case TIMESYNC:
            case LOG_REQUEST_LIST:
            case LOG_REQUEST_DATA:
            case LOG_REQUEST_END:
                return true;
            case COMMAND_LONG: {
                com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(FcLink.padded(p));
                return readCommand(c.command) || c.command == COMPONENT_ARM_DISARM && c.param1 == 0f
                        || c.command == SET_CAMERA_ZOOM && c.param1 == 1f && c.param2 == 0f // the zoom's stop
                        || cameraCapture(c.command);
            }
            case GIMBAL_MANAGER_SET_PITCHYAW: {
                // the camera's stop: rates zero, no angle target - never held back (the lock going on mid-pan)
                com.MAVLink.common.msg_gimbal_manager_set_pitchyaw g = new com.MAVLink.common.msg_gimbal_manager_set_pitchyaw(FcLink.padded(p));
                return g.pitch_rate == 0f && g.yaw_rate == 0f && Float.isNaN(g.pitch) && Float.isNaN(g.yaw);
            }
            case COMMAND_INT: {
                com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(FcLink.padded(p));
                return readCommand(c.command) || c.command == COMPONENT_ARM_DISARM && c.param1 == 0f || cameraCapture(c.command);
            }
            default:
                return false;
        }
    }

    /** COMPONENT_ARM_DISARM's param2 that forces it past ArduPilot's own checks (21196). */
    public static final float FORCE_MAGIC = 21196f;

    /**
     * Never written to the Pixhawk, locked or not: COMPONENT_ARM_DISARM with the force value - it bypasses ArduRover's
     * own "throttle not neutral" arming check (and a forced disarm stops nothing a plain one doesn't).
     */
    public static boolean neverAllowed(MAVLinkPacket p) {
        if (p == null) return true;
        if (p.msgid == COMMAND_LONG) {
            com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(FcLink.padded(p));
            return c.command == COMPONENT_ARM_DISARM && c.param2 == FORCE_MAGIC;
        }
        if (p.msgid == COMMAND_INT) {
            com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(FcLink.padded(p));
            return c.command == COMPONENT_ARM_DISARM && c.param2 == FORCE_MAGIC;
        }
        return false;
    }

    static boolean cameraCapture(int command) {
        for (int c : CAMERA_CAPTURE) if (c == command) return true;
        return false;
    }

    static boolean readCommand(int command) {
        for (int c : READ_COMMANDS) if (c == command) return true;
        return false;
    }
}
