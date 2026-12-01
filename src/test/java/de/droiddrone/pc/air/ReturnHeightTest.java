package de.droiddrone.pc.air;

import de.droiddrone.common.group.ExitPlan;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-216 (2026-11-26, ArduPilot's logs of the pilot's session): every follower's return height (RTL_ALT_M, from its exit
 * plan) climbed about 2.5 m/s to 280 - 320 m while the drones hovered at 70 m - an RTL then would have climbed far over
 * the 160 m ceiling. The plans' top took every member's height: one flying its exit plan's RTL while still heard (its
 * phone not hearing the PC) climbed to its plan's return height, the next set was over that, and so on. Now the return
 * heights stand on the group's real top - down as well as up (Q-92: it follows the lead) - never under its own layers
 * and, where they fit, never over the ceiling. The PC's group controller alone, places made up, three followers as that
 * day.
 */
class ReturnHeightTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = Groups.GROUND;
    final AirParams p = Groups.params();
    /** F-216's hysteresis (GroupController.RETURN_TOP_BAND_M), written out: the return heights' top moves by more than this. */
    static final double BAND_M = 3;

    private static Map<String, Double> batteries(int n) {
        Map<String, Double> b = new LinkedHashMap<>();
        for (int i = 1; i <= n; i++) b.put(String.format("F%02d", i), 40.0 + 5 * i);
        return b;
    }

    /** Every follower in its place and flying its orders, heard now - but one (climber, NaN: none) climbing on its own at alt. */
    private static Map<String, GroupController.Report> reports(GroupController g, long now, String climber, double alt) {
        Map<String, GroupController.Report> out = new LinkedHashMap<>();
        for (String id : g.members().keySet()) {
            double[] at = g.cellPlace(id);
            if (at == null) continue;
            boolean own = id.equals(climber);
            out.put(id, new GroupController.Report(id, new V2(at[0], at[1]), own ? alt : at[2], V2.ZERO, own ? 2.5 : 0, 80, true, 0, now,
                    !own, false, GROUND));
        }
        return out;
    }

    private static GroupController.Report lead(double alt, long now) {
        return new GroupController.Report("LEAD", new V2(0, Groups.LEAD_N), alt, V2.ZERO, 0, 80, true, 0, now, true, false, GROUND);
    }

    /** {lowest, highest} return height (AMSL) of a set. */
    private static double[] range(Map<String, ExitPlan> plans) {
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (ExitPlan pl : plans.values()) {
            lo = Math.min(lo, GROUND + pl.returnAltRelM);
            hi = Math.max(hi, GROUND + pl.returnAltRelM);
        }
        return new double[]{lo, hi};
    }

    @Test
    void aDroneClimbingOnItsOwnRaisesNobodysReturnHeight() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(3), V2.ZERO, new V2(-600, 0));
        double pointAlt = g.rankAmsl(0), ceiling = GROUND + GroupDesign.ceiling(p);
        String climber = "F03";
        double from = g.cellPlace(climber)[2];
        double worst = -Double.MAX_VALUE, lowest = Double.MAX_VALUE;
        int sets = 0;
        for (long t = 0; t <= 120_000; t += 200) { // two minutes of its RTL climbing at ArduPilot's 2.5 m/s: to 370 m
            GroupController.Out out = g.tick(t, reports(g, t, climber, from + 2.5 * t / 1000.0), lead(pointAlt, t), List.of(), V2.ZERO);
            if (out.plans() == null) continue;
            sets++;
            double[] r = range(out.plans());
            lowest = Math.min(lowest, r[0]);
            worst = Math.max(worst, r[1]);
        }
        assertTrue(sets >= 10, "plans at least every refresh: " + sets);
        assertTrue(worst <= ceiling + 1e-6, "no return height over the ceiling (" + ceiling + "): " + worst);
        // a step over the group's own top: its over-layer at the floor (the floor-based minimum)
        double over = GROUND + new Wedge(p).overAlt(3);
        assertTrue(lowest >= over + p.layerM() - 1e-6, "every return height over the wedge's top: " + lowest);
    }

    /** Q-92: the group climbs 30 m with its lead - the return heights with it - and comes back down: they come down too. */
    @Test
    void theReturnHeightsFollowTheGroupDownAsWellAsUp() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(3), V2.ZERO, new V2(-600, 0));
        double pointAlt = g.rankAmsl(0);
        double own = g.rankAmsl(Wedge.lastRank(3) + 1) + p.layerM(); // the lead's own layer: a step over the over-layer
        long t = 0;
        double[] first = null, last = null;
        for (; t <= 20_000; t += 200) {
            GroupController.Out out = g.tick(t, reports(g, t, null, Double.NaN), lead(own, t), List.of(), V2.ZERO);
            if (out.plans() != null) last = range(out.plans());
            if (first == null) first = last;
        }
        assertNotNull(first);
        assertArrayEquals(first, last, 1e-9, "nothing moved: the same heights");
        for (; t <= 60_000; t += 200) { // the lead 30 m up
            GroupController.Out out = g.tick(t, reports(g, t, null, Double.NaN), lead(own + 30, t), List.of(), V2.ZERO);
            if (out.plans() != null) last = range(out.plans());
        }
        assertEquals(pointAlt + 30, g.rankAmsl(0), 0.1, "the group up with its lead");
        assertEquals(first[0] + 30, last[0], BAND_M + 1e-6, "the return heights up with it");
        for (; t <= 100_000; t += 200) { // and back down
            GroupController.Out out = g.tick(t, reports(g, t, null, Double.NaN), lead(own, t), List.of(), V2.ZERO);
            if (out.plans() != null) last = range(out.plans());
        }
        assertEquals(pointAlt, g.rankAmsl(0), 1e-9, "the group down at its floor");
        assertEquals(first[0], last[0], BAND_M + 1e-6, "the return heights down with it - no ratchet");
        assertEquals(first[1], last[1], BAND_M + 1e-6);
    }

    /**
     * One flying its orders but far over its place (a drone on its way back down to it): the return heights stay under the
     * ceiling - they stand on the group's own layers and on the lead (a step over its over-layer, Q-92), not on any one
     * drone over them. Before, on it: over 400 m.
     */
    @Test
    void aDroneHighOverItsPlaceLiftsNoReturnHeightOverTheCeiling() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(3), V2.ZERO, new V2(-600, 0));
        double own = g.rankAmsl(Wedge.lastRank(3) + 1) + p.layerM(), ceiling = GROUND + GroupDesign.ceiling(p);
        double[] last = null;
        for (long t = 0; t <= 30_000; t += 200) {
            Map<String, GroupController.Report> r = reports(g, t, null, Double.NaN);
            double[] at = g.cellPlace("F02");
            r.put("F02", new GroupController.Report("F02", new V2(at[0], at[1]), GROUND + 300, V2.ZERO, 0, 80, true, 0, t, true, false, GROUND));
            GroupController.Out out = g.tick(t, r, lead(own, t), List.of(), V2.ZERO);
            if (out.plans() != null) last = range(out.plans());
        }
        assertNotNull(last);
        assertTrue(last[1] <= ceiling + 1e-6, "none over the ceiling (" + ceiling + "): " + last[1]);
        assertTrue(last[0] >= own + p.layerM() - 1e-6, "every one over the lead: " + last[0]);
    }

    // ------------------------------------------------------------------ 2026-11-30 (Q-97, the pilot: "raise")

    /** Q-97's words among a tick's events. */
    private static long returnWords(List<String> events) {
        return events.stream().filter(e -> e.startsWith(GroupController.RETURN_HEIGHTS)).count();
    }

    /**
     * Ticks a group for the given seconds from t0, every follower in its place and a reserve (if any) up in its approach
     * layer behind the wedge, the lead at the point's height; Q-97's words and the last set's {lowest, highest} return
     * height (AMSL, followers only) and the lead's (AMSL) collected.
     */
    private static long fly(GroupController g, long t0, double seconds, double leadAlt, List<String> said, double[] last) {
        long t = t0;
        for (; t <= t0 + (long) (seconds * 1000); t += 200) {
            Map<String, GroupController.Report> r = reports(g, t, null, Double.NaN);
            for (Map.Entry<String, GroupController.Member> m : g.members().entrySet()) {
                if (r.containsKey(m.getKey())) continue; // a reserve, not in a place yet: holds in its layer, 80 m behind
                double alt = m.getValue().approachAlt;
                r.put(m.getKey(), new GroupController.Report(m.getKey(), new V2(20, -80), alt, V2.ZERO, 0, 80, true, 0, t, true, false, GROUND));
            }
            GroupController.Out out = g.tick(t, r, lead(leadAlt, t), List.of(), V2.ZERO);
            for (String e : out.events()) if (e.startsWith(GroupController.RETURN_HEIGHTS)) said.add(e);
            if (out.plans() != null && last != null) {
                double[] rg = range(out.plans());
                last[0] = rg[0];
                last[1] = rg[1];
                last[2] = GROUND + out.leadRtlAltRelM();
            }
        }
        return t;
    }

    /**
     * Q-97 (2026-11-30, the pilot: "Allow the return heights over the ceiling for big groups, and say so when the group
     * forms"): eight followers at the floor get a return height each - 110 to 190 m with the lead's, as F-216 built
     * them, over the 160 m ceiling for the top ones (unchanged). The window is told once when the group forms - not at
     * every set made after it (a minute of them).
     */
    @Test
    void aBigGroupIsToldOnceItsReturnHeightsGoOverTheCeiling() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(8), V2.ZERO, new V2(-600, 0));
        double ceiling = GroupDesign.ceiling(p);
        List<String> said = new java.util.ArrayList<>();
        double[] last = new double[3];
        fly(g, 0, 60, g.rankAmsl(0), said, last);
        assertEquals(List.of("RETURN HEIGHTS: up to 190 m - over the 160 m ceiling (8 followers)"), said, "said once, short and plain");
        // the heights themselves as built (F-216): a step over the over-layer, a step each - over the ceiling at the top
        double over = GROUND + new Wedge(p).overAlt(8);
        assertEquals(over + p.layerM(), last[0], 1e-6, "the lowest a step over the wedge's top");
        assertEquals(GROUND + 190, Math.max(last[1], last[2]), 1e-6, "the highest, the lead's among them: 190 m");
        assertTrue(Math.max(last[1], last[2]) > GROUND + ceiling, "over the ceiling - allowed for a big group (Q-97)");
    }

    /** Q-97: a small group's return heights fit under the ceiling - nothing said, nor when one more joins and they still fit. */
    @Test
    void aSmallGroupIsToldNothing() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(3), V2.ZERO, new V2(-600, 0));
        List<String> said = new java.util.ArrayList<>();
        double[] last = new double[3];
        long t = fly(g, 0, 30, g.rankAmsl(0), said, last);
        assertTrue(Math.max(last[1], last[2]) <= GROUND + GroupDesign.ceiling(p) + 1e-6, "all under the ceiling: " + last[1] + " / " + last[2]);
        assertTrue(g.addReserve("R1", 95, new V2(20, -80), g.nextApproachAlt(), t), "a reserve joins");
        fly(g, t + 200, 30, g.rankAmsl(0), said, last);
        assertEquals(List.of(), said, "nothing said");
    }

    /**
     * Q-97: once per change - six at the floor, the lead low, fit exactly (the top return height on the ceiling: nothing
     * said); a reserve joins and the seven no longer fit: said once; a minute on, nothing more; another joins: said
     * again, once, for eight.
     */
    @Test
    void aGroupThatGrowsOverTheCeilingByAJoinIsToldOncePerJoin() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(6), V2.ZERO, new V2(-600, 0));
        List<String> said = new java.util.ArrayList<>();
        double[] last = new double[3];
        long t = fly(g, 0, 30, g.rankAmsl(0), said, last);
        assertEquals(List.of(), said, "six fit under the ceiling");
        assertEquals(GROUND + GroupDesign.ceiling(p), Math.max(last[1], last[2]), 1e-6, "the top one on it");
        assertTrue(g.addReserve("R1", 95, new V2(20, -80), g.nextApproachAlt(), t), "a seventh joins");
        t = fly(g, t + 200, 60, g.rankAmsl(0), said, null);
        assertEquals(1, said.size(), "said once for the join: " + said);
        assertTrue(said.get(0).matches("RETURN HEIGHTS: up to 1[6-9][0-9] m - over the 160 m ceiling \\(7 followers\\)"), said.get(0));
        assertTrue(g.addReserve("R2", 96, new V2(40, -80), g.nextApproachAlt(), t), "an eighth joins");
        fly(g, t + 200, 60, g.rankAmsl(0), said, null);
        assertEquals(2, said.size(), "once more for that join, and no more: " + said);
        assertTrue(said.get(1).matches("RETURN HEIGHTS: up to [12][0-9][0-9] m - over the 160 m ceiling \\(8 followers\\)"), said.get(1));
        assertEquals(2, returnWords(said));
    }
}
