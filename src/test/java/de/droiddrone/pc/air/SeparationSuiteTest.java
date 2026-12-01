package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PRD AC-14 and AC-26, the separation suite: every case in the kinematic model, the phones' own rules and the PC's
 * group controller as they run, the closest approach measured every 0.1 s. Any pair inside the protection radius
 * sideways AND the vertical protection in height fails. The closest approach of each case is written to
 * build/air-separation.txt. Not tried on a drone; ArduPilot's own behaviour is modelled, not run (SITL comes later).
 * <p>
 * 2026-11-25 WEDGE (the pilot's Q-43 - Q-60): the group flies the wedge - the point facing the lead, a rank 10 m back,
 * 10 m out and a step higher; 8 m sideways and 8 m in height protection. Rewritten from the cube's suite: the same
 * cases, the cube's layers and faces read as the wedge's ranks and arms.
 */
class SeparationSuiteTest {
    private static final List<String> TABLE = new ArrayList<>();

    private static void record(String name, VirtualAirspace a) {
        TABLE.add(String.format(Locale.ROOT, "%-46s %s", name, Groups.describe(a)));
        assertTrue(a.separated(), name + ": " + Groups.describe(a) + "\nevents: " + a.events);
    }

    @AfterAll
    static void writeTable() throws Exception {
        Path out = Path.of("build", "air-separation.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, TABLE);
        TABLE.forEach(System.out::println);
    }

    static double leadAlt(VirtualAirspace a) {
        return a.copters.get("LEAD").u;
    }

    private static boolean has(VirtualAirspace a, String event) {
        return a.events.stream().anyMatch(e -> e.contains(event));
    }

    /** The places the group's members hold now, in order. */
    private static List<Integer> places(VirtualAirspace a) {
        return a.gc.members().values().stream().filter(m -> m.place > 0).map(m -> m.place).sorted().toList();
    }

    // ------------------------------------------------------------------ hand-overs

    @Test
    void discardLeadTheNewLeadLeavesForwardFromThePointAndTheWaveFillsIt() {
        VirtualAirspace a = Groups.group(20, 11);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        double away = leadAlt(a);
        a.onNewLead = id -> a.pilot = Groups.goTo(-150, -300, away + 10);
        a.run(5);
        String next = a.gc.discardLead(a.now);
        assertNotNull(next);
        a.run(400); // the wave down 19 places, each across the keel
        assertTrue(has(a, "NEW LEAD " + next), a.events.toString());
        assertEquals(next, a.leadId);
        assertTrue(a.outside.contains("LEAD"), "the old lead keeps its mode, outside the group (E3)");
        List<Integer> want = new ArrayList<>();
        for (int n = 1; n <= 19; n++) want.add(n);
        assertEquals(want, places(a), "every place from the point on taken again: the wave (Q-55)\n" + a.events);
        record("hand-over (DISCARD LEAD)", a);
    }

    @Test
    void aLeadSilentThirtySecondsIsTakenOverByThePoint() {
        VirtualAirspace a = Groups.group(20, 12);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.onNewLead = id -> a.pilot = Groups.goTo(250, 0, leadAlt(a) + 30);
        a.run(5);
        String point = Groups.inPlace(a, 1).id;
        a.setLink("LEAD", false);
        a.run(120);
        assertTrue(has(a, "LEAD TAKEN OVER " + point), a.events.toString());
        assertTrue(has(a, "NEW LEAD"));
        record("automatic takeover (lead silent 30 s)", a);
    }

    // ------------------------------------------------------------------ reserves

    /** Ten followers: their five reserves' approach layers fit under the 160 m ceiling (AC-13; the cube's case had 12). */
    @Test
    void oneToFiveReservesJoinFromOneSite() {
        for (int k = 1; k <= 5; k++) {
            VirtualAirspace a = Groups.group(10, 20 + k);
            a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
            a.run(2);
            for (int i = 0; i < k; i++) a.launchReserve("R" + i, -400, i * 25.0, 95);
            a.run(260 + 40 * k);
            for (int i = 0; i < k; i++) assertTrue(has(a, "IN GROUP R" + i), k + " reserves: " + a.events);
            record(k + " reserve(s) from one site", a);
        }
    }

    /** Twelve followers: four reserves' approach layers fit under the 160 m ceiling (AC-13; the cube's case had 16). */
    @Test
    void reservesJoinFromSeveralSitesAtOnce() {
        VirtualAirspace a = Groups.group(12, 30);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(2);
        a.launchReserve("R0", -400, 0, 95);
        a.launchReserve("R1", 400, 0, 96);
        a.launchReserve("R2", 0, -500, 97);
        a.launchReserve("R3", 300, 300, 98);
        a.run(400);
        for (int i = 0; i < 4; i++) assertTrue(has(a, "IN GROUP R" + i), a.events.toString());
        record("4 reserves from 4 sites", a);
    }

    // ------------------------------------------------------------------ the lead and other drones

    @Test
    void theLeadFlownStraightThroughTheGroupMakesItGiveWay() {
        for (double speed : new double[]{8, 12}) {
            VirtualAirspace a = Groups.group(20, 40);
            double alt = a.gc.rankAmsl(5); // a middle rank's height: the worst one (before, the cube's middle layer)
            VirtualCopter lead = a.copters.get("LEAD");
            lead.e = 0;
            lead.n = 300;
            lead.u = alt;
            a.pilot = (t, l) -> new double[]{0, 300 - speed * t, alt};
            a.run(70);
            assertTrue(has(a, "TRAFFIC"));
            record("lead flown through the group at " + (int) speed + " m/s", a);
        }
    }

    @Test
    void convergingOnAnotherGroupTheGroupStopsShortOfIt() {
        VirtualAirspace a = Groups.group(12, 50);
        // another group's drones parked 400 m east at its own ranks' heights: the lead pulls this group towards them
        Wedge w = new Wedge(a.params);
        for (int i = 0; i < 8; i++) {
            V2 c = w.at(i + 1);
            String id = "X" + i;
            a.add(id, 400 + c.e(), c.n(), a.gc.rankAmsl(Wedge.rank(i + 1)));
            a.outside.add(id);
        }
        a.pilot = Groups.goTo(520, 0, a.gc.rankAmsl(8));
        a.run(120);
        double worstGap = Double.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            VirtualCopter x = a.copters.get("X" + i);
            worstGap = Math.min(worstGap, a.gc.outsideEdge(new V2(x.e, x.n).minus(a.gc.centre())));
        }
        assertTrue(worstGap >= a.params.radiusM(), "the group's edge stays clear of the other group: " + worstGap);
        record("groups converging", a);
    }

    // ------------------------------------------------------------------ links

    /** The point, each arm, and an arm's end: cut off, the group moves away, the drone climbs where it hangs and goes home. */
    @Test
    void eachDronesLinkLostAtThePointOnEachArmAndAtAnArmsEndTheGroupMovesAwayAndTheDroneLeavesAlone() {
        int[] at = {1, 2, 5, 20};
        String[] name = {"the point", "left arm", "right arm", "left arm's end"};
        for (int k = 0; k < at.length; k++) {
            VirtualAirspace a = Groups.group(20, 60 + k);
            a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
            a.run(3);
            String id = Groups.inPlace(a, at[k]).id;
            a.setLink(id, false);
            a.run(760);
            assertTrue(has(a, "LINK LOST " + id) && has(a, "MOVE AWAY FROM " + id), a.events.toString());
            assertTrue(a.copters.get(id).landed, "it flew its plan home");
            record("link lost, " + name[k] + " (" + id + ")", a);
        }
    }

    @Test
    void aLinkBackWithinThirtySecondsTheDroneCarriesOn() {
        VirtualAirspace a = Groups.group(12, 65);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(3);
        a.setLink("F03", false);
        a.run(20);
        a.setLink("F03", true);
        a.run(30);
        assertTrue(has(a, "LINK BACK F03"));
        assertEquals(GroupController.State.IN_CELL, a.gc.members().get("F03").state());
        record("link back within the wait", a);
    }

    @Test
    void thePcLostForOverTwoMinutesEveryFollowerClimbsWhereItIsWithPlansOfEveryAge() {
        for (double age : new double[]{0.2, 3, 6, 9.8}) {
            VirtualAirspace a = Groups.group(20, 70);
            a.pilot = Groups.goTo(0, 400, leadAlt(a)); // the group is following when the PC goes
            a.run(12);
            // wait for a refresh, then the plan's age
            String before = a.gc.plans().values().iterator().next().seq + "";
            int guard = 0;
            while ((a.gc.plans().values().iterator().next().seq + "").equals(before) && guard++ < 200) a.step();
            a.run(age);
            for (de.droiddrone.common.group.ExitPlan pl : a.gc.plans().values()) assertEquals(0, pl.laneEndRadiusM, 1e-9, "no lane (Q-47)");
            a.pcAlive = false;
            a.run(700);
            long down = a.copters.values().stream().filter(c -> c.landed).count();
            assertEquals(a.copters.size(), down, "everyone home and down");
            record(String.format(Locale.ROOT, "PC lost >2 min, plans %.1f s old", age), a);
        }
    }

    /** AC-33 (WEDGE, Q-46): three at 3 % at once - the point and two ranks back - each straight down its own column. */
    @Test
    void threeDronesAtThreePercentAtOnce() {
        VirtualAirspace a = Groups.group(20, 80);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(3);
        List<String> low = new ArrayList<>();
        List<double[]> at = new ArrayList<>();
        for (int n : new int[]{1, 4, 5}) {
            String id = Groups.inPlace(a, n).id;
            low.add(id);
            at.add(a.gc.cellPlace(id));
            a.copters.get(id).battery = 3;
        }
        a.run(300);
        for (int i = 0; i < low.size(); i++) {
            VirtualCopter c = a.copters.get(low.get(i));
            assertTrue(c.landed, low.get(i) + " landed");
            assertEquals(at.get(i)[0], c.e, 4, low.get(i) + " straight down its column");
            assertEquals(at.get(i)[1], c.n, 4, low.get(i) + " straight down its column");
        }
        record("three at 3 %: the point and rank 2", a);
    }

    // ------------------------------------------------------------------ GNSS

    /**
     * AC-26 / AC-42: one drone loses GNSS in wind from each of eight directions, the group flying: it holds its height
     * and drifts; the group goes on clear of its estimate and its growing error circle - never downwind of where it
     * was, where the drone drifts to.
     */
    @Test
    void oneDroneLosesGnssInWindFromEachDirection() {
        String[] from = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        for (int w = 0; w < 8; w++) {
            double b = Math.toRadians(45 * w); // the wind comes from this bearing: it blows the other way
            V2 wind = new V2(-Math.sin(b) * 6, -Math.cos(b) * 6);
            VirtualAirspace a = Groups.group(20, 90 + w);
            a.wind = wind;
            a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
            a.run(3);
            String id = Groups.inPlace(a, 5).id; // rank 2 on the right arm (before: the cube's east face, layer 1)
            VirtualCopter lost = a.copters.get(id);
            double alt0 = lost.u;
            lost.setGnss(false, a.t());
            a.run(90);
            assertTrue(has(a, "GNSS LOST " + id));
            assertEquals(alt0, lost.u, 0.5, "A5: it holds its height (wind from " + from[w] + ")");
            // AC-42: clear of its estimate plus its error circle by a protection radius outside the group's edge (the way
            // taken is the safest of 24 - not always upwind: see GroupController.driftEscape)
            GroupController.Member m = a.gc.members().get(id);
            double out = a.gc.outsideEdge(lost.estimate().minus(a.gc.centre()));
            double err = Math.min(lost.errorM(a.t()), GroupController.GNSS_ERR_CAP_M);
            assertTrue(out >= a.gc.params().radiusM() + err, "AC-42: the group clear of it (wind from " + from[w] + "): "
                    + out + " m outside the edge, " + m.state());
            record("GNSS lost, one drone, wind from " + from[w], a);
        }
    }

    /** AC-42: its GNSS back, the drone rejoins through the transit areas and is in a place again. */
    @Test
    void aDroneWhoseGnssComesBackRejoins() {
        VirtualAirspace a = Groups.group(12, 97);
        a.wind = new V2(-3, 2);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(3);
        a.copters.get("F04").setGnss(false, a.t());
        a.run(60);
        a.copters.get("F04").setGnss(true, a.t());
        a.run(300);
        assertTrue(has(a, "GNSS BACK F04"), a.events.toString());
        assertTrue(has(a, "REJOIN F04"), a.events.toString());
        assertEquals(GroupController.State.IN_CELL, a.gc.members().get("F04").state(), "back in a place " + a.events);
        record("GNSS lost 60 s, then back: rejoins", a);
    }

    /**
     * AC-42: GNSS and link lost together - it can't fly its exit plan: it holds its height (centred sticks) until its
     * pack is at 3 %, then lands where it is; the group keeps clear of it all the way down.
     */
    @Test
    void gnssAndLinkLostTheDroneHoldsItsHeightAndLandsAtThreePercent() {
        VirtualAirspace a = Groups.group(12, 98);
        a.wind = new V2(2, 3);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(3);
        VirtualCopter c = a.copters.get("F05");
        c.battery = 12;
        c.drainPerS = 0.2;
        double alt0 = c.u;
        c.setGnss(false, a.t());
        a.setLink("F05", false);
        double lowest = alt0;
        while (c.battery > 3.5) {
            a.run(1);
            lowest = Math.min(lowest, c.u);
        }
        assertEquals(alt0, lowest, 0.5, "it held its height till 3 %");
        a.run(200);
        assertTrue(c.landed, "down at 3 %");
        record("GNSS and link lost: holds, lands at 3 %", a);
    }

    /**
     * AC-12 / A5: drones with a layer of their own (no group: the lead, dispatched drones) lose GNSS together - each holds
     * its height on its barometer and drifts with the wind, and as they all drift alike they stay a layer apart; none is
     * moved sideways by the PC.
     */
    @Test
    void dronesOnLayersOfTheirOwnLoseGnssEachHoldsItsHeight() {
        AirParams p = Groups.params();
        VirtualAirspace a = new VirtualAirspace(p, 0, 99);
        a.wind = new V2(4, -2);
        double[] alts = {60, 70, 80, 90};
        for (int i = 0; i < alts.length; i++) {
            String id = "S" + i;
            VirtualCopter c = a.add(id, i * 3, -i * 2, alts[i]); // nearly stacked: only their layers keep them apart
            c.homeAmsl = 0;
            a.outside.add(id);
        }
        a.run(2);
        for (int i = 0; i < alts.length; i++) a.copters.get("S" + i).setGnss(false, a.t());
        a.run(120);
        for (int i = 0; i < alts.length; i++) assertEquals(alts[i], a.copters.get("S" + i).u, 0.5, "S" + i + " held its height");
        record("drones on layers of their own lose GNSS (A5)", a);
    }

    /**
     * FL-8 (WEDGE, Q-56 / Q-58): places never under the protection radius + 5 m apart sideways (AC-6) - 14.1 m between
     * neighbours, 20 m across a rank at one height; the lead flown slowly at the group stays out of the keep-out zone
     * round its edge (AC-34), and the group gives way to it as one: no follower leaves its place to dodge (AC-19).
     */
    @Test
    void theGroupGivesWayToTheLeadAsOneAndKeepsItOutOfTheKeepOutZone() {
        VirtualAirspace a = Groups.group(20, 41);
        AirParams p = a.gc.params();
        for (String x : a.gc.members().keySet()) {
            for (String y : a.gc.members().keySet()) {
                if (x.compareTo(y) >= 0) continue;
                double[] cx = a.gc.cellPlace(x), cy = a.gc.cellPlace(y);
                double d = Math.hypot(cx[0] - cy[0], cx[1] - cy[1]);
                assertTrue(d >= Math.hypot(p.cellM(), p.backM()) - 1e-6 && d >= p.radiusM() + 5, x + "-" + y + " places " + d + " m apart");
                if (Math.abs(cx[2] - cy[2]) < 1e-6) assertTrue(d >= 2 * p.cellM() - 1e-6, x + "-" + y + " at one height " + d + " m apart");
            }
        }
        VirtualCopter lead = a.copters.get("LEAD");
        double alt = lead.u;
        lead.e = 0;
        lead.n = Groups.radiusAt(a.gc, new V2(0, 1), p.keepOutM() + 60);
        a.pilot = (t, l) -> new double[]{0, l.n - 3, alt}; // on at 3 m/s, well under the group's top speed
        double closest = Double.MAX_VALUE, worstCell = 0;
        for (int s = 0; s < 120; s++) {
            a.run(1);
            closest = Math.min(closest, a.gc.outsideEdge(lead.pos().minus(a.gc.centre())));
            worstCell = Math.max(worstCell, Groups.worstCellError(a));
        }
        assertTrue(a.gc.centre().length() > 30, "the group gave way: " + a.gc.centre());
        assertTrue(closest >= p.keepOutM() - 5, "the lead kept out of the keep-out zone: " + closest + " m from the edge");
        assertTrue(worstCell < 6, "the group moved as one: a follower " + worstCell + " m off its place");
        record("FL-8: the lead flown slowly at the group", a);
    }

    /** AC-20 (WEDGE): two lose GNSS - the group lands, those two first, then place by place, the point first. */
    @Test
    void twoDronesLoseGnssTheGroupLandsPlaceByPlaceLowestFirst() {
        VirtualAirspace a = Groups.group(12, 95);
        a.wind = new V2(3, 1);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(3);
        a.copters.get("F01").setGnss(false, a.t());
        a.copters.get("F02").setGnss(false, a.t());
        java.util.Map<String, Integer> placeOf = new java.util.HashMap<>();
        for (GroupController.Member m : a.gc.members().values()) placeOf.put(m.id, m.place);
        List<String> downOrder = new ArrayList<>();
        for (int s = 0; s < 12000; s++) {
            a.step();
            for (String id : placeOf.keySet()) if (a.copters.get(id).landed && !downOrder.contains(id)) downOrder.add(id);
        }
        assertTrue(has(a, "GNSS LOST FOR THE GROUP"));
        for (String id : placeOf.keySet()) assertTrue(a.copters.get(id).landed, id + " down");
        List<Integer> rest = new ArrayList<>();
        for (String id : downOrder) if (!id.equals("F01") && !id.equals("F02")) rest.add(placeOf.get(id));
        List<Integer> sorted = new ArrayList<>(rest);
        java.util.Collections.sort(sorted);
        assertEquals(sorted, rest, "the rest down place by place, the lowest first: " + downOrder);
        record("GNSS lost, two drones (group lands)", a);
    }

    // ------------------------------------------------------------------ moves

    /**
     * The battery order turned upside down: every drone must move over the top - up its column, back along the keel, down
     * a shaft, forward under the wedge and up into its new place (Q-48). The shafts never all taken.
     */
    @Test
    void theBatteryOrderUpsideDownEveryoneMovesOverTheTop() {
        VirtualAirspace a = Groups.group(12, 100);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, leadAlt(a));
        a.run(3);
        for (GroupController.Member m : a.gc.members().values()) a.copters.get(m.id).battery = 90 - m.place;
        int most = 0;
        for (int s = 0; s < 12000; s++) {
            a.step();
            most = Math.max(most, a.gc.scheduler().shaftsInUse());
        }
        assertTrue(most <= Wedge.Shaft.values().length, "never more shafts than there are: " + most);
        // the order check every 5 min is not waited for: the first check after the change is at the next enter/exit; the
        // ranks right: the lowest batteries in front
        List<GroupController.Member> ms = new ArrayList<>(a.gc.members().values());
        ms.sort(java.util.Comparator.comparingDouble(m -> a.copters.get(m.id).battery));
        for (int i = 0; i < ms.size(); i++) {
            assertEquals(GroupController.State.IN_CELL, ms.get(i).state(), ms.get(i).id + " " + a.events);
            assertEquals(Wedge.rank(i + 1), Wedge.rank(ms.get(i).place), ms.get(i).id + " in the rank of its battery " + a.events);
        }
        record("battery order upside down: all over the top", a);
    }

    @Test
    void aDroneStoppingWhileTheGroupMovesStopsTheGroup() {
        VirtualAirspace a = Groups.group(20, 110);
        a.pilot = Groups.goTo(0, 600, leadAlt(a));
        a.run(15);
        double moving = a.gc.velocity().length();
        assertTrue(moving > 5);
        a.paused.add("F05");
        a.run(12);
        assertTrue(a.gc.velocity().length() < 0.2, "stopped for it (AC-40)");
        a.paused.remove("F05");
        a.run(60);
        assertTrue(a.gc.centre().n() > 300, "on again once it is normal");
        record("a drone stopping while the group moves", a);
    }

    @Test
    void movesJoinsAndExitsWhileTheGroupFollowsTheLead() {
        VirtualAirspace a = Groups.group(16, 120);
        double alt = leadAlt(a) + 10;
        a.pilot = (t, l) -> new double[]{300 * Math.sin(t / 60), 250 + t * 2, alt}; // a slow wander, the group in tow
        // 2026-12-01 (Q-77, "following the lead first"): the new lead off for good at 10 m/s, under the moves' 12 - at its
        // 15 the group follows it at 15 and the moves wait for good (FollowFirstTest); before, at 15
        a.onNewLead = id -> {
            a.copters.get(id).pilotSpeed = 10;
            a.pilot = (t, l) -> new double[]{l.e + 200, l.n + 200, alt + 20};
        };
        a.run(5);
        for (GroupController.Member m : a.gc.members().values()) a.copters.get(m.id).battery = 40 + 2 * (16 - m.place);
        a.launchReserve("R0", -300, 200, 99);
        a.run(30);
        a.gc.discardLead(a.now);
        a.run(300);
        assertTrue(has(a, "IN GROUP R0"), a.events.toString());
        assertTrue(has(a, "NEW LEAD"));
        record("moves, a join and an exit while following", a);
    }

    // ------------------------------------------------------------------ the phase-4 gate's pure parts

    /** The lead flown round the group in its band (45 m off the edge, inside the leash): no follower moves, no turn. */
    @Test
    void gateACirclingLeadInsideTheLeashMovesNoFollower() {
        VirtualAirspace a = Groups.group(20, 130);
        double alt = leadAlt(a);
        GroupController gc = a.gc;
        a.pilot = (t, l) -> {
            double ang = t / 20;
            V2 d = new V2(Math.sin(ang), Math.cos(ang));
            return new double[]{d.e() * Groups.radiusAt(gc, d, 45), d.n() * Groups.radiusAt(gc, d, 45), alt};
        };
        double nearest = Double.MAX_VALUE, furthest = 0;
        for (int s = 0; s < 1200; s++) {
            a.step();
            if (a.t() < 10) continue; // from LEAD_N onto its circle
            double out = gc.outsideEdge(a.copters.get("LEAD").pos().minus(gc.centre()));
            nearest = Math.min(nearest, out);
            furthest = Math.max(furthest, out);
        }
        assertTrue(nearest > a.params.keepOutM() && furthest < a.params.leashM(), "flown in its band: " + nearest + " - " + furthest);
        assertEquals(0, a.gc.centre().length(), 0.5, "the group stayed where it was");
        assertEquals(0, a.gc.headingDeg(), 1e-9, "and did not turn (Q-45: only when the leash pulls)");
        assertTrue(Groups.worstCellError(a) < 0.5);
        record("gate: circling lead inside the leash", a);
    }

    @Test
    void gateAHundredMetreSprintIsFollowedAndTheFloorIsHeld() {
        VirtualAirspace a = Groups.group(20, 140);
        a.pilot = Groups.goTo(0, Groups.LEAD_N + 120, leadAlt(a) + 5); // 120 m past where it hovered: past the leash
        double floor = Groups.GROUND + a.params.floorM();
        double lowest = Double.MAX_VALUE;
        for (int s = 0; s < 600; s++) {
            a.step();
            for (String id : a.gc.members().keySet()) lowest = Math.min(lowest, a.copters.get(id).u);
        }
        // 2026-11-24: the keeping distance from the group's edge (the lead's 50 m dead zone)
        assertEquals(a.params.keepM(), a.gc.outsideEdge(a.copters.get("LEAD").pos().minus(a.gc.centre())), 2,
                "stopped the keeping distance from the lead");
        assertTrue(Groups.worstCellError(a) < 1.5);
        assertTrue(lowest >= floor + a.params.layerM() - 0.5, "followers held their heights over the floor: " + lowest);
        double raised = a.gc.setFloor(60);
        a.run(30);
        for (String id : a.gc.members().keySet()) assertTrue(a.copters.get(id).u >= Groups.GROUND + raised + a.params.layerM() - 0.5, "the floor raised live (FL-14)");
        assertEquals(10, a.gc.setFloor(3), "never under 10 m");
        record("gate: 100 m sprint, floor held and raised", a);
    }

    // ------------------------------------------------------------------ random cases

    /**
     * Random cases (AC-14 "random scenarios"): an event every 10 s for 5 min - the lead flown anywhere, links cut and back,
     * GNSS lost, packs draining fast, reserves called, DISCARD LEAD. Twelve seeds in the normal suite; the long run (30
     * seeds, 10 min each) under the night tag.
     */
    @Test
    void randomCasesSeeded() {
        for (long seed = 1; seed <= 12; seed++) randomCase(seed, 300);
    }

    /**
     * The nightly run (AC-14 "random scenarios run every night"): gradlew benchNight; AIR_SEEDS=N for how many (30),
     * seeds from 100, 10 min each; every seed is run and every one that lost separation is said.
     */
    @Tag("night")
    @Test
    void randomCasesNightly() {
        List<Long> seeds = nightSeeds();
        List<String> lost = new ArrayList<>();
        for (long seed : seeds) {
            try {
                randomCase(seed, 600);
            } catch (AssertionError e) {
                lost.add(String.valueOf(e.getMessage()).split("\n")[0]);
            }
        }
        assertTrue(lost.isEmpty(), lost.size() + " of " + seeds.size() + " lost separation:\n" + String.join("\n", lost));
    }

    /**
     * 2026-11-30 (seed 115): the night's seeds - AIR_SEEDS of them from 100 (30 unless set), or just the ones AIR_SEED
     * names (env or -Dair.seed, a comma list such as 115 or 115,160): one red seed replayed without running all 30.
     */
    static List<Long> nightSeeds() {
        String one = System.getProperty("air.seed", System.getenv("AIR_SEED"));
        List<Long> seeds = new ArrayList<>();
        if (one != null && !one.isBlank()) {
            for (String s : one.split(",")) if (s.trim().matches("[0-9]+")) seeds.add(Long.parseLong(s.trim()));
            if (!seeds.isEmpty()) return seeds;
        }
        String env = System.getenv("AIR_SEEDS");
        int n = env != null && env.matches("[0-9]+") ? Integer.parseInt(env) : 30;
        for (long seed = 100; seed < 100 + n; seed++) seeds.add(seed);
        return seeds;
    }

    /**
     * Seeds the round of 2026-11-23 broke (they kept separation before it): 160 - the new lead, cut off on its way out of
     * the group; 164 - a drone near 3 % chasing its place at speed; 113 - a cut-off drone back after the group had moved.
     */
    @Test
    void seedsOnceBrokenKeepSeparation() {
        randomCase(160, 600);
        randomCase(164, 600);
        randomCase(113, 600);
    }

    /**
     * The random cases, then the PC gone for good - every follower climbs where it is at once with whatever plans the
     * overlapping failures left (drones cut off earlier with older plans, GNSS lost for the group and landing place by
     * place, reserves on their way), nobody left to correct anything. Seeds 7, 9, 154 and 180 lost separation until every
     * set of plans was proven with the plans the drones already cut off were flying (ExitPlanner.Hanging), and with the old
     * leads' ways home (seed 124). 2026-11-25 (WEDGE, the 8 m radius): seeds 7 and 9 lost it again - a follower's way home
     * crossed the lead's home while the lead came down there (4.4 m): such a follower now flies above the lead's return
     * height (ExitPlanner, AC-41). Half of these seeds end with the PC gone (by seed).
     */
    @Test
    void randomCasesThenThePcGoes() {
        List<String> lost = new ArrayList<>();
        for (long seed : new long[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 124, 154, 180}) {
            try {
                randomCase(seed, seed < 100 ? 300 : 600, true);
            } catch (AssertionError e) {
                lost.add(String.valueOf(e.getMessage()).split("\n")[0]);
            }
        }
        assertTrue(lost.isEmpty(), lost.size() + " lost separation:\n" + String.join("\n", lost));
    }

    /**
     * The rule behind seeds 7 and 9 (AC-41, 2026-11-25): a follower whose way home passes over the lead's home flies above
     * the lead's return height - the lead comes down there through every height under its own; one whose way doesn't
     * stays under the lead; and the set is proven with the lead's way home.
     */
    @Test
    void aFollowerWhoseWayHomeCrossesTheLeadsHomeFliesAboveTheLead() {
        AirParams p = Groups.params();
        double g = Groups.GROUND;
        V2 rally = new V2(-600, 0);
        List<ExitPlanner.Input> in = List.of(
                new ExitPlanner.Input("OVER", ExitPlanner.Where.CELL, new V2(20, -10), g + 70, 0, true, g, rally), // home west, over the lead's
                new ExitPlanner.Input("CLEAR", ExitPlanner.Where.CELL, new V2(-10, 0), g + 60, 0, true, g, new V2(-10, -600))); // home south
        ExitPlanner.Lead lead = new ExitPlanner.Lead(new V2(0, 70), g + 110, new V2(-150, -5), g);
        ExitPlanner.Result r = new ExitPlanner(p).plan(V2.ZERO, V2.ZERO, in, g + 110, lead, VirtualAirspace.prover(p, g));
        assertTrue(r.plans().get("OVER").returnAltAmsl() > r.leadReturnAltAmsl(), "over the lead: " + r.plans() + " lead " + r.leadReturnAltAmsl());
        assertTrue(r.plans().get("CLEAR").returnAltAmsl() < r.leadReturnAltAmsl(), "the rest under it: " + r.plans());
        for (ExitPlanner.Plan pl : r.plans().values()) assertEquals(0, pl.laneEndRadiusM(), 1e-9, "no lane (Q-47)");
        assertTrue(r.proven(), "proven with the lead's way home: " + r.closest());
    }

    /** As {@link #randomCasesNightly}, each case ending with the PC gone for good where its seed says so. */
    @Tag("night")
    @Test
    void randomCasesThenThePcGoesNightly() {
        List<Long> seeds = nightSeeds(); // 2026-11-30 (seed 115): AIR_SEED replays one seed
        List<String> lost = new ArrayList<>();
        for (long seed : seeds) {
            try {
                randomCase(seed, 600, true);
            } catch (AssertionError e) {
                lost.add(String.valueOf(e.getMessage()).split("\n")[0]);
            }
        }
        assertTrue(lost.isEmpty(), lost.size() + " of " + seeds.size() + " lost separation:\n" + String.join("\n", lost));
    }

    /**
     * The integrator's case on the real wire (GroupLinkLoopbackTest), here without UDP: ground at sea level, the lead
     * standing at (150, 0) 80 m in PILOT, four followers starting off their places at 60 - 90 m, 8 s of following, then
     * F2's link cut for 4 s (it brakes and holds, its reports stop: the PC takes it as cut off), then back.
     */
    @Test
    void integratorsCaseALinkCutWhileTheGroupFormsUp() {
        AirParams p = AirParams.defaults();
        VirtualAirspace a = new VirtualAirspace(p, 0, 7);
        a.gc = new GroupController(p, 0, a.lat0, a.lon0, VirtualAirspace.prover(p, 0));
        java.util.Map<String, Double> batt = new java.util.LinkedHashMap<>();
        double[][] start = {{-30, -30, 60}, {30, -30, 70}, {-30, 30, 80}, {30, 30, 90}};
        for (int i = 1; i <= 4; i++) batt.put("F" + i, 90.0 - 5 * i);
        a.gc.form("LEAD", batt, V2.ZERO, new V2(-300, 0));
        for (int i = 1; i <= 4; i++) {
            VirtualCopter c = a.add("F" + i, start[i - 1][0], start[i - 1][1], start[i - 1][2]);
            c.battery = batt.get("F" + i);
            c.homeAmsl = 0;
            a.follower("F" + i);
        }
        VirtualCopter lead = a.add("LEAD", 150, 0, 80);
        lead.homeAmsl = 0;
        a.leadId = "LEAD";
        a.pilot = Groups.goTo(150, 0, 80);
        a.run(8);
        a.setLink("F2", false);
        a.run(4);
        a.setLink("F2", true);
        a.run(60);
        record("integrator's case: F2 cut 4 s while forming up", a);
    }

    static void randomCase(long seed, double seconds) {
        randomCase(seed, seconds, false);
    }

    /** @param thenPcGone end with the PC gone for good (the lead home over everyone, every follower climbing where it is) */
    static void randomCase(long seed, double seconds, boolean thenPcGone) {
        Random r = new Random(seed);
        VirtualAirspace a = Groups.group(8 + r.nextInt(17), seed);
        a.wind = new V2(r.nextGaussian() * 3, r.nextGaussian() * 3);
        double alt = leadAlt(a) + 10;
        double[] goal = {0, Groups.LEAD_N};
        a.pilot = (t, l) -> new double[]{goal[0], goal[1], alt};
        a.onNewLead = id -> a.pilot = (t, l) -> new double[]{l.e + 150, l.n - 150, alt + 20};
        // AC-41: the lead's home (where its RTL comes down) beside the group, from any side; with thenPcGone, half the cases end with
        // the PC gone for good - every follower climbs where it is, the lead home over and down past them
        Random h = new Random(seed * 31 + 7);
        double ang = h.nextDouble() * 2 * Math.PI, far = 80 + h.nextInt(80);
        a.copters.get("LEAD").rallyE = far * Math.sin(ang);
        a.copters.get("LEAD").rallyN = far * Math.cos(ang);
        boolean pcGoes = h.nextBoolean() && thenPcGone;
        List<String> ids = new ArrayList<>(a.gc.members().keySet());
        int reserves = 0;
        for (double t = 0; t < seconds; t += 10) {
            int what = r.nextInt(10);
            String id = ids.get(r.nextInt(ids.size()));
            switch (what) {
                case 0 -> { goal[0] = r.nextInt(600) - 300; goal[1] = r.nextInt(600) - 300; }
                case 1 -> a.setLink(id, false);
                case 2 -> a.setLink(id, true);
                case 3 -> { if (a.copters.get(id).gnssOk && a.gc.members().size() > 4) a.copters.get(id).setGnss(false, a.t()); }
                case 4 -> a.copters.get(id).drainPerS = 0.5; // a pack draining fast (a sudden cell failure is not modelled: see the class doc)
                case 5 -> { if (reserves < 3) a.launchReserve("R" + reserves++, r.nextInt(800) - 400, -500 - reserves * 30.0, 90); }
                case 6 -> { if (r.nextInt(3) == 0) a.gc.discardLead(a.now); }
                default -> { }
            }
            a.run(10);
        }
        if (pcGoes) {
            a.pcAlive = false;
            a.run(480);
        }
        record("random case, seed " + seed + (pcGoes ? ", then the PC gone" : ""), a);
    }
}
