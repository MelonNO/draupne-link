package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;

/**
 * The choke point's own rule (FcLink.out), message by message: what is never written to the Pixhawk. Today one thing:
 * COMPONENT_ARM_DISARM with the force value - it bypasses ArduRover's own "throttle not neutral" arming check (and a
 * forced disarm stops nothing a plain one doesn't). The rover lock and its allow list are gone (round 6, the pilot's
 * order); this rule was beside it and stays. Pure.
 */
public final class FcOutRule {
    private FcOutRule() {}

    static final int COMMAND_INT = 75, COMMAND_LONG = 76, COMPONENT_ARM_DISARM = 400;

    /** COMPONENT_ARM_DISARM's param2 that forces it past ArduPilot's own checks (21196). */
    public static final float FORCE_MAGIC = 21196f;

    /** Never written to the Pixhawk: a forced ARM or DISARM. */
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
}
