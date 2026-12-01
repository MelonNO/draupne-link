package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-92 (2026-11-26, the pilot: "The follower group needs to also follow the lead in height, with a minimum floor that they
 * never enter below"): the whole wedge under the lead - its over-layer a step under it (the coordinator's rule after seed
 * 7: nothing of the group over the lead, whose link-loss RTL climbs straight up); never under the floor (the point a step
 * over it), never with the group's top over the ceiling - said once when it stops there. Every layer climbs and comes
 * down together at 2 m/s at most, after a 3 m dead band; the transit layers with them (a reserve joins and a new lead
 * leaves while the group is up). A lead lower than that: the wedge at its floor, over the lead, as before. In the
 * kinematic model, separation kept all the way. Before, the wedge stood on the ground whatever height the lead flew.
 */
class LeadHeightTest {
    /** Q-92's rate (GroupController.LEAD_HEIGHT_RATE_MS), written out: the base moves at most this per PC tick (0.2 s). */
    private static final double PER_TICK_M = 2.0 * 0.2;

    /** The over-layer's height (AMSL) now: a step over the top rank. */
    private static double overAmsl(VirtualAirspace a) {
        return a.gc.rankAmsl(Wedge.lastRank(a.gc.span()) + 1);
    }

    private static long count(VirtualAirspace a, String word) {
        return a.events.stream().filter(e -> e.contains(word)).count();
    }

    /** Every two followers in their places, one a rank behind the other: the one behind higher by more than half a step. */
    private static void ranksInOrder(VirtualAirspace a) {
        for (GroupController.Member mx : a.gc.members().values()) {
            for (GroupController.Member my : a.gc.members().values()) {
                if (mx.place <= 0 || my.place <= 0 || Wedge.rank(mx.place) >= Wedge.rank(my.place)) continue;
                VirtualCopter cx = a.copters.get(mx.id), cy = a.copters.get(my.id);
                assertTrue(cy.u - cx.u > 5, "rank order kept: " + my.id + " over " + mx.id + " by " + (cy.u - cx.u) + " m at " + a.t() + " s");
            }
        }
    }

    /** The lead climbs 30 m: the wedge with it; down under the floor: the wedge down to the floor and no lower; landed: held there. */
    @Test
    void theGroupClimbsWithItsLeadAndComesDownToTheFloorNoLower() {
        VirtualAirspace a = Groups.group(8, 5);
        AirParams p = a.params;
        double u0 = SeparationSuiteTest.leadAlt(a), floorPoint = Groups.GROUND + p.floorM() + p.layerM();
        assertEquals(overAmsl(a) + p.layerM(), u0, 1e-9, "the lead starts a step over the over-layer (Groups)");
        a.pilot = Groups.goTo(0, Groups.LEAD_N, u0);
        a.run(5);
        assertEquals(floorPoint, a.gc.rankAmsl(0), 1e-9, "a step under the lead already: nothing moves");

        a.pilot = Groups.goTo(0, Groups.LEAD_N, u0 + 30);
        double last = a.gc.rankAmsl(0), over = -Double.MAX_VALUE;
        for (int s = 0; s < 400; s++) { // 40 s
            a.step();
            double now = a.gc.rankAmsl(0);
            assertTrue(Math.abs(now - last) <= PER_TICK_M + 1e-9, "no faster than 2 m/s: " + (now - last) + " m in a tick at " + a.t() + " s");
            last = now;
            if (s % 10 == 0) ranksInOrder(a);
            for (GroupController.Member m : a.gc.members().values()) over = Math.max(over, a.copters.get(m.id).u - a.copters.get("LEAD").u);
        }
        assertEquals(floorPoint + 30, a.gc.rankAmsl(0), 0.1, "the wedge 30 m up with its lead");
        assertEquals(u0 + 30 - p.layerM(), overAmsl(a), 0.1, "its over-layer a step under the lead");
        assertTrue(over < -p.layerM() - 3, "nobody ever over the lead - the top rank two steps under it: " + over);
        for (GroupController.Member m : a.gc.members().values()) {
            assertEquals(GroupController.State.IN_CELL, m.state(), m.id);
            assertEquals(a.gc.cellPlace(m.id)[2], a.copters.get(m.id).u, 1.5, m.id + " climbed with its place");
        }

        double held = a.gc.rankAmsl(0);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, u0 + 32); // inside the dead band: the wedge doesn't bob
        a.run(10);
        assertEquals(held, a.gc.rankAmsl(0), 1e-9, "2 m off the lead: it stays");

        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + 20); // under the floor: the wedge at its floor, over the lead
        double lowest = Double.MAX_VALUE;
        for (int s = 0; s < 600; s++) { // 60 s
            a.step();
            for (GroupController.Member m : a.gc.members().values()) lowest = Math.min(lowest, a.copters.get(m.id).u);
            if (s % 10 == 0) ranksInOrder(a);
        }
        assertEquals(floorPoint, a.gc.rankAmsl(0), 1e-9, "down to the floor: the point a step over it");
        assertTrue(lowest > floorPoint - 2, "nobody under the floor's point on the way down: " + lowest);

        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + 1); // LEAD DOWN (Q-11): the floor holds them
        a.run(20);
        a.pilot = null; // on the ground, its motors off (as GroupClosedOnLeadTest lands it)
        a.copters.get("LEAD").landed = true;
        a.copters.get("LEAD").u = Groups.GROUND;
        a.run(20);
        assertEquals(1, count(a, "LEAD DOWN"), a.events.toString());
        assertEquals(floorPoint, a.gc.rankAmsl(0), 1e-9, "held at the floor under a landed lead");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * The lead climbs over what the ceiling allows: the group's top stops at it - said once an episode. 2026-12-01 (Q-96):
     * its top is one reserve's approach layer over the over-layer (room for one reserve kept): the over-layer a step under.
     */
    @Test
    void theCeilingCapsTheClimbAndSaysSoOnce() {
        VirtualAirspace a = Groups.group(8, 6);
        AirParams p = a.params;
        double ceiling = Groups.GROUND + GroupDesign.ceiling(p);
        int over = Wedge.lastRank(8) + 1; // the over-layer's rank
        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + 300);
        double highest = 0;
        for (int s = 0; s < 1200; s++) { // 120 s
            a.step();
            for (GroupController.Member m : a.gc.members().values()) highest = Math.max(highest, a.copters.get(m.id).u);
        }
        assertEquals(ceiling - p.layerM(), a.gc.rankAmsl(over), 0.01, "the over-layer a step under the ceiling (Q-96: one reserve's layer kept)");
        assertTrue(highest < ceiling - 2 * p.layerM() + 2, "the top rank two steps under it: " + highest);
        assertEquals(1, count(a, "CEILING"), a.events.toString());
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("CEILING 160 m: the group follows the lead no higher")), a.events.toString());
        for (double u : new double[]{290, 305, 295}) { // the lead up there, a little up and down: nothing more said
            a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + u);
            a.run(10);
        }
        assertEquals(1, count(a, "CEILING"), a.events.toString());
        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + 150); // under it again (the lead comes down at 2.5 m/s) ...
        a.run(120);
        assertEquals(Groups.GROUND + 150 - p.layerM(), a.gc.rankAmsl(over), 0.1, "the over-layer a step under the lead again");
        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + 300); // ... and over it: said again
        a.run(60);
        assertEquals(2, count(a, "CEILING"), a.events.toString());
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * The transit layers move with the base: a reserve called with the group at its floor climbs to its approach layer while
     * the group climbs 30 m with its lead - under the group's approach layers by then, it is given the next and climbs to
     * it, joins down the BACK shaft and up into its place at the group's new height. Then DISCARD LEAD: the point leaves
     * straight forward at its height (under the rest of the wedge, Q-47), the wave fills its place; the pilot flies it up.
     */
    @Test
    void aReserveJoinsAndANewLeadLeavesWhileTheGroupClimbs() {
        VirtualAirspace a = Groups.group(6, 8);
        double u0 = SeparationSuiteTest.leadAlt(a);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, u0);
        a.run(2);
        a.launchReserve("R0", -300, 0, 95);
        a.run(3);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, u0 + 30);
        a.run(360);
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("IN GROUP R0")), a.events.toString());
        double floorPoint = Groups.GROUND + a.params.floorM() + a.params.layerM();
        assertEquals(floorPoint + 30, a.gc.rankAmsl(0), 0.1, "the group up with its lead");
        double[] r0 = a.gc.cellPlace("R0");
        assertNotNull(r0);
        assertEquals(Groups.GROUND + 30 + new Wedge(a.params).alt(a.gc.members().get("R0").place), r0[2], 0.1, "R0's place up with it");
        assertEquals(r0[2], a.copters.get("R0").u, 1.5, "and R0 in it");
        assertTrue(a.separated(), "the join: " + Groups.describe(a) + "\n" + a.events);

        double up = a.gc.rankAmsl(0);
        // the new lead leaves at the point's height, under the wedge; flown up to where the old lead was, the wedge stays
        a.onNewLead = id -> a.pilot = Groups.goTo(-200, 200, u0 + 30);
        String next = a.gc.discardLead(a.now);
        assertNotNull(next);
        a.run(200);
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("NEW LEAD " + next)), a.events.toString());
        List<Integer> places = new ArrayList<>();
        for (GroupController.Member m : a.gc.members().values()) if (m.place > 0) places.add(m.place);
        places.sort(null);
        assertEquals(List.of(1, 2, 3, 4, 5, 6), places, "the wave filled the point\n" + a.events);
        assertEquals(up, a.gc.rankAmsl(0), 0.1, "a step under the new lead again");
        assertTrue(a.separated(), "the hand-over: " + Groups.describe(a) + "\n" + a.events);
    }

    /**
     * 2026-12-01 (Q-96, the pilot's answer "asbuilt": "2 m/s, 3 m dead band; the cap leaves room for one reserve's
     * layer"): the group stopped at the ceiling with its lead far over it still has room for one reserve - the next
     * approach layer under the ceiling, and a reserve called then is taken in, not refused "no layer under the ceiling".
     */
    @Test
    void theCapLeavesRoomForOneReservesLayer() {
        VirtualAirspace a = Groups.group(8, 6);
        AirParams p = a.params;
        double ceiling = Groups.GROUND + GroupDesign.ceiling(p);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + 300);
        a.run(120);
        double next = a.gc.nextApproachAlt();
        assertTrue(GroupDesign.underCeiling(p, next - a.gc.groundAmsl()), "the next reserve's layer " + next + " under the ceiling " + ceiling);
        assertEquals(ceiling, next, 0.01, "the cap: one reserve's layer at the ceiling");
        int over = Wedge.lastRank(8) + 1;
        assertEquals(ceiling - p.layerM(), a.gc.rankAmsl(over), 0.01, "the over-layer a step under it");
        assertTrue(a.gc.addReserve("R0", 90, null, Double.NaN, a.now), "a reserve called at the cap is taken in");
        assertFalse(a.gc.addReserve("R1", 90, null, Double.NaN, a.now), "room for one: a second is refused at the cap");
    }
}
