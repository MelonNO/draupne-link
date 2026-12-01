package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.GeoLocal;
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
 * The whole fleet flow against real ArduPilot Copter (five SITL instances, 20 to 24), through the window's own
 * controls: four drones marked and DISPATCHed - each holds at its slot; the pilot TAKEs CONTROL of one and makes the
 * other three a FOLLOW GROUP; DISCARD LEAD on the radio (the drone at the wedge's point is the new lead and leaves
 * straight forward at its own height, flown out by the PC); CALL RESERVE on the radio (a fifth drone climbs from the
 * ground and joins); one follower's link cut (it brakes where it is, holds 2 min, then its RTL climbs straight up where
 * it stopped and takes it home); then the PC gone for everyone (every follower climbs out where it is, the lead home
 * over them). Separation measured all along (never inside the protection: 8 m sideways AND 8 m in height); every drone
 * must end landed at its own home or rally point. Real time, about 20 minutes. gradlew fleetSitl.
 * <p>
 * 2026-11-25 T2 / WEDGE (the pilot's Q-43 - Q-60): the cube's abort layer, lanes and corner exits are gone. DISCARD LEAD
 * takes the point (Q-48) and it leaves straight forward (Q-47) - the window flies it out itself (F-114), as the pilot's
 * sticks do nothing in GUIDED; before, the test's pilot flew the new lead down into the abort layer and out. A cut-off
 * follower's plan has no lane (radius 0): it climbs straight up where it braked (RTL_CONE_SLOPE 0, as Drone setup writes
 * it). The separation rule is the protection's (AirParams radiusM / vertM, Q-57), no longer the cube's 10 m / 9.5 m.
 * <p>
 * 2026-11-26 SitlFlow red: DISCARD LEAD's old lead (D1) joins the new lead's group as a follower (F-207), so the PC is
 * gone for it too and it goes home by its exit plan like the others - before, it was kept out of the cut and sent home
 * last by an RTL from the test, which its follower (still hearing the PC) took back to GUIDED.
 */
@Tag("ardusitl")
class SitlFlowTest {
    static final double LAT = 59.91, LON = 10.72, ALT = 100;
    static final int FIRST = 20;
    private final List<ArduSitl> sitls = new ArrayList<>();
    private final Map<String, SitlFleetPhone> phones = new LinkedHashMap<>();
    private final Map<String, double[]> homes = new HashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private de.droiddrone.pc.gui.FleetOpsAccess ops;
    private double worst = Double.MAX_VALUE;
    private String worstAt = "";
    /** The cut-off followers watched on their way out (WEDGE: brake, hold, straight up). */
    private final Map<String, WedgeChecks.CutOff> watches = new LinkedHashMap<>();

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (SitlFleetPhone p : phones.values()) p.close();
        for (ArduSitl s : sitls) s.close();
    }

    private SitlFleetPhone drone(String name, double e, double n) throws Exception {
        double[] at = GeoLocal.offset(LAT, LON, e, n);
        ArduSitl s = ArduSitl.start(FIRST + sitls.size(), at[0], at[1], ALT, 1);
        sitls.add(s);
        s.awaitReady(120_000);
        assertEquals(0, new de.droiddrone.pc.setup.ardu.ArduTools(s.fc).simpleAccelCal(), "accelerometer");
        // 2026-11-25 T2 / WEDGE: as Drone setup writes it (ArduPlan) - RTL climbs straight up where it is (Q-47)
        assertEquals(0f, s.fc.setParam("RTL_CONE_SLOPE", 0, 3000), "RTL_CONE_SLOPE");
        SitlFleetPhone p = new SitlFleetPhone(s, "DD");
        phones.put(name, p);
        homes.put(name, at);
        return p;
    }

    /** Waits, the PC's tick and the window's refresh running and the separation measured, until ok (fails after ms). */
    private void fly(BooleanSupplier ok, long ms, String what) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            ops.tick();
            ops.refresh(); // F-114: DISCARD LEAD's new lead flown out of the group from here
            measure(what);
            if (ok.getAsBoolean()) return;
            Thread.sleep(250);
        }
        fail("waited " + ms / 1000 + " s for: " + what + " (" + where() + ") " + log);
    }

    private void measure(String phase) {
        Map<String, double[]> at = new LinkedHashMap<>();
        for (Map.Entry<String, SitlFleetPhone> e : phones.entrySet()) at.put(e.getKey(), e.getValue().fc.position());
        List<String> names = new ArrayList<>(at.keySet());
        for (int i = 0; i < names.size(); i++) {
            for (int j = i + 1; j < names.size(); j++) {
                double[] a = at.get(names.get(i)), b = at.get(names.get(j));
                if (a == null || b == null || a[3] < 3 || b[3] < 3) continue; // one on the ground (or taking off from it)
                double m = WedgeChecks.margin(a, b); // T2 / WEDGE: the protection, 8 m / 8 m (was 10 m / 9.5 m)
                if (m < worst) {
                    worst = m;
                    worstAt = names.get(i) + "-" + names.get(j) + " in " + phase + " at " + where();
                }
            }
        }
        long now = System.currentTimeMillis();
        for (WedgeChecks.CutOff w : watches.values()) {
            SitlFleetPhone p = phones.get(w.id);
            w.sample(now, at.get(w.id), p.fc.customMode() == SitlFleetPhone.RTL, at);
        }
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

    private boolean down(SitlFleetPhone p) {
        double[] pos = p.fc.position();
        return pos != null && pos[3] < 1.5 && !p.fc.armedFlag();
    }

    @Test
    void dispatchFollowDiscardCallCutAndHome() throws Exception {
        Assumptions.assumeTrue(ArduSitl.installed(), "ArduPilot SITL not installed");
        String[] sent = {"D1", "D2", "D3", "D4"};
        for (int i = 0; i < sent.length; i++) drone(sent[i], i * 25, 0);
        SitlFleetPhone reserve = drone("R1", 40, 120);
        ops = new de.droiddrone.pc.gui.FleetOpsAccess(null, n -> phones.get(n) == null ? null : phones.get(n).address(), log, (lat, lon) -> ALT);
        ops.onFlyOut((d, lat, lon, alt, ms) -> phones.get(d) == null ? "no such drone" : phones.get(d).flyOut(lat, lon, alt));
        for (ArduSitl s : sitls) s.awaitPreArm(120_000);

        // FD-3: dispatched, each to its slot and layer
        for (String n : sent) ops.click(n, "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
        Thread.sleep(2500);
        double[] target = GeoLocal.offset(LAT, LON, 40, 300);
        ops.dispatch(target[0], target[1]);
        fly(() -> phones.entrySet().stream().filter(e -> !e.getKey().equals("R1")).allMatch(e -> holding(e.getValue(), target)),
                300_000, "all four at their slots");
        assertTrue(String.valueOf(ops.stateOf("D1")).startsWith("YOUR TURN"), "FLEET says YOUR TURN: " + ops.stateOf("D1"));

        // FD-4 / FL-1: the pilot takes D1; the others follow it
        ops.click("D1", "TAKE CONTROL");
        assertEquals("D1", ops.flown());
        phones.get("D1").setPiloted(true);
        for (String f : List.of("D2", "D3", "D4")) ops.click(f, "FOLLOW GROUP: add");
        ops.click("D2", "FOLLOW GROUP: start");
        fly(ops::grouped, 15_000, "the group formed");
        long settle = System.currentTimeMillis() + 60_000;
        fly(() -> System.currentTimeMillis() > settle, 70_000, "the group forming");
        ops.click("R1", "SAFE TO AUTOLAUNCH, ADD TO RESERVE");

        // FL-6: DISCARD LEAD on the radio - WEDGE (Q-48): the drone at the point is the new lead; it leaves straight forward
        // at its own height (Q-47), flown out by the window itself (F-114: in the pilot's session its phone drops the
        // group's orders, and the sticks do nothing in GUIDED)
        String point = inPlace(1);
        assertNotNull(point, "a drone at the point: " + ops.places() + " " + log);
        ops.flip(5);
        String lead = ops.flown();
        assertNotEquals("D1", lead, "a new lead: " + log);
        assertEquals(point, lead, "the drone at the point is the new lead (Q-48): " + log);
        phones.get("D1").setPiloted(false);
        SitlFleetPhone nl = phones.get(lead);
        nl.setPiloted(true);
        fly(() -> ops.memberState(lead) == null, 90_000, lead + " has left the group");
        assertTrue(log.stream().noneMatch(l -> l.contains("FLY IT OUT")), lead + " flown out by the PC, not given up (F-114): " + log);

        // AL-5: CALL RESERVE on the radio - R1 climbs from the ground and joins (WEDGE: down the BACK shaft, in from below)
        ops.flip(6);
        fly(() -> reserve.isFollower() && ops.memberState("R1") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 240_000,
                "R1 in its place");

        // AC-37: one follower's link cut - WEDGE (Q-47): no lane; it brakes where it is, holds 2 min, then its RTL climbs
        // straight up where it stopped and takes it home
        String cut = List.of("D2", "D3", "D4").stream().filter(d -> !d.equals(lead)).findFirst().orElseThrow();
        SitlFleetPhone cp = phones.get(cut);
        cp.linkUp = false;
        long cutAt = System.currentTimeMillis();
        fly(() -> System.currentTimeMillis() - cutAt > 500, 5000, "the cut"); // a datagram already in hand handled
        ExitPlan cutPlan = cp.plan(); // what it flies now: no plan reaches it any more
        assertNotNull(cutPlan, cut + " holds an exit plan");
        assertEquals(0, cutPlan.laneEndRadiusM, 0.05, "no lane: it climbs where it is (Q-47)");
        WedgeChecks.CutOff cw = watch(cut, cutAt, cutPlan);
        fly(() -> cw.climbed || down(cp), 240_000 + Math.round(cutPlan.startDelayS * 1000), cut + " up its own column");
        assertNull(cw.why(WedgeChecks.holdS(cutPlan)), cw + " " + where());
        fly(() -> down(cp), 480_000, cut + " home by its exit plan");
        assertLandedAtItsOwn(cut, cutPlan);

        // AC-37: the PC gone - every follower climbs out where it is after 2 min; the lead home over them after 20 s.
        // 2026-11-26 SitlFlow red: D1, the old lead, is one of the followers now and loses the PC with them. F-207 joins
        // a discarded lead by its own fresh report (before, only the pilot link's word, which this test's window never
        // has: D1 never joined, and stayed in AUTO to the end). Left out of the cut, D1 still heard the PC: the group held
        // it at its place (LEAD DOWN, FL-4) and its follower took the test's RTL back to GUIDED 0.1 s later - D1 hovered
        // at 50 m until the test gave up. Now it must have joined (the pilot, 2026-11-24), and goes home by its own rules
        assertTrue(phones.get("D1").isFollower(), "D1, the old lead, a follower of " + lead + "'s group (F-207): " + log);
        Map<String, ExitPlan> plans = new HashMap<>();
        long goneAt = System.currentTimeMillis();
        List<String> gone = new ArrayList<>();
        for (Map.Entry<String, SitlFleetPhone> p : phones.entrySet()) {
            if (p.getKey().equals(lead) || down(p.getValue())) continue;
            p.getValue().linkUp = false;
            gone.add(p.getKey());
        }
        fly(() -> System.currentTimeMillis() - goneAt > 500, 5000, "the PC gone");
        for (String d : gone) {
            ExitPlan plan = phones.get(d).plan();
            assertNotNull(plan, d + " holds an exit plan");
            plans.put(d, plan);
            watch(d, goneAt, plan);
        }
        assertTrue(plans.containsKey("D1"), "D1 cut off with the other followers: " + plans.keySet());
        double leadAlt = Double.isNaN(nl.leadRtlAltM) ? 80 : nl.leadRtlAltM;
        // the lead holds (its phone's brake; here GUIDED holds it where it is, SITL's own radio being at low throttle)
        fly(() -> System.currentTimeMillis() - goneAt > 20_000, 30_000, "the lead holding");
        nl.rtl(leadAlt);
        fly(() -> plans.keySet().stream().allMatch(d -> down(phones.get(d))) && down(nl), 600_000, "everyone home");
        for (Map.Entry<String, ExitPlan> p : plans.entrySet()) {
            WedgeChecks.CutOff w = watches.get(p.getKey());
            assertNull(w.why(WedgeChecks.holdS(p.getValue())), w + " " + where());
            assertLandedAtItsOwn(p.getKey(), p.getValue());
        }
        assertLandedAtItsOwn(lead, null);
        // 2026-11-26 SitlFlow red: no "old lead last, by RTL at its own height" any more - D1 is a follower and went home
        // above by its exit plan (watched and checked as every other one). That RTL came from the test, not its phone:
        // the stand-in's follower took it back (the phone keeps an RTL it didn't ask for, Q-62; the stand-in doesn't)
        assertTrue(worst > 0, "never two inside 8 m sideways and 8 m in height: " + worst + " (" + worstAt + ")");
    }

    /** The follower in this place now (1 = the point), or null. */
    private String inPlace(int n) {
        for (Map.Entry<String, de.droiddrone.pc.gui.FleetOpsAccess.Place> e : ops.places().entrySet()) if (e.getValue().n() == n) return e.getKey();
        return null;
    }

    /** A cut-off follower watched from now on; its climb's top is its plan's return height over its home. */
    private WedgeChecks.CutOff watch(String d, long cutAt, ExitPlan plan) {
        WedgeChecks.CutOff w = new WedgeChecks.CutOff(d, cutAt, phones.get(d).sitl.homeAlt + plan.returnAltRelM);
        watches.put(d, w);
        return w;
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

    /** In AUTO, within 80 m of the target, standing still: at its LOITER_UNLIM. */
    private static boolean holding(SitlFleetPhone p, double[] target) {
        double[] pos = p.fc.position();
        if (pos == null || p.fc.customMode() != 3) return false;
        return GeoLocal.distance(target[0], target[1], pos[0], pos[1]) < 80 && Math.hypot(pos[5], pos[6]) < 0.5;
    }
}
