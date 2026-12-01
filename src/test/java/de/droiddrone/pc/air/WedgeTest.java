package de.droiddrone.pc.air;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 WEDGE (the pilot's Q-43 - Q-60): the places' geometry, nobody above anybody, the frame turned with the
 * group's heading, the hull and the distance outside it; phase A: the moves' shapes (Q-46 - Q-48). With the pilot's
 * numbers: 10 m to the side and 10 m back a rank (Q-58), 10 m height steps, the floor at 40 m. The clearance proof and
 * the scheduler over the wedge: AirspacePartsTest.
 */
class WedgeTest {
    private static final AirParams D = AirParams.defaults();
    /** The pilot's spacing (Q-56, Q-58): the cell 10 m - the defaults' since phase A. */
    private static final AirParams P = GroupDesign.with(D, 10, 10, D.keepOutM(), D.leashM(), D.keepM(), 40, D.ceilingM());
    private final Wedge w = new Wedge(P);

    @Test
    void thePointInFrontAndLowestThenLeftAndRightInTurnEachRankAStepHigher() {
        assertEquals(10, P.backM(), 1e-9, "10 m back a rank (Q-58)");
        assertEquals(8, P.radiusM(), 1e-9, "8 m sideways (Q-57)");
        assertEquals(8, P.vertM(), 1e-9, "8 m in height (Q-57)");
        assertEquals(10, P.layerM(), 1e-9, "the height step stays 10 m");

        assertEquals(0, Wedge.rank(1));
        assertEquals(0, Wedge.side(1), "place 1: the point, on the keel");
        assertEquals(new V2(0, 10), w.at(1), "the point a rank ahead of the centre");
        assertEquals(50, w.alt(1), 1e-9, "the point one step over the 40 m floor (Q-51)");

        assertEquals(new V2(-10, 0), w.at(2), "2 left");
        assertEquals(new V2(10, 0), w.at(3), "3 right");
        assertEquals(new V2(-20, -10), w.at(4), "4 left, a rank further back");
        assertEquals(new V2(20, -10), w.at(5));
        assertEquals(-1, Wedge.side(2));
        assertEquals(1, Wedge.side(3));
        assertEquals(-1, Wedge.side(4));
        assertEquals(1, Wedge.side(5));
        assertEquals(60, w.alt(2), 1e-9);
        assertEquals(60, w.alt(3), 1e-9, "one height a rank (Q-59)");
        assertEquals(70, w.alt(4), 1e-9);
        assertEquals(70, w.alt(5), 1e-9);

        List<Wedge.Place> places = w.placesFor(20);
        assertEquals(20, places.size());
        for (Wedge.Place pl : places) {
            assertEquals(pl.n(), Wedge.placeOf(pl.rank(), pl.side()), "place " + pl.n());
            assertEquals(P.floorM() + (pl.n() / 2 + 1) * P.layerM(), pl.alt(), 1e-9, "place " + pl.n() + ": a step a rank");
            if (pl.n() == 1) continue;
            assertTrue(pl.at().n() < w.at(1).n(), "the point in front of " + pl.n());
            assertTrue(pl.alt() > w.alt(1), "the point lowest: " + pl.n());
            assertEquals(pl.side() * pl.rank() * P.cellM(), pl.at().e(), 1e-9, "10 m out a rank: " + pl.n());
        }
        assertEquals(150, w.alt(20), 1e-9, "20 followers: the top rank at 150 m");
        assertEquals(160, w.overAlt(20), 1e-9, "the over-layer a step over it");
        assertEquals(GroupDesign.DEFAULT_CEILING_M, w.overAlt(20), 1e-9, "the default ceiling fits 20 followers (Q-60)");
        assertEquals(P.floorM(), w.underAlt(), 1e-9, "the under-layer at the floor");
        assertTrue(w.at(1).length() > 1, "no place on the centre: the point's offset never 0");
        assertThrows(IllegalArgumentException.class, () -> Wedge.rank(0));
    }

    @Test
    void nobodyAboveAnybodyAndNeighbours141mApart() {
        List<Wedge.Place> places = w.placesFor(20);
        double closest = Double.MAX_VALUE;
        for (Wedge.Place a : places) {
            for (Wedge.Place b : places) {
                if (a.n() >= b.n()) continue;
                double h = a.at().dist(b.at());
                assertTrue(h >= 10 - 1e-9, a.n() + " and " + b.n() + " only " + h + " m apart sideways");
                assertTrue(h >= P.radiusM() + 2, a.n() + " and " + b.n() + ": inside the protection sideways");
                if (h < closest - 1e-9) closest = h;
                if (Math.abs(h - Math.hypot(10, 10)) < 1e-9) {
                    assertEquals(10, Math.abs(a.alt() - b.alt()), 1e-9, a.n() + " and " + b.n() + ": a step apart in height");
                }
            }
        }
        assertEquals(Math.hypot(10, 10), closest, 1e-9, "the closest two places: 14.1 m sideways");
        assertEquals(14.14, w.at(1).dist(w.at(2)), 0.01, "the point and 2");
        assertEquals(14.14, w.at(2).dist(w.at(4)), 0.01, "2 and 4, one arm");
        assertEquals(20, w.at(2).dist(w.at(3)), 1e-9, "one rank: 20 m across the keel, at one height");
        for (Wedge.Shaft s : Wedge.Shaft.values()) {
            for (int n = 1; n <= 20; n++) {
                for (Wedge.Place pl : w.placesFor(n)) {
                    assertTrue(w.shaft(s, n).dist(pl.at()) >= P.radiusM() + 2, s + " with " + n + ": too near place " + pl.n());
                }
            }
        }
    }

    @Test
    void theFrameTurnsWithTheHeadingAndBack() {
        V2 fwd = new V2(0, 1), right = new V2(1, 0);
        assertVec(new V2(0, 1), Wedge.toWorld(fwd, 0), "heading north: as it is");
        assertVec(new V2(1, 0), Wedge.toWorld(fwd, 90), "heading east: forward is east");
        assertVec(new V2(0, -1), Wedge.toWorld(right, 90), "heading east: right is south");
        assertVec(new V2(0, -1), Wedge.toWorld(fwd, 180), "heading south");
        assertVec(new V2(-1, 0), Wedge.toWorld(fwd, 270), "heading west");
        assertVec(new V2(0, 10), Wedge.toWorld(w.at(2), 90), "place 2, left of a wedge facing east: north of the centre");
        double[] headings = {0, 1, 30, 45, 90, 135, 179.9, 180, 225, 270, 315, 359.9, -45, 405, 725};
        for (double psi : headings) {
            V2 f = Wedge.toWorld(fwd, psi);
            assertEquals(Math.sin(Math.toRadians(psi)), f.e(), 1e-9, "forward at " + psi);
            assertEquals(Math.cos(Math.toRadians(psi)), f.n(), 1e-9, "forward at " + psi);
            for (Wedge.Place pl : w.placesFor(9)) {
                V2 world = Wedge.toWorld(pl.at(), psi);
                assertEquals(pl.at().length(), world.length(), 1e-9, "a turn keeps distances");
                assertVec(pl.at(), Wedge.toLocal(world, psi), "place " + pl.n() + " at " + psi);
            }
            V2 any = new V2(-37.5, 112.25);
            assertVec(any, Wedge.toWorld(Wedge.toLocal(any, psi), psi), "world -> wedge -> world at " + psi);
        }
    }

    @Test
    void theHullRoundThePlacesAndShaftsAndTheDistanceOutsideIt() {
        for (int n = 1; n <= 20; n++) {
            List<V2> hull = w.hull(n);
            assertTrue(hull.size() >= 3, n + ": a polygon");
            for (Wedge.Place pl : w.placesFor(n)) assertTrue(w.outsideEdge(pl.at(), n) <= 1e-9, n + ": place " + pl.n() + " inside");
            for (Wedge.Shaft s : Wedge.Shaft.values()) assertTrue(w.outsideEdge(w.shaft(s, n), n) <= 1e-9, n + ": " + s + " inside");
            // one follower: the BACK shaft a rank behind the point is the centre, on the hull's back side
            assertTrue(n == 1 ? w.outsideEdge(V2.ZERO, n) <= 1e-9 : w.outsideEdge(V2.ZERO, n) < 0, n + ": the centre inside");
            if (n >= 3) assertTrue(w.outsideEdge(w.keel(Wedge.lastRank(n)), n) < 0, n + ": the keel inside the V");
            assertEquals(30, w.outsideEdge(w.at(1).plus(new V2(0, 30)), n), 1e-9, n + ": 30 m ahead of the point");
            V2 back = w.shaft(Wedge.Shaft.BACK, n);
            assertEquals(25, w.outsideEdge(back.plus(new V2(0, -25)), n), 1e-9, n + ": 25 m behind the BACK shaft");
        }
        // 5 followers: the point, LEFT and RIGHT shafts one step past the arms' ends; BACK on the back side between them
        assertEquals(new V2(-30, -20), w.shaft(Wedge.Shaft.LEFT, 5));
        assertEquals(new V2(30, -20), w.shaft(Wedge.Shaft.RIGHT, 5));
        assertEquals(new V2(0, -20), w.shaft(Wedge.Shaft.BACK, 5));
        assertEquals(List.of(new V2(-30, -20), new V2(30, -20), new V2(0, 10)), w.hull(5), "a triangle, counter-clockwise");
        V2 outward = new V2(-1, 1).unit(); // off the left arm, square to it
        assertEquals(10, w.outsideEdge(w.at(4).plus(outward.times(10)), 5), 1e-9, "10 m off the left arm");
        assertEquals(0, w.outsideEdge(w.at(4), 5), 1e-9, "the arm's places on the hull's side");
        assertEquals(-Math.sqrt(50), w.outsideEdge(V2.ZERO, 5), 1e-9, "the centre 7.1 m inside the arms");
        // 4 followers: the right arm a rank shorter - its shaft where place 5 would be
        assertEquals(new V2(20, -10), w.shaft(Wedge.Shaft.RIGHT, 4));
        assertEquals(new V2(-30, -20), w.shaft(Wedge.Shaft.LEFT, 4));
        assertEquals(new V2(0, -20), w.shaft(Wedge.Shaft.BACK, 4));
        assertEquals(4, w.hull(4).size());
        // one follower: the point and the three shafts round it
        assertEquals(List.of(new V2(-10, 0), new V2(10, 0), new V2(0, 10)), w.hull(1));
    }

    @Test
    void theDefaultsAreThePilotsSpacing() {
        assertEquals(10, D.cellM(), 1e-9, "Q-56: 10 m to the side a rank");
        assertEquals(P, D, "the pilot's numbers are the defaults");
    }

    @Test
    void aReserveWaitsBesideBackComesDownItAndInFromBelow() {
        // 5 followers, the reserve promised place 6 (rank 3, left): the wedge is 6 for its move
        double approach = GroupDesign.approachM(P, 6, 0);
        assertEquals(w.overAlt(6) + 10, approach, 1e-9, "its approach layer a step over the over-layer");
        List<Wedge.Stage> j = w.join(6, 5, approach);
        assertEquals(6, j.size(), "wait, down, foot, in, up, on up (2026-11-26, Q-98: the way in in two; 2026-11-30: the climb in two)");
        Wedge.Stage wait = j.get(0), down = j.get(1), foot = j.get(2), in = j.get(3), up = j.get(4), onUp = j.get(5);
        V2 back = w.shaft(Wedge.Shaft.BACK, 6);
        assertEquals(new V2(0, -30), back, "BACK a rank behind rank 3");
        assertTrue(wait.resources().isEmpty(), "it waits holding nothing");
        assertEquals(List.of(new Wedge.Point(new V2(10, -40), approach)), wait.points(), "beside BACK: 10 m behind and right, never over it");
        for (int g = 6; g <= 21; g++) {
            assertTrue(w.shaft(Wedge.Shaft.BACK, g).dist(wait.points().get(0).at()) >= w.clearSideM(), "clear of BACK as the wedge grows: " + g);
        }
        assertTrue(w.outsideEdge(wait.points().get(0).at(), 6) >= 7, "outside the hull");
        assertTrue(down.entersShaft(), "it takes BACK from outside");
        // 2026-11-30 (Q-98, "shorter waits at the shaft"): down the shaft to a step over the under-layer, the foot not held
        // yet (the one before may still be there: clearUpM over it); the last step down with the foot
        assertEquals(Set.of(Wedge.shaftRes(Wedge.Shaft.BACK), Wedge.keelOverRes(4), Wedge.xingRes(4)), down.resources(),
                "the shaft and the keel's crossings at its rank over the under-layer");
        assertEquals(List.of(new Wedge.Point(back, approach), new Wedge.Point(back, 40 + w.clearUpM())), down.points(),
                "straight down to a step over the under-layer");
        assertEquals(Set.of(Wedge.shaftRes(Wedge.Shaft.BACK), Wedge.keelUnderRes(4)), foot.resources(), "at the foot: only that spot");
        assertEquals(List.of(new Wedge.Point(back, 40)), foot.points(), "the last step down, and a hold there");
        assertTrue(in.resources().containsAll(Set.of(Wedge.placeRes(6), Wedge.colRes(6), Wedge.keelUnderRes(3), Wedge.keelUnderRes(4))),
                "the way in only with the place: " + in.resources());
        assertFalse(in.resources().contains(Wedge.shaftRes(Wedge.Shaft.BACK)), "the shaft let go once it is on its way");
        assertEquals(List.of(new Wedge.Point(back, 40), new Wedge.Point(w.keel(3), 40)), in.points(),
                "from the foot, where it is (BACK let go there, Q-98 2026-11-30), forward under the keel");
        // Q-98 (2026-11-26): out and up holding only the keel at its rank, its column and its place - the shaft's foot and
        // the keel back to it let go where this stage starts, where the drone already is
        assertEquals(Set.of(Wedge.placeRes(6), Wedge.colRes(6), Wedge.keelUnderRes(3)), up.resources());
        assertTrue(in.resources().containsAll(up.resources()), "granted at once: it holds all of it");
        List<Wedge.Point> pts = up.points();
        assertEquals(new Wedge.Point(w.keel(3), 40), pts.get(0), "from where it is");
        assertEquals(new Wedge.Point(w.at(6), 40), pts.get(1), "out under its place");
        // 2026-11-30 (Q-98, "shorter waits at the shaft"): a step up its own column with the keel, the rest without it
        assertEquals(new Wedge.Point(w.at(6), 40 + w.clearUpM()), pts.get(2), "straight up a step (Q-46)");
        assertEquals(3, pts.size());
        assertTrue(up.resources().stream().noneMatch(down.resources()::contains), "the next one may come down BACK meanwhile");
        assertEquals(Set.of(Wedge.placeRes(6), Wedge.colRes(6)), onUp.resources(), "the keel let go a step up its column");
        assertTrue(up.resources().containsAll(onUp.resources()), "granted at once: it holds all of it");
        assertEquals(List.of(new Wedge.Point(w.at(6), 40 + w.clearUpM()), new Wedge.Point(w.at(6), w.alt(6))), onUp.points(),
                "from where it is straight on up into its place (Q-46)");
        assertTrue(w.alt(6) > 40 + w.clearUpM(), "its place over that step");
        assertTrue(w.at(6).dist(w.keel(3)) >= w.clearSideM(), "its column clear of the keel sideways");
    }

    @Test
    void theWaveCrossesTheKeelBehindItsRankAndStepsDown() {
        // 4 to 3: half a rank behind rank 2, then a step down to 3 (Q-48)
        Wedge.Stage a = w.advance(4).get(0);
        assertEquals(Set.of(Wedge.placeRes(4), Wedge.placeRes(3), Wedge.xingRes(1), Wedge.xingRes(2), Wedge.xingRes(3)), a.resources());
        assertEquals(List.of(new Wedge.Point(new V2(0, -15), 70), new Wedge.Point(w.at(3), 60)), a.points());
        assertEquals(6.3, V2.segDist(w.at(2), w.at(4), w.at(3)), 0.05, "the straight line: 6.3 m from place 2");
        double via = Math.min(V2.segDist(w.at(2), w.at(4), new V2(0, -15)), V2.segDist(w.at(2), new V2(0, -15), w.at(3)));
        assertEquals(12.1, via, 0.05, "this way: 12.1 m");
        // 5 to 4: one rank, one height, across the keel
        Wedge.Stage b = w.advance(5).get(0);
        assertEquals(List.of(new Wedge.Point(new V2(0, -15), 70), new Wedge.Point(w.at(4), 70)), b.points());
        assertTrue(b.resources().containsAll(Set.of(Wedge.xingRes(2), Wedge.xingRes(3))), "rank 2's crossing and BACK's behind it");
        // 2 to 1: straight, it crosses no arm
        Wedge.Stage c = w.advance(2).get(0);
        assertEquals(List.of(new Wedge.Point(w.at(1), 50)), c.points());
        assertEquals(Set.of(Wedge.placeRes(2), Wedge.placeRes(1), Wedge.xingRes(0), Wedge.xingRes(1)), c.resources());
        assertThrows(IllegalArgumentException.class, () -> w.advance(1));
    }

    @Test
    void aReorderGoesUpOverTheKeelDownAShaftAndInFromBelow() {
        // 8 followers, 3 to 8 by LEFT: LEFT stands on place 10 (rank 5, left)
        assertEquals(5, Wedge.shaftRank(Wedge.Shaft.LEFT, 8));
        assertEquals(10, Wedge.shaftSpot(Wedge.Shaft.LEFT, 8));
        assertEquals(4, Wedge.shaftRank(Wedge.Shaft.RIGHT, 8));
        assertEquals(9, Wedge.shaftSpot(Wedge.Shaft.RIGHT, 8));
        assertEquals(0, Wedge.shaftSpot(Wedge.Shaft.BACK, 8));
        assertEquals(w.at(10), w.shaft(Wedge.Shaft.LEFT, 8));
        List<Wedge.Stage> r = w.reorder(3, 8, Wedge.Shaft.LEFT, 8);
        assertEquals(7, r.size(), "up, top, over, foot, in, up, on up (2026-11-26, Q-98: the way in in two; 2026-11-30: the climb in two)");
        Wedge.Stage up = r.get(0), top = r.get(1), leave = r.get(2), foot = r.get(3), in = r.get(4), into = r.get(5), onUp = r.get(6);
        double over = w.overAlt(8);
        assertEquals(100, over, 1e-9, "8 followers: the top rank (4) at 90 m, the over-layer at 100");
        assertEquals(Set.of(Wedge.placeRes(3), Wedge.topRes(3)), up.resources(), "up its own column: no shaft needed to leave");
        assertEquals(List.of(new Wedge.Point(w.at(3), over)), up.points());
        assertEquals(Set.of(Wedge.topRes(3)), top.resources(), "at the top: its place let go");
        assertEquals(up.points(), top.points(), "a hold");
        assertFalse(up.entersShaft());
        assertTrue(leave.entersShaft());
        assertTrue(leave.resources().containsAll(Set.of(Wedge.topRes(3), Wedge.shaftRes(Wedge.Shaft.LEFT), Wedge.placeRes(10),
                Wedge.colRes(10), Wedge.topRes(10))), "the shaft and the place it stands on, over and under");
        assertFalse(leave.resources().contains(Wedge.placeRes(3)));
        for (int k = 1; k <= 5; k++) assertTrue(leave.resources().contains(Wedge.keelOverRes(k)), "the over-layer's keel, rank " + k);
        assertEquals(List.of(new Wedge.Point(w.keel(1), over), new Wedge.Point(w.keel(5), over),
                new Wedge.Point(w.at(10), over), new Wedge.Point(w.at(10), 40)), leave.points(), "over, back, out, down");
        assertEquals(Set.of(Wedge.shaftRes(Wedge.Shaft.LEFT), Wedge.colRes(10)), foot.resources());
        assertEquals(List.of(new Wedge.Point(w.keel(5), 40), new Wedge.Point(w.keel(4), 40)), in.points(), "in under the keel");
        assertTrue(in.resources().containsAll(Set.of(Wedge.placeRes(8), Wedge.colRes(8), Wedge.colRes(10))));
        assertEquals(List.of(new Wedge.Point(w.keel(4), 40), new Wedge.Point(w.at(8), 40), new Wedge.Point(w.at(8), 40 + w.clearUpM())),
                into.points(), "and a step up 8's column (2026-11-30, Q-98)");
        assertEquals(Set.of(Wedge.placeRes(8), Wedge.colRes(8), Wedge.keelUnderRes(4)), into.resources(), "the shaft's spot let go");
        assertEquals(List.of(new Wedge.Point(w.at(8), 40 + w.clearUpM()), new Wedge.Point(w.at(8), w.alt(8))), onUp.points(), "and on up into 8");
        assertEquals(Set.of(Wedge.placeRes(8), Wedge.colRes(8)), onUp.resources(), "the keel let go");
        // by BACK: down through the keel's crossing at its rank
        Wedge.Stage back = w.reorder(8, 1, Wedge.Shaft.BACK, 8).get(2);
        assertTrue(back.resources().containsAll(Set.of(Wedge.shaftRes(Wedge.Shaft.BACK), Wedge.xingRes(5), Wedge.keelOverRes(5),
                Wedge.keelUnderRes(5))), back.resources().toString());
        assertThrows(IllegalArgumentException.class, () -> w.reorder(4, 4, Wedge.Shaft.BACK, 8));
    }

    @Test
    void overAndUnderOnlyOnTheKeelNeverStraightOverOrUnderAnotherPlace() {
        // the plan: no route passes straight over or under a place but a drone's own column - here: the over- and
        // under-layer's legs keep the protection sideways from every column but the mover's own, its target's and the
        // one its side shaft stands on
        for (int f = 1; f <= 20; f++) {
            for (int from = 1; from <= f; from++) {
                for (int to = 1; to <= f; to++) {
                    if (to == from) continue;
                    for (Wedge.Shaft s : Wedge.Shaft.values()) {
                        Wedge.Point at = new Wedge.Point(w.at(from), w.alt(from));
                        for (Wedge.Stage st : w.reorder(from, to, s, f)) {
                            for (Wedge.Point q : st.points()) {
                                boolean level = Math.abs(q.alt() - at.alt()) < 1e-9
                                        && (Math.abs(q.alt() - w.overAlt(f)) < 1e-9 || Math.abs(q.alt() - w.underAlt()) < 1e-9);
                                for (int n = 1; level && n <= f + 2; n++) {
                                    if (n == from || n == to || n == Wedge.shaftSpot(s, f)) continue;
                                    assertTrue(V2.segDist(w.at(n), at.at(), q.at()) >= w.clearSideM() - 1e-9,
                                            f + ": " + from + " to " + to + " by " + s + " over or under place " + n);
                                }
                                at = q;
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void outUpDownAndTheNewLeadForward() {
        Wedge.Stage up = w.exitUp(7, 130);
        assertEquals(Set.of(Wedge.placeRes(7), Wedge.topRes(7)), up.resources(), "the column over it");
        assertEquals(List.of(new Wedge.Point(w.at(7), 130)), up.points(), "straight up its own column (Q-47)");
        Wedge.Stage land = w.land(7);
        assertTrue(land.emergency(), "3 %");
        assertEquals(Set.of(Wedge.placeRes(7), Wedge.colRes(7)), land.resources(), "the column under it");
        assertEquals(List.of(new Wedge.Point(w.at(7), 0)), land.points(), "straight down its own column");
        Wedge.Stage lead = w.newLeadOut();
        assertEquals(Set.of(Wedge.placeRes(1), Wedge.FWD), lead.resources());
        Wedge.Point out = lead.points().get(0);
        assertEquals(new Wedge.Point(new V2(0, 10 + 20 + 8), 50), out, "straight forward at its own height (Q-47)");
        for (int n = 1; n <= 20; n++) assertEquals(P.keepOutM() + P.radiusM(), w.outsideEdge(out.at(), n), 1e-9, "past the keep-out zone");
    }

    private static void assertVec(V2 want, V2 got, String what) {
        assertEquals(want.e(), got.e(), 1e-9, what + " (east) " + got);
        assertEquals(want.n(), got.n(), 1e-9, what + " (north) " + got);
    }
}
