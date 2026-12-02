package de.droiddrone.pc.rover.roads;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static de.droiddrone.pc.rover.roads.RoadPlannerTest.at;
import static de.droiddrone.pc.rover.roads.RoadPlannerTest.tags;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3, the pilot (2 Dec): "all routes are okay even highways, the user should decide whats smart and legal not the
 * program". Nothing is left out for legal or "is it wise" reasons: each such way is used and marked on the path and in
 * the short list, at a cost that still prefers the ordinary ways when they are about as short. Only what wheels
 * cannot pass stays out.
 */
class RoadRulesAllWaysTest {
    static final Map<String, String> TRACK = RoadPlannerTest.TRACK;

    /** Track 0-500 m, the way under test 500-1500 m, track 1500-2000 m: the only way through. */
    private static RoadPath through(Map<String, String> middle) {
        RoadPlannerTest.B b = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0).node(3, 1500, 0).node(4, 2000, 0);
        b.way(TRACK, 1, 2).way(middle, 2, 3).way(TRACK, 3, 4);
        return new RoadPlanner(b.g).plan(at(0, 0), at(2000, 0));
    }

    /** The way under test straight (1000 m), or a track round it (1300 m). */
    private static RoadPath orRound(Map<String, String> straight) {
        RoadPlannerTest.B b = new RoadPlannerTest.B().node(1, 0, 0).node(2, 1000, 0).node(3, 500, 415);
        b.way(straight, 1, 2).way(TRACK, 1, 3, 2);
        return new RoadPlanner(b.g).plan(at(0, 0), at(1000, 0));
    }

    @Test
    void theMotorwayIsTakenWhenItIsTheOnlyWay() {
        RoadPath p = through(tags("highway", "motorway"));
        assertTrue(p.found(), p.message());
        assertEquals(1000, p.metres(Mark.MOTORWAY), 0.5);
        assertEquals(1000, p.metres(Mark.PUBLIC_ROAD), 0.5, "a road with traffic too");
        assertTrue(p.summary().contains("1.0 km motorway"), p.summary());
        assertEquals(1000, through(tags("highway", "motorway_link")).metres(Mark.MOTORWAY), 0.5);
        assertEquals(0, orRound(tags("highway", "motorway")).metres(Mark.MOTORWAY), "a track about as short is liked better");
    }

    @Test
    void aMotorRoadIsUsedAndMarked() {
        RoadPath p = through(tags("highway", "trunk", "motorroad", "yes"));
        assertTrue(p.found(), p.message());
        assertEquals(1000, p.metres(Mark.MOTOR_ROAD), 0.5);
        assertTrue(p.summary().contains("1.0 km motor road"), p.summary());
        assertEquals(0, orRound(tags("highway", "primary", "motorroad", "yes")).metres(Mark.MOTOR_ROAD));
    }

    @Test
    void aWayClosedToEveryoneIsUsedAndMarked() {
        RoadPath p = through(tags("highway", "track", "tracktype", "grade2", "access", "no"));
        assertTrue(p.found(), p.message());
        assertEquals(1000, p.metres(Mark.NO_ACCESS), 0.5);
        assertTrue(p.summary().contains("1.0 km no access"), p.summary());
        assertEquals(0, orRound(tags("highway", "track", "tracktype", "grade2", "access", "no")).metres(Mark.NO_ACCESS));
        // closed to cars, open on foot: not "no access" for the list (as before)
        assertEquals(0, through(tags("highway", "track", "tracktype", "grade2", "access", "no", "foot", "yes")).metres(Mark.NO_ACCESS));
    }

    @Test
    void againstAOneWayIsUsedAndMarked() {
        // a one-way road drawn 1 -> 2, driven 2 -> 1: the only way
        RoadPlannerTest.B b = new RoadPlannerTest.B().node(1, 0, 0).node(2, 1000, 0);
        b.way(tags("highway", "unclassified", "oneway", "yes"), 1, 2);
        RoadPath back = new RoadPlanner(b.g).plan(at(1000, 0), at(0, 0));
        assertTrue(back.found(), back.message());
        assertEquals(1000, back.metres(Mark.AGAINST_ONEWAY), 0.5);
        assertTrue(back.summary().contains("1.0 km against one-way"), back.summary());
        RoadPath with = new RoadPlanner(b.g).plan(at(0, 0), at(1000, 0));
        assertEquals(0, with.metres(Mark.AGAINST_ONEWAY), "with the one-way: nothing to mark");
        // on one segment, both ends clicked on it
        RoadPath part = new RoadPlanner(b.g).plan(at(800, 0), at(200, 0));
        assertTrue(part.found());
        assertEquals(600, part.metres(Mark.AGAINST_ONEWAY), 0.5);
        // -1: drawn against its one-way
        RoadPlannerTest.B r = new RoadPlannerTest.B().node(1, 0, 0).node(2, 1000, 0);
        r.way(tags("highway", "unclassified", "oneway", "-1"), 1, 2);
        assertEquals(1000, new RoadPlanner(r.g).plan(at(0, 0), at(1000, 0)).metres(Mark.AGAINST_ONEWAY), 0.5);
        assertEquals(0, new RoadPlanner(r.g).plan(at(1000, 0), at(0, 0)).metres(Mark.AGAINST_ONEWAY));
        // a way round of about the same length is liked better
        RoadPlannerTest.B sq = new RoadPlannerTest.B().node(1, 0, 0).node(2, 1000, 0).node(3, 1000, 150).node(4, 0, 150);
        sq.way(tags("highway", "unclassified", "oneway", "yes"), 1, 2).way(TRACK, 2, 3, 4, 1);
        assertEquals(0, new RoadPlanner(sq.g).plan(at(1000, 0), at(0, 0)).metres(Mark.AGAINST_ONEWAY));
    }

    @Test
    void aWayUnderConstructionIsUsedAndMarked() {
        RoadPath p = through(tags("highway", "construction", "construction", "residential"));
        assertTrue(p.found(), p.message());
        assertEquals(1000, p.metres(Mark.CONSTRUCTION), 0.5);
        assertTrue(p.summary().contains("1.0 km under construction"), p.summary());
        assertTrue(through(tags("highway", "construction")).found(), "what it will be not said");
        assertEquals(0, orRound(tags("highway", "construction", "construction", "track")).metres(Mark.CONSTRUCTION));
        // planned only: there is nothing on the ground
        assertEquals(RoadPath.Status.NO_PATH, through(tags("highway", "proposed")).status());
    }

    @Test
    void aHardTrailIsUsedAndMarked() {
        for (String sac : List.of("demanding_mountain_hiking", "alpine_hiking", "demanding_alpine_hiking", "difficult_alpine_hiking")) {
            RoadPath p = through(tags("highway", "path", "surface", "rock", "sac_scale", sac));
            assertTrue(p.found(), sac + ": " + p.message());
            assertEquals(1000, p.metres(Mark.HARD_TRAIL), 0.5, sac);
            assertTrue(p.summary().contains("1.0 km hard trail"), p.summary());
        }
        assertEquals(0, through(tags("highway", "path", "surface", "ground", "sac_scale", "mountain_hiking")).metres(Mark.HARD_TRAIL));
        assertEquals(0, orRound(tags("highway", "path", "surface", "ground", "sac_scale", "demanding_mountain_hiking")).metres(Mark.HARD_TRAIL));
    }

    @Test
    void aLockedGateIsUsedAndMarked() {
        RoadPlannerTest.B b = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0, "barrier", "gate", "locked", "yes").node(3, 1000, 0);
        b.way(TRACK, 1, 2, 3);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(1000, 0));
        assertTrue(p.found(), p.message());
        assertEquals(1, p.count(Mark.LOCKED_GATE));
        assertEquals(0, p.count(Mark.GATE), "counted once, as locked");
        RoadPath.Stretch s = p.stretches().get(0);
        assertEquals(Mark.LOCKED_GATE, s.mark());
        assertEquals(1, s.from());
        assertEquals("locked gate", s.note());
        assertEquals("1.0 km, 10 min, 1 locked gate", p.summary());
        // a gate closed to everyone: passed, marked a gate, its note says so
        RoadPlannerTest.B c = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0, "barrier", "lift_gate", "access", "no").node(3, 1000, 0);
        c.way(TRACK, 1, 2, 3);
        RoadPath q = new RoadPlanner(c.g).plan(at(0, 0), at(1000, 0));
        assertEquals(1, q.count(Mark.GATE));
        assertEquals("lift gate, no access", q.stretches().get(0).note());
        // a way round of about the same length is liked better than the locked gate
        RoadPlannerTest.B d = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0, "barrier", "gate", "locked", "yes").node(3, 1000, 0).node(4, 500, 400);
        d.way(TRACK, 1, 2, 3).way(TRACK, 1, 4, 3);
        assertEquals(0, new RoadPlanner(d.g).plan(at(0, 0), at(1000, 0)).count(Mark.LOCKED_GATE));
    }

    @Test
    void privateWaysStayUsedAndMarked() {
        RoadPath p = through(tags("highway", "service", "access", "private"));
        assertEquals(1000, p.metres(Mark.PRIVATE), 0.5);
    }

    @Test
    void onlyWhatWheelsCannotPassStaysOut() {
        assertEquals(RoadPath.Status.NO_PATH, through(tags("highway", "steps")).status());
        for (String[] shut : new String[][]{{"barrier", "stile"}, {"barrier", "kissing_gate"}, {"barrier", "turnstile"},
                {"barrier", "full-height_turnstile"}, {"barrier", "block"}, {"barrier", "bollard", "maxwidth:physical", "0.6"},
                {"barrier", "cycle_barrier", "maxwidth", "0.8"}}) {
            RoadPlannerTest.B s = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0, shut).node(3, 1000, 0);
            s.way(TRACK, 1, 2, 3);
            assertEquals(RoadPath.Status.NO_PATH, new RoadPlanner(s.g).plan(at(0, 0), at(1000, 0)).status(), String.join("=", shut));
        }
        // bollards of no stated width, or wide enough: passed and marked
        for (String[] wide : new String[][]{{"barrier", "bollard"}, {"barrier", "bollard", "maxwidth:physical", "1.5"}}) {
            RoadPlannerTest.B s = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0, wide).node(3, 1000, 0);
            s.way(TRACK, 1, 2, 3);
            assertEquals(1, new RoadPlanner(s.g).plan(at(0, 0), at(1000, 0)).count(Mark.BARRIER), String.join("=", wide));
        }
        // water and ski routes (Kartverket), ferries (NVDB), impassable
        assertNull(NorwayRoads.turTags("VV", "", ""));
        assertNull(NorwayRoads.turTags("ST", "", "V"), "a winter-only route goes over snow and ice");
        assertNull(NorwayRoads.nvdbTags(NorwayRoadsTest.seg("Bilferje", "E", "V")));
        assertEquals(RoadPath.Status.NO_PATH, through(tags("highway", "track", "smoothness", "impassable")).status());
    }

    @Test
    void norwaysSourcesFollowTheSameRules() {
        // a route with no track on the ground: used, a hard trail
        Map<String, String> it = NorwayRoads.turTags("IT", "", "");
        assertNotNull(it);
        assertTrue(Mark.HARD_TRAIL.in(WayRules.way(it).marks()));
        // a road being built: used, under construction
        Map<String, String> a = NorwayRoads.nvdbTags(NorwayRoadsTest.seg("Enkel bilveg", "K", "A"));
        assertNotNull(a);
        assertTrue(Mark.CONSTRUCTION.in(WayRules.way(a).marks()));
        assertNull(NorwayRoads.nvdbTags(NorwayRoadsTest.seg("Enkel bilveg", "K", "P")), "planned only: nothing on the ground");
    }

    @Test
    void theShortListInOrder() {
        // track, a locked gate, motorway against its one-way, a hard trail
        RoadPlannerTest.B b = new RoadPlannerTest.B().node(1, 0, 0).node(2, 500, 0, "barrier", "gate", "locked", "yes")
                .node(3, 1000, 0).node(4, 2000, 0).node(5, 2500, 0);
        b.way(TRACK, 1, 2, 3).way(tags("highway", "motorway", "oneway", "yes"), 4, 3)
                .way(tags("highway", "path", "surface", "rock", "sac_scale", "alpine_hiking"), 4, 5);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(2500, 0), 10);
        assertEquals("2.5 km, 15 min, 1 locked gate, 1.0 km public road, 1.0 km motorway, 1.0 km against one-way, 500 m hard trail", p.summary());
        assertEquals(List.of("1 locked gate", "1.0 km public road", "1.0 km motorway", "1.0 km against one-way", "500 m hard trail"), p.marksInWords());
    }
}
