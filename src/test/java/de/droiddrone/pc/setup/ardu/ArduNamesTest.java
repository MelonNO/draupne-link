package de.droiddrone.pc.setup.ardu;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** ArduPilot 4.6 / 4.7 names, units and the parameters an enable shows (SitlParamNamesTest checks them on real 4.7.3). */
class ArduNamesTest {
    /** A board as Copter 4.7 has it: the new names, the avoidance off (its AVD_* hidden). */
    static Map<String, Float> copter47() {
        Map<String, Float> p = new HashMap<>();
        for (Map.Entry<String, ArduPlan.Wanted> e : ArduPlan.wanted(ArduPlan.Choices.defaults(1)).entrySet()) p.put(e.getKey(), 0f);
        for (String old : ArduNames.RENAMED_47.keySet()) p.remove(old);
        p.put("MAV_SYSID", 1f);
        p.put("MAV_GCS_SYSID", 255f);
        p.put("RTL_ALT_M", 15f);
        p.put("WP_SPD", 10f);
        p.put("WP_SPD_UP", 2.5f);
        p.put("WP_SPD_DN", 1.5f);
        p.put("WP_ACC", 2.5f);          // 4.7.3's defaults (2026-11-24: Drone setup sets them)
        p.put("WP_ACC_Z", 1f);          // 4.7.3's default (2026-11-26, Q-98: Drone setup sets it)
        p.put("LOIT_SPEED_MS", 12.5f);
        p.put("RTL_SPEED_MS", 0f);
        p.put("ATC_ANGLE_MAX", 30f);
        p.keySet().removeIf(k -> k.startsWith("AVD_") && !k.equals("AVD_ENABLE"));
        // the stick map and the channels' reversal, as every board has them (the plan reverses the pitch channel)
        p.put("RCMAP_PITCH", 2f);
        for (int n = 1; n <= 16; n++) p.put("RC" + n + "_REVERSED", 0f);
        return p;
    }

    /**
     * F-154 (2026-11-25, the pilot's lab test): ArduPilot's own 30 s look-ahead stopped drones of one group 22 - 67 m
     * apart and sent one home. Drone setup has it look as far ahead as the PC's model of it, and fly on after a stop.
     */
    @Test
    void theAvoidanceLooksAsFarAheadAsThePcsModelAndFliesOnAfterAStop() {
        Map<String, ArduPlan.Wanted> w = ArduPlan.wanted(ArduPlan.Choices.defaults(1));
        assertEquals((float) de.droiddrone.pc.air.ConflictPredictor.HORIZON_S, w.get("AVD_F_TIME").value(), 1e-4);
        assertTrue(w.get("AVD_W_TIME").value() >= w.get("AVD_F_TIME").value(), "warned before it stops");
        assertEquals(1f, w.get("AVD_F_RCVRY").value(), "fly on in its mode, not RTL");
    }

    /**
     * 2026-11-25 WEDGE (Q-57, Q-47): ArduPilot's own avoidance stops inside the PC's protection - 8 m sideways, 8 m in
     * height - and warns at twice that; RTL climbs straight up where it is (a follower leaves the wedge up its own
     * column). RTL_CONE_SLOPE is one name in 4.6 and 4.7 (the lab's 4.7.3 has it; ArduPilot's default 3).
     */
    @Test
    void theAvoidanceStopsInsideThePcsProtectionAndRtlClimbsStraightUp() {
        Map<String, ArduPlan.Wanted> w = ArduPlan.wanted(ArduPlan.Choices.defaults(1));
        de.droiddrone.pc.air.AirParams air = de.droiddrone.pc.air.AirParams.defaults();
        // 2026-12-01 (Q-111): it stops outside the protection - 10 m sideways (2 m over it), 8 m in height. Before, 8 / 8
        assertEquals(10f, w.get("AVD_F_DIST_XY").value());
        assertEquals(8f, w.get("AVD_F_DIST_Z").value());
        assertEquals(16f, w.get("AVD_W_DIST_XY").value());
        assertEquals(16f, w.get("AVD_W_DIST_Z").value());
        assertEquals((float) air.avoidXyM(), w.get("AVD_F_DIST_XY").value(), "the PC's protection radius and its margin");
        assertEquals((float) air.avoidZM(), w.get("AVD_F_DIST_Z").value(), "the PC's vertical protection and its margin");
        assertTrue(air.avoidXyM() > air.radiusM() && air.avoidZM() >= air.vertM(), "never inside the protection");
        // 2026-12-01 (Q-111): never over the wedge's own spacing - the height step (layerM, 10 m) and the neighbours a rank
        // apart, hypot(cell, back) (14.1 m): over the step, followers in their places stopped each other (the model: 40 - 91
        // stops in 350 s of FOLLOW GROUP at 12 / 12)
        assertTrue(air.avoidZM() < air.layerM(), "under the wedge's height step: " + air.avoidZM());
        assertTrue(air.avoidXyM() < Math.hypot(air.cellM(), air.backM()), "under the neighbours' distance: " + air.avoidXyM());
        assertEquals(0f, w.get("RTL_CONE_SLOPE").value(), "straight up");
        assertNull(ArduNames.alias("RTL_CONE_SLOPE"), "not renamed in 4.7");
        assertNull(ArduNames.shownBy("RTL_CONE_SLOPE"), "always there");
        Map<String, Float> p = copter47();
        p.put("RTL_CONE_SLOPE", 3f);
        List<String> lines = ArduPlan.lines(ArduPlan.plan(ArduPlan.Choices.defaults(1), p));
        assertTrue(lines.contains("RTL_CONE_SLOPE 3 -> 0  (RTL climbs straight up)"), String.join(" | ", lines));
        assertTrue(lines.contains("AVD_F_DIST_XY -> 10  (10 m sideways; once AVD_ENABLE is on)"), String.join(" | ", lines)); // Q-111
        assertTrue(lines.contains("AVD_W_DIST_Z -> 16  (warn at 16 m; once AVD_ENABLE is on)"), String.join(" | ", lines));
    }

    /**
     * Q-30 (2026-11-25, the pilot: "write" - ArduPilot's own failsafe first): the lab's Copter 4.7.3 has FS_OPTIONS 16 by
     * default, its GCS failsafe going on in the pilot's modes - the phone app stopped in POS HOLD and nothing happened.
     * Drone setup writes 0: RTL in every mode.
     */
    @Test
    void thePhoneAppStoppedSendsItHomeInEveryMode() {
        Map<String, ArduPlan.Wanted> w = ArduPlan.wanted(ArduPlan.Choices.defaults(1));
        assertEquals(1f, w.get("FS_GCS_ENABLE").value(), "RTL");
        assertEquals(0f, w.get("FS_OPTIONS").value(), "no bit 4 (16): in the pilot's modes too");
        List<String> lines = ArduPlan.lines(ArduPlan.plan(ArduPlan.Choices.defaults(1), copter47WithFsOptions16()));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("FS_OPTIONS 16 -> 0")), String.join(" | ", lines));
    }

    private static Map<String, Float> copter47WithFsOptions16() {
        Map<String, Float> p = copter47();
        p.put("FS_OPTIONS", 16f);
        return p;
    }

    /**
     * Q-98 (2026-11-26, the pilot: "Make the movement quicker"): Drone setup writes the followers' climbs at 5 m/s, their
     * descents at 3 m/s and both's acceleration at 2.5 m/s/s - ArduPilot's own 1 m/s/s made every step of a join (down
     * the BACK shaft, up its column) slow to start and slow to stop. The numbers the PC's model flies (FleetSpeeds), in
     * both firmwares' names; the SITL lab's drones get them from this plan (SitlLab).
     */
    @Test
    void droneSetupWritesTheQuickerClimbsAndDescents() {
        Map<String, ArduPlan.Wanted> w = ArduPlan.wanted(ArduPlan.Choices.defaults(1));
        assertEquals(500f, w.get("WPNAV_SPEED_UP").value(), "climb 5 m/s");
        assertEquals(300f, w.get("WPNAV_SPEED_DN").value(), "descend 3 m/s");
        assertEquals(250f, w.get("WPNAV_ACCEL_Z").value(), "speeding up and braking at 2.5 m/s/s");
        assertEquals((float) (de.droiddrone.common.group.FleetSpeeds.CLIMB_MS * 100), w.get("WPNAV_SPEED_UP").value(), "the model's climb");
        assertEquals((float) (de.droiddrone.common.group.FleetSpeeds.DESCENT_MS * 100), w.get("WPNAV_SPEED_DN").value(), "the model's descent");
        assertEquals((float) (de.droiddrone.common.group.FleetSpeeds.VERT_ACCEL_MS2 * 100), w.get("WPNAV_ACCEL_Z").value());
        assertEquals(de.droiddrone.common.group.FleetSpeeds.VERT_ACCEL_MS2, new de.droiddrone.pc.air.virt.VirtualCopter("X", 0, 0, 100, 0, 1)
                .brakingAsArduPilot().accelU, 1e-9, "the model brakes its height changes as the drones are set");
        // on Copter 4.7 (the lab's 4.7.3): its own names, in m/s and m/s/s
        List<String> lines = ArduPlan.lines(ArduPlan.plan(ArduPlan.Choices.defaults(1), copter47()));
        assertTrue(lines.contains("WP_SPD_UP 2.50 -> 5  (climb 5 m/s (Copter 4.7))"), String.join(" | ", lines));
        assertTrue(lines.contains("WP_SPD_DN 1.50 -> 3  (descend 3 m/s (Copter 4.7))"), String.join(" | ", lines));
        assertTrue(lines.contains("WP_ACC_Z 1 -> 2.50  (climb/descent speeds up at 2.5 m/s/s (Copter 4.7))"), String.join(" | ", lines));
        assertTrue(lines.contains("WPNAV_ACCEL_Z - this firmware has WP_ACC_Z, left out"), String.join(" | ", lines));
        assertEquals(1f, ArduNames.value(Map.of("WP_ACC_Z", 0.01f), "WPNAV_ACCEL_Z"), 1e-4, "read in the 4.6 name's cm/s/s");
    }

    @Test
    void the47NamesGoBesideThe46OnesInTheirOwnUnits() {
        Map<String, ArduPlan.Wanted> w = ArduNames.withAliases(ArduPlan.wanted(ArduPlan.Choices.defaults(7)));
        assertEquals(7f, w.get("MAV_SYSID").value());
        assertEquals(255f, w.get("MAV_GCS_SYSID").value());
        assertEquals(30f, w.get("RTL_ALT_M").value(), 1e-4, "3000 cm = 30 m");
        assertEquals(25f, w.get("WP_SPD").value(), 1e-4, "2500 cm/s = 25 m/s (followers' top speed, 2026-11-24)");
        assertEquals(5f, w.get("WP_SPD_UP").value(), 1e-4);
        assertEquals(3f, w.get("WP_SPD_DN").value(), 1e-4, "300 cm/s = 3 m/s (2026-11-26, Q-98)");
        assertEquals(4f, w.get("WP_ACC").value(), 1e-4, "400 cm/s/s = 4 m/s/s");
        assertEquals(2.5f, w.get("WP_ACC_Z").value(), 1e-4, "250 cm/s/s = 2.5 m/s/s (Q-98)");
        assertEquals(15f, w.get("LOIT_SPEED_MS").value(), 1e-4, "1500 cm/s = 15 m/s");
        assertEquals(15f, w.get("RTL_SPEED_MS").value(), 1e-4);
        assertEquals(45f, w.get("ATC_ANGLE_MAX").value(), 1e-4, "4500 cdeg = 45 deg");
        assertEquals(670f, w.get("ACRO_RP_RATE").value(), "ACRO's names: the same in 4.6 and 4.7");
        Map<String, ArduPlan.Wanted> t = ArduNames.withAliases(ArduTuning.wanted(new ArduTuning.Choice(ArduTuning.Frame.AP_X, ArduTuning.Size.FIVE, 4, 0)));
        assertEquals(t.get("ATC_ACCEL_R_MAX").value() / 100, t.get("ATC_ACC_R_MAX").value(), 1e-3, "cdeg/s/s -> deg/s/s");
        assertEquals(1500f, ArduNames.value(Map.of("RTL_ALT_M", 15f), "RTL_ALT"), 1e-3, "read in the 4.6 name's units");
        assertEquals(3f, ArduNames.value(Map.of("MAV_SYSID", 3f), "SYSID_THISMAV"));
        assertNull(ArduNames.value(Map.of(), "SYSID_THISMAV"));
    }

    @Test
    void on47TheOldNamesAreLeftOutTheAvoidanceShowsOnceOnAndNothingIsSilentlyUnset() {
        List<ArduPlan.Change> plan = ArduPlan.plan(ArduPlan.Choices.defaults(5), copter47());
        List<String> lines = ArduPlan.lines(plan);
        assertTrue(lines.stream().noneMatch(l -> l.startsWith("NOT SET")), String.join("\n", lines));
        assertTrue(lines.contains("SYSID_THISMAV - this firmware has MAV_SYSID, left out"), String.join("\n", lines));
        assertTrue(lines.contains("MAV_SYSID 1 -> 5  (this drone's own id in the fleet (Copter 4.7))"), String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("RTL_ALT_M 15 -> 30")), String.join("\n", lines));
        assertTrue(lines.contains("AVD_F_ACTION -> 6  (too close: stop and hold; once AVD_ENABLE is on)"), String.join("\n", lines));
        ArduPlan.Change old = plan.stream().filter(c -> c.name().equals("RTL_ALT")).findFirst().orElseThrow();
        assertFalse(old.writable(), "the 4.6 name is never written to a 4.7 board");
        assertTrue(plan.stream().filter(c -> c.name().equals("AVD_F_DIST_XY")).findFirst().orElseThrow().writable());
    }

    @Test
    void aSafetyParameterNothingStandsForIsSaidFirst() {
        Map<String, Float> p = copter47();
        p.remove("AVD_ENABLE"); // a firmware built without avoidance
        p.remove("FS_EKF_ACTION");
        List<String> lines = ArduPlan.lines(ArduPlan.plan(ArduPlan.Choices.defaults(5), p));
        assertTrue(lines.get(0).startsWith("NOT SET: "), lines.get(0));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("NOT SET: FS_EKF_ACTION")), String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("NOT SET: AVD_F_ACTION") && l.contains("(AVD_ENABLE off)")) || lines.stream().anyMatch(l -> l.startsWith("NOT SET: AVD_F_ACTION")),
                String.join("\n", lines));
        p.put("BATT_MONITOR", 0f);
        p.keySet().removeIf(k -> k.startsWith("BATT_") && !k.equals("BATT_MONITOR"));
        lines = ArduPlan.lines(ArduPlan.plan(ArduPlan.Choices.defaults(5), p));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("NOT SET: BATT_FS_CRT_ACT") && l.contains("(BATT_MONITOR off)")), String.join("\n", lines));
    }
}
