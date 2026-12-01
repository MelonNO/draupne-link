package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DISCARD LEAD from the point (2026-11-25 WEDGE, the pilot's Q-47 / Q-48): the drone at the point - the lowest place
 * taken, the lowest battery - leaves straight forward at its own height, and the places behind it move up one each.
 * Before (the cube): the bottom row's lowest battery down into the abort layer and out by a corner; with nobody in the
 * bottom row (2026-11-24, the pilot: "change to the one closest") the closest out by a shaft. The class keeps its name.
 */
class DiscardNoBottomRowTest {
    @Test
    void thePointLeavesStraightForwardAtItsOwnHeight() {
        VirtualAirspace a = Groups.group(12, 77);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        GroupController.Member point = Groups.inPlace(a, 1);
        double lowest = a.gc.members().values().stream().mapToDouble(m -> a.copters.get(m.id).battery).min().orElseThrow();
        assertEquals(lowest, a.copters.get(point.id).battery, 1e-9, "the point has the lowest battery (Q-49)");
        double[] place = a.gc.cellPlace(point.id);
        String next = a.gc.discardLead(a.now);
        assertEquals(point.id, next, "the drone at the point is the next lead (Q-48)");
        assertEquals(GroupController.State.LEAVING, a.gc.members().get(next).state());
        List<Wedge.Stage> exit = a.gc.members().get(next).stages;
        assertEquals(1, exit.size(), "one stage: straight forward");
        assertTrue(exit.get(0).resources().containsAll(List.of(Wedge.placeRes(1), Wedge.FWD)), exit.get(0).resources().toString());
        Wedge.Point out = exit.get(0).points().get(exit.get(0).points().size() - 1);
        assertEquals(a.gc.wedge().alt(1), out.alt(), 1e-9, "at its own height (Q-47)");
        assertEquals(0, out.at().e(), 1e-9, "on the keel: straight ahead of the point");
        assertTrue(a.gc.wedge().outsideEdge(out.at(), 12) >= a.params.keepOutM() + a.params.radiusM() - 1e-6,
                "past the keep-out zone and a radius: " + out.at());
        VirtualCopter c = a.copters.get(next);
        double lowestAlt = c.u, highestAlt = c.u, east = 0;
        a.onNewLead = id -> { }; // the pilot holds it where the exit left it
        for (int i = 0; i < 400 && !a.events.stream().anyMatch(e -> e.endsWith("NEW LEAD " + next)); i++) {
            a.step();
            lowestAlt = Math.min(lowestAlt, c.u);
            highestAlt = Math.max(highestAlt, c.u);
            east = Math.max(east, Math.abs(c.e - place[0]));
        }
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("NEW LEAD " + next)), a.events.toString());
        assertEquals(place[2], lowestAlt, 1, "never down");
        assertEquals(place[2], highestAlt, 1, "never up");
        assertTrue(east < 3, "straight forward: " + east + " m to the side");
        assertTrue(a.separated(), "separation kept: " + Groups.describe(a) + "\n" + a.events);
    }

    /** With place 1 empty (its drone landing at 3 %) the lowest place taken leaves - straight forward from its own place. */
    @Test
    void withThePointEmptyTheLowestPlaceTakenLeavesForward() {
        VirtualAirspace a = Groups.group(12, 77);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        String point = Groups.inPlace(a, 1).id;
        a.copters.get(point).battery = 3;
        a.run(0.4);
        assertEquals(GroupController.State.LANDING, a.gc.members().get(point).state(), a.events.toString());
        String two = Groups.inPlace(a, 2).id;
        String next = a.gc.discardLead(a.now);
        assertEquals(two, next, "place 2: the lowest place taken");
        Wedge.Point out = a.gc.members().get(next).stages.get(0).points().get(0);
        assertEquals(a.gc.wedge().at(2).e(), out.at().e(), 1e-9, "straight ahead of place 2: a cell to the side of the point");
        assertEquals(a.gc.wedge().alt(2), out.alt(), 1e-9);
        a.onNewLead = id -> a.pilot = Groups.goTo(-150, 300, SeparationSuiteTest.leadAlt(a) + 10);
        a.run(150);
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("NEW LEAD " + next)), a.events.toString());
        assertTrue(a.copters.get(point).landed, "the point down its own column");
        assertTrue(a.separated(), "separation kept: " + Groups.describe(a) + "\n" + a.events);
    }

    /**
     * 2026-11-25, the pilot: "When discarding with drones not in the formation but moving to the formation, it should just
     * give control to one of the drones moving instead of giving a warning".
     */
    @Test
    void withNobodyInACellOneOnItsWayTakesOverAtOnce() {
        VirtualAirspace a = Groups.group(2, 77);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        for (GroupController.Member m : a.gc.members().values()) m.state = GroupController.State.MOVING; // nobody in a place
        VirtualCopter lead = a.copters.get("LEAD");
        a.gc.addReserve("FAR", 80, V2.ZERO, Double.NaN, a.now);
        a.gc.addReserve("NEAR", 80, V2.ZERO, Double.NaN, a.now);
        a.gc.members().get("FAR").lastPos = new V2(lead.e + 400, lead.n);
        a.gc.members().get("NEAR").lastPos = new V2(lead.e + 60, lead.n);
        String next = a.gc.discardLead(a.now);
        assertEquals("NEAR", next, "on its approach and closest to the lead: no warning, it takes over");
        assertEquals(GroupController.State.GONE, a.gc.members().get(next).state(), "not in a place: it leaves the group as it is");
        assertFalse(a.gc.leaving(), "no way out of the wedge to wait for: the next DISCARD may come at once");
    }

    /**
     * 2026-11-25 (review R1): the one on its way that takes over is the group's lead from then on, as one that left by
     * the point is. Before, it only left the group: the group's lead stayed the old drone and no NEW LEAD came.
     */
    @Test
    void theOneOnItsWayThatTakesOverIsTheGroupsNewLead() {
        VirtualAirspace a = Groups.group(0, 77); // nobody in a place
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        VirtualCopter lead = a.copters.get("LEAD");
        a.gc.addReserve("NEAR", 80, V2.ZERO, Double.NaN, a.now);
        a.gc.members().get("NEAR").lastPos = new V2(lead.e + 60, lead.n);
        assertEquals("NEAR", a.gc.discardLead(a.now));
        assertEquals("NEAR", a.gc.lead(), "the group's lead at once: no way out of the wedge to wait for");
        a.run(1);
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("NEW LEAD NEAR")), a.events.toString());
        assertEquals("NEAR", a.leadId, "the tick named it the new lead");
        assertEquals("NEAR", a.gc.lead());
    }

    /** The wedge turned: "forward" is the way the point faces, not north. */
    @Test
    void forwardIsWhereThePointFaces() {
        AirParams p = Groups.params();
        VirtualAirspace a = new VirtualAirspace(p, Groups.GROUND, 5);
        a.gc = new GroupController(p, Groups.GROUND, a.lat0, a.lon0, VirtualAirspace.prover(p, Groups.GROUND));
        java.util.Map<String, Double> batt = new java.util.LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) batt.put("F" + i, 50.0 + i);
        a.gc.form("LEAD", batt, V2.ZERO, new V2(-600, 0), 90); // facing east
        for (String id : batt.keySet()) {
            double[] at = a.gc.cellPlace(id);
            VirtualCopter c = a.add(id, at[0], at[1], at[2]);
            c.battery = batt.get(id);
            c.homeAmsl = Groups.GROUND;
            a.follower(id);
        }
        assertEquals(90, a.gc.headingDeg(), 1e-9);
        double[] point = a.gc.cellPlace("F1");
        assertEquals(p.backM(), point[0], 1e-9, "the point a rank east of the centre");
        VirtualCopter lead = a.add("LEAD", Groups.LEAD_N, 0, Groups.GROUND + Groups.leadAgl(p, 5));
        lead.homeAmsl = Groups.GROUND;
        a.leadId = "LEAD";
        a.pilot = Groups.goTo(Groups.LEAD_N, 0, lead.u);
        a.run(2);
        assertEquals("F1", a.gc.discardLead(a.now));
        a.run(0.4);
        double[] t = a.gc.exitTarget("F1");
        assertEquals(point[1], t[1], 2, "east of its place, not north");
        assertTrue(t[0] > point[0] + p.keepOutM(), "ahead to the east: " + t[0]);
    }
}
