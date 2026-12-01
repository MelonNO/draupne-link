package de.droiddrone.pc.rover;

/**
 * All the pad and the rover's buttons need of the rest of the app: one link, the vehicle's kind and a STOP. The window
 * makes one per connection (ControlLink for the packets, the vehicle rules for the kind and HOLD). Every call must be
 * quick and must not block: send is called on the joystick thread.
 */
public interface RoverLinkPort {
    /**
     * Sends one rover packet: RoverWire.ROVER_AIM or ROVER_SET with its payload (the caller frames nothing). Unnumbered,
     * once; false when not sent (no link, a spectator's link, an old far end).
     */
    boolean send(byte packetId, byte[] payload);

    /** STOP: the rover's HOLD mode, sent as the mode buttons send a mode. False when not sent. */
    boolean stop();

    /** The connected vehicle drives (rover or boat): only then do the pad and the rover's buttons do anything. */
    boolean isGroundVehicle();

    /** A line for the window's log (optional). */
    default void event(String line) {
    }
}
