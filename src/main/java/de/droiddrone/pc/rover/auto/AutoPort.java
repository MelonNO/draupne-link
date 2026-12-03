package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverWire;

import java.util.List;
import java.util.function.Consumer;

/**
 * All the self-driving controls need of the rest of the app: the rover flown from here, what it says, and the ways to
 * send it a self-driving command. The window makes one over its link (LinkAutoPort); the tests a fake. Every call is
 * quick and does not block (an upload runs on a thread of its own and answers by its callback).
 * <p>
 * Every start goes as a command the rover's Pi judges by its own rules (the lock, both diffs at an end, a position);
 * never the MAVLink tunnel around them.
 */
public interface AutoPort {
    /** Where the rover is, from fresh telemetry: a place good enough to drive by (fix and the FC's own word). */
    record Fix(double lat, double lon, boolean ok, double speedKmh, int courseDeg, long at) {}

    /** A rover is connected and this PC pilots it (not a watcher, not a spectator). */
    boolean pilotOfRover();

    /** The rover's name (for the log and the box); null: none. */
    String name();

    /** The rover's newest ROVER_STATE (a new object for each one that came); null: none yet. */
    RoverWire.State state();

    /** The rover's place now; null: none. */
    Fix fix();

    /** ArduRover's mode from fresh telemetry, -1: not known. */
    int mode();

    /** Armed, in fresh telemetry. */
    boolean armed();

    /** Where the rover was armed (ArduPilot's home) {lat, lon}; null: not known. */
    double[] home();

    /** A self-driving command (FcCommand bytes) to the rover's Pi. False: not sent. */
    boolean send(byte[] fcCommand);

    /**
     * Click-to-go's place: GUIDED there at speedMs (the Pi caps it at the self-driving limit), judged by the Pi's GUIDED
     * rule. Runs off the caller's thread; stillWanted is asked right before the place goes (false: not sent); done gets
     * null when ArduRover took it, else why not in a few words (RoverGuided.STOPPED when stillWanted said no).
     */
    void goTo(double lat, double lon, double speedMs, java.util.function.BooleanSupplier stillWanted, Consumer<String> done);

    /**
     * The self-driving limit for the drive under way (DO_CHANGE_SPEED through the rover's tunnel; the Pi caps it):
     * ArduRover's RTL and SMART_RTL drive at its own WP_SPEED otherwise (SITL: 8.1 km/h with a 6 km/h limit). Off the
     * caller's thread; done gets null when taken, else why not.
     */
    void limitSpeed(double speedMs, Consumer<String> done);

    /** STOP: HOLD, as the rover's STOP button sends it (repeated until the rover shows it). False: not sent. */
    boolean stop();

    /** One ROVER_SET (repeated until the rover answers). False: not sent. */
    boolean set(int item, int value);

    /** The rover's newest answer to a ROVER_SET of this item that it refused, in words; null: none (or it took it). */
    default String setRefused(int item) {
        return null;
    }

    /** The rover's answer to a command: MAVLink's command number, MAV_RESULT (0 accepted), when it came (clock ms). */
    record Ack(int command, int result, long at) {}

    /** The rover's newest answer to a command; null: none. */
    Ack lastAck();

    /**
     * The route to the rover's Pi, which uploads it to the Pixhawk and reads it back. done gets null when it is on the
     * rover, else why not in a few words (on the upload's own thread).
     */
    void upload(List<MissionItem> items, Consumer<String> done);

    /** A line for the window's log. */
    default void log(String line) {
    }

    // ------------------------------------------------------------------ round 11 (G1): GO HERE arms and drives

    /**
     * GO HERE approved on a disarmed rover: its Pi asked to arm it - ROVER_SET SET_ARM_TO_DRIVE with this approval's stamp,
     * ahead of everything, sent for 2 s at most and never again (RoverSets). The Pi arms only by its own rules. False: not
     * sent (no link, no controller).
     */
    default boolean armToDrive() {
        return false;
    }

    /** The rover's final answer to a ROVER_SET (RoverWire.RESULT_*, RoverSets.RESULT_NO_ANSWER) and when it came (clock ms). */
    record SetAnswer(int result, long at) {}

    /** The rover's newest final answer to a ROVER_SET of this item; null: none. */
    default SetAnswer setAnswer(int item) {
        return null;
    }

    /** Why the sticks in use are not at rest for an arming, in the driver's words ("release the trigger"); null: at rest. */
    default String sticksWhy() {
        return null;
    }

    /** This PC's own ARM (Menu held, the radio's switch) is on and the rover not armed yet: that ARM is on its way. */
    default boolean armOnItsWay() {
        return false;
    }

    /** The Pixhawk's newest reason not to arm since this time (clock ms), "PreArm: " / "Arm: " taken off; null: none. */
    default String armReason(long since) {
        return null;
    }
}
