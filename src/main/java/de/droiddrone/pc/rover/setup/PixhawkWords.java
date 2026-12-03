package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.BetaflightUsb;

import java.util.ArrayList;
import java.util.List;

/**
 * "Set up a new rover", step 5 (round 8): what the PIXHAWK page says of the board on USB, and the way on where the app
 * cannot put ArduRover on it itself - Mission Planner's, step by step, for a Pixhawk 6X. Plain words, no Swing.
 */
public final class PixhawkWords {
    private PixhawkWords() {
    }

    /** ArduPilot's own ArduRover file for a Pixhawk 6X (firmware.ardupilot.org, Rover/stable: Pixhawk6X and Pixhawk6X-bdshot). */
    public static final String FILE_6X = "firmware.ardupilot.org/Rover/stable/Pixhawk6X/ardurover.apj";

    /** Mission Planner's way, for a board this app cannot put ArduRover on (the port is let go first). */
    public static final List<String> MISSION_PLANNER = List.of(
            "ArduRover by Mission Planner:",
            "1. Mission Planner, NOT connected: SETUP > Install Firmware.",
            "2. Click the Rover picture (ArduRover, OFFICIAL). Asked for a board: Pixhawk6X.",
            "3. Asked to: unplug the Pixhawk, click OK, plug it in again.",
            "4. Wait for \"Upload Done\". Close Mission Planner.",
            "5. Here: SEARCH AGAIN.",
            "Or Load custom firmware: " + FILE_6X);

    /** PX4 on the board: the headline. */
    public static String px4(String firmware, String port) {
        return firmware + " on " + port + ": not ArduPilot. This app can't put ArduRover on it.";
    }

    /** The footer's word for a PX4 board. */
    public static final String PX4_STATUS = "PX4 on the Pixhawk: ArduRover by Mission Planner first.";

    /** ArduPilot older than 4.7: the plan's names are 4.7's. */
    public static String older(String firmware) {
        return firmware + ": older than 4.7. NEWEST ARDUROVER first (4.7 renamed settings this guide writes).";
    }

    /** Another vehicle's ArduPilot: the deliberate way is MAKE THIS BOARD A ROVER; Mission Planner's is the other. */
    public static final String MAKE_OR_MISSION_PLANNER = "The new rover's Pixhawk: MAKE THIS BOARD A ROVER below. "
            + "If that stops (this app does not see a Pixhawk 6X's PX4 bootloader): unplug it, plug it in, then:";

    /** Lines for ports that said nothing, or that another program holds. */
    public static List<String> ports(List<BetaflightUsb.Port> silent, List<BetaflightUsb.Port> busy) {
        List<String> l = new ArrayList<>();
        for (BetaflightUsb.Port p : silent) l.add("Silent: " + p.systemName() + " - " + p.description());
        for (BetaflightUsb.Port p : busy) l.add("In use: " + p.systemName() + " - " + p.description() + " (close Mission Planner)");
        return l;
    }
}
