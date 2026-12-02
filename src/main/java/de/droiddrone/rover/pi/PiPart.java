package de.droiddrone.rover.pi;

import de.droiddrone.rover.RoverWire;

import java.nio.file.Path;

/**
 * One part of the rover's Pi program that is built apart from the core (camera files, the parked rover, the router's
 * signal ...). The core ({@link RoverPi}) calls it; the part reaches the rover only through its {@link Host}, so the
 * lock, the pilot's session rule and the single way to the Pixhawk hold for every part alike.
 *
 * <p>Threads: {@link #set} and a packet handler run on the link's session thread, {@link #fill} and {@link #tick} on
 * the state thread (5 times a second). None may block (no file, no network, no wait for the Pixhawk): slow work goes
 * to {@link Host#slow}. Never the stick thread. A part that throws is skipped for that call only.
 *
 * <p>Plain Java, no AWT.
 */
public interface PiPart {
    /** {@link #set}: this item is not this part's. */
    int NOT_MINE = -1;

    /** Once, before the first call of anything else. */
    default void start(Host host) {}

    /**
     * A ROVER_SET item from the pilot's session (never a watcher's). Only the items of this part's own range (the
     * table in {@link RoverWire}).
     * @return a RoverWire.RESULT_*, or {@link #NOT_MINE}
     */
    default int set(int item, int value, long nowMs) { return NOT_MINE; }

    /** Before every ROVER_STATE goes: put this part's entry into {@link RoverWire.State#extras} (its own id range). */
    default void fill(RoverWire.State state, long nowMs) {}

    /** 5 times a second. */
    default void tick(long nowMs) {}

    /** The Pi program ends. */
    default void close() {}

    /** What the core gives a part. */
    interface Host {
        /** The Pixhawk: reads, and writes through the choke point. */
        FcPort fc();

        /** Always false since round 6 (the rover lock is gone); kept until the parts drop their checks. */
        @Deprecated
        default boolean locked() {
            return false;
        }

        /** A rover-aware pilot's session is there and its frames are fresh. */
        boolean pilotFresh();

        /** One packet to the pilot's PC (dropped when there is none). False: not sent. */
        boolean sendToPilot(byte packet, byte[] payload);

        /** Packets of this number from the PILOT's session come to the handler (one handler per number). */
        void on(byte packet, PiLink.Handler handler);

        /** Runs later on the Pi's one slow thread (files, waits for the Pixhawk). */
        void slow(Runnable work);

        /** The Pi's folder for what must outlive a restart. */
        Path stateDir();

        /** A line in the Pi's log; never per frame. */
        void log(String line);
    }
}
