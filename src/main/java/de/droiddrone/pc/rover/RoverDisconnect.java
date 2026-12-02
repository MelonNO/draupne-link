package de.droiddrone.pc.rover;

import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Round 5 (the pilot: "when dissconnect is pressed while armed on a rover no pop up is needed just dissarm the rover and
 * put it into standby"): DISCONNECT on a rover, step by step - an armed rover is asked to DISARM (the plain disarm, as
 * Menu held does) and waited for up to {@link #WAIT_MS} to say disarmed; if it does not, that is said (log and screen)
 * and the link ends all the same (the rover's own link-loss rule then holds it in HOLD and disarms it). Then STANDBY is
 * asked (nobody watches: its camera stream closes) and the link ends. A disarmed rover: STANDBY and the end at once.
 * <p>
 * The window's thread only: {@link #start} on the press, {@link #tick} from a timer until it says it is done.
 */
public final class RoverDisconnect {
    /** How long an armed rover is given to say disarmed. */
    public static final long WAIT_MS = 3000;
    public static final String NOT_DISARMED = "The rover did not say disarmed in 3 s: disconnected anyway - its link-loss "
            + "rule holds it in HOLD and disarms it.";

    /** What the window gives it: the rover's word, and the four acts. */
    public interface Port {
        /** The rover is armed now (its fresh state, or this PC's ARM on; not known: true). */
        boolean armed();

        /** The plain DISARM (the ARM channel low and ROVER_SET DISARM, as Menu held). */
        void disarm();

        /** STANDBY asked of the rover (nobody watching: its camera stream closes). */
        void standby();

        /** The link ends. */
        void disconnect();
    }

    private final Port port;
    private final LongSupplier clock;
    private final Consumer<String> log, warn;
    private long until = -1;
    private boolean done;

    /**
     * @param log  a line for the window's log
     * @param warn the screen's word when the rover did not say disarmed (and the log's)
     */
    public RoverDisconnect(Port port, LongSupplier clock, Consumer<String> log, Consumer<String> warn) {
        this.port = port;
        this.clock = clock;
        this.log = log;
        this.warn = warn;
    }

    /** The press. @return true when it is over already (a disarmed rover), false while it waits for the DISARM */
    public boolean start() {
        if (done || until >= 0) return done;
        if (!port.armed()) return end(null);
        log.accept("DISCONNECT: the rover is armed - DISARM first (up to " + WAIT_MS / 1000 + " s).");
        port.disarm();
        until = clock.getAsLong() + WAIT_MS;
        return false;
    }

    /** Each timer tick while it waits. @return true once it is over (the timer stops) */
    public boolean tick() {
        if (done) return true;
        if (until < 0) return start();
        if (!port.armed()) return end("Rover disarmed.");
        if (clock.getAsLong() < until) return false;
        warn.accept(NOT_DISARMED);
        return end(null);
    }

    /** It is waiting for the rover's DISARM now. */
    public boolean waiting() {
        return until >= 0 && !done;
    }

    private boolean end(String line) {
        if (line != null) log.accept(line);
        done = true;
        port.standby();
        log.accept("Rover in standby; disconnected.");
        port.disconnect();
        return true;
    }

    /** For the window: whether one is armed by its word (the rover's fresh state, this PC's ARM, or no word at all). */
    public static boolean armed(RoverDriving d) {
        if (d == null) return false;
        de.droiddrone.rover.RoverWire.State s = d.drive().freshState();
        return d.drive().armOn() || s == null || s.has(de.droiddrone.rover.RoverWire.FLAG_ARMED);
    }
}
