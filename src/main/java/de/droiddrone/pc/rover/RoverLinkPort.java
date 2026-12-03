package de.droiddrone.pc.rover;

/**
 * All the pad and the rover's buttons need of the rest of the app: one link, the vehicle's kind and a STOP. The window
 * makes one per connection (ControlLink for the packets, the vehicle rules for the kind and HOLD). Every call must be
 * quick, must not block and must be thread-safe: they come from the joystick thread (each poll: isGroundVehicle; send,
 * stop), the window's thread (the buttons) and the link's receiver (a ROVER_STATE answer starts the next ROVER_SET).
 */
public interface RoverLinkPort {
    /**
     * Sends one rover packet: RoverWire.ROVER_AIM or ROVER_SET with its payload (the caller frames nothing). Unnumbered,
     * once; false when not sent (no link, a spectator's link, an old far end).
     */
    boolean send(byte packetId, byte[] payload);

    /** STOP: the rover's HOLD mode, sent as the mode buttons send a mode. False when not sent. */
    boolean stop();

    /** GO: the rover's MANUAL mode, sent as the mode buttons send a mode. False when not sent. */
    boolean go();

    /** The vehicle's mode now: ArduRover's custom mode number from fresh telemetry, -1 when not known. Quick. */
    int mode();

    /**
     * MANUAL or SPEED (ArduRover's ACRO: it holds the speed the stick asks) - a stick mode - sent as the mode buttons send
     * a mode. False when not sent. A port without it: MANUAL as GO, SPEED never.
     */
    default boolean stickMode(int mode) {
        return mode == de.droiddrone.rover.RoverRules.MODE_MANUAL && go();
    }

    /** The rover's newest answer to a mode command (null: none, or a port without answers). Quick. */
    default ModeAnswer modeAnswer() {
        return null;
    }

    /**
     * A mode command's answer: MAVLink's MAV_RESULT (0 accepted, 1 busy, 2 denied - the Pi's own refusal, 3 unsupported,
     * 4 failed - the Pixhawk's, 255 no Pixhawk), and when it came (the same clock as DriveInput's, ms).
     */
    record ModeAnswer(int result, long at) {}

    /** The telemetry the PC already reads from this vehicle (battery, attitude, GPS) for the warnings; null: none. */
    default de.droiddrone.pc.FcTelemetry telemetry() {
        return null;
    }

    /** The connected vehicle drives (rover or boat): only then do the pad and the rover's buttons do anything. */
    boolean isGroundVehicle();

    /** A line for the window's log (optional). */
    default void event(String line) {
    }

    /**
     * Round 11 (G1): a self-driving start of this window's is under way and not shown yet (GO HERE arming the rover, its
     * place asked): View's tap cancels it as it cancels a self-driving mode. A port without it: none.
     */
    default boolean selfDrivingStarting() {
        return false;
    }
}
