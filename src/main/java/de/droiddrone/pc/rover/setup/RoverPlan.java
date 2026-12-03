package de.droiddrone.pc.rover.setup;

import de.droiddrone.common.CellVolts;
import de.droiddrone.pc.setup.ardu.ArduNames;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * "Set up a new rover", step 6: what a DRAUPNE rover's Pixhawk (ArduRover 4.7) needs, from a factory-fresh ArduRover -
 * the sibling of the drones' {@link ArduPlan}. Each setting has one plain line of why. The values are those the real
 * rover runs with since the night of 1 to 2 Dec (its changes and the simulator's proof: docs/rover/SITL-FINDINGS.md,
 * tools/rover/rover-settings.param), so a rover set up by this plan behaves as that one.
 * <ul>
 *   <li>The Pi is the ground station and the radio: no RC receiver, sticks only as RC overrides from system 255 (the
 *       Pi), steering on channel 1, throttle on 2, the unused yaw and pitch sticks moved to channels nothing sends.</li>
 *   <li>Pi lost: steering and throttle to neutral 0.5 s after its last frame, HOLD 1 s later (measured in the simulator:
 *       throttle output at rest 0.84 s, HOLD 1.52 s). Never a stick gesture that arms; never arming off centre.</li>
 *   <li>Outputs from the rover's map ({@link RoverOutputs}): steering, throttle, the switch script's three outputs (front
 *       diff, rear diff: ArduPilot's Script 1 and 2, toggled by a pulse on RC3 / RC4 - tools/rover/
 *       draupne_switches.lua) and the lights as a pass-through of RC5. Any other output that would also drive is
 *       switched off.</li>
 *   <li>Battery 4S or 6S Li-ion: warnings only, at the drones' per-cell limits (3.2 V low, 3.0 V critical).</li>
 *   <li>The SIYI gimbal on a serial port, the camera driver through it; MAVLink to the Pi over the rover's own network
 *       (the design's addresses: Pixhawk .14, Pi .26, router .1).</li>
 *   <li>No fence. The compass and the level are the CALIBRATE page's, not this plan's.</li>
 * </ul>
 * Plain Java, no Swing.
 */
public final class RoverPlan {
    private RoverPlan() {
    }

    /** RC channels: the Pi's sticks (RCMAP) and its switch channels (OutputsConfig.defaults, the switch script). */
    public static final int RC_STEERING = 1, RC_THROTTLE = 2, RC_FRONT_DIFF = 3, RC_REAR_DIFF = 4, RC_LIGHTS = 5;
    /** Round 4 (the pilot, 2 Dec: "Compleetly remove the high and low gear this servo is removed"): channel 6 unused. */
    public static final int RC_UNUSED = 6;
    /** Where the unused yaw and pitch sticks go: channels nothing sends (on 4 and 7 they blocked arming). */
    public static final int RC_UNUSED_YAW = 11, RC_UNUSED_PITCH = 12;
    /**
     * The channels the first rover had Mission Planner's camera sticks on (pan, tilt, zoom). A new rover keeps none (the
     * pilot, 2 Dec): the plan clears them - the Pi aims the camera, and an RC camera option may pull the gimbal back.
     */
    public static final int RC_CAM_PAN = 7, RC_CAM_TILT = 8, RC_CAM_ZOOM = 9;
    /**
     * Outputs nothing is connected to (the pilot, 2 Dec): 6 had the gear servo (removed, round 4); the first rover passed
     * channel 6 through on 7, 8 and 9.
     */
    public static final int[] OUTPUTS_UNUSED = {6, 7, 8, 9};

    /** SERVOn_FUNCTION values (ArduPilot's SRV_Channel functions). */
    public static final int FN_NONE = 0, FN_STEERING = 26, FN_THROTTLE = 70, FN_THROTTLE_LEFT = 73, FN_THROTTLE_RIGHT = 74,
            FN_SCRIPT_1 = 94, FN_SCRIPT_2 = 95, FN_SCRIPT_3 = 96, FN_RCIN_1 = 51;
    /** RCx_OPTION values: mount yaw, mount pitch, camera zoom. */
    public static final int OPTION_MOUNT_YAW = 214, OPTION_MOUNT_PITCH = 213, OPTION_CAMERA_ZOOM = 167;

    /** A switch's ends (SERVOn_MIN off: diff open; SERVOn_MAX on: locked), as the Pi's OutputsConfig reads them. */
    public static final int SWITCH_OFF_US = 1100, SWITCH_ON_US = 1900;
    /** The Pi's full stick (it clamps to these) and the dead zone it compensates. */
    public static final int STICK_MIN_US = 1101, STICK_MAX_US = 1901, STICK_DZ_US = 30;

    /** The rover's own network (the design's table). */
    public static final int[] LAN_PIXHAWK = {192, 168, 144, 14}, LAN_PI = {192, 168, 144, 26}, LAN_ROUTER = {192, 168, 144, 1};
    public static final int LAN_MASK_BITS = 24, PI_MAVLINK_PORT = 14550;
    /** The Pi's line on the Pixhawk: NET_P2 (NET_P1 is left as it is - on the first rover, the owner's own line). */
    public static final int PI_NET_PORT = 2;

    /** Per cell, Li-ion: warn at the drones' LOW, warn again at their critical 3.0 V. */
    public static final double LOW_CELL_V = CellVolts.LOW, CRITICAL_CELL_V = 3.0;
    /** BATT_MONITOR: the Holybro digital power module (I2C, INA2xx), and the analog one. */
    public static final int BATT_DIGITAL = 21, BATT_ANALOG = 4;
    public static final int MOUNT_SIYI = 8, CAMERA_THROUGH_MOUNT = 4, SERIAL_PROTOCOL_GIMBAL = 8, SERIAL_PROTOCOL_MAVLINK2 = 2;

    /** The owner's choices for one rover. autoLimitKmh: the self-driving speed limit (WP_SPEED). */
    public record Choices(int sysId, int cells, int capacityMah, RoverOutputs outputs, int gimbalSerial, int batteryMonitor,
                          double autoLimitKmh) {
        public Choices {
            if (sysId < 1 || sysId > 250) throw new IllegalArgumentException("fleet id " + sysId + ": 1 to 250");
            if (cells < 1 || cells > 14) throw new IllegalArgumentException("cells " + cells);
            if (capacityMah < 100) throw new IllegalArgumentException("pack " + capacityMah + " mAh");
            if (outputs == null) throw new IllegalArgumentException("no output map");
            if (gimbalSerial < 1 || gimbalSerial > 8) throw new IllegalArgumentException("gimbal on SERIAL" + gimbalSerial);
            if (autoLimitKmh < RoverDriveWire.AUTO_LIMIT_MIN_X10 / 10.0 || autoLimitKmh > RoverDriveWire.AUTO_LIMIT_MAX_X10 / 10.0)
                throw new IllegalArgumentException("self-driving limit " + autoLimitKmh + " km/h");
        }

        /** The real rover's: 4S, 3300 mAh, its outputs, the gimbal on SERIAL1 (TELEM1), the digital power module, 6 km/h. */
        public static Choices defaults(int sysId) {
            return new Choices(sysId, 4, 3300, RoverOutputs.REAL, 1, BATT_DIGITAL, RoverDriveWire.DEFAULT_AUTO_LIMIT_X10 / 10.0);
        }

        public Choices withOutputs(RoverOutputs o) {
            return new Choices(sysId, cells, capacityMah, o, gimbalSerial, batteryMonitor, autoLimitKmh);
        }
    }

    /** Everything the rover needs, in the order it is written (an enable before what it shows), with the reason. */
    public static Map<String, ArduPlan.Wanted> wanted(Choices c) {
        Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
        RoverOutputs o = c.outputs();
        // identity
        put(w, "MAV_SYSID", c.sysId(), "this rover's own id in the fleet");
        put(w, "FRAME_CLASS", 1, "a wheeled rover");
        // the Pi is the ground station and the radio: no RC receiver
        put(w, "MAV_GCS_SYSID", 255, "sticks only from the Pi (it speaks as 255)");
        put(w, "MAV_GCS_SYSID_HI", 0, "no other id may send sticks");
        put(w, "RC_OVERRIDE_TIME", 1, "the Pi's sticks held 1 s (0 would switch them off)");
        put(w, "RC_OPTIONS", 32, "no arming unless the throttle is centred");
        put(w, "ARMING_RUDDER", 0, "steering never arms or disarms");
        put(w, "ARMING_REQUIRE", 1, "throttle at rest until armed");
        put(w, "ARMING_SKIPCHK", 0, "every pre-arm check on");
        put(w, "ARMING_NEED_LOC", 0, "arms without GPS (MANUAL and HOLD)");
        put(w, "BRD_SAFETY_DEFLT", 0, "no safety button to press");
        // Pi lost: stop, then HOLD (the simulator's timings, SITL-FINDINGS c.)
        put(w, "FS_THR_ENABLE", 1, "Pi silent: the Pixhawk stops by itself");
        put(w, "FS_THR_VALUE", 910, "below 910 is no signal, never full reverse");
        put(w, "RC_FS_TIMEOUT", 0.5, "Pi silent 0.5 s: wheels straight, throttle neutral (at rest by 0.9 s)");
        put(w, "FS_TIMEOUT", 1, "then HOLD (1.5 s after the Pi's last frame)");
        put(w, "FS_ACTION", 2, "the failsafe holds: HOLD");
        put(w, "FS_GCS_ENABLE", 1, "back-up: no ground station heard: HOLD");
        put(w, "FS_GCS_TIMEOUT", 2, "back-up after 2 s");
        put(w, "FS_OPTIONS", 0, "nothing more while in HOLD");
        // the sticks: steering on 1, throttle on 2; the unused ones off the switch and camera channels
        put(w, "RCMAP_PITCH", RC_UNUSED_PITCH, "unused pitch stick off the camera channel");
        put(w, "RCMAP_YAW", RC_UNUSED_YAW, "unused yaw stick off the rear diff channel");
        put(w, "RCMAP_ROLL", RC_STEERING, "steering on channel " + RC_STEERING);
        put(w, "RCMAP_THROTTLE", RC_THROTTLE, "throttle on channel " + RC_THROTTLE);
        for (int ch : new int[]{RC_STEERING, RC_THROTTLE}) {
            String what = ch == RC_STEERING ? "steering" : "throttle";
            put(w, "RC" + ch + "_MIN", STICK_MIN_US, what + ": the Pi's full stick " + STICK_MIN_US);
            put(w, "RC" + ch + "_MAX", STICK_MAX_US, what + ": the Pi's full stick " + STICK_MAX_US);
            put(w, "RC" + ch + "_TRIM", RoverRules.NEUTRAL_US, what + " at rest: " + RoverRules.NEUTRAL_US);
            put(w, "RC" + ch + "_DZ", STICK_DZ_US, what + ": the dead zone the Pi makes up for");
            put(w, "RC" + ch + "_REVERSED", 0, ch == RC_STEERING ? "above 1500 = right" : "above 1500 = forward");
        }
        // modes: no channel picks one
        put(w, "MODE_CH", 0, "no channel changes the mode");
        for (int i = 1; i <= 6; i++) put(w, "MODE" + i, RoverRules.MODE_HOLD, "if a mode channel is ever set: HOLD");
        // the switch channels do only their switch
        put(w, "RC" + RC_FRONT_DIFF + "_OPTION", 0, "channel " + RC_FRONT_DIFF + ": front diff switch only");
        put(w, "RC" + RC_REAR_DIFF + "_OPTION", 0, "channel " + RC_REAR_DIFF + ": rear diff switch only");
        put(w, "RC" + RC_LIGHTS + "_OPTION", 0, "channel " + RC_LIGHTS + ": lights only");
        put(w, "RC" + RC_UNUSED + "_OPTION", 0, "channel " + RC_UNUSED + ": unused (no gear any more)");
        // outputs. The steering's and the throttle's SERVOn_REVERSED (and their ends) are never written here: the rover's
        // own direction, set on the OUTPUTS page or by the pilot, is kept (round 7; RoverPlanKeepsDirectionTest)
        put(w, "SERVO" + o.steering() + "_FUNCTION", FN_STEERING, "output " + o.steering() + ": steering servo");
        put(w, "SERVO" + o.throttle() + "_FUNCTION", FN_THROTTLE, "output " + o.throttle() + ": both ESCs, forward and reverse");
        put(w, "SERVO" + o.frontDiff() + "_FUNCTION", FN_SCRIPT_1, "output " + o.frontDiff() + ": front diff (switch script)");
        put(w, "SERVO" + o.rearDiff() + "_FUNCTION", FN_SCRIPT_2, "output " + o.rearDiff() + ": rear diff (switch script)");
        put(w, "SERVO" + o.lights() + "_FUNCTION", FN_RCIN_1 - 1 + RC_LIGHTS,
                "output " + o.lights() + ": lights follow channel " + RC_LIGHTS + ", kept if the Pi dies");
        for (int out : new int[]{o.frontDiff(), o.rearDiff()}) {
            String what = out == o.frontDiff() ? "front diff" : "rear diff";
            put(w, "SERVO" + out + "_MIN", SWITCH_OFF_US, what + ": off at " + SWITCH_OFF_US);
            put(w, "SERVO" + out + "_MAX", SWITCH_ON_US, what + ": on at " + SWITCH_ON_US);
            put(w, "SERVO" + out + "_REVERSED", 0, what + ": not reversed (the Pi reads its ends)");
        }
        for (int out : OUTPUTS_UNUSED) {
            if (!o.uses(out)) put(w, "SERVO" + out + "_FUNCTION", FN_NONE, "output " + out + ": nothing connected" + (out == 6 ? " (no gear)" : ""));
        }
        put(w, "SERVO_RC_FS_MSK", 0, "Pi lost: the lights keep their state");
        put(w, "SCR_ENABLE", 1, "runs the switch script");
        // gimbal and camera (the SIYI on a serial port, aimed by the Pi; no RC camera sticks)
        put(w, "SERIAL" + c.gimbalSerial() + "_PROTOCOL", SERIAL_PROTOCOL_GIMBAL, "SERIAL" + c.gimbalSerial() + ": the gimbal");
        put(w, "SERIAL" + c.gimbalSerial() + "_BAUD", 115, "the gimbal at 115200");
        put(w, "MNT1_TYPE", MOUNT_SIYI, "SIYI gimbal");
        put(w, "MNT1_DEFLT_MODE", 3, "RC aiming until the Pi takes it (at its start)");
        // the pilot's limits (2 Dec): LOOK BACK needs the camera to turn past 90 deg each way
        put(w, "MNT1_YAW_MIN", -135, "pan to 135 deg left (look back)");
        put(w, "MNT1_YAW_MAX", 135, "pan to 135 deg right (look back)");
        put(w, "MNT1_PITCH_MIN", -90, "tilt straight down");
        put(w, "MNT1_PITCH_MAX", 25, "tilt 25 deg up");
        put(w, "CAM1_TYPE", CAMERA_THROUGH_MOUNT, "camera driver through the gimbal: zoom");
        for (int ch : new int[]{RC_CAM_PAN, RC_CAM_TILT, RC_CAM_ZOOM}) {
            put(w, "RC" + ch + "_OPTION", 0, "channel " + ch + ": no camera stick (the Pi aims it)");
        }
        // battery: warnings only
        double low = round2(LOW_CELL_V * c.cells()), crit = round2(CRITICAL_CELL_V * c.cells());
        put(w, "BATT_MONITOR", c.batteryMonitor(), c.batteryMonitor() == BATT_DIGITAL ? "Holybro digital power module" : "power module type " + c.batteryMonitor());
        put(w, "BATT_CAPACITY", c.capacityMah(), "pack size");
        put(w, "BATT_LOW_VOLT", low, "warn at " + fmt(LOW_CELL_V) + " V a cell");
        put(w, "BATT_CRT_VOLT", crit, "warn again at " + fmt(CRITICAL_CELL_V) + " V a cell");
        // round 8: below BATT_LOW_VOLT ArduRover still refuses to arm ("Battery 1 low voltage failsafe"), action or not
        put(w, "BATT_FS_LOW_ACT", 0, "low battery: a warning only (it refuses to arm then)");
        put(w, "BATT_FS_CRT_ACT", 0, "critical: a warning only, it never stops by itself");
        put(w, "BATT_ARM_VOLT", 0, "no arming voltage of its own (the low warning's applies)");
        put(w, "BATT_ARM_MAH", 0, "no arming capacity of its own");
        // speeds
        put(w, "WP_SPEED", round2(c.autoLimitKmh() / 3.6), "self-driving at " + fmt(c.autoLimitKmh()) + " km/h");
        put(w, "RTL_SPEED", 0, "home at the same speed");
        // no fence
        put(w, "FENCE_ENABLE", 0, "no fence");
        // MAVLink to the Pi over the rover's network
        put(w, "NET_ENABLE", 1, "Ethernet on: MAVLink to the Pi");
        put(w, "NET_DHCP", 0, "a fixed address");
        ip(w, "NET_IPADDR", LAN_PIXHAWK, "the Pixhawk at " + dotted(LAN_PIXHAWK));
        put(w, "NET_NETMASK", LAN_MASK_BITS, "the rover's network");
        ip(w, "NET_GWADDR", LAN_ROUTER, "the router at " + dotted(LAN_ROUTER));
        String p = "NET_P" + PI_NET_PORT + "_";
        put(w, p + "TYPE", 1, "a UDP line to the Pi");
        ip(w, p + "IP", LAN_PI, "the Pi at " + dotted(LAN_PI));
        put(w, p + "PORT", PI_MAVLINK_PORT, "the Pi's port " + PI_MAVLINK_PORT);
        put(w, p + "PROTOCOL", SERIAL_PROTOCOL_MAVLINK2, "MAVLink 2");
        return w;
    }

    /**
     * The plan against the board's parameters now: every wanted value that differs, the ones the board hides or lacks
     * apart, and any other output that would also steer, drive or move a switch switched off.
     */
    public static List<ArduPlan.Change> plan(Choices c, Map<String, Float> now) {
        Map<String, ArduPlan.Wanted> all = new LinkedHashMap<>(wanted(c));
        RoverOutputs o = c.outputs();
        for (int n = 1; n <= RoverOutputs.MAX_OUTPUT; n++) {
            if (o.uses(n)) continue;
            Float f = now.get("SERVO" + n + "_FUNCTION");
            if (f == null || !drives(Math.round(f))) continue;
            int fn = Math.round(f);
            put(all, "SERVO" + n + "_FUNCTION", FN_NONE, fn == FN_SCRIPT_3 ? "output " + n + ": off (the gear servo is removed)"
                    : "output " + n + ": off (" + what(fn) + " is on " + mapped(o, fn) + ")");
        }
        List<ArduPlan.Change> out = changes(all, now);
        // round 8 (the factory ArduRover in the simulator): it shows RC1_DZ 30 at its start - a start value it gives the
        // steering channel, not stored - and after the sticks moved (RCMAP) and a restart it read 0, so SETTINGS asked
        // again. When the plan moves the sticks, their dead zones are written (stored) even where they read the same.
        if (out.stream().anyMatch(x -> x.name().startsWith("RCMAP_"))) {
            for (int ch : new int[]{RC_STEERING, RC_THROTTLE}) {
                String n = "RC" + ch + "_DZ";
                Float have = now.get(n);
                if (have == null || out.stream().anyMatch(x -> x.name().equals(n))) continue;
                ArduPlan.Wanted w = all.get(n);
                out.add(new ArduPlan.Change(n, have, w.value(), w.why() + " (stored: its start value moves with RCMAP)", null, null));
            }
        }
        // round 8: the Pi keeps WP_SPEED at its share of the same limit (RoverDrive.CRUISE_SHARE) - that is already so,
        // else SETTINGS would ask again on every rover whose Pi has run, and the Pi would undo it at its next start
        Float wp = now.get("WP_SPEED");
        if (wp != null && ArduPlan.same(wp, (float) piCruiseMs(c))) out.removeIf(x -> x.name().equals("WP_SPEED"));
        return out;
    }

    /**
     * CALIBRATE's COMPASS OFF FOR NOW (round 8): every compass out of use, not only the first. A Pixhawk 6X has its own
     * compass beside the GPS's (the first rover: COMPASS_DEV_ID and COMPASS_DEV_ID2); with COMPASS_USE 0 alone ArduRover
     * skips the compass checks but its EKF takes the heading from the next compass in use - the Pixhawk's own,
     * uncalibrated (the simulator: "EKF3 IMU0 MAG1 initial yaw alignment complete").
     */
    public static Map<String, ArduPlan.Wanted> compassOff() {
        Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
        w.put("COMPASS_USE", new ArduPlan.Wanted(0, "compass off until it is calibrated outdoors"));
        w.put("COMPASS_USE2", new ArduPlan.Wanted(0, "the second compass (the Pixhawk's own) off too"));
        w.put("COMPASS_USE3", new ArduPlan.Wanted(0, "the third off too"));
        return w;
    }

    /** The WP_SPEED the Pi keeps for this limit (m/s): {@link de.droiddrone.rover.pi.RoverDrive#CRUISE_SHARE} of it. */
    public static double piCruiseMs(Choices c) {
        return c.autoLimitKmh() / 3.6 * de.droiddrone.rover.pi.RoverDrive.CRUISE_SHARE;
    }

    /** A function that moves the rover or one of its switches: only the map's output may have it. */
    static boolean drives(int function) {
        return function == FN_STEERING || function == FN_THROTTLE || function == FN_THROTTLE_LEFT || function == FN_THROTTLE_RIGHT
                || function == FN_SCRIPT_1 || function == FN_SCRIPT_2 || function == FN_SCRIPT_3;
    }

    private static String what(int function) {
        return switch (function) {
            case FN_STEERING -> "steering";
            case FN_SCRIPT_1 -> "front diff";
            case FN_SCRIPT_2 -> "rear diff";
            default -> "throttle";
        };
    }

    private static String mapped(RoverOutputs o, int function) {
        int out = switch (function) {
            case FN_STEERING -> o.steering();
            case FN_SCRIPT_1 -> o.frontDiff();
            case FN_SCRIPT_2 -> o.rearDiff();
            default -> o.throttle();
        };
        return "output " + out;
    }

    /** Wanted values against the board's: what changes, the hidden and missing ones apart (ArduPlan's Change). */
    public static List<ArduPlan.Change> changes(Map<String, ArduPlan.Wanted> wanted, Map<String, Float> now) {
        List<ArduPlan.Change> out = new ArrayList<>();
        for (Map.Entry<String, ArduPlan.Wanted> e : wanted.entrySet()) {
            Float have = now.get(e.getKey());
            float to = e.getValue().value();
            if (have != null && ArduPlan.same(have, to)) continue;
            String other = null, shownBy = null;
            if (have == null) {
                ArduNames.Alias a = ArduNames.alias(e.getKey());
                if (a != null && now.containsKey(a.name())) other = a.name();
                String en = shownBy(e.getKey());
                if (en != null && turnsOn(en, wanted, now)) shownBy = en;
            }
            out.add(new ArduPlan.Change(e.getKey(), have == null ? Float.NaN : have, to, e.getValue().why(), other, shownBy));
        }
        return out;
    }

    /** This enable is on, or is turned on by the plan and can be (its own enable on or turned on too). */
    private static boolean turnsOn(String en, Map<String, ArduPlan.Wanted> wanted, Map<String, Float> now) {
        Float enNow = now.get(en);
        ArduPlan.Wanted w = wanted.get(en);
        boolean onNow = enNow != null && enNow != 0, wantedOn = w != null && w.value() != 0;
        if (onNow && (w == null || wantedOn)) return true;
        if (!wantedOn) return false;
        if (enNow != null) return true; // on the board, turned on first
        String outer = shownBy(en);
        return outer != null && turnsOn(outer, wanted, now);
    }

    /** The enable whose 0 hides this parameter (ArduPilot hides a group while it is off), or null. */
    public static String shownBy(String name) {
        java.util.regex.Matcher m = NET_PORT.matcher(name);
        if (m.matches()) return m.group(2).equals("TYPE") ? "NET_ENABLE" : "NET_P" + m.group(1) + "_TYPE";
        if (name.startsWith("NET_") && !name.equals("NET_ENABLE")) return "NET_ENABLE";
        if (name.startsWith("MNT1_") && !name.equals("MNT1_TYPE")) return "MNT1_TYPE";
        if (name.startsWith("CAM1_") && !name.equals("CAM1_TYPE")) return "CAM1_TYPE";
        if (name.startsWith("SCR_") && !name.equals("SCR_ENABLE")) return "SCR_ENABLE";
        return ArduNames.shownBy(name); // BATT_* behind BATT_MONITOR (and the drones' AVD_*)
    }

    private static final Pattern NET_PORT = Pattern.compile("NET_P(\\d)_(\\w+)");

    /** The network's parameters: a board without Ethernet lacks them, and that blocks nothing (the Pi's USB cable then). */
    public static boolean network(String name) {
        return name.startsWith("NET_");
    }

    private static final Pattern RESTART = Pattern.compile(
            "RCMAP_\\w+|NET_\\w+|MNT1_TYPE|CAM1_TYPE|SCR_ENABLE|BRD_SAFETY\\w*|SERIAL\\d+_(?:PROTOCOL|BAUD)|BATT_MONITOR|FRAME_CLASS|MAV_SYSID");

    /** ArduRover uses this new value only after a restart (the Pixhawk reads it at start). */
    public static boolean needsRestart(String name) {
        return name != null && RESTART.matcher(name).matches();
    }

    /**
     * What keeps CONFIRM grey: a setting the board lacks with nothing standing for it - an older ArduRover (4.6 names) or
     * another vehicle's firmware. The network's are only noted (a board without Ethernet).
     */
    public static List<String> blocking(List<ArduPlan.Change> plan) {
        List<String> b = new ArrayList<>();
        for (ArduPlan.Change c : plan) {
            if (c.missing() && c.shownBy() == null && !network(c.name())) b.add(c.name());
        }
        return b;
    }

    /**
     * The plan's lines for CONFIRM: what this board lacks first (NOT SET), then the changes, those an enable shows, the
     * other version's names left out, and last what a restart is needed for.
     */
    public static List<String> lines(List<ArduPlan.Change> plan) {
        List<String> l = new ArrayList<>();
        for (ArduPlan.Change c : plan) {
            if (!c.missing() || c.shownBy() != null) continue;
            String en = shownBy(c.name());
            String why = c.other() != null ? "this firmware has " + c.other() + ": update ArduRover first"
                    : network(c.name()) ? "no Ethernet on this board" : "not on this board" + (en == null ? "" : " (" + en + " off)");
            l.add("NOT SET: " + c.name() + " - " + why + "  (" + c.why() + ")");
        }
        for (ArduPlan.Change c : plan) if (!c.missing()) l.add(c.line());
        for (ArduPlan.Change c : plan) {
            if (c.missing() && c.shownBy() != null) l.add(c.name() + " -> " + num(c.to()) + "  (" + c.why() + "; once " + c.shownBy() + " is on)");
        }
        Set<String> restart = new HashSet<>();
        for (ArduPlan.Change c : plan) if (c.writable() && needsRestart(c.name())) restart.add(c.name());
        if (!restart.isEmpty()) l.add("Then RESTART PIXHAWK: ArduRover uses " + restart.size() + " of these only after a restart.");
        return l;
    }

    /** Any of these written: the Pixhawk must restart before the rover is used. */
    public static boolean restartFor(List<String> written) {
        for (String n : written) if (needsRestart(n)) return true;
        return false;
    }

    /** "4S Li-ion 3300 mAh, outputs 1 steering, 2 throttle ..., fleet id 3". */
    public static String summary(Choices c) {
        return c.cells() + "S Li-ion " + c.capacityMah() + " mAh, outputs " + c.outputs().describe() + ", fleet id " + c.sysId();
    }

    private static void ip(Map<String, ArduPlan.Wanted> w, String prefix, int[] a, String why) {
        for (int i = 0; i < 4; i++) put(w, prefix + i, a[i], why);
    }

    static String dotted(int[] a) {
        return a[0] + "." + a[1] + "." + a[2] + "." + a[3];
    }

    private static void put(Map<String, ArduPlan.Wanted> w, String name, double value, String why) {
        w.put(name, new ArduPlan.Wanted((float) value, why));
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    static String num(float v) {
        if (Float.isNaN(v)) return "-";
        if (v == Math.rint(v) && Math.abs(v) < 1e7) return Long.toString((long) v);
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : String.format(Locale.ROOT, "%.1f", v);
    }
}
