package de.droiddrone.pc.air;

import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-169 (2026-11-25): no follower's rally point - where it comes down when cut off - lies under the lead. FOLLOW GROUP
 * lays the rally points' line from the lead's spot (GroupLink.form) and the point took the first: cut off later, it
 * braked, held 2 min, climbed where it was, flew home to that spot and came down there, where the pilot may still hover
 * the lead. Now no rally point is within two protection radii of where the lead was at FOLLOW GROUP, nor of where it is
 * whenever the plans are made again. Places are made up.
 */
class RallyClearOfLeadTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = Groups.GROUND;
    final AirParams p = Groups.params();

    private static Map<String, Double> batteries(int n) {
        Map<String, Double> b = new LinkedHashMap<>();
        for (int i = 1; i <= n; i++) b.put(String.format("F%02d", i), 40.0 + 5 * i);
        return b;
    }

    /** Every follower in its place, heard now. */
    private static Map<String, GroupController.Report> inPlace(GroupController g, long now) {
        Map<String, GroupController.Report> out = new LinkedHashMap<>();
        for (String id : g.members().keySet()) {
            double[] at = g.cellPlace(id);
            if (at != null) out.put(id, new GroupController.Report(id, new V2(at[0], at[1]), at[2], V2.ZERO, 0, 80, true, 0, now, true, false, GROUND));
        }
        return out;
    }

    private static GroupController.Report lead(V2 at, long now) {
        return new GroupController.Report("LEAD", at, GROUND + 110, V2.ZERO, 0, 80, true, 0, now, true, false, GROUND);
    }

    private static V2 rally(ExitPlan pl) {
        return new V2(GeoLocal.east(LAT, LON, pl.rallyLat, pl.rallyLon), GeoLocal.north(LAT, LON, pl.rallyLat, pl.rallyLon));
    }

    /** FOLLOW GROUP's line from the lead's spot: the first plans give nobody a point within two radii of it. */
    @Test
    void theLeadsSpotAtFollowGroupIsNobodysRallyPoint() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        V2 spot = new V2(0, Groups.LEAD_N);
        g.form("LEAD", batteries(6), V2.ZERO, spot); // as GroupLink lays it; the lead's spot from its first report
        GroupController.Out out = g.tick(0, inPlace(g, 0), lead(spot, 0), List.of(), V2.ZERO);
        assertNotNull(out.plans(), "the first plans");
        assertEquals(6, out.plans().size());
        for (Map.Entry<String, ExitPlan> e : out.plans().entrySet()) {
            double d = rally(e.getValue()).dist(spot);
            assertTrue(d >= 2 * p.radiusM() - 1e-6, e.getKey() + " comes down " + d + " m from the lead's spot");
        }
    }

    /** The pilot hovers the lead over a follower's rally point: the next plans give that follower another one. */
    @Test
    void aLeadHoveringOverARallyPointMovesItAtTheNextPlans() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        g.form("LEAD", batteries(6), V2.ZERO, new V2(-600, 0));
        g.tick(0, inPlace(g, 0), lead(new V2(0, Groups.LEAD_N), 0), List.of(), V2.ZERO);
        V2 was = g.rallies().get("F03");
        long t = p.refreshMs(); // the plans' refresh
        GroupController.Out out = g.tick(t, inPlace(g, t), lead(was, t), List.of(), V2.ZERO);
        assertNotNull(out.plans(), "plans again at the refresh");
        double d = rally(out.plans().get("F03")).dist(was);
        assertTrue(d >= 2 * p.radiusM() - 1e-6, "F03 now comes down " + d + " m from the lead");
        for (Map.Entry<String, ExitPlan> e : out.plans().entrySet()) {
            assertTrue(rally(e.getValue()).dist(was) >= 2 * p.radiusM() - 1e-6, e.getKey() + " under the lead");
        }
    }

    /**
     * The proof in the kinematic model: the lead hovers all along where it was at FOLLOW GROUP, its own home elsewhere;
     * the point is cut off and flies its whole exit - the hold, the climb where it stopped, the way home and the way down -
     * never inside 8 m sideways and 8 m in height of the lead, flown and as the PC predicts it (GroupController.predicted:
     * the lead's ADS-B target, AC-11). Before, it came down onto the lead.
     */
    @Test
    void theLeadHoversWhereItWasAtFollowGroupAndThePointCutOffKeepsClearOfIt() {
        int n = 6;
        VirtualAirspace a = new VirtualAirspace(p, GROUND, 169);
        a.gc = new GroupController(p, GROUND, a.lat0, a.lon0, VirtualAirspace.prover(p, GROUND));
        V2 spot = new V2(0, Groups.LEAD_N);
        Map<String, Double> batt = batteries(n);
        a.gc.form("LEAD", batt, V2.ZERO, spot); // the rally points' line from the lead's spot, as FOLLOW GROUP lays it
        for (String id : batt.keySet()) {
            double[] at = a.gc.cellPlace(id);
            VirtualCopter c = a.add(id, at[0], at[1], at[2]);
            c.battery = batt.get(id);
            c.homeAmsl = GROUND;
            a.follower(id);
        }
        VirtualCopter lead = a.add("LEAD", spot.e(), spot.n(), GROUND + Groups.leadAgl(p, n));
        lead.homeAmsl = GROUND;
        lead.rallyE = 150; // its RTL's own home (AC-41): where it took off, not where it hovers
        lead.rallyN = -200;
        a.leadId = "LEAD";
        a.pilot = Groups.goTo(spot.e(), spot.n(), lead.u);
        a.run(3);
        String point = Groups.inPlace(a, 1).id;
        ExitPlan plan = a.gc.plans().get(point);
        assertNotNull(plan, "the point has its plan");
        assertTrue(rally(plan).dist(spot) >= 2 * p.radiusM() - 1e-6, "its rally point " + rally(plan).dist(spot) + " m from the lead's spot");
        a.setLink(point, false);
        VirtualCopter cut = a.copters.get(point);
        double flownH = Double.NaN, flownV = Double.NaN, predH = Double.NaN, predV = Double.NaN, worstFlown = Double.MAX_VALUE,
                worstPred = Double.MAX_VALUE;
        boolean predicted = false;
        for (int s = 0; s < 6000 && !cut.landed; s++) {
            a.step();
            double h = Math.hypot(cut.e - lead.e, cut.n - lead.n), v = Math.abs(cut.u - lead.u);
            double score = Math.max(h / p.radiusM(), v / p.vertM());
            if (score < worstFlown) {
                worstFlown = score;
                flownH = h;
                flownV = v;
            }
            double[] at = a.gc.predicted(point, a.now);
            if (at == null) continue;
            predicted = true;
            double ph = Math.hypot(at[0] - lead.e, at[1] - lead.n), pv = Math.abs(at[2] - lead.u);
            double ps = Math.max(ph / p.radiusM(), pv / p.vertM());
            if (ps < worstPred) {
                worstPred = ps;
                predH = ph;
                predV = pv;
            }
        }
        assertTrue(cut.landed, "its exit flown, down at " + cut.e + ", " + cut.n + "\n" + a.events);
        assertTrue(predicted, "the PC predicted it while it was unheard");
        assertTrue(Math.hypot(lead.e - spot.e(), lead.n - spot.n()) < 3, "the lead hovered at its spot all along");
        assertTrue(worstFlown >= 1, "flown: " + flownH + " m sideways and " + flownV + " m in height from the hovering lead");
        assertTrue(worstPred >= 1, "predicted: " + predH + " m sideways and " + predV + " m in height from the hovering lead");
        assertTrue(Math.hypot(cut.e - spot.e(), cut.n - spot.n()) >= 2 * p.radiusM() - 2, "down clear of the lead's spot");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }
}
