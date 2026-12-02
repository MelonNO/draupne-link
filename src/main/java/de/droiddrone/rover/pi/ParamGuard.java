package de.droiddrone.rover.pi;

import java.util.regex.Pattern;

/**
 * The Pixhawk parameters no PC may write through the MAVLink tunnel, armed or not: what the Pi's stick map, the
 * Pixhawk's own stops (failsafes, the GCS's system id), its modes and the outputs rest on. A later setup screen gets
 * its own audited path. Everything else passes the tunnel only while the rover is known DISARMED (RoverPi).
 */
public final class ParamGuard {
    private ParamGuard() {}

    static final Pattern DENIED = Pattern.compile(String.join("|",
            "RCMAP_.*", "RC([1-9]|1[0-6])_.*", "MODE_CH", "MODE[1-6]", "INITIAL_MODE", "FS_.*", "RC_FS_TIMEOUT",
            "RC_OVERRIDE_TIME", "RC_OPTIONS", "ARMING_.*", "MAV_GCS_SYSID.*", "MAV_SYSID", "SYSID_MYGCS", "SYSID_THISMAV",
            "SERVO\\d+_FUNCTION", "SERVO[1-8]_(MIN|MAX|TRIM|REVERSED)", "BATT\\d?_FS_.*", "BRD_SAFETY.*", "SCR_ENABLE",
            // the Pixhawk's own drive back (draupne-driveback.lua: its wait and its output check) and the self-driving
            // speed the Pi keeps (review 3, 10): never from a PC
            "DRV_.*", "WP_SPEED", "RTL_SPEED"));

    /** Never written through the tunnel. */
    public static boolean denied(String name) {
        return name != null && DENIED.matcher(name.trim().toUpperCase(java.util.Locale.ROOT)).matches();
    }
}
