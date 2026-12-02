package de.droiddrone.pc.setup.ardu;

import de.droiddrone.common.CellVolts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fleet PRD AP-7, AS-8, AS-9 (with FD-5, AP-5, RT-10, AL-15, AC-11): what Drone setup writes to an ArduPilot Copter for
 * DRAUPNE - built from the pilot's choices and what the flight controller has now, as a plan the pilot reads before
 * CONFIRM. Only the parameters that change are in it; each says why in a few words. A parameter this firmware doesn't
 * have is listed apart (an older ArduPilot) and never written.
 * <p>
 * The choices behind the numbers (ArduPilot Copter 4.6):
 * <ul>
 *   <li>Sticks come only as RC overrides from the phone (SYSID_MYGCS 255 = the phone's ground station id), no radio
 *       receiver: no radio failsafe (FS_THR_ENABLE 0); overrides never time out by themselves (RC_OVERRIDE_TIME -1) - the
 *       phone holds the sticks centred while its own link-loss rule runs, and ArduPilot's GCS failsafe (5 s without the
 *       phone's heartbeat: the app itself stopped) brings the drone home by RTL. The 5 s are a margin over the phone's
 *       1 Hz heartbeat on a busy USB link. In every mode (Q-30, 2026-11-25: FS_OPTIONS 0 - ArduPilot's default 16 lets
 *       it go on in the pilot's modes, POS HOLD, STABILIZE, ACRO, where it then did nothing; the pilot: ArduPilot's own
 *       failsafe first, the phone's only for what ArduPilot can't do).</li>
 *   <li>Battery never sends it home and never blocks arming (FD-5, AS-8): low = a warning only (BATT_FS_LOW_ACT 0) at
 *       3.2 V a cell; critical = LAND where it is (BATT_FS_CRT_ACT 1) at 3.0 V a cell - 3 % on the Li-ion curve
 *       ({@link CellVolts}); BATT_ARM_VOLT / BATT_ARM_MAH 0.</li>
 *   <li>No terrain data on the drone (RT-10): TERRAIN_ENABLE 0. Routes carry heights above sea level.</li>
 *   <li>RTL climbs straight up where it is (RTL_CONE_SLOPE 0; ArduPilot's 3 climbs less near home): a follower leaving
 *       the WEDGE goes straight up its own column (2026-11-25, Q-47). The same name in Copter 4.6 and 4.7.</li>
 *   <li>Crash check disarms (AL-15): FS_CRASH_CHECK 1; vibration failsafe on (FS_VIBE_ENABLE 1).</li>
 *   <li>GNSS lost (A5, AS-8): the EKF failsafe holds height and waits - FS_EKF_ACTION 2 (AltHold in a mode that needs a
 *       position; Copter 4.6 and 4.7 alike), not 1 (its default: LAND).</li>
 *   <li>Avoidance of the other DRAUPNE drones, given as ADSB_VEHICLE by the PC (AC-11, FD-8): AVD_ENABLE 1, stop and
 *       hold (AVD_F_ACTION 6 = hover) inside the PC's protection - 8 m sideways / 8 m height (AirParams radiusM / vertM;
 *       2026-11-25 WEDGE, Q-57: before, 10 / 10) - warn inside twice that, 16 m; 2026-12-01 (Q-111): it stops at 10 m
 *       sideways / 8 m in height (AirParams avoidXyM / avoidZM), outside the protection; ADSB_TYPE 1 takes the
 *       messages. It looks 5 s ahead (AVD_F_TIME, as the PC's ConflictPredictor; warns 10 s ahead) and flies on in its
 *       mode after a stop (AVD_F_RCVRY 1, not ArduPilot's RTL) - F-154. Not tried on a real drone.</li>
 *   <li>The arm switch (ArduPilot's RCx_OPTION 153) and the 6-position mode channel on the AUX channels DRAUPNE's
 *       radio mapping uses for ARM and the flight mode switch (frame channel = 4 + AUX).</li>
 * </ul>
 */
public final class ArduPlan {
    /** ArduPilot's arm / disarm switch function for an RCx_OPTION. */
    public static final int RC_OPTION_ARM_DISARM = 153;
    /**
     * Copter's flight modes on the mode switch by default, positions 1 to 6: ACRO, ACRO, STABILIZE, STABILIZE, POS HOLD,
     * POS HOLD (2026-11-24, the pilot: "Change the mode switch to be acro ..., stabilise, pos hold"). A 3-position switch
     * (about 1000 / 1500 / 2000 us) lands on positions 1, 4 and 6: ACRO down, STABILIZE in the middle, POS HOLD up; a
     * 2-position one on ACRO and POS HOLD. Before (GU-4): STABILIZE, ALT HOLD, LOITER. RTL and LAND are the OSD's buttons.
     * ACRO as Betaflight's acro: {@link #acro}.
     */
    public static final int[] DEFAULT_MODES = {1, 1, 0, 0, 16, 16};

    /**
     * The drones' speeds by default (2026-11-24, the pilot: "Increase the travel speed of the drones", "Increase the
     * ascent speed of the autolaunch"): routes and followers 25 m/s (WPNAV_SPEED; 20 that morning - FleetSpeeds, one table with the PC's model), climbs 5 m/s (WPNAV_SPEED_UP - a
     * reserve's launch climb too: the phone's GUIDED take-off climbs at it), descents 2.5 m/s. Before: 10, 2.5, 1.5.
     * 2026-11-26 (Q-98, the pilot: "Make the movement quicker"): descents 3 m/s.
     */
    public static final double CRUISE_MS = de.droiddrone.common.group.FleetSpeeds.FOLLOWER_TOP_MS,
            CLIMB_MS = de.droiddrone.common.group.FleetSpeeds.CLIMB_MS, DESCENT_MS = de.droiddrone.common.group.FleetSpeeds.DESCENT_MS;
    /**
     * 2026-11-26 (Q-98): the climbs' and descents' acceleration (m/s/s, WPNAV_ACCEL_Z; 4.7: WP_ACC_Z) - GUIDED's and
     * AUTO's height changes start and stop at it. ArduPilot's own 1 m/s/s: the lab's joins came down the BACK shaft and up
     * their columns at 3.5 m/s at the most on a 20 m step (5 s to speed, 5 s to a stop). FleetSpeeds, one table with the
     * PC's model (VirtualCopter.brakingAsArduPilot).
     */
    public static final double CLIMB_ACCEL_MS2 = de.droiddrone.common.group.FleetSpeeds.VERT_ACCEL_MS2;
    /**
     * The pilot's own LOITER / POS HOLD top speed, and RTL's (m/s); before: ArduPilot's own (12.5, the route speed).
     * 2026-11-24: the lead's no faster than the group follows it (FleetSpeeds.LEAD_TOP_MS, 15; the pilot's 70 km/h
     * formation is not there yet - AirParams.defaults) - one table with the PC's model and the phone (FleetSpeeds).
     */
    public static final double LOITER_MS = de.droiddrone.common.group.FleetSpeeds.LEAD_TOP_MS,
            RTL_MS = de.droiddrone.common.group.FleetSpeeds.RTL_MS;
    /**
     * Route acceleration (m/s/s): 20 m/s within 5 s (ArduPilot's 2.5 took 8 s and 80 m to get there). The group's own
     * limit stays under it (AirParams.accelMs2), so the followers keep up.
     */
    public static final double ROUTE_ACCEL_MS2 = 4;
    /**
     * Top lean in the self-levelling modes and routes (deg; ACRO has none). The lean sets the top speed: SITL's quad,
     * drag-limited, flew 10.7 m/s at ArduPilot's 30 deg and 13.0 m/s at 45 deg (2026-11-24, a 2 km GUIDED leg with
     * WPNAV_SPEED 20) - 20 m/s would take over 60 deg. 45 deg, as most tuned copters; a real drone's top speed is its
     * own (WPNAV_SPEED 20 is the cap, not a promise).
     */
    public static final double LEAN_MAX_DEG = 45;

    /** The pilot's choices for one drone. */
    public record Choices(int sysId, int cells, int capacityMah, int armAux, int modeAux, int[] flightModes,
                          double rtlAltM, double cruiseMs, double climbMs, double descentMs, boolean avoidance) {
        public static Choices defaults(int sysId) {
            return new Choices(sysId, 4, 3000, 1, 2, DEFAULT_MODES.clone(), 30, CRUISE_MS, CLIMB_MS, DESCENT_MS, true);
        }
    }

    /**
     * ACRO made as close to Betaflight's acro as ArduPilot goes (the pilot: rates, no self-levelling, air mode).
     * Betaflight's defaults (RC rate 1.0, super rate 0.7, no expo) give 670 deg/s at full stick and 200 deg/s per stick
     * at the centre: ArduPilot's expo curve x(1 - e) + e x^3 with e = 0.7 has the same centre slope (0.3 of the top)
     * and within 3 % of it at half stick. Yaw 400 deg/s, expo 0.5 (the centre as Betaflight's). No trainer: nothing
     * levels it or limits the lean. Air mode in ACRO: the PIDs work at zero throttle. No smoothing of the rate input
     * (Betaflight's sticks go straight to the rate loop).
     */
    static void acro(Map<String, Wanted> w) {
        put(w, "ACRO_RP_RATE", 670, "ACRO roll/pitch 670 deg/s (Betaflight's)");
        put(w, "ACRO_RP_EXPO", 0.7, "ACRO centre as Betaflight's super rate");
        put(w, "ACRO_Y_RATE", 400, "ACRO yaw 400 deg/s");
        put(w, "ACRO_Y_EXPO", 0.5, "ACRO yaw centre as Betaflight's");
        put(w, "ACRO_TRAINER", 0, "ACRO: no levelling, no lean limit");
        put(w, "ACRO_OPTIONS", 1, "ACRO air mode");
        put(w, "ACRO_RP_RATE_TC", 0, "ACRO sticks unsmoothed");
        put(w, "ACRO_Y_RATE_TC", 0, "ACRO yaw unsmoothed");
    }

    /**
     * One parameter that changes: its value now (NaN: the firmware has none), the new one, and why. For one the firmware
     * lacks: other - its other version's name, which the firmware has (this one is left out); shownBy - the enable that
     * shows it, on now or written first by this plan (Drone setup looks for it again then).
     */
    public record Change(String name, float now, float to, String why, String other, String shownBy) {
        public Change(String name, float now, float to, String why) {
            this(name, now, to, why, null, null);
        }

        public boolean missing() {
            return Float.isNaN(now);
        }

        /** Written: on the board now, or shown by an enable before it is written. */
        public boolean writable() {
            return !missing() || shownBy != null;
        }

        /** Missing with nothing to stand for it: not set on this board at all. */
        public boolean notSet() {
            return missing() && other == null && shownBy == null;
        }

        /** "RTL_ALT 1500 -> 3000  (come home 30 m up)" */
        public String line() {
            return name + " " + num(now) + " -> " + num(to) + "  (" + why + ")";
        }
    }

    private ArduPlan() {
    }

    /** What the choices want, in the order it is written (identity first, then the rest), with the reason. */
    public static Map<String, Wanted> wanted(Choices c) {
        Map<String, Wanted> w = new LinkedHashMap<>();
        put(w, "SYSID_THISMAV", c.sysId(), "this drone's own id in the fleet");
        put(w, "SYSID_MYGCS", 255, "sticks only from DRAUPNE's drone app");
        // sticks and failsafes
        put(w, "FS_THR_ENABLE", 0, "no radio receiver: the drone app is the radio");
        put(w, "RC_OVERRIDE_TIME", -1, "sticks held by the drone app, never timed out");
        put(w, "FS_GCS_ENABLE", 1, "drone app stopped: RTL");
        put(w, "FS_GCS_TIMEOUT", 5, "5 s without the drone app's heartbeat");
        // Q-30 (2026-11-25, the pilot: "write"; checked on the lab's 4.7.3 first: its default is 16, bit 4 "continue in
        // pilot controlled modes on GCS failsafe" - the phone app stopped while flown in POS HOLD and nothing happened)
        put(w, "FS_OPTIONS", 0, "drone app stopped: RTL in every mode");
        put(w, "FS_CRASH_CHECK", 1, "crash: disarm");
        put(w, "FS_VIBE_ENABLE", 1, "vibration failsafe on");
        put(w, "FS_EKF_ACTION", 2, "GNSS lost: hold height, wait (A5)");
        // battery: warnings only, LAND at 3 %
        double low = CellVolts.LOW * c.cells(), crit = 3.0 * c.cells();
        put(w, "BATT_CAPACITY", c.capacityMah(), "pack size");
        put(w, "BATT_LOW_VOLT", round2(low), "warn at 3.2 V a cell");
        put(w, "BATT_CRT_VOLT", round2(crit), "3 % (3.0 V a cell)");
        put(w, "BATT_FS_LOW_ACT", 0, "low battery: a warning only");
        put(w, "BATT_FS_CRT_ACT", 1, "3 %: land where it is");
        put(w, "BATT_ARM_VOLT", 0, "battery never blocks arming");
        put(w, "BATT_ARM_MAH", 0, "battery never blocks arming");
        // routes
        put(w, "TERRAIN_ENABLE", 0, "no terrain data on the drone");
        put(w, "RTL_ALT", Math.round(c.rtlAltM() * 100), "come home " + Math.round(c.rtlAltM()) + " m up");
        put(w, "RTL_ALT_TYPE", 0, "home height above take-off");
        put(w, "RTL_CONE_SLOPE", 0, "RTL climbs straight up"); // WEDGE (Q-47): its own column, never toward home
        put(w, "RALLY_INCL_HOME", 0, "RTL to its own rally point when it has one (AC-10)");
        put(w, "WPNAV_SPEED", Math.round(c.cruiseMs() * 100), "route speed " + fmt(c.cruiseMs()) + " m/s");
        put(w, "WPNAV_SPEED_UP", Math.round(c.climbMs() * 100), "climb " + fmt(c.climbMs()) + " m/s");
        put(w, "WPNAV_SPEED_DN", Math.round(c.descentMs() * 100), "descend " + fmt(c.descentMs()) + " m/s");
        put(w, "WPNAV_ACCEL", Math.round(ROUTE_ACCEL_MS2 * 100), "speeds up at " + fmt(ROUTE_ACCEL_MS2) + " m/s/s");
        // Q-98 (2026-11-26): the height changes' start and stop - a join's shaft and column, the wave's step down
        put(w, "WPNAV_ACCEL_Z", Math.round(CLIMB_ACCEL_MS2 * 100), "climb/descent speeds up at " + fmt(CLIMB_ACCEL_MS2) + " m/s/s");
        put(w, "LOIT_SPEED", Math.round(LOITER_MS * 100), "POS HOLD / LOITER " + fmt(LOITER_MS) + " m/s");
        put(w, "RTL_SPEED", Math.round(RTL_MS * 100), "RTL " + fmt(RTL_MS) + " m/s");
        put(w, "ANGLE_MAX", Math.round(LEAN_MAX_DEG * 100), "lean up to " + fmt(LEAN_MAX_DEG) + " deg (for the speeds)");
        acro(w);
        // switches
        int modeAux = modeAuxBeside(c.armAux(), c.modeAux()); // never ARM and the modes on one channel
        int armCh = 4 + c.armAux(), modeCh = 4 + modeAux;
        put(w, "RC" + armCh + "_OPTION", RC_OPTION_ARM_DISARM, "ARM on AUX" + c.armAux());
        put(w, "FLTMODE_CH", modeCh, "mode switch on AUX" + modeAux);
        int[] modes = c.flightModes();
        for (int i = 0; i < 6 && i < modes.length; i++) put(w, "FLTMODE" + (i + 1), modes[i], "mode switch position " + (i + 1));
        // the others, kept apart
        if (c.avoidance()) {
            put(w, "ADSB_TYPE", 1, "other DRAUPNE drones as traffic");
            put(w, "AVD_ENABLE", 1, "avoid other DRAUPNE drones");
            put(w, "AVD_F_ACTION", 6, "too close: stop and hold");
            // 2026-11-25 WEDGE (Q-57): the PC's own protection, 8 m sideways and 8 m in height; warned at twice that
            // 2026-12-01 (Q-111): stopped outside the protection - 10 m sideways, 8 m in height (AirParams.avoidXyM / avoidZM:
            // the margins the wedge's spacing allows). Before, at the protection itself, 8 / 8
            de.droiddrone.pc.air.AirParams air = de.droiddrone.pc.air.AirParams.defaults();
            put(w, "AVD_F_DIST_XY", air.avoidXyM(), fmt(air.avoidXyM()) + " m sideways");
            put(w, "AVD_F_DIST_Z", air.avoidZM(), fmt(air.avoidZM()) + " m in height");
            put(w, "AVD_W_DIST_XY", 2 * air.radiusM(), "warn at " + fmt(2 * air.radiusM()) + " m");
            put(w, "AVD_W_DIST_Z", 2 * air.vertM(), "warn at " + fmt(2 * air.vertM()) + " m");
            // F-154 (2026-11-25, the pilot's lab test): ArduPilot's own 30 s look-ahead read any drift between drones
            // in the group's 20 m cells as a collision - stopped 22 - 67 m apart, then sent home (its recovery: RTL).
            // The PC's model of it (ConflictPredictor, VirtualAirspace) looks 5 s ahead and flies on after
            put(w, "AVD_F_TIME", de.droiddrone.pc.air.ConflictPredictor.HORIZON_S, "look 5 s ahead");
            put(w, "AVD_W_TIME", 10, "warn 10 s ahead");
            put(w, "AVD_F_RCVRY", 1, "after a stop: fly on in its mode");
        }
        return w;
    }

    /** One wanted value and its reason. */
    public record Wanted(float value, String why) {
    }

    /**
     * The plan: every wanted value that differs from the flight controller's (more than its float rounding), and the
     * ones it lacks, apart. The arm channel's other functions on the same channel are not touched.
     */
    public static List<Change> plan(Choices c, Map<String, Float> now) {
        return plan(c, Map.of(), now);
    }

    /**
     * With more wanted values (fleet AS-11: frame and board turn carried from Betaflight), after the choices'. An arm
     * switch left on another channel by an earlier setup or Mission Planner (ARM moved to another AUX, or the mode
     * switch now on its channel: every flip of it would arm or disarm) is taken off.
     */
    public static List<Change> plan(Choices c, Map<String, Wanted> extra, Map<String, Float> now) {
        Map<String, Wanted> all = new LinkedHashMap<>(wanted(c));
        int armCh = 4 + c.armAux(), modeCh = 4 + modeAuxBeside(c.armAux(), c.modeAux());
        for (int n = 1; n <= 16; n++) {
            Float o = now.get("RC" + n + "_OPTION");
            if (o == null || n == armCh || !armFunction(Math.round(o))) continue;
            put(all, "RC" + n + "_OPTION", 0, n == modeCh ? "no ARM on the mode switch" : "old ARM switch off");
        }
        // the pitch stick: ArduPilot takes the LOWER value as forward (nose down), DRAUPNE sends sticks as Betaflight
        // does (forward higher) - unreversed, pushing forward raised the nose and the drone flew backwards (SITL lab,
        // 2026-11-24: channel 2 at 2000, ArduPilot's wanted pitch +20 deg). On whichever channel the board has pitch.
        Float pitchMap = now.get("RCMAP_PITCH");
        int pitchCh = pitchMap == null || pitchMap < 1 || pitchMap > 16 ? 2 : Math.round(pitchMap);
        put(all, "RC" + pitchCh + "_REVERSED", 1, "pitch stick forward = nose down (DRAUPNE's sticks are Betaflight's way)");
        all.putAll(extra);
        return changes(all, now);
    }

    /** ArduPilot's arm switch functions: ARM/DISARM (153), with AirMode (154), and 4.1's ArmDisarm (41). */
    static boolean armFunction(int option) {
        return option == RC_OPTION_ARM_DISARM || option == 154 || option == 41;
    }

    /**
     * The mode switch's AUX beside the ARM switch's: the one asked for, or another when both would be one channel (an
     * ARM carried from Betaflight on the AUX this PC's radio has the modes on) - AUX2, or AUX3 when ARM is on AUX2.
     */
    public static int modeAuxBeside(int armAux, int modeAux) {
        return modeAux != armAux ? modeAux : armAux == 2 ? 3 : 2;
    }

    /** Any set of wanted values (AS-6 ports, AS-7 tuning) against the FC's: what changes, the missing ones kept apart. */
    public static List<Change> changes(Map<String, Wanted> wanted, Map<String, Float> now) {
        Map<String, Wanted> all = ArduNames.withAliases(wanted); // Copter 4.7's names beside 4.6's: the board has one
        List<Change> out = new ArrayList<>();
        for (Map.Entry<String, Wanted> e : all.entrySet()) {
            Float have = now.get(e.getKey());
            float to = e.getValue().value();
            if (have != null && same(have, to)) continue;
            String other = null, shownBy = null;
            if (have == null) {
                ArduNames.Alias a = ArduNames.alias(e.getKey());
                if (a != null && now.containsKey(a.name())) other = a.name();
                String en = ArduNames.shownBy(e.getKey());
                // its enable on the board and on, or turned on by this plan first: it shows then
                Wanted turnOn = en == null ? null : all.get(en);
                Float enNow = en == null ? null : now.get(en);
                if (en != null && enNow != null && (enNow != 0 || turnOn != null && turnOn.value() != 0)) shownBy = en;
            }
            out.add(new Change(e.getKey(), have == null ? Float.NaN : have, to, e.getValue().why(), other, shownBy));
        }
        return out;
    }

    /** Equal as ArduPilot stores it: integers exactly, the rest to 1/1000. */
    public static boolean same(float a, float b) {
        return Math.abs(a - b) <= Math.max(1e-3f, Math.abs(b) * 1e-6f);
    }

    /**
     * The plan's lines for CONFIRM: what nothing on this board stands for first (NOT SET - a failsafe or the avoidance
     * missing is never silent), then the changes, those an enable shows, and last the other version's names left out.
     */
    public static List<String> lines(List<Change> plan) {
        List<String> l = new ArrayList<>();
        java.util.Set<String> said = new java.util.HashSet<>();
        for (Change c : plan) {
            if (!c.notSet() || said.contains(c.name())) continue;
            ArduNames.Alias a = ArduNames.alias(c.name());
            if (a != null) said.add(a.name());
            String en = ArduNames.shownBy(c.name());
            l.add("NOT SET: " + c.name() + (a == null ? "" : " / " + a.name()) + " - not on this board" + (en == null ? "" : " (" + en + " off)")
                    + "  (" + c.why() + ")");
        }
        for (Change c : plan) if (!c.missing()) l.add(c.line());
        for (Change c : plan) if (c.missing() && c.shownBy() != null) l.add(c.name() + " -> " + num(c.to()) + "  (" + c.why() + "; once " + c.shownBy() + " is on)");
        for (Change c : plan) if (c.missing() && c.other() != null && c.shownBy() == null) l.add(c.name() + " - this firmware has " + c.other() + ", left out");
        return l;
    }

    private static void put(Map<String, Wanted> w, String name, double value, String why) {
        w.put(name, new Wanted((float) value, why));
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
