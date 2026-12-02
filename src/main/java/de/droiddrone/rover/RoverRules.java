package de.droiddrone.rover;

/**
 * The rules a ground vehicle differs in from everything that flies, in one place so the PC and the Pi program judge
 * alike. On a copter "throttle low" is the safe stick; on a rover low is FULL REVERSE and the safe stick is the centre.
 *
 * <p>Plain Java, no AWT.
 */
public final class RoverRules {
    private RoverRules() {}

    /** Stick centre: stopped, wheels straight. Also what "no input" is sent as. */
    public static final int NEUTRAL_US = 1500;
    /** How far from the centre a stick still counts as centred, for arming. */
    public static final int CENTRE_BAND_US = 50;

    /** ArduRover's custom mode numbers (they are NOT Copter's: Copter's RTL 6 is FOLLOW here, GUIDED 4 is HOLD). */
    public static final int MODE_MANUAL = 0, MODE_ACRO = 1, MODE_STEERING = 3, MODE_HOLD = 4, MODE_LOITER = 5,
            MODE_FOLLOW = 6, MODE_SIMPLE = 7, MODE_DOCK = 8, MODE_CIRCLE = 9, MODE_AUTO = 10, MODE_RTL = 11,
            MODE_SMART_RTL = 12, MODE_GUIDED = 15, MODE_INITIALISING = 16;

    /** MAVLink MAV_TYPE values of vehicles that drive or float: the stick rules above apply to them. */
    public static final int MAV_TYPE_GROUND_ROVER = 10, MAV_TYPE_SURFACE_BOAT = 11;

    /** PC silent this long: the Pi stops the rover (HOLD). */
    public static final int LINK_LOST_MS = 1000;
    /** No throttle for this long after a diff lock or the gear was told to move. */
    public static final int AUX_SETTLE_MS = 1500;
    /** A switched output counts as "at its end" within this many microseconds of the end value. */
    public static final int AUX_END_BAND_US = 25;
    /** Diff locks and gear are only moved below this speed. */
    public static final double AUX_MAX_SPEED_MS = 2.0 / 3.6;

    /** The pilot's hands drive: the sticks go to the Pixhawk in these (MANUAL, and SPEED = ArduRover's ACRO). */
    public static boolean isStickMode(int mode) {
        return mode == MODE_MANUAL || mode == MODE_ACRO;
    }

    /**
     * The Pixhawk drives by itself and gives its own throttle: the Pi's throttle interlock cannot hold it back. So
     * these are entered only with both diffs and the gear at an end, and no diff or gear is moved while in one (the
     * rover is put in HOLD first).
     */
    public static boolean isSelfDriving(int mode) {
        return mode == MODE_GUIDED || mode == MODE_AUTO || mode == MODE_RTL || mode == MODE_SMART_RTL;
    }

    /** Every mode a PC may ever ask the rover for; each has its own conditions on the Pi. Nothing else is taken. */
    public static boolean pilotMayAsk(int mode) {
        return mode == MODE_HOLD || isStickMode(mode) || isSelfDriving(mode);
    }

    public static boolean isGround(int mavType) {
        return mavType == MAV_TYPE_GROUND_ROVER || mavType == MAV_TYPE_SURFACE_BOAT;
    }

    /** True when a stick is at rest in the middle. */
    public static boolean centred(int us) {
        return Math.abs(us - NEUTRAL_US) <= CENTRE_BAND_US;
    }

    /** The throttle counts as at rest within this of neutral while the Pixhawk's own dead zone has not been read. */
    public static final int THROTTLE_REST_UNKNOWN_US = 5;

    /**
     * The throttle REALLY at rest: inside the Pixhawk's own dead zone for the throttle channel ({@code dzUs}; below 0 =
     * not read yet: {@link #THROTTLE_REST_UNKNOWN_US}). The 50 us centre band is for the steering only: a lightly held
     * trigger (1550) is inside that band and still drives the rover. Whoever arms, asks a stick mode or hands the rover
     * back to the driver judges the throttle by this (the Pi also by the frame it would send).
     */
    public static boolean throttleAtRest(int throttleUs, int dzUs) {
        return Math.abs(throttleUs - NEUTRAL_US) <= (dzUs < 0 ? THROTTLE_REST_UNKNOWN_US : dzUs);
    }

    /** The arming rule: both the steering and the throttle stick at rest in the middle. */
    public static boolean safeToArm(int steeringUs, int throttleUs) {
        return centred(steeringUs) && centred(throttleUs);
    }

    /**
     * Throttle after the pilot's limit: the stick's distance from the centre scaled to {@code limitPct} percent, so the
     * whole stick travel stays usable. Out-of-range input is clamped to 1000..2000 first.
     */
    public static int limitThrottle(int throttleUs, int limitPct) {
        int t = Math.max(1000, Math.min(2000, throttleUs));
        int pct = Math.max(0, Math.min(100, limitPct));
        return NEUTRAL_US + Math.round((t - NEUTRAL_US) * pct / 100f);
    }

    public static String modeName(int mode) {
        switch (mode) {
            case MODE_MANUAL: return "MANUAL";
            case MODE_ACRO: return "SPEED";
            case MODE_STEERING: return "STEERING";
            case MODE_HOLD: return "HOLD";
            case MODE_LOITER: return "LOITER";
            case MODE_FOLLOW: return "FOLLOW";
            case MODE_SIMPLE: return "SIMPLE";
            case MODE_DOCK: return "DOCK";
            case MODE_CIRCLE: return "CIRCLE";
            case MODE_AUTO: return "AUTO";
            case MODE_RTL: return "HOME";
            case MODE_SMART_RTL: return "HOME (TRACK)";
            case MODE_GUIDED: return "GUIDED";
            case MODE_INITIALISING: return "STARTING";
            default: return "MODE " + mode;
        }
    }
}
