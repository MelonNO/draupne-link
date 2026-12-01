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
     * before. A rover, for now: the ones the pilot drives in or that stop it where it is - MANUAL, ACRO, STEERING, HOLD,
     * LOITER (the mode bar offers MANUAL and HOLD). Never one it drives off in by itself: RTL, SMART RTL, GUIDED, AUTO,
     * FOLLOW, CIRCLE, DOCK ... - not rover-correct yet. Copter's RTL 6 is FOLLOW here and LAND 9 CIRCLE: both refused.
     */
    public boolean modeAllowed(int mode) {
        if (!ground()) return true;
        return mode == RoverRules.MODE_MANUAL || mode == RoverRules.MODE_ACRO || mode == RoverRules.MODE_STEERING
                || mode == RoverRules.MODE_HOLD || mode == RoverRules.MODE_LOITER;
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

    /** MAVLink messages that move a vehicle or change its mode: never through the tunnel to a rover (for now). */
    private static final int MSG_SET_MODE = 11, MSG_MANUAL_CONTROL = 69, MSG_RC_OVERRIDE = 70, MSG_ATTITUDE_TARGET = 82,
            MSG_POSITION_TARGET_LOCAL = 84, MSG_POSITION_TARGET_GLOBAL = 86, MSG_COMMAND_INT = 75, MSG_COMMAND_LONG = 76;
    /**
     * MAV_CMDs that move a vehicle, arm it or change its mode: NAV_WAYPOINT, LOITER_UNLIM, RETURN_TO_LAUNCH, LAND, TAKEOFF,
     * DO_CHANGE_SPEED, DO_SET_SERVO, DO_REPEAT_SERVO, DO_REPOSITION, DO_PAUSE_CONTINUE, DO_MOTOR_TEST, MISSION_START,
     * COMPONENT_ARM_DISARM. DO_SET_MODE (176) and SET_MODE go through to a mode {@link #modeAllowed} has.
     */
    private static final int[] MOVING_COMMANDS = {16, 17, 20, 21, 22, 178, 183, 184, 192, 193, 209, 300, 400};
    private static final int CMD_DO_SET_MODE = 176;

    /**
     * Whether these MAVLink frames may go through the phone's (the Pi's) tunnel to this vehicle. A copter: all, as
     * before. A rover: none that moves it, arms it or changes its mode (GUIDED POINT, GO LOOK, a group's orders, a
     * ground station's buttons) - its sticks and the mode bar's MANUAL / STOP are the only ways for now. Parameters,
     * missions uploaded, streams asked: through. Frames that can't be read: not through.
     */
    public boolean tunnelAllowed(byte[] frames) {
        if (!ground()) return true;
        if (frames == null) return false;
        int i = 0;
        while (i < frames.length) {
            int stx = frames[i] & 0xff;
            int len, msgId, payload, total;
            if (stx == 0xFE) { // MAVLink 1
                if (i + 6 > frames.length) return false;
                len = frames[i + 1] & 0xff;
                msgId = frames[i + 5] & 0xff;
                payload = i + 6;
                total = len + 8;
            } else if (stx == 0xFD) { // MAVLink 2
                if (i + 10 > frames.length) return false;
                len = frames[i + 1] & 0xff;
                int incompat = frames[i + 2] & 0xff;
                msgId = (frames[i + 7] & 0xff) | (frames[i + 8] & 0xff) << 8 | (frames[i + 9] & 0xff) << 16;
                payload = i + 10;
                total = len + 12 + ((incompat & 1) != 0 ? 13 : 0);
            } else {
                return false;
            }
            if (i + total > frames.length) return false;
            switch (msgId) {
                case MSG_MANUAL_CONTROL, MSG_RC_OVERRIDE, MSG_ATTITUDE_TARGET, MSG_POSITION_TARGET_LOCAL,
                     MSG_POSITION_TARGET_GLOBAL -> {
                    return false;
                }
                case MSG_SET_MODE -> { // custom_mode u32 at payload offset 0
                    if (!modeAllowed(leInt(frames, payload, len, 0))) return false;
                }
                case MSG_COMMAND_INT, MSG_COMMAND_LONG -> {
                    // both carry the command at payload offset 28 (u16, little end); MAVLink 2 cuts trailing zeros
                    int lo = len > 28 ? frames[payload + 28] & 0xff : 0, hi = len > 29 ? frames[payload + 29] & 0xff : 0;
                    int command = lo | hi << 8;
                    for (int c : MOVING_COMMANDS) if (c == command) return false;
                    // DO_SET_MODE: param2 (float, offset 4) is the custom mode
                    if (command == CMD_DO_SET_MODE && !modeAllowed(Math.round(Float.intBitsToFloat(leInt(frames, payload, len, 4))))) {
                        return false;
                    }
                }
                default -> { }
            }
            i += total;
        }
        return true;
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
     * before. A ground vehicle: steering and throttle both centred ({@link RoverRules#safeToArm}).
     */
    public static boolean sticksSafe(short[] ch, boolean ground, int throttleBottomMaxUs) {
        if (ch == null || ch.length <= THROTTLE_INDEX) return false;
        return ground ? RoverRules.safeToArm(ch[STEERING_INDEX], ch[THROTTLE_INDEX]) : ch[THROTTLE_INDEX] <= throttleBottomMaxUs;
    }

    /** The throttle's at-rest value: a copter's bottom (1000), a ground vehicle's centre (1500). */
    public static int restingThrottle(boolean ground) {
        return ground ? RoverRules.NEUTRAL_US : RcMapper.MIN_CHANNEL_LEVEL;
    }
}
