package de.droiddrone.pc;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcInfo;
import de.droiddrone.rover.RoverRules;

/**
 * What an ArduPilot link drives or flies, and its modes by meaning (rover work, 2026-12-01). ArduPilot numbers its modes
 * per vehicle: Copter's RTL 6 is FOLLOW on a rover, Copter's GUIDED 4 is HOLD, LAND 9 is CIRCLE. Everything that sends
 * or reads a mode asks this for the number, never a Copter constant, so nothing sends a Copter number to a rover.
 * <p>
 * COPTER gives exactly the numbers the app used before (pure refactor). ROVER gives ArduRover's. -1: the vehicle has no
 * such mode (a rover can't LAND).
 * <p>
 * The stick frame is AETR (roll, pitch, yaw, throttle, then AUX); the phone or the rover's Pi puts each on the FC's
 * RCMAP channel. On a rover ArduPilot steers with RCMAP_ROLL (default RC1) and drives with RCMAP_THROTTLE (default
 * RC3): the frame's roll (index 0) is the steering, its throttle (index 3) the throttle. Plain Java, no AWT.
 */
public enum ArduVehicle {
    COPTER, ROVER;

    /** The stick frame's steering channel on a ground vehicle (its roll: RCMAP_ROLL). */
    public static final int STEERING_INDEX = 0;
    /** The stick frame's throttle channel, for both (RCMAP_THROTTLE). */
    public static final int THROTTLE_INDEX = PcConfig.THROTTLE_INDEX;

    /** Drives or floats: the centre is the safe stick, low throttle is full reverse. */
    public boolean ground() {
        return this == ROVER;
    }

    /** Stop where it is: Copter LOITER, Rover HOLD. */
    public int stopMode() {
        return ground() ? RoverRules.MODE_HOLD : ArduModes.LOITER;
    }

    /** Back home: Copter RTL, Rover RTL (11). */
    public int homeMode() {
        return ground() ? RoverRules.MODE_RTL : ArduModes.RTL;
    }

    /** Back home the way it came: SMART RTL. */
    public int smartHomeMode() {
        return ground() ? RoverRules.MODE_SMART_RTL : ArduModes.SMART_RTL;
    }

    public int guidedMode() {
        return ground() ? RoverRules.MODE_GUIDED : ArduModes.GUIDED;
    }

    public int autoMode() {
        return ground() ? RoverRules.MODE_AUTO : ArduModes.AUTO;
    }

    /** The pilot's sticks straight to the outputs: Copter STABILIZE, Rover MANUAL. */
    public int manualMode() {
        return ground() ? RoverRules.MODE_MANUAL : ArduModes.STABILIZE;
    }

    /** Rate stick: Copter ACRO, Rover ACRO (its speed mode). */
    public int acroMode() {
        return ground() ? RoverRules.MODE_ACRO : ArduModes.ACRO;
    }

    /** Where a take-over out of GUIDED hands the sticks back (GuidedHandBack): Copter POS HOLD, Rover HOLD. */
    public int handBackMode() {
        return ground() ? RoverRules.MODE_HOLD : ArduModes.POSHOLD;
    }

    /** -1 on a rover: it has no LAND. */
    public int landMode() {
        return ground() ? -1 : ArduModes.LAND;
    }

    /** The mode's name as the pilot reads it. Copter: as ArduModes names a quad's. */
    public String modeName(int mode) {
        return ground() ? RoverRules.modeName(mode) : ArduModes.name(mode, 2); // 2 = MAV_TYPE_QUADROTOR
    }

    /** It is on its way home (or, on a copter, down) by itself. */
    public boolean isReturn(int mode) {
        return ground() ? mode == RoverRules.MODE_RTL || mode == RoverRules.MODE_SMART_RTL : ArduModes.isReturnOrLand(mode);
    }

    /**
     * The modes this PC may send this vehicle by command (FcCommand MODE, DO_SET_MODE, SET_MODE). A copter: any, as
     * before. A rover (review A7: as the Pi's whitelist): MANUAL and HOLD only - the mode bar's two. Everything else
     * (ACRO, STEERING, LOITER, RTL, GUIDED, AUTO ...) refused; Copter's RTL 6 is FOLLOW here and LAND 9 CIRCLE.
     */
    public boolean modeAllowed(int mode) {
        if (!ground()) return true;
        return mode == RoverRules.MODE_MANUAL || mode == RoverRules.MODE_HOLD;
    }

    /**
     * Whether this PC may send this command (FcCommand bytes) to this vehicle. A copter: everything, as before. A rover:
     * a mode {@link #modeAllowed} has and the barometer's calibration; never START / PAUSE / CONTINUE (they are Copter's
     * AUTO and LOITER on the phone) nor GO LOOK.
     */
    public boolean commandAllowed(byte[] command) {
        if (!ground()) return true;
        FcCommand k = command == null ? null : FcCommand.read(command, command.length);
        if (k == null) return false;
        return k.kind == FcCommand.MODE ? modeAllowed(k.mode) : k.kind == FcCommand.BARO_CAL;
    }

    /**
     * Rover self-driving (round 2): what the self-driving controls (click-to-go, HOME, routes) may send a rover, apart
     * from {@link #commandAllowed} (the mode bar's MANUAL and HOLD, unchanged): HOLD, the four self-driving modes (GUIDED,
     * AUTO, RTL, SMART_RTL), START (the route from its start), PAUSE, CONTINUE, and a place to drive to (GO_LOOK's
     * place). The rover's Pi judges each again by its own rules (lock, diffs and gear at an end, a position). Never MANUAL
     * or another stick mode: those are the mode bar's. A copter: false - its commands go the way they always went.
     */
    public boolean autoCommandAllowed(byte[] command) {
        if (!ground()) return false;
        FcCommand k = command == null ? null : FcCommand.read(command, command.length);
        if (k == null) return false;
        return switch (k.kind) {
            case FcCommand.MODE -> k.mode == RoverRules.MODE_HOLD || RoverRules.isSelfDriving(k.mode);
            case FcCommand.MISSION_START, FcCommand.PAUSE, FcCommand.CONTINUE, FcCommand.GO_LOOK -> true;
            default -> false;
        };
    }

    /** MAVLink messages that move a vehicle or set its sticks: never through the tunnel to a rover. */
    private static final int MSG_SET_MODE = 11, MSG_PARAM_SET = 23, MSG_MANUAL_CONTROL = 69, MSG_RC_OVERRIDE = 70,
            MSG_ATTITUDE_TARGET = 82, MSG_POSITION_TARGET_LOCAL = 84, MSG_POSITION_TARGET_GLOBAL = 86, MSG_COMMAND_INT = 75,
            MSG_COMMAND_LONG = 76, MSG_PARAM_EXT_SET = 323;
    /**
     * Review A7: the MAV_CMDs that go through the tunnel to a rover - the ones that only read: GET_HOME_POSITION,
     * SET_MESSAGE_INTERVAL, REQUEST_MESSAGE, REQUEST_PROTOCOL_VERSION, REQUEST_AUTOPILOT_CAPABILITIES - and DO_SET_MODE
     * to MANUAL or HOLD. Everything else (DO_AUX_FUNCTION, DO_SET_SERVO, arming, repositions, DO_SET_PARAMETER ...) not.
     */
    private static final int[] READ_COMMANDS = {410, 511, 512, 519, 520};
    private static final int CMD_DO_SET_MODE = 176;
    /**
     * Review A7: parameters never written to a rover through the tunnel - the stick map, the mode switch and modes, the
     * failsafes, the RC override's timing and options, arming, the ground station's and its own id, the servo outputs'
     * functions, the safety switch, scripting and the fence (the Pi has the same list).
     */
    static final java.util.regex.Pattern PROTECTED_PARAMS = java.util.regex.Pattern.compile(
            "RCMAP_.*|RC\\d+_.*|MODE_CH|MODE\\d+|INITIAL_MODE|FS_.*|RC_FS_TIMEOUT|RC_OVERRIDE_TIME|RC_OPTIONS|ARMING_.*"
                    + "|MAV_GCS_SYSID.*|MAV_SYSID|SERVO\\d+_FUNCTION|BATT\\d*_FS_.*|BRD_SAFETY.*|SCR_ENABLE|FENCE_.*");

    /** Whether these MAVLink frames may go through the tunnel to this vehicle (FC not known disarmed). */
    public boolean tunnelAllowed(byte[] frames) {
        return tunnelRefusal(frames, false) == null;
    }

    /**
     * Why these MAVLink frames may not go through the phone's (the Pi's) tunnel to this vehicle; null: they may. A copter:
     * all, as before. A rover (review A7, the Pi's whitelist mirrored): only read-type commands, DO_SET_MODE and SET_MODE
     * to MANUAL or HOLD (a whole-number mode), and parameters written only while its FC says DISARMED and never a
     * {@link #PROTECTED_PARAMS} one; never stick, attitude or position messages. Frames that can't be read: not through.
     * @param disarmed the FC said DISARMED, fresh
     */
    public String tunnelRefusal(byte[] frames, boolean disarmed) {
        if (!ground()) return null;
        if (frames == null) return "no frames";
        int i = 0;
        while (i < frames.length) {
            int stx = frames[i] & 0xff;
            int len, msgId, payload, total;
            if (stx == 0xFE) { // MAVLink 1
                if (i + 6 > frames.length) return "a frame cut short";
                len = frames[i + 1] & 0xff;
                msgId = frames[i + 5] & 0xff;
                payload = i + 6;
                total = len + 8;
            } else if (stx == 0xFD) { // MAVLink 2
                if (i + 10 > frames.length) return "a frame cut short";
                len = frames[i + 1] & 0xff;
                int incompat = frames[i + 2] & 0xff;
                msgId = (frames[i + 7] & 0xff) | (frames[i + 8] & 0xff) << 8 | (frames[i + 9] & 0xff) << 16;
                payload = i + 10;
                total = len + 12 + ((incompat & 1) != 0 ? 13 : 0);
            } else {
                return "not MAVLink";
            }
            if (i + total > frames.length) return "a frame cut short";
            String why = switch (msgId) {
                case MSG_MANUAL_CONTROL, MSG_RC_OVERRIDE, MSG_ATTITUDE_TARGET, MSG_POSITION_TARGET_LOCAL,
                     MSG_POSITION_TARGET_GLOBAL -> "message " + msgId + " (sticks or targets)";
                case MSG_SET_MODE -> { // custom_mode u32 at payload offset 0
                    int m = leInt(frames, payload, len, 0);
                    yield modeAllowed(m) ? null : "SET_MODE " + m;
                }
                case MSG_PARAM_SET -> paramRefusal(text(frames, payload, len, 6, 16), disarmed); // param_id at offset 6
                case MSG_PARAM_EXT_SET -> paramRefusal(text(frames, payload, len, 2, 16), disarmed); // param_id at offset 2
                case MSG_COMMAND_INT, MSG_COMMAND_LONG -> {
                    // both carry the command at payload offset 28 (u16, little end); MAVLink 2 cuts trailing zeros
                    int lo = len > 28 ? frames[payload + 28] & 0xff : 0, hi = len > 29 ? frames[payload + 29] & 0xff : 0;
                    int command = lo | hi << 8;
                    if (command == CMD_DO_SET_MODE) { // param2 (float, offset 4): the custom mode, a whole number
                        float f = Float.intBitsToFloat(leInt(frames, payload, len, 4));
                        yield f == Math.rint(f) && modeAllowed((int) f) ? null : "DO_SET_MODE " + f;
                    }
                    boolean read = false;
                    for (int c : READ_COMMANDS) read |= c == command;
                    yield read ? null : "MAV_CMD " + command;
                }
                default -> null;
            };
            if (why != null) return why;
            i += total;
        }
        return null;
    }

    /** MAV_CMD_DO_REPOSITION: GUIDED to a place (its param2 bit 1: change to GUIDED); DO_CHANGE_SPEED (param2: m/s). */
    static final int CMD_DO_REPOSITION = 192, CMD_DO_CHANGE_SPEED = 178;

    /**
     * Rover round 2, click-to-go: why these frames may not go through the rover's tunnel for the self-driving controls;
     * null: they may. As {@link #tunnelRefusal}, plus two things: DO_REPOSITION (COMMAND_INT / COMMAND_LONG 192), the place
     * to drive to in GUIDED, which the rover's Pi judges by GUIDED's own rule (unlocked, the pilot's fresh frames, a
     * position, diffs and gear at an end, not just after a STOP); and DO_CHANGE_SPEED (178) with a speed of 0 or more -
     * the self-driving limit, which the Pi caps again (ArduRover 4.7.3 FAILS a DO_REPOSITION that carries a speed). A
     * copter: never.
     */
    public String autoTunnelRefusal(byte[] frames, boolean disarmed) {
        if (!ground()) return "not a rover";
        if (frames == null) return "no frames";
        int i = 0;
        while (i < frames.length) {
            int stx = frames[i] & 0xff, len, msgId, payload, total;
            if (stx == 0xFE) {
                if (i + 6 > frames.length) return "a frame cut short";
                len = frames[i + 1] & 0xff;
                msgId = frames[i + 5] & 0xff;
                payload = i + 6;
                total = len + 8;
            } else if (stx == 0xFD) {
                if (i + 10 > frames.length) return "a frame cut short";
                len = frames[i + 1] & 0xff;
                msgId = (frames[i + 7] & 0xff) | (frames[i + 8] & 0xff) << 8 | (frames[i + 9] & 0xff) << 16;
                payload = i + 10;
                total = len + 12 + ((frames[i + 2] & 1) != 0 ? 13 : 0);
            } else {
                return "not MAVLink";
            }
            if (i + total > frames.length) return "a frame cut short";
            int command = msgId == MSG_COMMAND_INT || msgId == MSG_COMMAND_LONG
                    ? (len > 28 ? frames[payload + 28] & 0xff : 0) | (len > 29 ? frames[payload + 29] & 0xff : 0) << 8 : -1;
            boolean reposition = command == CMD_DO_REPOSITION;
            // DO_CHANGE_SPEED (178) with a speed of 0 or more: the self-driving limit, which the Pi caps again
            float speed = Float.intBitsToFloat(leInt(frames, payload, len, 4));
            boolean speedLimit = command == CMD_DO_CHANGE_SPEED && speed >= 0 && !Float.isInfinite(speed);
            if (!reposition && !speedLimit) {
                String why = tunnelRefusal(java.util.Arrays.copyOfRange(frames, i, i + total), disarmed);
                if (why != null) return why;
            }
            i += total;
        }
        return null;
    }

    /** A parameter write to a rover: only DISARMED, never a protected one. */
    private static String paramRefusal(String name, boolean disarmed) {
        String n = name.trim().toUpperCase(java.util.Locale.ROOT);
        if (PROTECTED_PARAMS.matcher(n).matches()) return "parameter " + n + " (never through the tunnel)";
        return disarmed ? null : "parameter " + n + " (only while DISARMED)";
    }

    /** A fixed-length text field (NUL-padded) at off in a payload of len bytes. */
    private static String text(byte[] f, int payload, int len, int off, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int k = 0; k < n && off + k < len; k++) {
            int c = f[payload + off + k] & 0xff;
            if (c == 0) break;
            sb.append((char) c);
        }
        return sb.toString();
    }

    /** A little-end int32 at off in a MAVLink payload of len bytes (the bytes past len are zeros: MAVLink 2's cut). */
    private static int leInt(byte[] f, int payload, int len, int off) {
        int v = 0;
        for (int i = 3; i >= 0; i--) v = v << 8 | (off + i < len ? f[payload + off + i] & 0xff : 0);
        return v;
    }

    /** Short word for the pilot: what it is. */
    public String word() {
        return ground() ? "ROVER" : "DRONE";
    }

    /** By MAVLink's MAV_TYPE: a rover or a boat is ROVER, anything else COPTER (0, not said, too: as before). */
    public static ArduVehicle ofMavType(int mavType) {
        return RoverRules.isGround(mavType) ? ROVER : COPTER;
    }

    /**
     * What a link drives or flies, from the FC's own word (FcInfo: variant and MAV_TYPE) and a hint from the far end
     * (its version says "-rover.", or its name is a rover's). Null: not known yet - only ever with a rover hint, so a
     * drone's link is COPTER from the first frame, as before.
     * <ul>
     *   <li>ArduPilot / PX4 known: a ground MAV_TYPE is ROVER; a flying one COPTER (the FC's word wins over a hint); with
     *   a rover hint and the type not said (0): null.</li>
     *   <li>Betaflight / INAV known: COPTER (a rover is ArduPilot only; a wrong hint must not keep a drone's sticks).</li>
     *   <li>Nothing known: COPTER, or null with a rover hint.</li>
     * </ul>
     */
    public static ArduVehicle resolve(FcInfo fc, boolean roverHint) {
        int variant = fc == null ? FcInfo.FC_VARIANT_UNKNOWN : fc.getFcVariant();
        if (variant == FcInfo.FC_VARIANT_ARDUPILOT || variant == FcInfo.FC_VARIANT_PX4) {
            int type = fc.getPlatformType();
            if (RoverRules.isGround(type)) return ROVER;
            return roverHint && type <= 0 ? null : COPTER;
        }
        if (variant == FcInfo.FC_VARIANT_BETAFLIGHT || variant == FcInfo.FC_VARIANT_INAV) return COPTER;
        return roverHint ? null : COPTER;
    }

    /**
     * The safe sticks to start or arm with. A copter: the throttle at the bottom (at or below throttleBottomMaxUs) - as
     * before. A ground vehicle: the steering centred and (rover round 4) the throttle REALLY at rest -
     * {@link RoverRules#throttleAtRest} (the PC does not know the Pixhawk's dead zone: 5 us), not the 50 us centre band:
     * a lightly held trigger or a radio's stick resting at 1540 drives a rover.
     */
    public static boolean sticksSafe(short[] ch, boolean ground, int throttleBottomMaxUs) {
        if (ch == null || ch.length <= THROTTLE_INDEX) return false;
        return ground ? RoverRules.centred(ch[STEERING_INDEX]) && RoverRules.throttleAtRest(ch[THROTTLE_INDEX], -1)
                : ch[THROTTLE_INDEX] <= throttleBottomMaxUs;
    }

    /** The throttle's at-rest value: a copter's bottom (1000), a ground vehicle's centre (1500). */
    public static int restingThrottle(boolean ground) {
        return ground ? RoverRules.NEUTRAL_US : RcMapper.MIN_CHANNEL_LEVEL;
    }
}
