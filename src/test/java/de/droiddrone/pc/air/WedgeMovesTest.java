package de.droiddrone.pc.air;

import de.droiddrone.common.group.FleetSpeeds;
import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 WEDGE (the pilot's Q-45 - Q-55): the group's moves in the kinematic model - the wedge turned towards the
 * lead while the leash pulls it, the wave down the places after DISCARD LEAD, a swap over the top, and a reserve that
 * joins from below while the group moves. Separation kept all the way.
 */
class WedgeMovesTest {
    private static boolean has(VirtualAirspace a, String event) {
        return a.events.stream().anyMatch(e -> e.contains(event));
    }

    private static double off(double a, double b) {
        double d = ((a - b) % 360 + 540) % 360 - 180;
        return Math.abs(d);
    }

    /** Q-45: a catch-up to a lead 90 and 180 degrees round - the wedge turns its point to it, everyone on their places. */
    @Test
    void theWedgeTurnsNinetyAndOneEightyDegreesInACatchUp() {
        for (double bearing : new double[]{90, 180}) {
            VirtualAirspace a = Groups.group(8, 3);
            double u = SeparationSuiteTest.leadAlt(a);
            a.pilot = Groups.goTo(0, Groups.LEAD_N, u);
            a.run(5);
            assertEquals(0, a.gc.headingDeg(), 1e-9, "no turn without the leash");
            double far = 1500;
            V2 to = new V2(Math.sin(Math.toRadians(bearing)), Math.cos(Math.toRadians(bearing))).times(far);
            a.pilot = Groups.goTo(to.e(), to.n(), u);
            double worstCell = 0, fastestTip = 0, lastPsi = a.gc.headingDeg();
            boolean turned = false;
            for (int s = 0; s < 2400; s++) {
                a.step();
                double psi = a.gc.headingDeg();
                if (s % 10 == 9) { // over each second (the PC turns it every 0.2 s)
                    fastestTip = Math.max(fastestTip, Math.toRadians(off(psi, lastPsi)) * 64); // 8 followers: the hull's tip 64 m out
                    lastPsi = psi;
                }
                if (off(psi, bearing) < 2) turned = true;
                worstCell = Math.max(worstCell, Groups.worstCellError(a));
            }
            assertTrue(turned, bearing + ": the point turned to the lead: " + a.gc.headingDeg());
            assertEquals(0, off(a.gc.headingDeg(), bearing), GroupController.TURN_START_DEG, bearing + ": it faces the lead");
            assertTrue(fastestTip <= GroupController.TURN_TIP_MS + 0.3, bearing + ": the tip no faster than 3 m/s: " + fastestTip);
            for (GroupController.Member m : a.gc.members().values()) assertEquals(GroupController.State.IN_CELL, m.state(), m.id);
            // at the catch-up's 15 m/s a follower trails its place 5 - 6 m, and up to 10 m while the group halves its speed
            // for one behind and speeds up again (AC-18) - neighbours are a step apart in height: no loss (asserted below)
            assertTrue(worstCell < 12, bearing + ": everyone near its place all the way: " + worstCell);
            assertTrue(Groups.worstCellError(a) < 1.5, bearing + ": on its place at the end");
            V2 rel = a.copters.get("LEAD").pos().minus(a.gc.centre());
            assertEquals(a.params.keepM(), a.gc.outsideEdge(rel), 3, bearing + ": stopped its keeping distance off the lead");
            // the point is the nearest place to the lead
            double[] point = a.gc.cellPlace(Groups.inPlace(a, 1).id);
            VirtualCopter lead = a.copters.get("LEAD");
            for (GroupController.Member m : a.gc.members().values()) {
                double[] pl = a.gc.cellPlace(m.id);
                assertTrue(Math.hypot(pl[0] - lead.e, pl[1] - lead.n) >= Math.hypot(point[0] - lead.e, point[1] - lead.n) - 1e-6,
                        bearing + ": " + m.id + " nearer the lead than the point");
            }
            assertTrue(a.separated(), bearing + ": " + Groups.describe(a) + "\n" + a.events);
        }
    }

    /** Q-48 / Q-55: after DISCARD LEAD every place behind the point moves up one, by the keel - a wave, front first. */
    @Test
    void theWaveAfterDiscardLead() {
        VirtualAirspace a = Groups.group(9, 21);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.onNewLead = id -> a.pilot = Groups.goTo(-200, 200, SeparationSuiteTest.leadAlt(a) + 20);
        a.run(3);
        Map<String, Integer> was = new HashMap<>();
        for (GroupController.Member m : a.gc.members().values()) was.put(m.id, m.place);
        String next = a.gc.discardLead(a.now);
        assertEquals(1, was.get(next));
        Map<String, Double> firstMove = new HashMap<>();
        for (int s = 0; s < 2400; s++) {
            a.step();
            for (GroupController.Member m : a.gc.members().values()) {
                if (m.state() == GroupController.State.MOVING && !firstMove.containsKey(m.id)) {
                    assertFalse(a.gc.leaving(), "nobody moves while the new lead leaves (AC-7)");
                    firstMove.put(m.id, a.t());
                }
            }
        }
        assertTrue(has(a, "NEW LEAD " + next), a.events.toString());
        for (Map.Entry<String, Integer> e : was.entrySet()) {
            if (e.getKey().equals(next)) continue;
            assertEquals(e.getValue() - 1, a.gc.placeOf(e.getKey()), e.getKey() + " one place up\n" + a.events);
        }
        for (int n = 3; n <= 9; n++) {
            String ahead = null, me = null;
            for (Map.Entry<String, Integer> e : was.entrySet()) {
                if (e.getValue() == n - 1) ahead = e.getKey();
                if (e.getValue() == n) me = e.getKey();
            }
            assertTrue(firstMove.get(me) > firstMove.get(ahead), "place " + n + " moves after the one ahead of it: a wave");
        }
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * AC-30 / Q-48: place 4's battery drops under place 3's - a rank apart, the two swap over the top: up their own
     * columns, back along the keel over the wedge, down a shaft, forward under it and up into the other's place.
     */
    @Test
    void aSwapOverTheTop() {
        VirtualAirspace a = Groups.group(4, 31);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        String three = Groups.inPlace(a, 3).id, four = Groups.inPlace(a, 4).id, two = Groups.inPlace(a, 2).id;
        a.copters.get(four).battery = a.copters.get(two).battery - 0.5; // between the point's and place 2's: rank 1 now
        Wedge w = a.gc.wedge();
        double over = Groups.GROUND + w.overAlt(4), under = Groups.GROUND + w.underAlt();
        Map<String, double[]> highLow = new HashMap<>();
        for (String id : List.of(three, four)) highLow.put(id, new double[]{0, Double.MAX_VALUE});
        // the order is checked at every enter or exit, else every 5 min (AC-30): here nobody comes or goes
        for (int s = 0; s < 4500; s++) {
            a.step();
            for (String id : List.of(three, four)) {
                double[] hl = highLow.get(id);
                hl[0] = Math.max(hl[0], a.copters.get(id).u);
                hl[1] = Math.min(hl[1], a.copters.get(id).u);
            }
        }
        assertEquals(3, a.gc.placeOf(four), "the lower battery a rank ahead\n" + a.events);
        assertEquals(4, a.gc.placeOf(three), "\n" + a.events);
        for (String id : List.of(three, four)) {
            assertEquals(over, highLow.get(id)[0], 1.0, id + " out over the top");
            assertEquals(under, highLow.get(id)[1], 1.0, id + " in from below");
        }
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /** Q-46: a reserve called while the group follows the lead comes down a shaft, along under the keel and up into its place. */
    @Test
    void aJoinFromBelowWhileMoving() {
        VirtualAirspace a = Groups.group(4, 41);
        double u = SeparationSuiteTest.leadAlt(a);
        a.pilot = (t, l) -> new double[]{0, Groups.LEAD_N + 2 * t, u}; // 2 m/s north: past the leash, the group in tow
        a.run(40);
        assertTrue(a.gc.velocity().length() > 1, "the group follows: " + a.gc.velocity());
        a.launchReserve("R0", -150, -100, 95);
        double lowest = Double.MAX_VALUE;
        boolean in = false;
        for (int s = 0; s < 4000 && !in; s++) {
            a.step();
            if (a.gc.members().containsKey("R0") && a.gc.members().get("R0").state() == GroupController.State.APPROACH) {
                lowest = Math.min(lowest, a.copters.get("R0").u);
            }
            in = has(a, "IN GROUP R0");
        }
        assertTrue(in, a.events.toString());
        assertEquals(5, a.gc.placeOf("R0"), "at the end (FA8)");
        assertEquals(Groups.GROUND + a.gc.wedge().underAlt(), lowest, 1.0, "in from below: the under-layer (Q-46)");
        assertTrue(a.gc.velocity().length() > 1, "the group still moving");
        a.run(5);
        assertTrue(Groups.worstCellError(a) < 2, "on its place");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * 2026-11-26 (lab-0045, lab-wedge-join): FleetOps adds a called reserve once it is past its own floor, still climbing
     * (the model's launches add theirs at the approach layer). One that took off beside the wedge, its last report a few
     * metres under the group's floor, is planned out sideways past the edge at that height first - and the orders fly any
     * point at the floor at least. Its out stage must count as done there: before, it held at the floor beside the wedge
     * for good (APPROACH; 6.5 min in the lab, then the scene gave up).
     */
    @Test
    void aReservePastItsFloorBesideTheWedgeJoins() {
        VirtualAirspace a = Groups.group(3, 41);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        double under = Groups.GROUND + a.gc.wedge().underAlt() - 3; // its last report: 3 m under the group's floor
        VirtualCopter r = a.add("R0", -26, 0, under); // 16 m beside place 2 (the lab: 15 m), inside the edge's 19 m
        r.homeAmsl = Groups.GROUND;
        r.battery = 80;
        a.follower("R0");
        assertTrue(a.gc.addReserve("R0", 80, new V2(-26, 0), a.gc.nextApproachAlt(), a.now), "taken");
        boolean in = false;
        double highest = under;
        for (int s = 0; s < 3000 && !in; s++) { // 300 s
            a.step();
            highest = Math.max(highest, a.copters.get("R0").u);
            in = has(a, "IN GROUP R0");
        }
        assertTrue(in, "in from beside the wedge (it got up to " + Math.round(highest - Groups.GROUND) + " m): " + a.events);
        assertEquals(4, a.gc.placeOf("R0"), "at the end (FA8)");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /** A reserve as FleetOps adds one (2026-11-26, lab-0045): past its own floor, still climbing to its approach layer. */
    private static VirtualCopter climbingReserve(VirtualAirspace a, String id, double e, double n) {
        VirtualCopter r = a.add(id, e, n, Groups.GROUND + a.params.floorM() + 5);
        r.homeAmsl = Groups.GROUND;
        r.battery = 90;
        a.follower(id);
        assertTrue(a.gc.addReserve(id, 90, new V2(e, n), a.gc.nextApproachAlt(), a.now), "taken");
        return r;
    }

    /** The fastest any order now asks (its velocity, its speed cap), m/s. */
    private static double fastestOrder(VirtualAirspace a) {
        double f = 0;
        for (de.droiddrone.common.group.FollowerBrain b : a.phones.values()) {
            de.droiddrone.common.group.GroupOrder o = b.order();
            if (o != null) f = Math.max(f, Math.max(Math.hypot(o.velE, o.velN), o.speedCap));
        }
        return f;
    }

    /**
     * F-185 (2026-11-26, the lab): a reserve 1 km out, added still climbing while the wedge turns 90 degrees to its lead.
     * Its way in is the world's: no order asks more than the drones' top speed (FleetSpeeds), and it flies about straight
     * to the wait point. Before, its hold and climb points turned with the wedge and its orders added the turn's speed at
     * 1 km: ArduPilot was asked 53 - 64 m/s, and it flew 1371 m for 1022.
     */
    @Test
    void aReserveOneKilometreOutWhileTheWedgeTurnsFliesStraightIn() {
        VirtualAirspace a = Groups.group(4, 51);
        double u = SeparationSuiteTest.leadAlt(a);
        a.pilot = Groups.goTo(1500, 0, u); // 90 degrees round, far: the leash pulls, the wedge turns east
        for (int s = 0; s < 600 && off(a.gc.headingDeg(), 0) < 3; s++) a.step();
        assertTrue(off(a.gc.headingDeg(), 0) >= 3, "the wedge turns: " + a.gc.headingDeg());
        V2 start = a.gc.centre().plus(new V2(-1000, 0)); // 1 km behind it, off the lead's way
        VirtualCopter r = climbingReserve(a, "R0", start.e(), start.n());
        GroupController.Member m = a.gc.members().get("R0");
        double fastest = 0, flown = 0, turnedBy = 0, psi0 = a.gc.headingDeg();
        V2 was = r.pos(), atWait = null;
        boolean in = false;
        for (int s = 0; s < 6000 && !in; s++) {
            a.step();
            fastest = Math.max(fastest, fastestOrder(a));
            turnedBy = Math.max(turnedBy, off(a.gc.headingDeg(), psi0));
            if (atWait == null) {
                flown += r.pos().dist(was);
                was = r.pos();
                if (m.stage >= m.downStage && m.downStage > 0) atWait = r.pos(); // off the wait point, down the BACK shaft
            }
            in = has(a, "IN GROUP R0");
        }
        double straight = atWait == null ? Double.NaN : start.dist(atWait);
        System.out.printf(java.util.Locale.ROOT, "F-185: fastest order %.1f m/s; %.0f m flown for %.0f m; turned %.0f deg; in at %.0f s%n",
                fastest, flown, straight, turnedBy, a.t());
        assertTrue(turnedBy > 60, "the wedge turned meanwhile: " + turnedBy);
        assertTrue(fastest <= FleetSpeeds.FOLLOWER_TOP_MS + 1e-6, "no order over the drones' top speed: " + fastest);
        assertNotNull(atWait, "at the wait point: " + a.events);
        assertTrue(flown <= 1.1 * straight, "about straight to the wait point: " + Math.round(flown) + " m for " + Math.round(straight));
        assertTrue(in, a.events.toString());
        assertEquals(5, a.gc.placeOf("R0"), "at the end (FA8)");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * F-186 (2026-11-26, the lab): the way in at transit speed. A reserve added still climbing, 1 km from a group that
     * holds: after its climb it flies to the wait point at the catch-up's 15 m/s (AirParams.catchUpMs); the moves' 8 m/s
     * only within the leash of the hull and in the wedge. Before, the catch-up was its first stage's alone - the climb's:
     * 1 km at 8.0 m/s, 3 min 17 s, and 4 - 5 min to its place. Q-98 (2026-11-26): its own 18 m/s (wayInMs), the moves' 10.
     */
    @Test
    void aReservesWayInIsFlownAtTransitSpeed() {
        VirtualAirspace a = Groups.group(4, 52);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        VirtualCopter r = climbingReserve(a, "R0", -1000, 0);
        double t0 = a.t(), wayM = 0, wayS = 0, asked = 0, askedMax = 0, inAt = Double.NaN;
        int orders = 0;
        V2 was = r.pos();
        for (int s = 0; s < 6000 && Double.isNaN(inAt); s++) {
            a.step();
            boolean far = a.gc.outsideEdge(r.pos().minus(a.gc.centre())) > a.params.leashM();
            if (far && r.pos().dist(new V2(-1000, 0)) > 50) { // on its way, past its first 50 m (it speeds up)
                wayM += r.pos().dist(was);
                wayS += VirtualAirspace.STEP_MS / 1000.0;
                de.droiddrone.common.group.GroupOrder o = a.phones.get("R0").order();
                double v = Math.hypot(o.velE, o.velN);
                asked += v;
                orders++;
                askedMax = Math.max(askedMax, Math.max(v, o.speedCap));
            }
            was = r.pos();
            if (has(a, "IN GROUP R0")) inAt = a.t();
        }
        assertFalse(Double.isNaN(inAt), a.events.toString());
        double flown = wayM / wayS, took = inAt - t0;
        System.out.printf(java.util.Locale.ROOT, "F-186: way in asked %.1f m/s, flown %.1f m/s; in its place after %.0f s%n",
                asked / orders, flown, took);
        assertEquals(a.params.wayInMs(), asked / orders, 0.5, "the way in asked at its own speed (Q-98: wayInMs)");
        assertTrue(askedMax <= a.params.wayInMs() + 1e-6, "and no faster: " + askedMax);
        // the model flies a GUIDED target with its velocity ~10 % over it (8.9 m/s before, for 8)
        assertTrue(flown > a.params.wayInMs() - 1, "flown at about its " + a.params.wayInMs() + " m/s: " + flown);
        assertTrue(took < 150, "from 1 km into its place in under 2.5 min: " + took + " s");
        assertEquals(5, a.gc.placeOf("R0"));
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * 2026-11-26 (lab-0530, lab-wedge-join): an order's place is where its drone is now - its last report carried on at
     * the report's velocity for the report's age - not where the report had it. Phones report twice a second, the PC
     * orders five times: before, the place was up to half a second old, and in SITL every GUIDED target lay 0.6 - 3.9 m
     * behind its drone at 8 m/s (ArduPilot pulled back by each order, 80 % of the velocity asked flown).
     */
    @Test
    void anOrdersPlaceIsWhereItsDroneIsNowNotWhereItsReportHadIt() {
        VirtualAirspace a = Groups.group(3, 41);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(5);
        long now = a.now + VirtualAirspace.PC_MS;
        Map<String, GroupController.Report> reports = new HashMap<>();
        for (String id : a.gc.members().keySet()) {
            VirtualCopter c = a.copters.get(id);
            boolean old = id.equals("F01"); // heard 400 ms ago, flying east at 8 m/s
            reports.put(id, new GroupController.Report(id, c.pos(), c.u, old ? new V2(8, 0) : V2.ZERO, 0, c.battery, true, 0,
                    old ? now - 400 : now, true, false, Groups.GROUND));
        }
        VirtualCopter l = a.copters.get("LEAD");
        GroupController.Report lead = new GroupController.Report("LEAD", l.pos(), l.u, V2.ZERO, 0, 90, true, 0, now, true, false, Groups.GROUND);
        GroupController.Out out = a.gc.tick(now, reports, lead, List.of(), V2.ZERO);
        de.droiddrone.common.group.GroupOrder o = out.orders().get("F01");
        assertNotNull(o, "F01 ordered: " + out.orders().keySet());
        V2 place = new V2(de.droiddrone.common.group.GeoLocal.east(a.lat0, a.lon0, o.centreLat, o.centreLon) + o.offE,
                de.droiddrone.common.group.GeoLocal.north(a.lat0, a.lon0, o.centreLat, o.centreLon) + o.offN);
        V2 heard = a.copters.get("F01").pos(), there = heard.plus(new V2(8 * 0.4, 0));
        assertEquals(0, place.dist(there), 0.15, "the order's place: where F01 is now, 3.2 m on from its report (" + heard + "): " + place);
        for (String id : List.of("F02", "F03")) { // heard just now: their reports' places
            de.droiddrone.common.group.GroupOrder f = out.orders().get(id);
            V2 at = new V2(de.droiddrone.common.group.GeoLocal.east(a.lat0, a.lon0, f.centreLat, f.centreLon) + f.offE,
                    de.droiddrone.common.group.GeoLocal.north(a.lat0, a.lon0, f.centreLat, f.centreLon) + f.offN);
            assertEquals(0, at.dist(a.copters.get(id).pos()), 0.15, id + ": " + at);
        }
    }

    /**
     * 2026-11-26 (lab-0530, lab-wedge-join): the lab's join with the phones' reports twice a second (FleetRole) - a
     * wedge of three at rest, its lead beside it; once the reserve is at the under-layer the lead flies off at 12 m/s,
     * the group follows it (to 8 m/s) and turns 15 degrees. The reserve climbs straight up into place 4: within 3.5 m of
     * its column (the bench's measure), in the PC's own frame. Before, the orders' places were the reports' (up to
     * half a second old): ArduPilot was held back by each, and climbing past its neighbours' heights, its catch-up cut
     * by ORCA, it fell back along the arm - 4.3 m off its column on the way up, 6.0 m at the top (SITL: 5.0 and 7.9).
     */
    @Test
    void aReserveClimbsIntoItsPlaceWhileTheGroupFollowsWithReportsTwiceASecond() {
        VirtualAirspace a = Groups.group(3, 41);
        a.reportEveryMs = 500;
        double lu = SeparationSuiteTest.leadAlt(a);
        a.pilot = (t, l) -> new double[]{-37.6, 55, lu}; // the lab's: 67 m from the centre, at 326 degrees
        a.run(20);
        Wedge w = a.gc.wedge();
        double appr = a.gc.nextApproachAlt();
        VirtualCopter r = a.add("R0", -20, -80, appr);
        r.homeAmsl = Groups.GROUND;
        r.battery = 95;
        a.follower("R0");
        assertTrue(a.gc.addReserve("R0", 95, new V2(-20, -80), appr, a.now), "taken");
        // 2026-12-01 (Q-76, "come in low"): at the floor layer at its low point beside the wedge - before, BACK's foot
        V2 back = w.lowPoint(4, 4), col = w.at(4);
        double under = w.underAlt(), placeAlt = w.alt(4), climbOff = 0, topOff = 0;
        int phase = 0; // 0 coming, 1 at the under-layer (the lead flies off), 2 climbing
        boolean in = false;
        for (int s = 0; s < 6000 && !in; s++) {
            a.step();
            // the PC's frame now: its centre carried on from its last tick
            V2 centre = a.gc.centre().plus(a.gc.velocity().times((a.now % VirtualAirspace.PC_MS) / 1000.0));
            V2 loc = Wedge.toLocal(r.pos().minus(centre), a.gc.headingDeg());
            double h = r.u - Groups.GROUND;
            if (phase == 0 && h <= under + 3 && loc.dist(back) < 6) {
                phase = 1;
                long t0 = a.now;
                a.pilot = (t, l) -> new double[]{-37.6, 55 + Math.min(300, 12 * (a.now - t0) / 1000.0), lu};
            }
            if (phase == 1 && h > under + 3) phase = 2;
            if (phase == 2 && h < placeAlt - 3) climbOff = Math.max(climbOff, loc.dist(col));
            if (phase == 2) topOff = Math.max(topOff, loc.dist(col));
            in = has(a, "IN GROUP R0");
        }
        assertTrue(in && phase == 2, "in from below (phase " + phase + "): " + a.events);
        assertTrue(a.gc.velocity().length() > 5, "the group following its lead: " + a.gc.velocity());
        assertTrue(off(a.gc.headingDeg(), 0) > 10, "and turned: " + a.gc.headingDeg());
        assertEquals(4, a.gc.placeOf("R0"));
        assertTrue(climbOff <= 3.5, "straight up its column (Q-46): " + climbOff + " m off it on the way up");
        assertTrue(topOff <= 3.5, "and into its place: " + topOff + " m off its column at most");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /** How far q is from a way of straight legs through these points. */
    private static double fromWay(V2 q, List<V2> pts) {
        double d = Double.POSITIVE_INFINITY;
        for (int i = 0; i + 1 < pts.size(); i++) d = Math.min(d, V2.segDist(q, pts.get(i), pts.get(i + 1)));
        return d;
    }

    /**
     * F-194 (2026-11-26, lab-wedge-discard): the wave after DISCARD LEAD as the lab flies it - a wedge of four at rest, its
     * lead beside it, the phones' reports twice a second (FleetRole) and ArduPilot's braking (VirtualCopter.jerk: in the
     * model's way before, a drone stopped on its new place and was down at its height before the end of its way showed).
     * Each move by Wedge.advance's way, measured as the scene does: in the wedge's frame, from 2.5 m off its place until
     * it is within 2 m of its new place and 1.5 m of its height - the moves with a step down (2 to 1, 4 to 3) still coming
     * down when they get there. Within 3.5 m of the way: the old orders, at the reports' places, 2.0 / 0.3 / 3.3 m here
     * (SITL 3.6 / 2.5 / 3.4 at most); the orders' places carried on at the reports' own velocities ran ahead of the
     * braking drones and on past their new places - 3.7 / 0.8 / 6.0 m here, SITL two runs of three over the scene's 4 m.
     */
    @Test
    void theWaveWithReportsTwiceASecondKeepsToTheKeelsWay() {
        VirtualAirspace a = Groups.group(4, 41);
        a.reportEveryMs = 500;
        for (VirtualCopter c : a.copters.values()) c.brakingAsArduPilot();
        double lu = SeparationSuiteTest.leadAlt(a);
        a.pilot = (t, l) -> new double[]{-37.6, 55, lu}; // the lab's: beside the wedge
        a.run(20);
        Map<String, Integer> was = new HashMap<>();
        String[] from = new String[5];
        for (GroupController.Member m : a.gc.members().values()) {
            was.put(m.id, m.place);
            from[m.place] = m.id;
        }
        String next = a.gc.discardLead(a.now);
        assertEquals(1, was.get(next), "the point leaves (Q-48)");
        a.onNewLead = id -> { // a fleet-only drone in the lab: it holds where its way out ended
            VirtualCopter c = a.copters.get(id);
            double e = c.e, n = c.n, u = c.u;
            a.pilot = (t, l) -> new double[]{e, n, u};
        };
        Wedge w = a.gc.wedge();
        V2 c0 = a.gc.centre();
        double psi = a.gc.headingDeg();
        double[] off = new double[5];
        long[] start = {-1, -1, -1, -1, -1}, in = {-1, -1, -1, -1, -1};
        for (int s = 0; s < 1200; s++) { // 2 min
            a.step();
            for (int n = 2; n <= 4; n++) {
                VirtualCopter c = a.copters.get(from[n]);
                V2 loc = Wedge.toLocal(c.pos().minus(c0), psi);
                double h = c.u - Groups.GROUND;
                List<V2> way = new java.util.ArrayList<>(List.of(w.at(n)));
                for (Wedge.Point pt : w.advance(n).get(0).points()) way.add(pt.at());
                if (start[n] < 0 && (loc.dist(w.at(n)) > 2.5 || Math.abs(h - w.alt(n)) > 2)) start[n] = a.now;
                if (start[n] >= 0 && in[n] < 0) {
                    off[n] = Math.max(off[n], fromWay(loc, way));
                    if (loc.dist(w.at(n - 1)) <= 2 && Math.abs(h - w.alt(n - 1)) <= 1.5) in[n] = a.now;
                }
            }
        }
        System.out.printf(java.util.Locale.ROOT, "F-194: the wave off the keel's way: 2 to 1 %.1f m, 3 to 2 %.1f m, 4 to 3 %.1f m%n", off[2], off[3], off[4]);
        assertEquals(0, a.gc.centre().dist(c0), 0.5, "the group held still");
        for (int n = 2; n <= 4; n++) {
            assertTrue(in[n] > 0, from[n] + " reached place " + (n - 1) + ": " + a.events);
            assertEquals(n - 1, a.gc.placeOf(from[n]), from[n] + " one place up (Q-55)");
            assertTrue(off[n] <= 3.5, String.format(java.util.Locale.ROOT, "%s went %d to %d by the keel's way: %.1f m off it", from[n], n, n - 1, off[n]));
        }
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    // ------------------------------------------------------------------ 2026-11-26 (lab-1710): a move's way sped up in time

    /** Degrees between two directions (0 - 180). */
    private static double angleDeg(V2 a, V2 b) {
        double c = a.dot(b) / Math.max(1e-9, a.length() * b.length());
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c))));
    }

    /** The order's velocity (east, north). */
    private static V2 orderVel(VirtualAirspace a, String id) {
        de.droiddrone.common.group.GroupOrder o = a.phones.get(id).order();
        return o == null ? null : new V2(o.velE, o.velN);
    }

    /**
     * 2026-11-26 (lab-1710, lab-wedge-discard: "MobileWhiskey went 2 to 1 by the keel's way: 4.1 m off it"): the wave's 2
     * to 1 sets off at rest 20 m beside place 3's drone, at its height. ORCA's half-plane for two drones at rest that far
     * apart lets each close at 0.75 m/s ((20 - 11) / 6 s, half each), so the way's (5.3, 5.3) went out as (0.8, 5.7) for
     * 1.2 s (SITL's GUIDED targets 18:14:43.36 - 44.35); ArduPilot built speed north, took 2 s to turn to the way and ran
     * 4.2 m off it and 3.4 m past place 1. Sped up in time, along its way, its first orders lie inside that half-plane
     * (which opens as it moves): each heads along the way - within 15 deg (ORCA's half-plane still bends it 10 deg as the
     * reports catch up; before, 37) - with the lab's settings before Q-98 and after.
     */
    @Test
    void theWavesTwoToOneSetsOffAlongItsWayBesidePlaceThreesDrone() {
        for (boolean before : new boolean[]{true, false}) {
            String when = before ? "before Q-98" : "Q-98";
            VirtualAirspace a = Groups.group(4, 41, before ? beforeQ98() : Groups.params());
            a.reportEveryMs = 500;
            for (VirtualCopter c : a.copters.values()) asTheLab(c, before);
            double lu = SeparationSuiteTest.leadAlt(a);
            a.pilot = (t, l) -> new double[]{-37.6, 55, lu}; // the lab's: beside the wedge
            a.run(20);
            String[] from = new String[5];
            for (GroupController.Member m : a.gc.members().values()) from[m.place] = m.id;
            a.gc.discardLead(a.now);
            a.onNewLead = id -> { // a fleet-only drone in the lab: it holds where its way out ended
                VirtualCopter c = a.copters.get(id);
                double e = c.e, n = c.n, u = c.u;
                a.pilot = (t, l) -> new double[]{e, n, u};
            };
            Wedge w = a.gc.wedge();
            V2 way = Wedge.toWorld(w.at(1).minus(w.at(2)), a.gc.headingDeg());
            List<String> seen = new java.util.ArrayList<>();
            double worst = 0;
            for (int s = 0; s < 1200 && seen.size() < 8; s++) {
                a.step();
                if (s % 2 != 0 || a.gc.members().get(from[2]).state() != GroupController.State.MOVING) continue;
                V2 v = orderVel(a, from[2]);
                if (v == null || v.length() < 0.2) continue; // still held (the new lead not out yet)
                worst = Math.max(worst, angleDeg(v, way));
                seen.add(String.format(java.util.Locale.ROOT, "(%.2f, %.2f)", v.e(), v.n()));
            }
            assertEquals(8, seen.size(), when + ": " + from[2] + " set off: " + a.events);
            assertTrue(worst <= 15, when + ": " + from[2] + "'s first orders 2 to 1 head along its way (45 deg): " + Math.round(worst)
                    + " deg off at most - " + seen);
            for (int s = 0; s < 1200 && a.gc.placeOf(from[2]) != 1; s++) a.step();
            assertEquals(1, a.gc.placeOf(from[2]), when + ": in place 1 - " + a.events);
            assertTrue(a.separated(), when + ": " + Groups.describe(a) + "\n" + a.events);
        }
    }

    /**
     * 2026-11-26 (lab-1710, lab-wedge-join: "4.7 m off the way"): the lab's join, the lead off as the reserve reaches the
     * under-layer - the group sets off after it just as the reserve turns at the keel's corner under rank 2 to fly out
     * under place 4. Its new leg went out at full speed in one order (SITL: 9.1 m/s west at 18:01:39.83), ArduPilot (WP_ACC
     * 4, jerk 5) spent all of its acceleration on it: its desired north speed fell from 2.0 to 0.9 m/s while 2.6 - 6.0 were
     * asked, and it fell 4.4 m behind the keel's way in the placed drones' frame. Now its own velocity (its order's less the
     * group's) grows at most the group's own acceleration a second (accelMs2 x 0.2 s an order, a little more for the
     * wedge's turn and the catch-up across the leg); and it keeps to its way (the bench's 4 m).
     */
    @Test
    void aReservesLegAtTheKeelsCornerIsSpedUpInTimeWhileTheGroupSetsOff() {
        for (boolean before : new boolean[]{true, false}) {
            String when = before ? "before Q-98" : "Q-98";
            AirParams p = before ? beforeQ98() : Groups.params();
            VirtualAirspace a = Groups.group(3, 41, p);
            a.reportEveryMs = 500;
            for (VirtualCopter c : a.copters.values()) asTheLab(c, before);
            double lu = SeparationSuiteTest.leadAlt(a);
            a.pilot = (t, l) -> new double[]{-37.6, 55, lu}; // the lab's: 67 m from the centre, at 326 degrees
            a.run(20);
            Wedge w = a.gc.wedge();
            double appr = a.gc.nextApproachAlt();
            VirtualCopter r = a.add("R0", -20, -80, appr);
            asTheLab(r, before);
            r.homeAmsl = Groups.GROUND;
            r.battery = 95;
            a.follower("R0");
            assertTrue(a.gc.addReserve("R0", 95, new V2(-20, -80), appr, a.now), "taken");
            GroupController.Member m = a.gc.members().get("R0");
            // 2026-12-01 (Q-76, "come in low"): its way at the floor layer from its low point beside the wedge straight in
            // under its place - before, from BACK's foot along the keel, its corner under rank 2, out under place 4
            V2 back = w.lowPoint(4, 4);
            List<V2> keelWay = List.of(back, w.at(4));
            double under = w.underAlt(), keelOff = 0, worstGrowth = 0;
            String worstSaid = "-";
            int phase = 0; // 0 coming, 1 at the under-layer (the lead flies off), 2 climbing
            V2 ownWas = null;
            boolean in = false;
            for (int s = 0; s < 6000 && !in; s++) {
                a.step();
                V2 centre = a.gc.centre().plus(a.gc.velocity().times((a.now % VirtualAirspace.PC_MS) / 1000.0));
                V2 loc = Wedge.toLocal(r.pos().minus(centre), a.gc.headingDeg());
                double h = r.u - Groups.GROUND;
                if (phase == 0 && h <= under + 3 && loc.dist(back) < 6) {
                    phase = 1;
                    long t0 = a.now;
                    a.pilot = (t, l) -> new double[]{-37.6, 55 + Math.min(300, 12 * (a.now - t0) / 1000.0), lu};
                }
                if (phase == 1 && h > under + 3) phase = 2;
                if (phase == 1) keelOff = Math.max(keelOff, fromWay(loc, keelWay));
                if (phase >= 1 && a.now % VirtualAirspace.PC_MS == 0 && m.state() == GroupController.State.APPROACH) {
                    V2 v = orderVel(a, "R0");
                    V2 own = v == null ? null : v.minus(a.gc.velocity());
                    if (own != null && ownWas != null && own.length() - ownWas.length() > worstGrowth) {
                        worstGrowth = own.length() - ownWas.length();
                        worstSaid = String.format(java.util.Locale.ROOT, "%.1f to %.1f m/s at %.1f s, the group at %.1f m/s", ownWas.length(),
                                own.length(), a.t(), a.gc.velocity().length());
                    }
                    ownWas = own;
                }
                in = has(a, "IN GROUP R0");
            }
            System.out.printf(java.util.Locale.ROOT, "lab-1710 join (%s): %.1f m off the keel's way; its own speed grew %.2f m/s in one order at most (%s)%n",
                    when, keelOff, worstGrowth, worstSaid);
            assertTrue(in && phase == 2, when + ": in from below (phase " + phase + "): " + a.events);
            assertTrue(a.gc.velocity().length() > 3, when + ": the group following its lead: " + a.gc.velocity());
            assertTrue(worstGrowth <= p.accelMs2() * VirtualAirspace.PC_MS / 1000.0 + 0.6, when + ": its own speed sped up in time"
                    + " - one order " + worstSaid);
            assertTrue(keelOff <= 4, when + ": along the keel at the under-layer to under its place (Q-46): " + keelOff + " m off it");
            assertTrue(a.separated(), when + ": " + Groups.describe(a) + "\n" + a.events);
        }
    }

    // ------------------------------------------------------------------ Q-98 (2026-11-26): quicker movement

    /** The group's speeds before Q-98: moves in the group 8 m/s, the catch-up and a reserve's way in 15. */
    private static AirParams beforeQ98() {
        AirParams d = Groups.params();
        return new AirParams(d.cellM(), d.layerM(), d.radiusM(), d.keepOutM(), d.leashM(), d.keepM(), d.floorM(), 8, 15, d.accelMs2(),
                d.lostWaitMs(), d.lostMoveM(), d.holdMs(), d.refreshMs(), d.leadSilentMs(), d.orderCheckMs(), d.transitWaitMs(),
                d.ceilingM(), d.brakeMs2(), d.backM(), d.vertM(), 15);
    }

    /**
     * A drone braking as the lab's SITL drones do (F-194: WP_ACC 4, jerk 5), its height changes as Drone setup sets them
     * now (Q-98: 3 m/s down, 2.5 m/s/s) or before (2.5 m/s down, ArduPilot's own 1 m/s/s); climbs 5 m/s either way.
     */
    private static VirtualCopter asTheLab(VirtualCopter c, boolean beforeQ98) {
        c.brakingAsArduPilot();
        if (beforeQ98) {
            c.accelU = VirtualCopter.ARDUPILOT_ACCEL_Z_MS2;
            c.descent = 2.5;
        }
        return c;
    }

    /**
     * Seconds from the call of a reserve on the ground 1 km from a wedge of four that holds (its lead hovering in its band)
     * until it is IN GROUP in place 5 - its launch climb, its way in, down BACK, under the keel and up - with the phones'
     * reports twice a second.
     */
    private static double oneKilometreJoinS(boolean beforeQ98) {
        VirtualAirspace a = Groups.group(4, 61, beforeQ98 ? beforeQ98() : Groups.params());
        a.reportEveryMs = 500;
        for (VirtualCopter c : a.copters.values()) asTheLab(c, beforeQ98);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(5);
        double t0 = a.t();
        a.launchReserve("R0", -1000, 0, 95);
        asTheLab(a.copters.get("R0"), beforeQ98);
        for (int s = 0; s < 6000 && !has(a, "IN GROUP R0"); s++) a.step();
        String when = beforeQ98 ? "before Q-98" : "Q-98";
        assertTrue(has(a, "IN GROUP R0"), when + ": in within 10 min - " + a.events);
        assertEquals(5, a.gc.placeOf("R0"), when + ": at the end (FA8)");
        assertTrue(a.separated(), when + ": " + Groups.describe(a) + "\n" + a.events);
        return a.t() - t0;
    }

    /**
     * Q-98 (2026-11-26, the pilot: "Make the movement quicker"): a reserve called 1 km from the wedge is in its place
     * sooner with the new speeds - the way in at 18 m/s (was 15), the moves at 10 (was 8), descents at 3 m/s (was 2.5)
     * and the climbs and descents speeding up and braking at 2.5 m/s/s (ArduPilot's own 1 before) - with ArduPilot's
     * braking (VirtualCopter.brakingAsArduPilot) and separation kept. The lab (16:34 - 16:39): 2:45 - 4 min a join.
     */
    @Test
    void aReserveOneKilometreOutIsInItsPlaceSoonerWithTheQuickerSpeeds() {
        double before = oneKilometreJoinS(true), after = oneKilometreJoinS(false);
        System.out.printf(java.util.Locale.ROOT, "Q-98: a reserve 1 km out in its place after %.0f s, before %.0f s%n", after, before);
        assertTrue(after <= 0.9 * before, "at least a tenth sooner: " + after + " s, before " + before + " s");
        assertTrue(after < 150, "within 2.5 min of its call: " + after + " s");
    }

    /**
     * Q-98: the pilot's afternoon in the lab (16:34 - 16:39), in the model - a group of one, its lead flying off 1 km
     * east at its 15 m/s, two reserves called at once about 700 m away. {first IN GROUP, second IN GROUP, both in
     * and the group closed on its lead (RESERVE ARRIVED for both, Q-33), the second granted its way down BACK} seconds
     * from the call.
     */
    private static double[] twoReservesWhileTheGroupFollows(boolean beforeQ98) {
        VirtualAirspace a = Groups.group(1, 71, beforeQ98 ? beforeQ98() : Groups.params());
        a.reportEveryMs = 500;
        for (VirtualCopter c : a.copters.values()) asTheLab(c, beforeQ98);
        double u = SeparationSuiteTest.leadAlt(a);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, u);
        a.run(5);
        a.pilot = Groups.goTo(1000, Groups.LEAD_N, u);
        double t0 = a.t();
        List<String> ids = List.of("R0", "R1");
        a.launchReserve("R0", 500, -500, 95); // two posts side by side: both at the wait point about together
        a.launchReserve("R1", 540, -520, 96);
        for (String id : ids) asTheLab(a.copters.get(id), beforeQ98);
        Map<String, Double> in = new HashMap<>(), down = new HashMap<>();
        double arrived = Double.NaN;
        for (int s = 0; s < 6000 && Double.isNaN(arrived); s++) {
            a.step();
            for (String id : ids) {
                GroupController.Member m = a.gc.members().get(id);
                if (m != null && m.state() == GroupController.State.APPROACH && m.downStage > 0 && m.stage >= m.downStage) {
                    down.putIfAbsent(id, a.t() - t0);
                }
                if (!in.containsKey(id) && has(a, "IN GROUP " + id)) in.put(id, a.t() - t0);
            }
            if (in.size() == 2 && a.gc.closedOnLead()) arrived = a.t() - t0;
        }
        String when = beforeQ98 ? "before Q-98" : "Q-98";
        assertEquals(2, in.size(), when + ": both in their places - " + a.events);
        assertFalse(Double.isNaN(arrived), when + ": the group closed on its lead - " + a.events);
        assertTrue(a.separated(), when + ": " + Groups.describe(a) + "\n" + a.events);
        String first = in.get("R0") <= in.get("R1") ? "R0" : "R1", second = first.equals("R0") ? "R1" : "R0";
        return new double[]{in.get(first), in.get(second), arrived, down.getOrDefault(second, Double.NaN)};
    }

    /**
     * Q-98 (2026-11-26): the lab's afternoon - two reserves called while the group follows its lead 1 km off - is over
     * sooner: the group follows at the moves' 10 m/s while reserves come in (was 8: 165 s for 1 km in the lab), the
     * reserves fly in at 18, and the second comes down the BACK shaft while the first climbs into its place - the way in
     * is held in two (Wedge.in): once the first is under its rank, the shaft's foot is let go. Before, the second waited
     * at its wait point until the first was in its place (the lab: 28 s).
     */
    @Test
    void twoReservesCalledWhileTheGroupFollowsArriveSoonerAndTheSecondComesDownWhileTheFirstClimbs() {
        double[] before = twoReservesWhileTheGroupFollows(true), after = twoReservesWhileTheGroupFollows(false);
        System.out.printf(java.util.Locale.ROOT, "Q-98: two reserves both arrived after %.0f s, before %.0f s (in their places at %.0f / %.0f s,"
                + " before %.0f / %.0f s; the second down BACK at %.0f s)%n", after[2], before[2], after[0], after[1], before[0], before[1], after[3]);
        assertTrue(after[2] < before[2] - 5, "both arrived sooner: " + after[2] + " s, before " + before[2] + " s");
        // 2026-11-30 (the SITL lab's lab-wedge-join red): 9 s, was 10 - a reserve on its way to its wait point now keeps
        // clear of the BACK shaft's column while the other comes down it (GroupController.safeVelocities): here 1 s (112.0
        // s before that fix, 113.0 s with it, against 122.6 - 123 before Q-98). Separation first
        assertTrue(after[1] < before[1] - 9, "the second in its place 9 s sooner or more: " + after[1] + " s, before " + before[1] + " s");
        assertTrue(after[3] < after[0], "the second came down BACK while the first climbed into its place: down at " + after[3]
                + " s, the first in at " + after[0] + " s");
    }

    // ------------------------------------------------------------------ 2026-11-30 (Q-98's follow-up): moves at 12 m/s

    /**
     * 2026-11-30 (Q-98's follow-up): the model flies GUIDED at the velocity asked, its target set where the drone is with
     * every order (the PC's five a second, its phone's ten) - as ArduPilot does. Before, it moved its target a step (0.1 s)
     * on before it measured the place error and flew 12 % over: asked 10.8 m/s - 1.2 back on a group at 12 - it flew
     * 12.0, and the move's last metres never closed.
     */
    @Test
    void theModelFliesGuidedAtTheVelocityAsked() {
        for (boolean ardu : new boolean[]{false, true}) {
            VirtualCopter c = new VirtualCopter("F", 0, 0, 100, 0, 1);
            if (ardu) c.brakingAsArduPilot();
            double asked = 10.8, oe = 0, on = 0;
            for (int s = 0; s < 300; s++) { // 30 s
                if (s % 2 == 0) { // the PC's order every 0.2 s: its place now (GroupController.placeNow), the velocity asked
                    oe = c.e;
                    on = c.n;
                }
                double age = (s % 2) * 0.1; // its phone's target every 0.1 s: the order carried on (FollowerRule)
                double[] at = de.droiddrone.common.group.GeoLocal.offset(60, 10, oe, on + asked * age);
                c.apply(de.droiddrone.common.group.FleetIntent.guided(at[0], at[1], 100, Double.NaN, 24, 0, asked), 60, 10);
                c.step(0.1, 0, 0, 0);
            }
            assertEquals(asked, Math.hypot(c.ve, c.vn), 0.05, (ardu ? "ArduPilot's braking" : "the model's own") + ": the velocity asked");
        }
    }

    /**
     * 2026-11-30 (Q-98's follow-up, the pilot's "moves in the group 12 m/s"): a group of twelve following its lead far
     * ahead at the moves' 12 m/s; the drone at the point is taken home by ArduPilot (F-171) and the wave fills its place
     * one move after another - each move ends in its place (the controller's 2 m), none hangs short. Before (the model
     * 12 % over the velocity asked), the second move hung 2.0 - 2.4 m behind its point for good (OwnWayHomeTest's 3.5
     * min stall) - why the moves were held at 10.
     */
    @Test
    void theMovesCloseAtTwelveWhileTheGroupFollows() {
        assertEquals(12, Groups.params().moveCapMs(), 1e-9, "the pilot's 12 m/s (Q-98)");
        VirtualAirspace a = Groups.group(12, 171);
        // 2026-12-01 (Q-77, "following the lead first"): the lead at the moves' 12 m/s - faster, the group follows it at
        // the catch-up's 15 and the wave waits until it slows (FollowFirstTest); before, at its 15
        a.copters.get("LEAD").pilotSpeed = Groups.params().moveCapMs();
        a.pilot = Groups.goTo(0, 3000, a.copters.get("LEAD").u); // far ahead: the group follows
        a.run(25);
        String home = Groups.inPlace(a, 1).id;
        a.fcRtl(home);
        Map<String, Double> started = new HashMap<>();
        double slowestAtClose = Double.MAX_VALUE, longest = 0;
        java.util.Set<Integer> all = new java.util.TreeSet<>();
        for (int n = 1; n <= 11; n++) all.add(n);
        java.util.function.Supplier<java.util.Set<Integer>> places = () -> {
            java.util.Set<Integer> p = new java.util.TreeSet<>();
            for (GroupController.Member m : a.gc.members().values()) if (m.place > 0) p.add(m.place);
            return p;
        };
        for (int s = 0; s < 3000 && !places.get().equals(all); s++) {
            a.step();
            for (GroupController.Member m : a.gc.members().values()) {
                if (m.state() == GroupController.State.MOVING) {
                    started.putIfAbsent(m.id, a.t());
                } else if (started.containsKey(m.id) && m.place > 0) { // in its place: the move closed - how fast the group flew
                    longest = Math.max(longest, a.t() - started.remove(m.id));
                    slowestAtClose = Math.min(slowestAtClose, a.gc.velocity().length());
                }
            }
        }
        System.out.printf(java.util.Locale.ROOT, "Q-98 (12 m/s): the wave's moves closed with the group at %.1f m/s or more, the longest %.0f s%n",
                slowestAtClose, longest);
        assertEquals(all, places.get(), "the wave filled the point's place: " + a.events);
        assertTrue(started.isEmpty(), "no move left hanging: " + started.keySet());
        assertTrue(slowestAtClose > 11.5, "every move closed with the group at the moves' 12 m/s: " + slowestAtClose);
        assertTrue(longest < 30, "each move closed within 30 s: " + longest);
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    // ------------------------------------------------------------------ 2026-11-30: the SITL lab's lab-wedge-join red

    /**
     * The lab's lab-wedge-join, 2026-11-30 21:51:04 (its 97 s; ArduPilot's own logs): MobileYankee and MobileX-ray 7.5 m
     * apart sideways and 6.5 m in height. Three reserves had left the ground in a row 25 m apart; a group formed round the
     * first (place 1). MobileYankee (approach layer 80 m) came to its wait point first and was granted the BACK shaft:
     * over to the shaft's top and down it at 2.4 m/s. MobileX-ray, climbed to its own approach layer (70 m) 17 m west of
     * the wedge, flew to its wait point at the moves' cap near the wedge (12 m/s asked, 11 flown) on a straight line that
     * passed 6 m from the shaft, under MobileYankee's way down. Its wait holds nothing, and the safe velocities counted
     * MobileYankee, a layer over it, only once its reports showed it coming down: X-ray was turned aside 0.6 s before the
     * closest. Here the same - with ArduPilot's braking and the phones' reports twice a second - X's climb started at
     * every height from 20 to 62 m: when it sets off for its wait point against when the other comes down the shaft.
     * Before the fix: 7.2 m sideways, 7.7 m in height (X from 35 m); with the moves at 10 or 8 m/s, or the shaft's rules
     * before Q-98, still under 8 m both ways.
     */
    @Test
    void aReserveOnItsWayToItsWaitPointKeepsClearOfTheBackShaftWhileAnotherComesDownIt() {
        StringBuilder worst = new StringBuilder();
        double margin = Double.MAX_VALUE;
        String marginAt = "";
        for (double fromAgl = 20; fromAgl <= 62; fromAgl += 1) {
            VirtualAirspace a = Groups.group(1, 41);
            a.reportEveryMs = 500;
            for (VirtualCopter c : a.copters.values()) c.brakingAsArduPilot();
            VirtualCopter lead = a.copters.get("LEAD"); // the lab's lead: 37 m west and 55 m north of the centre
            lead.e = -37.5;
            lead.n = 55;
            a.pilot = Groups.goTo(-37.5, 55, lead.u);
            a.run(5);
            VirtualCopter x = a.add("X", -42, 0, Groups.GROUND + fromAgl), y = a.add("Y", -50, 0, Groups.GROUND + 80);
            for (VirtualCopter c : List.of(x, y)) {
                c.brakingAsArduPilot();
                c.homeAmsl = Groups.GROUND;
                c.battery = 95;
                a.follower(c.id);
            }
            assertTrue(a.gc.addReserve("X", 95, new V2(-42, 0), Groups.GROUND + 70, a.now), "X taken, its layer 70 m");
            assertTrue(a.gc.addReserve("Y", 96, new V2(-50, 0), Groups.GROUND + 80, a.now), "Y taken, its layer 80 m");
            for (int s = 0; s < 3000 && !(has(a, "IN GROUP X") && has(a, "IN GROUP Y")); s++) {
                a.step();
                double h = Math.hypot(x.e - y.e, x.n - y.n), v = Math.abs(x.u - y.u), m = Math.max(h - 8, v - 8);
                if (m < margin) {
                    margin = m;
                    marginAt = String.format(java.util.Locale.ROOT, "X from %.0f m: %.1f m apart sideways, %.1f m in height at %.1f s", fromAgl,
                            h, v, a.t());
                }
            }
            assertTrue(has(a, "IN GROUP X") && has(a, "IN GROUP Y"), fromAgl + ": both in - " + a.events);
            if (!a.separated()) {
                ExitPlanner.Closest c = a.closest();
                worst.append(String.format(java.util.Locale.ROOT, "%n  X from %.0f m: %s and %s %.1f m apart sideways, %.1f m in height at %.1f s",
                        fromAgl, c.a(), c.b(), c.horizontalM(), c.verticalM(), a.closestAtS()));
            }
        }
        System.out.printf(java.util.Locale.ROOT, "lab-wedge-join: X and Y at their closest %.1f m over the protection (8 m sideways or in height) - %s%n",
                margin, marginAt);
        assertEquals("", worst.toString(), "every pair 8 m apart sideways or 8 m in height");
    }
}
