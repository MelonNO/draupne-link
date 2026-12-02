package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;

import java.util.function.Consumer;

/**
 * The rover's flight controller (a Pixhawk running ArduRover) as the Pi's other parts see it: the camera / gimbal part
 * and the switched outputs' part use this, never the wire itself.
 * <p>
 * Everything written to the Pixhawk goes through {@link #send}: the choke point's rule is checked there, once, for
 * every message ({@link FcOutRule}). A refused message is not written and is counted; {@link #send} says false.
 * <p>
 * Listeners are called on the Pi's single reader thread: they must return quickly (copy what they need, act
 * elsewhere). A listener that throws is skipped for that message only.
 */
public interface FcPort {
    /** MAV_RESULT values of COMMAND_ACK, and this interface's own answers below zero. */
    int RESULT_ACCEPTED = 0, RESULT_TEMPORARILY_REJECTED = 1, RESULT_DENIED = 2, RESULT_UNSUPPORTED = 3,
            RESULT_FAILED = 4, RESULT_IN_PROGRESS = 5;
    /** {@link #command}: no COMMAND_ACK within the time given. */
    int RESULT_TIMEOUT = -1;
    /** Never returned since round 6 (the rover lock is gone); kept for the parts' code until they drop it. */
    @Deprecated
    int RESULT_LOCKED = -2;
    /** {@link #command}: not sent, no Pixhawk heard (no heartbeat within {@link FcLink#FRESH_MS}). */
    int RESULT_NO_FC = -3;

    /** A heartbeat from the Pixhawk within {@link FcLink#FRESH_MS}. */
    boolean alive();

    /** The Pixhawk's MAVLink system id from its heartbeat, -1 before the first. */
    int fcSysId();

    /** The Pixhawk said ARMED in a fresh heartbeat. */
    boolean armed();

    /** The Pixhawk said DISARMED in a fresh heartbeat (not known counts as armed for every safety rule). */
    boolean disarmedKnown();

    /** ArduRover's mode number (heartbeat custom mode, RoverRules.MODE_*), -1 before the first heartbeat. */
    int mode();

    /** Ground speed in m/s (VFR_HUD, else GPS_RAW_INT), NaN when not known within 3 s. */
    double groundSpeedMs();

    /** The Pixhawk's output 1..16 in microseconds (SERVO_OUTPUT_RAW), 0 when not known within 3 s. */
    int servoUs(int output);

    /** A parameter's value as last read from the Pixhawk, or null: not read (yet). See {@link #requestParam}. */
    Float param(String name);

    /** Asks the Pixhawk for a parameter (PARAM_REQUEST_READ), asked again every second until it answers. */
    void requestParam(String name);

    /**
     * Writes one message to the Pixhawk, addressed by the caller (use {@link #fcSysId()}; component 1). Its source is
     * this Pi's ({@link FcLink#GCS_SYSID} / {@link FcLink#GCS_COMPID}) whatever the packet says.
     * @return false: refused by the lock (counted), or the wire is gone
     */
    boolean send(MAVLinkPacket p);

    /**
     * COMMAND_LONG to the Pixhawk, waiting for its COMMAND_ACK. Blocks the calling thread (never call it from a
     * listener); for a command whose answer nobody waits for, use {@link #commandNoWait}.
     * @return a MAV_RESULT, or {@link #RESULT_TIMEOUT}, {@link #RESULT_NO_FC}
     */
    int command(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7, long timeoutMs)
            throws InterruptedException;

    /** COMMAND_LONG without waiting; its COMMAND_ACK comes to the listeners of message 77. False: not sent. */
    boolean commandNoWait(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7);

    /**
     * Every message of this id from the rover's MAVLink system - the autopilot's and its other components' (a gimbal's
     * GIMBAL_DEVICE_ATTITUDE_STATUS), on the reader thread. Check {@code p.compid} where it matters.
     */
    void onMessage(int msgId, Consumer<MAVLinkPacket> listener);

    void removeListener(int msgId, Consumer<MAVLinkPacket> listener);
}
