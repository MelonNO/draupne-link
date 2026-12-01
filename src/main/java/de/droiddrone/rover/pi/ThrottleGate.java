package de.droiddrone.rover.pi;

/**
 * The switched outputs' interlock (the diff locks and the gear, agent F's part): asked for every override frame the Pi
 * sends. While it says no, the throttle goes out at neutral (1500 us: stopped) and ROVER_STATE carries
 * FLAG_THROTTLE_BLOCKED. Steering is never held. Called on the stick thread and the Pi's tick thread: quick, no
 * blocking, no exceptions.
 */
@FunctionalInterface
public interface ThrottleGate {
    /** The default: never in the way. */
    ThrottleGate OPEN = nowMs -> true;

    /** @return true while throttle may pass */
    boolean throttleAllowed(long nowMs);
}
