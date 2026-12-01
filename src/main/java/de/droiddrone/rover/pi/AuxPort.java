package de.droiddrone.rover.pi;

import de.droiddrone.rover.RoverWire;

/**
 * ROVER_SET items the Pi doesn't handle itself - the switched outputs 0..3 (RoverWire.FRONT_DIFF ... LIGHTS), agent F's
 * part. Called on the link's session thread for each new ROVER_SET (a repeat of the same seq is answered from the last
 * result and never comes here); a long job answers {@link RoverWire#RESULT_WORKING} and the next repeats are asked
 * again. Must not block.
 */
@FunctionalInterface
public interface AuxPort {
    /** The default: no switched outputs on this Pi. */
    AuxPort NONE = (item, value, nowMs) -> RoverWire.RESULT_UNKNOWN_ITEM;

    /** @return a RoverWire.RESULT_* */
    int set(int item, int value, long nowMs);
}
