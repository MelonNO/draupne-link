package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-76, the pilot's "low": "come in low: approach at the floor layer, straight under its place, then up - no
 * descent through a shaft; several at once along different ways (BACK, LEFT, RIGHT)"; F-174: the lab's reserves 4 - 5
 * min from launch to their places, one at a time down the BACK shaft). In the kinematic model as the lab flies: the
 * phones' reports twice a second, ArduPilot's braking. Before (the BACK shaft): three reserves called at once beside a
 * wedge of four in their places after 86, 116 and 144 s, one coming down at a time on the hull's edge.
 */
class ComeInLowTest {
    private static boolean has(VirtualAirspace a, String event) {
        return a.events.stream().anyMatch(e -> e.contains(event));
    }

    /** A wedge as the lab flies it: reports twice a second, ArduPilot's braking; its lead hovering in its band. */
    private static VirtualAirspace lab(int followers, long seed) {
        VirtualAirspace a = Groups.group(followers, seed);
        a.reportEveryMs = 500;
        for (VirtualCopter c : a.copters.values()) c.brakingAsArduPilot();
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(5);
        return a;
    }

    /** What the reserves did: in their places (s from the call), the most coming down at once, how they came down. */
    private record Joins(Map<String, Double> in, int mostDownAtOnce, double nearestEdgeDown, double lowest, String said) {}

    private static Joins call(VirtualAirspace a, double[][] posts) {
        double t0 = a.t();
        for (int i = 0; i < posts.length; i++) {
            a.launchReserve("R" + i, posts[i][0], posts[i][1], 95 + i);
            a.copters.get("R" + i).brakingAsArduPilot();
        }
        Map<String, Double> in = new HashMap<>();
        int most = 0;
        double nearest = Double.MAX_VALUE, lowest = Double.MAX_VALUE;
        String said = "";
        for (int s = 0; s < 6000 && in.size() < posts.length; s++) {
            a.step();
            int down = 0;
            for (int i = 0; i < posts.length; i++) {
                String id = "R" + i;
                GroupController.Member m = a.gc.members().get(id);
                VirtualCopter c = a.copters.get(id);
                if (m != null && m.state() == GroupController.State.APPROACH && m.stage >= 0) lowest = Math.min(lowest, c.u - Groups.GROUND);
                // on its way down: granted the stage down from its approach layer, between that and the floor layer
                if (m != null && m.state() == GroupController.State.APPROACH && m.downStage > 0 && m.stage == m.downStage
                        && c.u - Groups.GROUND > a.params.floorM() + 3 && c.u < m.approachAlt - 3) {
                    down++;
                    double edge = a.gc.outsideEdge(c.pos().minus(a.gc.centre()));
                    if (edge < nearest) {
                        nearest = edge;
                        said = String.format(java.util.Locale.ROOT, "%s %.1f m outside the edge at %.0f m, %.1f s", id, edge, c.u - Groups.GROUND, a.t());
                    }
                }
                if (!in.containsKey(id) && has(a, "IN GROUP " + id)) in.put(id, a.t() - t0);
            }
            most = Math.max(most, down);
        }
        return new Joins(in, most, nearest, lowest, said);
    }

    /**
     * Three reserves called at once 400 m behind a wedge of four (places 5, 6 and 7: both arms): all three come down
     * together, each beside the wedge - never on its edge, where the BACK shaft stands - to the floor layer, and are in
     * their places within 100 s of the call. Before: one at a time down BACK, the third in after 144 s.
     */
    @Test
    void threeReservesCalledAtOnceComeDownTogetherOutsideTheWedgeAndInLow() {
        VirtualAirspace a = lab(4, 61);
        Joins j = call(a, new double[][]{{-150, -400}, {-100, -420}, {-50, -440}});
        double last = j.in().values().stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
        System.out.printf(java.util.Locale.ROOT, "Q-76: three reserves in their places after %s s; %d coming down at once; nearest the edge"
                + " coming down %s%n", j.in(), j.mostDownAtOnce(), j.said());
        assertEquals(3, j.in().size(), "all three in: " + a.events);
        assertEquals(List.of(5, 6, 7), List.of(a.gc.placeOf("R0"), a.gc.placeOf("R1"), a.gc.placeOf("R2")).stream().sorted().toList(),
                "at the end (FA8)");
        assertTrue(j.mostDownAtOnce() >= 2, "several coming down at once: " + j.mostDownAtOnce());
        assertTrue(j.nearestEdgeDown() >= 10, "down outside the wedge, never through a shaft: " + j.said());
        assertEquals(a.params.floorM(), j.lowest(), 1.0, "in at the floor layer (Q-76)");
        assertTrue(last <= 100, "the last within 100 s of the call (F-174's lab: 4 - 5 min; the BACK shaft here 144 s): " + j.in());
        a.run(5);
        assertTrue(Groups.worstCellError(a) < 2, "on their places");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * Three reserves from three sides of a wedge of eight - behind it, left and right of it - as the lab's posts may be:
     * each comes down beside the wedge at once with the others, in at the floor layer; within 2 min of the call
     * (before: 103, 140 and 174 s from one post behind it).
     */
    @Test
    void threeReservesFromThreeSidesOfAWedgeOfEight() {
        VirtualAirspace a = lab(8, 62);
        Joins j = call(a, new double[][]{{0, -450}, {-450, -100}, {450, -100}});
        double last = j.in().values().stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
        System.out.printf(java.util.Locale.ROOT, "Q-76: three from three sides in after %s s; %d coming down at once; nearest the edge %s%n",
                j.in(), j.mostDownAtOnce(), j.said());
        assertEquals(3, j.in().size(), "all three in: " + a.events);
        assertTrue(j.mostDownAtOnce() >= 2, "several coming down at once: " + j.mostDownAtOnce());
        assertTrue(j.nearestEdgeDown() >= 10, "down outside the wedge: " + j.said());
        assertEquals(a.params.floorM(), j.lowest(), 1.0, "in at the floor layer (Q-76)");
        assertTrue(last <= 120, "the last within 2 min of the call: " + j.in());
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    // ------------------------------------------------------------------ the coordinator's review: the lead in the proof

    /**
     * 2026-12-01 (Q-76, the coordinator's review: "make the lead part of the proof"): a reserve on its way down beside a
     * wedge of four (place 5, its low point 20 m right of it); the pilot flies the lead past it, 10 m out from its column,
     * a little under it - just outside the keep-out zone, so the group does not give way. The reserve backs up its column
     * to its approach layer and comes on down once the lead is by: never nearer the lead sideways than a protection radius
     * and 4 m while within the vertical protection (as OldLeadInTheLeadsWayTest measures). Before: on down into the lead's
     * height, kept from it by ORCA and the lead's own avoidance only.
     */
    @Test
    void theLeadFlownPastALowPointWhileAReserveComesDownThere() {
        VirtualAirspace a = lab(4, 61);
        VirtualCopter lead = a.copters.get("LEAD");
        double low = Groups.GROUND + 65; // under the reserve's way down (its approach layer 90 m), the wedge still at its floor
        lead.e = 50;
        lead.n = 40;
        lead.u = low;
        a.pilot = Groups.goTo(50, 40, low); // in its band, right of the wedge's front
        a.run(5);
        double appr = a.gc.nextApproachAlt();
        VirtualCopter r = a.add("R0", 80, -60, appr);
        r.brakingAsArduPilot();
        r.homeAmsl = Groups.GROUND;
        r.battery = 95;
        a.follower("R0");
        assertTrue(a.gc.addReserve("R0", 95, new V2(80, -60), appr, a.now), "taken");
        GroupController.Member m = a.gc.members().get("R0");
        double closest = Double.MAX_VALUE;
        boolean passed = false;
        Wedge.Shaft came = null;
        for (int s = 0; s < 3000 && !has(a, "IN GROUP R0"); s++) {
            a.step();
            if (!passed && m.state() == GroupController.State.APPROACH && m.downStage > 0 && m.stage == m.downStage && r.u < appr - 10) {
                passed = true; // 10 m down its column: the pilot flies the lead past it, 10 m out, 5 m under it
                came = m.joinShaft;
                a.pilot = Groups.goTo(50, -80, low);
            }
            if (Math.abs(lead.u - r.u) < a.params.vertM()) closest = Math.min(closest, Math.hypot(lead.e - r.e, lead.n - r.n));
        }
        System.out.printf(java.util.Locale.ROOT, "Q-76 review: the lead flown past a low point - nearest the reserve sideways within 8 m in height %.1f m;"
                + " in at %.0f s%n", closest, a.t());
        assertTrue(passed, "the reserve came down there: " + a.events);
        assertEquals(Wedge.Shaft.RIGHT, came, "its own side, clear when it came");
        assertTrue(has(a, "IN GROUP R0"), "in once the lead was by: " + a.events);
        assertTrue(closest >= a.params.radiusM() + 4, "never left to ORCA and the lead's own avoidance: " + closest + " m\n" + a.events);
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * 2026-12-01 (Q-76, the coordinator's review: "pick each reserve's low point and side away from the lead"): the lead
     * parked right of a wedge of four, in its band; three reserves called for places 5, 6 and 7. The two for the right arm
     * come in by BACK, the one for the left by LEFT - none comes down within 3 protection radii of the lead. Before: 5 and
     * 7 came down on the right, 15 and 11 m from it.
     */
    @Test
    void theLeadParkedOnOneSideTheReservesComeInByTheOthers() {
        VirtualAirspace a = Groups.group(4, 61);
        a.reportEveryMs = 500;
        for (VirtualCopter c : a.copters.values()) c.brakingAsArduPilot();
        VirtualCopter lead = a.copters.get("LEAD");
        lead.e = 55;
        lead.n = -10;
        a.pilot = Groups.goTo(55, -10, lead.u);
        a.run(5);
        double t0 = a.t();
        double[][] posts = {{-150, -400}, {-100, -420}, {-50, -440}};
        for (int i = 0; i < posts.length; i++) {
            a.launchReserve("R" + i, posts[i][0], posts[i][1], 95 + i);
            a.copters.get("R" + i).brakingAsArduPilot();
        }
        java.util.Map<Integer, Wedge.Shaft> wayOf = new java.util.TreeMap<>();
        Map<String, Double> in = new HashMap<>();
        double nearest = Double.MAX_VALUE;
        for (int s = 0; s < 6000 && in.size() < 3; s++) {
            a.step();
            for (int i = 0; i < 3; i++) {
                String id = "R" + i;
                GroupController.Member m = a.gc.members().get(id);
                VirtualCopter c = a.copters.get(id);
                if (m != null && m.state() == GroupController.State.APPROACH && m.downStage > 0 && m.stage == m.downStage) {
                    wayOf.put(m.target, m.joinShaft);
                    nearest = Math.min(nearest, Math.hypot(c.e - lead.e, c.n - lead.n));
                }
                if (!in.containsKey(id) && has(a, "IN GROUP " + id)) in.put(id, a.t() - t0);
            }
        }
        System.out.printf(java.util.Locale.ROOT, "Q-76 review: the lead parked right - ways %s, nearest the lead coming down %.1f m, in after %s s%n",
                wayOf, nearest, in);
        assertEquals(3, in.size(), "all three in: " + a.events);
        assertEquals(java.util.Set.of(5, 6, 7), wayOf.keySet(), "each came down: " + wayOf);
        assertEquals(Wedge.Shaft.BACK, wayOf.get(5), "the right arm's places by BACK: " + wayOf);
        assertEquals(Wedge.Shaft.BACK, wayOf.get(7), "the right arm's places by BACK: " + wayOf);
        assertEquals(Wedge.Shaft.LEFT, wayOf.get(6), "the left arm's by its own side: " + wayOf);
        assertTrue(nearest >= 3 * a.params.radiusM(), "none came down near the lead: " + nearest);
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }
}
