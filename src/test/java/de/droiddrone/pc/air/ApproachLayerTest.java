package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AC-5 / AC-13: the reserve's approach layer the group flies is the one GROUP DESIGN checks against the ceiling. Before,
 * the designer counted it a layer spacing lower than the group flew it: a design "at the ceiling" sent reserves over it.
 * 2026-11-25 WEDGE: a step over the over-layer - two over the top rank, as the cube's were two over its top layer - one
 * more for each reserve on its way; all of it under the ceiling (160 m, Q-60).
 */
class ApproachLayerTest {
    @ParameterizedTest
    @ValueSource(ints = {1, 8, 9, 16, 20})
    void theDesignerAndTheGroupAgreeOnTheApproachLayer(int followers) {
        VirtualAirspace a = Groups.group(followers, 5);
        AirParams p = a.params;
        assertEquals(GroupDesign.topM(p, followers, 1), a.gc.nextApproachAlt() - Groups.GROUND, 1e-9);
        assertEquals(GroupDesign.topM(p, followers, 0) + p.layerM(), GroupDesign.topM(p, followers, 1), 1e-9);
        assertEquals(GroupDesign.topM(p, followers, 1) + p.layerM(), GroupDesign.topM(p, followers, 2), 1e-9, "one more each");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 8, 9, 16, 19, 20, 21})
    void aStepOverTheOverLayerOneMoreEach(int followers) {
        AirParams p = AirParams.defaults();
        Wedge w = new Wedge(p);
        assertEquals(w.overAlt(followers), GroupDesign.topM(p, followers, 0), 1e-9, "no reserve: the over-layer");
        assertEquals(w.rankAlt(Wedge.lastRank(followers)), GroupDesign.topRankM(p, followers), 1e-9);
        assertEquals(w.rankAlt(Wedge.lastRank(followers)) + 2 * p.layerM(), GroupDesign.topM(p, followers, 1), 1e-9, "two steps over the top rank");
        assertEquals(GroupDesign.approachM(p, followers, 0), GroupDesign.topM(p, followers, 1), 1e-9, "the one rule");
        assertEquals(GroupDesign.topM(p, followers, 1) + p.layerM(), GroupDesign.topM(p, followers, 2), 1e-9, "one more each");
    }

    @Test
    void allUnderTheDefaultCeiling() {
        AirParams p = AirParams.defaults();
        assertEquals(160, GroupDesign.ceiling(p), 1e-9);
        assertTrue(GroupDesign.underCeiling(p, GroupDesign.topM(p, 20, 0)), "20 followers: the over-layer at 160 m (Q-60)");
        assertEquals(160, GroupDesign.topM(p, 20, 0), 1e-9);
        assertTrue(GroupDesign.underCeiling(p, GroupDesign.topM(p, 21, 0)), "a 21st shares rank 10");
        assertFalse(GroupDesign.underCeiling(p, GroupDesign.topM(p, 22, 0)), "a 22nd: rank 11, the over-layer at 170");
        assertTrue(GroupDesign.underCeiling(p, GroupDesign.topM(p, 19, 1)), "19 and a reserve on its way: its approach at 160 m");
        assertFalse(GroupDesign.underCeiling(p, GroupDesign.topM(p, 20, 1)), "20 and a reserve: 170 m (AC-13)");
        assertNull(GroupDesign.layerProblem(p, 20, 0));
        assertNull(GroupDesign.layerProblem(p, 19, 1));
        assertNotNull(GroupDesign.layerProblem(p, 20, 1));
        assertNotNull(GroupDesign.layerProblem(p, 22, 0));
    }

    /**
     * 2026-11-26 (red FleetFlowLoopbackTest.twoPressesCallTwoReservesEachInItsOwnLayer): two reserves called while the
     * group still climbed with its lead (Q-92) were given layers off its steps (86.5 / 96.5 m for 90 / 100). The second
     * joined first and kept its own; the first, under the group's lowest by then, was put at that lowest - 90 m, 6.5 m
     * under the other (vertM 8). A layer is a step clear of every one taken, the next one's too.
     */
    @Test
    void aReserveIsPutAStepClearOfALayerOffTheGroupsSteps() {
        VirtualAirspace a = Groups.group(2, 5);
        AirParams p = a.params;
        double lowest = a.gc.nextApproachAlt();
        assertTrue(a.gc.addReserve("R2", 80, new V2(-150, -60), lowest + 6.5, a.now), "taken");
        assertEquals(lowest + 6.5, a.gc.members().get("R2").approachAlt, 1e-9, "its own kept: nothing near it");
        assertTrue(a.gc.addReserve("R1", 80, new V2(-150, 60), lowest - 3.5, a.now), "taken");
        double r1 = a.gc.members().get("R1").approachAlt, r2 = a.gc.members().get("R2").approachAlt;
        assertTrue(r1 >= lowest - 1e-9, "never under the group's lowest: " + r1);
        assertTrue(Math.abs(r1 - r2) >= p.layerM() - 0.5, "a step apart: " + r1 + " / " + r2);
        double next = a.gc.nextApproachAlt();
        assertTrue(Math.abs(next - r1) >= p.layerM() - 0.5 && Math.abs(next - r2) >= p.layerM() - 0.5,
                "the next a step clear of both: " + next + " (" + r1 + " / " + r2 + ")");
    }
}
