package de.droiddrone.pc;

import java.util.Locale;

/**
 * The words for the far end and for the person at the sticks, in one place (rover round 3, the pilot's order of
 * 2 Dec 2026: "Change all names where phone is mentioned to drone. except under the pilot mode, that should be
 * device." and "When a rover is selected in the menu under pilot mode, change all names to control instead of pilot
 * as the rovers dont fly.").
 * <p>
 * The far end: a drone everywhere ({@link #DRONE}); on the pilot role's own screens - the PILOT MODE card with its
 * list, and the link's status lines while this PC pilots - a {@link #DEVICE}, since that may be a drone's phone or a
 * rover's Pi. Also a device where "drone" would name the wrong part: the phone's battery and GPS beside the flight
 * pack and the flight controller's GPS.
 * <p>
 * The role: a drone is piloted, a rover is controlled by a driver. {@link #forVehicle} turns a drone's text into a
 * rover's, so each sentence is written once, in the drone's words.
 */
public final class Words {
    /** The far end in general (it was "phone"). */
    public static final String DRONE = "drone";
    /** The far end on the pilot role's screens, and the phone as a box beside the drone's own battery and GPS. */
    public static final String DEVICE = "device";

    /** A drone's pilot words and a rover's, longest first (a phrase before the words inside it). */
    private static final String[][] ROVER_WORDS = {
            {"STANDBY MODE, then PILOT UAV", "DISCONNECT, then CONTROL ROVER"},
            {"YOU ARE NOT FLYING", "YOU ARE NOT IN CONTROL"},
            {"You are not flying", "You are not in control"},
            {"Not flying - another PC is the pilot", "Not in control - another PC drives it"},
            {"To fly:", "To drive:"},
            {"PILOT UAV", "CONTROL ROVER"},
            {"PILOT MODE", "CONTROL MODE"},
            {"Pilot mode", "Control mode"},
            {"PILOT LINK", "CONTROL LINK"},
            {"Pilot link", "Control link"},
            {"pilot link", "control link"},
            {"Pilot - fly the drone", "Control - drive the rover"},
            {"IS PILOT", "IS IN CONTROL"},
            {"is the pilot", "is in control"},
            {"is already the pilot", "is already in control"},
            {"another PC is the pilot", "another PC is in control"},
            {"NO PILOT", "NO DRIVER"},
            {"no pilot", "no driver"},
            {"as pilot", "as driver"},
            {"The pilot", "The driver"},
            {"the pilot", "the driver"},
            {"a pilot", "a driver"},
            {"Pilot flies.", "Control drives."},
    };

    private Words() {
    }

    /** The far end's word: {@link #DEVICE} on the pilot role's screens, else {@link #DRONE}. */
    public static String far(boolean pilotRole) {
        return pilotRole ? DEVICE : DRONE;
    }

    /** A rover is a rover wherever it is named (the coordinator, from the pilot's rover session of 2 Dec). */
    public static final String ROVER = "rover";

    /**
     * The far end's word from the role and the vehicle's kind: a rover known to be one is "rover"; a drone (or a far
     * end whose kind isn't known yet) is "device" on the pilot role's screens and "drone" elsewhere.
     */
    public static String far(boolean pilotRole, boolean rover) {
        return rover ? ROVER : far(pilotRole);
    }

    /**
     * FLEET's count over its list (round 5: rovers were counted as drones): "3 DRONES", "1 ROVER", and with both kinds
     * the shorter "4 VEHICLES" (each row's sign says which).
     */
    public static String fleetCount(int drones, int rovers) {
        if (drones > 0 && rovers > 0) return (drones + rovers) + " VEHICLES";
        if (rovers > 0) return rovers + (rovers == 1 ? " ROVER" : " ROVERS");
        return drones + (drones == 1 ? " DRONE" : " DRONES");
    }

    /** What one connection's armed time is called: a drone's flight, a rover's drive. */
    public static String trip(boolean rover) {
        return rover ? "drive" : "flight";
    }

    /** The word with a capital first letter ("drone" -> "Drone"). */
    public static String capital(String word) {
        return word == null || word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    /** The PILOT MODE card's title for the vehicle chosen or connected. */
    public static String modeTitle(boolean rover) {
        return rover ? "CONTROL MODE" : "PILOT MODE";
    }

    /** CONNECT AS's pilot item as shown for the vehicle chosen (the saved item stays the drone's text). */
    public static String roleItem(boolean rover) {
        return rover ? "Control - drive the rover" : "Pilot - fly the drone";
    }

    /** The big button before a link: PILOT UAV, or CONTROL ROVER for a rover. */
    public static String connectButton(boolean rover) {
        return rover ? "CONTROL ROVER" : "PILOT UAV";
    }

    /** The person at the sticks: the pilot, or a rover's driver. */
    public static String person(boolean rover) {
        return rover ? "driver" : "pilot";
    }

    /** The link this PC drives the vehicle on: Pilot link, or Control link. */
    public static String linkName(boolean rover) {
        return rover ? "Control link" : "Pilot link";
    }

    /** The role's word in capitals: PILOT, or CONTROL. */
    public static String role(boolean rover) {
        return rover ? "CONTROL" : "PILOT";
    }

    /**
     * A text written in a drone's words, for the vehicle: unchanged for a drone; for a rover its pilot words become the
     * rover's (PILOT UAV -> CONTROL ROVER, PILOT MODE -> CONTROL MODE, the pilot -> the driver, NO PILOT -> NO DRIVER).
     * ArduPilot and autopilot stay. Null stays null.
     */
    public static String forVehicle(String droneText, boolean rover) {
        if (!rover || droneText == null || droneText.toLowerCase(Locale.ROOT).indexOf("pilot") < 0) return droneText;
        String out = droneText;
        for (String[] w : ROVER_WORDS) out = replaceWord(out, w[0], w[1]);
        return out;
    }

    /** Each {@code from} that stands as words of their own (not inside ArduPilot or autopilot) becomes {@code to}. */
    private static String replaceWord(String text, String from, String to) {
        StringBuilder b = null;
        int i = 0, at;
        while ((at = text.indexOf(from, i)) >= 0) {
            int end = at + from.length();
            boolean alone = (at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1)))
                    && (end >= text.length() || !Character.isLetterOrDigit(text.charAt(end)));
            if (alone) {
                if (b == null) b = new StringBuilder(text.length() + 16);
                b.append(text, i, at).append(to);
                i = end;
            } else {
                if (b != null) b.append(text, i, end);
                else {
                    b = new StringBuilder(text.length() + 16);
                    b.append(text, 0, end);
                }
                i = end;
            }
        }
        if (b == null) return text;
        b.append(text, i, text.length());
        return b.toString();
    }
}
