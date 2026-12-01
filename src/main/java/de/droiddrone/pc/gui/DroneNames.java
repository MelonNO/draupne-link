package de.droiddrone.pc.gui;

/**
 * How a drone's name is SHOWN (2026-11-24, the pilot: "Remove the word mobile from all drone names in the map. Change it
 * to drone. In the fleet management and group flight it is sufficient with only alpha bravo etc"). The phones' names
 * ("MobileAlpha") stay the drones' ids everywhere else - commands, the log, files, the PHONE list. A leading "Mobile"
 * (any case, with more after it) only; any other name is shown as it is. The OSD drops it too (OsdFleet.shortName).
 */
final class DroneNames {
    private static final java.util.regex.Pattern MOBILE = java.util.regex.Pattern.compile("(?i)^mobile(?=[a-z0-9])");

    private DroneNames() {
    }

    /** On the map: "MobileAlpha" as "Drone Alpha". */
    static String map(String name) {
        String rest = rest(name);
        return rest == null ? name : "Drone " + rest;
    }

    /** In FLEET MANAGEMENT and GROUP FLIGHT: "MobileAlpha" as "Alpha". */
    static String list(String name) {
        String rest = rest(name);
        return rest == null ? name : rest;
    }

    /** What follows a leading "Mobile", or null when the name has none. */
    private static String rest(String name) {
        if (name == null) return null;
        java.util.regex.Matcher m = MOBILE.matcher(name);
        return m.find() ? name.substring(m.end()) : null;
    }
}
