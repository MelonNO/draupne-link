package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.GroupController;
import de.droiddrone.pc.gui.FleetOpsAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The WEDGE on real ArduPilot Copter (2026-11-25 T2, the pilot's Q-43 - Q-60): five SITL instances (31 to 35) - a lead the
 * pilot flies and four followers made a FOLLOW GROUP through the window's own FleetOps, each follower's phone the shared
 * FollowerBrain (SitlFleetPhone), the PC's own group controller. Each case from a fresh start:
 * <ul>
 * <li>the four form the wedge: each drone within 3 m of its place, the point one step over the floor and each rank a step
 *   higher, the two places of a rank at one height (Q-51, Q-54, Q-59), the V seen from the point (Q-55);</li>
 * <li>the point's link cut (the lowest drone: it climbs through every other rank's height): it brakes where it is, holds
 *   2 min, then its RTL climbs straight up where it braked - within 3 m (RTL_CONE_SLOPE 0, as Drone setup writes it) -
 *   at least 8 m sideways from every drone within 8 m of its height, and takes it home (Q-47, AC-37);</li>
 * <li>DISCARD LEAD on the radio: the point is the new lead (Q-48) and leaves straight forward at its own height (Q-47),
 *   flown out by the window itself (F-114); then the wave, each one place up into the one ahead (Q-55).</li>
 * </ul>
 * Separation measured all along (never inside the protection: 8 m sideways AND 8 m in height, Q-57). Real time, 5 to 10
 * minutes a case. gradlew fleetSitl --tests '*SitlWedgeTest*'.
 */
@Tag("ardusitl")
class SitlWedgeTest {
    static final double LAT = 59.92, LON = 10.73, ALT = 100;
    /** SITL instances 31 - 35: clear of the other gates' (and the lab's, 60 and up). */
    static final int FIRST = 31;
    /** The followers: equal batteries, so places 1 to 4 by name (Q-49: the lowest battery in front, ties by name). */
    static final String[] FOLLOWERS = {"F1", "F2", "F3", "F4"};
    /**
     * Where each takes off, metres east / north of (LAT, LON): a little out from its place round the centre (the four's
     * middle, 0 / 0; the point 10 m north of it) - each flies a short way in to its place at its own height, none across
     * another's way.
     */
    static final double[][] SPOTS = {{10, 20}, {-10, 0}, {30, 0}, {-30, -20}};
    /** Each one's take-off height over its home: its rank's (the floor 40 m, a step 10 m a rank). */
    static final double[] UP = {50, 60, 60, 70};
    /**
     * The lead: 40 m ahead of the point - in the dead zone (from the keep-out zone, 20 m, to the leash, 70 m): the group
     * stays - and 30 m over it.
     */
    static final double LEAD_E = 0, LEAD_N = 50, LEAD_UP = 80;
    /**
     * F-169 (2026-11-25): the lead stays where it was at FOLLOW GROUP while the point is cut - before the fix the point's
     * rally point was that spot and it came down onto the hovering lead (the test moved the lead 20 m aside to dodge it).
     * Now no rally point is within two protection radii of the lead: the test checks it with the lead left there.
     */
    static final double LEAD_ASIDE_M = 0;

    private final List<ArduSitl> sitls = new ArrayList<>();
    private final Map<String, SitlFleetPhone> phones = new LinkedHashMap<>();
    private final Map<String, double[]> homes = new HashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private FleetOpsAccess ops;
    private double worst = Double.MAX_VALUE;
    private String worstAt = "", why = "";
    private final Map<String, WedgeChecks.CutOff> watches = new LinkedHashMap<>();
    /** DISCARD LEAD's new lead on its way out, and its track (null: none). */
    private volatile SitlFleetPhone leaving;
    private volatile WedgeChecks.Forward track;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (SitlFleetPhone p : phones.values()) p.close();
        for (ArduSitl s : sitls) s.close();
    }

    @Test
    void aGroupOfFourFormsTheWedge() throws Exception {
        formWedge();
        // and holds it: 20 s later still each within 3 m of its place
        long until = System.currentTimeMillis() + 20_000;
        fly(() -> System.currentTimeMillis() > until, 30_000, "the wedge held");
        assertNull(formedWhy(4), "the wedge held: " + where());
        assertTrue(worst > 0, "never two inside 8 m sideways and 8 m in height: " + worst + " (" + worstAt + ")");
    }

    @Test
    void aCutFollowerClimbsStraightUpWhereItBraked() throws Exception {
        formWedge();
        double[] aside = GeoLocal.offset(LAT, LON, LEAD_E + LEAD_ASIDE_M, LEAD_N);
        phones.get("Lead").pilotTo(aside[0], aside[1], ALT + LEAD_UP);
        long moved = System.currentTimeMillis() + 15_000;
        fly(() -> System.currentTimeMillis() > moved, 25_000, "the lead aside");
        // AC-37: the point's link cut
        String cut = inPlace(1);
        assertNotNull(cut, "a drone at the point: " + ops.places());
        SitlFleetPhone cp = phones.get(cut);
        cp.linkUp = false;
        long cutAt = System.currentTimeMillis();
        fly(() -> System.currentTimeMillis() - cutAt > 500, 5000, "the cut"); // a datagram already in hand handled
        ExitPlan plan = cp.plan(); // what it flies now: no plan reaches it any more
        assertNotNull(plan, cut + " holds an exit plan");
        assertEquals(0, plan.laneEndRadiusM, 0.05, "no lane: it climbs where it is (Q-47)");
        WedgeChecks.CutOff w = new WedgeChecks.CutOff(cut, cutAt, cp.sitl.homeAlt + plan.returnAltRelM);
        watches.put(cut, w);
        fly(() -> w.climbed || down(cp), 240_000 + Math.round(plan.startDelayS * 1000), cut + " up its own column");
        assertNull(w.why(WedgeChecks.holdS(plan)), "braked, held, straight up: " + w + " " + where());
        assertFalse(w.crossed.isEmpty(), "it climbed through the others' heights: " + w + " " + where());
        fly(() -> down(cp), 300_000, cut + " home");
        assertLandedAtItsOwn(cut, plan);
        assertTrue(worst > 0, "never two inside 8 m sideways and 8 m in height: " + worst + " (" + worstAt + ")");
    }

    @Test
    void discardLeadThePointLeavesStraightForward() throws Exception {
        formWedge();
        Map<String, Integer> was = new LinkedHashMap<>();
        for (Map.Entry<String, FleetOpsAccess.Place> e : ops.places().entrySet()) was.put(e.getKey(), e.getValue().n());
        String point = inPlace(1);
        assertNotNull(point, "a drone at the point: " + was);
        SitlFleetPhone nl = phones.get(point);
        track = new WedgeChecks.Forward(nl.fc.position(), ops.headingDeg());
        leaving = nl;
        ops.flip(5); // FL-6: DISCARD LEAD on the radio
        assertEquals(point, ops.flown(), "the drone at the point is the new lead (Q-48): " + log);
        nl.setPiloted(true); // the pilot's session: its phone drops the group's orders (FL-7) - the window flies it out (F-114)
        fly(() -> ops.memberState(point) == null, 90_000, point + " out of the wedge");
        assertTrue(log.stream().noneMatch(l -> l.contains("FLY IT OUT")), point + " flown out by the PC, not given up (F-114): " + log);
        long out = System.currentTimeMillis();
        fly(() -> System.currentTimeMillis() - out > 5000 && still(nl), 30_000, point + " at its way out's end");
        WedgeChecks.Forward t = track;
        leaving = null;
        // out past the keep-out zone by its radius (Wedge.newLeadOut), less what the PC takes as there
        double ahead = WedgeChecks.P.keepOutM() + WedgeChecks.P.radiusM() - GroupController.REACHED_H_M - 1;
        assertNull(t.why(ahead), "straight forward at its own height (Q-47): " + t + " " + where());
        // Q-55: the wave - each one place up into the one emptied ahead of it
        fly(() -> waveWhy(was, point) == null, 240_000, "the wave: each one place up");
        assertTrue(worst > 0, "never two inside 8 m sideways and 8 m in height: " + worst + " (" + worstAt + ")");
    }

    // ------------------------------------------------------------------ the group

    /** Case 1: five drones up, the four made the lead's FOLLOW GROUP, until they are in the wedge (asserted). */
    private void formWedge() throws Exception {
        Assumptions.assumeTrue(ArduSitl.installed(), "ArduPilot SITL not installed");
        SitlFleetPhone lead = drone("Lead", LEAD_E, LEAD_N);
        for (int i = 0; i < FOLLOWERS.length; i++) drone(FOLLOWERS[i], SPOTS[i][0], SPOTS[i][1]);
        for (ArduSitl s : sitls) s.awaitPreArm(120_000);
        ops = new FleetOpsAccess("Lead", n -> phones.get(n) == null ? null : phones.get(n).address(), log, (la, lo) -> ALT);
        ops.onFlyOut((d, la, lo, alt, ms) -> phones.get(d) == null ? "no such drone" : phones.get(d).flyOut(la, lo, alt));
        lead.setPiloted(true); // the pilot flies it: never a follower (FL-7)
        lead.takeOff(LEAD_UP);
        for (int i = 0; i < FOLLOWERS.length; i++) phones.get(FOLLOWERS[i]).takeOff(UP[i]);
        fly(() -> up(lead, LEAD_UP) && java.util.stream.IntStream.range(0, FOLLOWERS.length).allMatch(i -> up(phones.get(FOLLOWERS[i]), UP[i])),
                120_000, "all five up");
        for (String f : FOLLOWERS) ops.click(f, "FOLLOW GROUP: add");
        ops.click(FOLLOWERS[0], "FOLLOW GROUP: start");
        fly(ops::grouped, 15_000, "the group formed");
        // formed and settled: each still, not just passing within 3 m of its place on the way in
        fly(() -> formedWhy(FOLLOWERS.length) == null && java.util.Arrays.stream(FOLLOWERS).allMatch(f -> still(phones.get(f))), 180_000,
                "the wedge formed");
        double psi = ops.headingDeg();
        assertTrue(Math.abs(((psi + 180) % 360 + 360) % 360 - 180) < 1, "formed pointing north, at the lead (Q-45): " + psi);
        assertNull(formedWhy(FOLLOWERS.length), "the wedge: " + where());
    }

    private SitlFleetPhone drone(String name, double e, double n) throws Exception {
        double[] at = GeoLocal.offset(LAT, LON, e, n);
        ArduSitl s = ArduSitl.start(FIRST + sitls.size(), at[0], at[1], ALT, 1);
        sitls.add(s);
        s.awaitReady(120_000);
        assertEquals(0, new de.droiddrone.pc.setup.ardu.ArduTools(s.fc).simpleAccelCal(), "accelerometer");
        assertEquals(0f, s.fc.setParam("RTL_CONE_SLOPE", 0, 3000), "RTL_CONE_SLOPE"); // as Drone setup writes it (Q-47)
        SitlFleetPhone p = new SitlFleetPhone(s, "DD");
        phones.put(name, p);
        homes.put(name, at);
        return p;
    }

    /** Why the followers in places are not the wedge of this many (null: they are); said in a failing wait too. */
    private String formedWhy(int followers) {
        List<WedgeChecks.Seat> seats = new ArrayList<>();
        for (Map.Entry<String, FleetOpsAccess.Place> e : ops.places().entrySet()) {
            FleetOpsAccess.Place pl = e.getValue();
            GroupController.State st = ops.memberState(e.getKey());
            double[] at = phones.get(e.getKey()).fc.position();
            if (st != GroupController.State.IN_CELL || at == null) return why = e.getKey() + " " + st + " (place " + pl.n() + ")";
            seats.add(new WedgeChecks.Seat(e.getKey(), pl.n(), new double[]{pl.lat(), pl.lon(), pl.altAmsl()}, at));
        }
        why = WedgeChecks.formedWhy(seats, followers, ops.groundAmsl(), ops.headingDeg(), WedgeChecks.NEAR_M);
        return why;
    }

    /** Why the wave isn't done (null: it is): each follower one place up from where it was, and the wedge of them formed. */
    private String waveWhy(Map<String, Integer> was, String gone) {
        Map<String, FleetOpsAccess.Place> now = ops.places();
        for (Map.Entry<String, Integer> e : was.entrySet()) {
            if (e.getKey().equals(gone)) continue;
            FleetOpsAccess.Place pl = now.get(e.getKey());
            if (pl == null || pl.n() != e.getValue() - 1) {
                return why = e.getKey() + " in place " + (pl == null ? "-" : pl.n()) + ", not " + (e.getValue() - 1);
            }
        }
        return formedWhy(was.size() - 1);
    }

    /** The follower in this place now (1 = the point), or null. */
    private String inPlace(int n) {
        for (Map.Entry<String, FleetOpsAccess.Place> e : ops.places().entrySet()) if (e.getValue().n() == n) return e.getKey();
        return null;
    }

    // ------------------------------------------------------------------ flying and measuring (as SitlFlowTest)

    /** Waits, the PC's tick and the window's refresh running and everything measured, until ok (fails after ms). */
    private void fly(BooleanSupplier ok, long ms, String what) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            ops.tick();
            ops.refresh(); // F-114: DISCARD LEAD's new lead flown out of the group from here
            measure(what);
            if (ok.getAsBoolean()) return;
            Thread.sleep(250);
        }
        fail("waited " + ms / 1000 + " s for: " + what + " - " + why + " (" + where() + ") " + log);
    }

    private void measure(String phase) {
        Map<String, double[]> at = new LinkedHashMap<>();
        for (Map.Entry<String, SitlFleetPhone> e : phones.entrySet()) at.put(e.getKey(), e.getValue().fc.position());
        List<String> names = new ArrayList<>(at.keySet());
        for (int i = 0; i < names.size(); i++) {
            for (int j = i + 1; j < names.size(); j++) {
                double[] a = at.get(names.get(i)), b = at.get(names.get(j));
                if (a == null || b == null || a[3] < 3 || b[3] < 3) continue; // one on the ground (or taking off from it)
                double m = WedgeChecks.margin(a, b);
                if (m < worst) {
                    worst = m;
                    worstAt = names.get(i) + "-" + names.get(j) + " in " + phase + " at " + where();
                }
            }
        }
        long now = System.currentTimeMillis();
        for (WedgeChecks.CutOff w : watches.values()) {
            w.sample(now, at.get(w.id), phones.get(w.id).fc.customMode() == SitlFleetPhone.RTL, at);
        }
        SitlFleetPhone l = leaving;
        WedgeChecks.Forward t = track;
        if (l != null && t != null) t.sample(l.fc.position());
    }

    private String where() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, SitlFleetPhone> e : phones.entrySet()) {
            double[] p = e.getValue().fc.position();
            sb.append(e.getKey()).append(p == null ? " ?" : String.format(java.util.Locale.ROOT, " %.0f/%.0f/%.0f m%d",
                    GeoLocal.east(LAT, LON, p[0], p[1]), GeoLocal.north(LAT, LON, p[0], p[1]), p[3], e.getValue().fc.customMode()))
                    .append("; ");
        }
        return sb.toString();
    }

    private static boolean up(SitlFleetPhone p, double heightM) {
        double[] pos = p.fc.position();
        return pos != null && pos[3] > heightM - 3;
    }

    private static boolean still(SitlFleetPhone p) {
        double[] pos = p.fc.position();
        return pos != null && Math.hypot(pos[5], pos[6]) < WedgeChecks.CutOff.STILL_MS;
    }

    private boolean down(SitlFleetPhone p) {
        double[] pos = p.fc.position();
        return pos != null && pos[3] < 1.5 && !p.fc.armedFlag();
    }

    /** Down within 25 m of its own home, its own rally point (AC-10) or its exit plan's rally point. */
    private void assertLandedAtItsOwn(String d, ExitPlan plan) {
        SitlFleetPhone p = phones.get(d);
        double[] pos = p.fc.position();
        assertTrue(down(p), d + " landed: " + where());
        List<double[]> own = new ArrayList<>();
        own.add(homes.get(d));
        if (plan != null) own.add(new double[]{plan.rallyLat, plan.rallyLon});
        List<de.droiddrone.common.MissionItem> r = p.rallyRead;
        if (r != null) for (de.droiddrone.common.MissionItem i : r) own.add(new double[]{i.x / 1e7, i.y / 1e7});
        double best = Double.MAX_VALUE;
        for (double[] o : own) best = Math.min(best, GeoLocal.distance(o[0], o[1], pos[0], pos[1]));
        assertTrue(best < 25, d + " landed " + Math.round(best) + " m from its own home or rally point: " + where());
    }
}
