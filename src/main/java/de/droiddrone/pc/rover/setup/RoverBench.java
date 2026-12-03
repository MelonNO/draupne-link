package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverWire;

/**
 * Round 8: what the setup's link check needs of a rover link - the app's ({@link AppBench}: ControlLink, RcSession,
 * DriveInput, the pad's mapping) or a made-up one in the tests (a rover that refuses to arm, one that keeps driving
 * after the cut). The check holds a pad as the pilot would; the link turns it into stick frames by the app's rules.
 */
public interface RoverBench {
    /** Opens the link to the rover; null when it answers as a rover (link ready, hello answered, a fresh state), else why not. */
    String connect(long timeoutMs) throws InterruptedException;

    /** The rover's name (as the setup knows it), never null. */
    String name();

    /** The link is open and the rover's state is fresh. */
    boolean connected();

    /** The rover's newest state if fresh, else null. */
    RoverWire.State state();

    /** ArduRover's mode from fresh telemetry, -1 not known. */
    int mode();

    /** The pad the check holds from the next tick on (sticks, triggers, buttons), as the pilot's pad would read. */
    void pad(PadState p);

    /** Stick frames go out (false: none at all - the cut, as a link lost). */
    void frames(boolean on);

    /** DISARM as the pad's Menu does it on an armed rover: the ARM channel low and SET_DISARM, asked again until taken. */
    void disarm();

    /** The link let go (after the check's own neutral and disarm). */
    void close();

    /** ROVER_SET item = value, asked again until the rover answers (RoverSets); false: not asked (no link). */
    default boolean ask(int item, int value) {
        return false;
    }

    /** The rover's answer to the newest ROVER_SET of this item (RoverWire.RESULT_*), -1: none yet. */
    default int answer(int item) {
        return -1;
    }

    /** What arrived of the rover's picture over this link in a while: whole frames, the stream's size (0: no config yet). */
    record Picture(int frames, int width, int height, long ms) {}

    /** Counts the rover's picture as it arrives over this link for ms; null: no link, or no video on it. */
    default Picture picture(long ms) throws InterruptedException {
        return null;
    }
}
