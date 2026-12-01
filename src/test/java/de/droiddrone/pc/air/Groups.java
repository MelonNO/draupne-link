package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Test helper: a follower group in the kinematic model, every follower in its place, the lead outside it. 2026-11-25
 * WEDGE: the pilot's spacing (10 m to the side and back a rank, Q-56 / Q-58), the point facing north, the lead in its
 * band ahead of the point.
 */
final class Groups {
    static final double GROUND = 100; // flat ground, metres above sea level
    /**
     * Where the lead hovers, metres north of the centre: 60 m ahead of the group's edge (the point, 10 m ahead of the
     * centre) - in its band, from the keep-out zone (20 m) to the leash (70 m). Before, 100 m: 44 m off the cube's edge.
     */
    static final double LEAD_N = 70;

    private Groups() {
    }

    /** The settings the tests fly: the defaults (the wedge's 10 m cell since phase A; written out, so a change shows). */
    static AirParams params() {
        AirParams d = AirParams.defaults();
        return GroupDesign.with(d, 10, d.layerM(), d.keepOutM(), d.leashM(), d.keepM(), d.floorM(), d.ceilingM());
    }

    /** n followers (F01..) with batteries 40..99 %, centre at (0, 0), the lead {@link #LEAD_N} m north at its own height. */
    static VirtualAirspace group(int n, long seed) {
        return group(n, seed, params());
    }

    static VirtualAirspace group(int n, long seed, AirParams p) {
        VirtualAirspace a = new VirtualAirspace(p, GROUND, seed);
        a.gc = new GroupController(p, GROUND, a.lat0, a.lon0, VirtualAirspace.prover(p, GROUND));
        Map<String, Double> batt = new LinkedHashMap<>();
        java.util.Random r = new java.util.Random(seed);
        for (int i = 1; i <= n; i++) batt.put(String.format("F%02d", i), 40 + r.nextInt(60) + 0.0);
        a.gc.form("LEAD", batt, V2.ZERO, new V2(-600, 0));
        for (String id : batt.keySet()) {
            double[] at = a.gc.cellPlace(id);
            VirtualCopter c = a.add(id, at[0], at[1], at[2]);
            c.battery = batt.get(id);
            c.homeAmsl = GROUND;
            a.follower(id);
        }
        VirtualCopter lead = a.add("LEAD", 0, LEAD_N, GROUND + leadAgl(p, n));
        lead.homeAmsl = GROUND;
        a.leadId = "LEAD";
        return a;
    }

    /**
     * The lead's own layer: two spacings over the wedge's top rank (a step over its over-layer) - Q-92 (2026-11-26): just
     * where the group, following its lead's height, keeps its over-layer a step under the lead; there it stays at its floor.
     */
    static double leadAgl(AirParams p, int n) {
        return new Wedge(p).rankAlt(Wedge.lastRank(n)) + 2 * p.layerM();
    }

    /** A pilot that flies straight to a point and stays there. */
    static VirtualAirspace.Pilot goTo(double e, double n, double u) {
        return (t, lead) -> new double[]{e, n, u};
    }

    /** How far from the centre, in this direction (airspace axes), a point is this far outside the group's edge. */
    static double radiusAt(GroupController gc, V2 dir, double fromEdge) {
        double lo = 0, hi = 4000;
        for (int i = 0; i < 50; i++) {
            double mid = (lo + hi) / 2;
            if (gc.outsideEdge(dir.unit().times(mid)) >= fromEdge) hi = mid;
            else lo = mid;
        }
        return hi;
    }

    /** The member in this place, or null. */
    static GroupController.Member inPlace(VirtualAirspace a, int place) {
        for (GroupController.Member m : a.gc.members().values()) if (m.place == place) return m;
        return null;
    }

    /** Every follower's distance from its place, the largest. */
    static double worstCellError(VirtualAirspace a) {
        double w = 0;
        for (String id : a.gc.members().keySet()) {
            GroupController.Member m = a.gc.members().get(id);
            if (m.state() != GroupController.State.IN_CELL) continue;
            double[] at = a.gc.cellPlace(id);
            VirtualCopter c = a.copters.get(id);
            w = Math.max(w, Math.hypot(c.e - at[0], c.n - at[1]));
        }
        return w;
    }

    static String describe(VirtualAirspace a) {
        var c = a.closest();
        if (c == null) return "nobody in the air";
        return String.format(java.util.Locale.ROOT, "same height: %5.1f m apart | under a radius sideways: %4.1f m apart in height | worst pair %s-%s %.1f / %.1f m at %.0f s",
                a.minSameHeightM(), a.minOverheadM(), c.a(), c.b(), c.horizontalM(), c.verticalM(), a.closestAtS());
    }
}
