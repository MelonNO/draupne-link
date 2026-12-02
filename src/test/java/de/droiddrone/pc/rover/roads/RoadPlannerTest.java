package de.droiddrone.pc.rover.roads;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The path finder on small made-up graphs: points laid out in metres east and north of a made-up origin. */
class RoadPlannerTest {
    static final double LAT0 = 60.0, LON0 = 10.0;

    /** {lat, lon} of a point x metres east, y metres north of the origin. */
    static double[] at(double x, double y) {
        return new double[]{LAT0 + y / Geo.M_PER_DEG, LON0 + x / (Geo.M_PER_DEG * Math.cos(Math.toRadians(LAT0)))};
    }

    static Map<String, String> tags(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /** A small graph builder: node(id, x, y, tags...), way(id, tags, node ids...). */
    static final class B {
        final RoadGraph g = new RoadGraph();
        private long nextWay = 100;

        B node(long id, double x, double y, String... kv) {
            double[] p = at(x, y);
            g.node(id, p[0], p[1], kv.length == 0 ? null : tags(kv));
            return this;
        }

        B way(Map<String, String> t, long... ids) {
            g.way(nextWay++, ids, t);
            return this;
        }
    }

    static final Map<String, String> TRACK = tags("highway", "track", "tracktype", "grade2");

    @Test
    void theShorterOfTwoTracks() {
        // 1 -> 2 -> 5 is 1000 + 1000 m; 1 -> 3 -> 5 is about 1414 + 1414 m
        B b = new B().node(1, 0, 0).node(2, 1000, 0).node(3, 1000, 1000).node(5, 2000, 0);
        b.way(TRACK, 1, 2, 5).way(TRACK, 1, 3, 5);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(2000, 0));
        assertTrue(p.found(), p.message());
        assertEquals(3, p.points().size(), "start, the middle point, the end");
        assertEquals(2000, p.lengthM(), 1);
        assertEquals(2000 / (RoadPlanner.defaultLimitKmh() / 3.6), p.timeS(), 1);
        assertEquals(List.of(), p.stretches(), "a graded track: nothing to mark");
        assertEquals("2.0 km, 20 min", p.summary());
    }

    @Test
    void stepsAreNeverUsed() {
        // straight on by steps (200 m), or round by a path (600 m)
        B b = new B().node(1, 0, 0).node(2, 200, 0).node(3, 0, 200).node(4, 200, 200);
        b.way(tags("highway", "steps"), 1, 2);
        b.way(tags("highway", "path", "surface", "gravel"), 1, 3, 4, 2);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(200, 0));
        assertTrue(p.found(), p.message());
        assertEquals(600, p.lengthM(), 1);
        // only steps: no path
        B only = new B().node(1, 0, 0).node(2, 200, 0).node(3, 400, 0);
        only.way(tags("highway", "steps"), 1, 2).way(TRACK, 2, 3);
        RoadPath none = new RoadPlanner(only.g).plan(at(0, 0), at(400, 0));
        assertEquals(RoadPath.Status.START_FAR, none.status(), "the steps are no way: the start lies 200 m from the track");
    }

    @Test
    void noPathBetweenTwoIslands() {
        B b = new B().node(1, 0, 0).node(2, 500, 0).node(3, 600, 0).node(4, 1100, 0);
        b.way(TRACK, 1, 2).way(TRACK, 3, 4); // 100 m of nothing between them
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(1100, 0));
        assertFalse(p.found());
        assertEquals(RoadPath.Status.NO_PATH, p.status());
        assertEquals("No path along roads and trails between these points.", p.summary());
        assertTrue(p.points().isEmpty());
    }

    @Test
    void anEndNotNearAnyWay() {
        B b = new B().node(1, 0, 0).node(2, 1000, 0);
        b.way(TRACK, 1, 2);
        RoadPath far = new RoadPlanner(b.g).plan(at(0, 0), at(500, 400));
        assertEquals(RoadPath.Status.END_FAR, far.status());
        assertEquals("No road or trail within 150 m of the end point.", far.message());
        RoadPath startFar = new RoadPlanner(b.g).plan(at(-300, 0), at(1000, 0));
        assertEquals(RoadPath.Status.START_FAR, startFar.status());
        assertEquals(RoadPath.Status.NO_ROADS, new RoadPlanner(new RoadGraph()).plan(at(0, 0), at(1, 1)).status());
    }

    @Test
    void theOffWayStretchesAreShownAsSuch() {
        B b = new B().node(1, 0, 0).node(2, 1000, 0);
        b.way(TRACK, 1, 2);
        // clicked 40 m north of the track's 100 m point, and 30 m south of its 900 m point
        RoadPath p = new RoadPlanner(b.g).plan(at(100, 40), at(900, -30));
        assertTrue(p.found(), p.message());
        assertEquals(4, p.points().size(), "click, on the track, on the track, click");
        assertEquals(40 + 800 + 30, p.lengthM(), 1);
        assertEquals(2, p.count(Mark.OFF_WAY));
        RoadPath.Stretch first = p.stretches().get(0), last = p.stretches().get(p.stretches().size() - 1);
        assertEquals(Mark.OFF_WAY, first.mark());
        assertEquals(0, first.from());
        assertEquals(1, first.to());
        assertEquals(40, first.lengthM(), 0.5);
        assertEquals(Mark.OFF_WAY, last.mark());
        assertEquals(30, last.lengthM(), 0.5);
        assertArrayEquals(at(100, 0), p.points().get(1), 1e-7);
        assertEquals("870 m, 9 min, 70 m off-way", p.summary());
        // on the way: no off-way leg
        RoadPath on = new RoadPlanner(b.g).plan(at(100, 0), at(900, 0));
        assertEquals(2, on.points().size());
        assertEquals(0, on.count(Mark.OFF_WAY));
    }

    @Test
    void startAndEndOnOneSegment() {
        B b = new B().node(1, 0, 0).node(2, 1000, 0);
        b.way(TRACK, 1, 2);
        RoadPath p = new RoadPlanner(b.g).plan(at(800, 0), at(200, 0));
        assertTrue(p.found(), p.message());
        assertEquals(600, p.lengthM(), 1);
        assertEquals(2, p.points().size());
        // one-way the other way: no way back along it
        B one = new B().node(1, 0, 0).node(2, 1000, 0);
        one.way(tags("highway", "service", "oneway", "yes"), 1, 2);
        assertEquals(RoadPath.Status.NO_PATH, new RoadPlanner(one.g).plan(at(800, 0), at(200, 0)).status());
        assertTrue(new RoadPlanner(one.g).plan(at(200, 0), at(800, 0)).found());
    }

    @Test
    void oneWayHoldsOnlyForEveryVehicle() {
        // a one-way road straight back (1000 m), or a track round (2000 m)
        for (String[] kv : new String[][]{{"oneway", "yes"}, {"junction", "roundabout"}}) {
            B b = square(tags("highway", "unclassified", kv[0], kv[1]));
            RoadPath p = new RoadPlanner(b.g).plan(at(1000, 0), at(0, 0));
            assertEquals(2000, p.lengthM(), 1, "a one-way for every vehicle is kept: " + kv[0]);
        }
        for (Map<String, String> t : List.of(tags("highway", "unclassified", "oneway", "yes", "oneway:bicycle", "no"),
                tags("highway", "unclassified", "oneway", "yes", "cycleway", "opposite_lane"),
                tags("highway", "unclassified", "oneway:motor_vehicle", "yes"),
                tags("highway", "unclassified", "oneway", "reversible"))) {
            RoadPath p = new RoadPlanner(square(t).g).plan(at(1000, 0), at(0, 0));
            assertEquals(1000, p.lengthM(), 1, "not every vehicle: ignored for a rover " + t);
        }
        // -1: only backwards along the drawn way, so straight back is fine
        RoadPath back = new RoadPlanner(square(tags("highway", "unclassified", "oneway", "-1")).g).plan(at(1000, 0), at(0, 0));
        assertEquals(1000, back.lengthM(), 1);
    }

    /** A road drawn 1 -> 2 (1000 m east) with the given tags; a track round the square back 2 -> 3 -> 4 -> 1. */
    private static B square(Map<String, String> road) {
        B b = new B().node(1, 0, 0).node(2, 1000, 0).node(3, 1000, 500).node(4, 0, 500);
        b.way(road, 1, 2).way(TRACK, 2, 3, 4, 1);
        return b;
    }

    @Test
    void gatesAreFlaggedAndClosedBarriersNotPassed() {
        B b = new B().node(1, 0, 0).node(2, 500, 0, "barrier", "lift_gate").node(3, 1000, 0);
        b.way(TRACK, 1, 2, 3);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(1000, 0));
        assertTrue(p.found());
        assertEquals(1, p.count(Mark.GATE));
        RoadPath.Stretch gate = p.stretches().get(0);
        assertEquals(Mark.GATE, gate.mark());
        assertEquals(1, gate.from());
        assertEquals(1, gate.to());
        assertEquals(500, gate.fromM(), 1);
        assertEquals("lift gate", gate.note());
        assertEquals("1.0 km, 10 min, 1 gate", p.summary());
        for (String[] shut : new String[][]{{"barrier", "stile"}, {"barrier", "kissing_gate"}, {"barrier", "gate", "locked", "yes"},
                {"barrier", "block"}, {"barrier", "gate", "access", "no"}}) {
            B s = new B().node(1, 0, 0).node(2, 500, 0, shut).node(3, 1000, 0);
            s.way(TRACK, 1, 2, 3);
            assertEquals(RoadPath.Status.NO_PATH, new RoadPlanner(s.g).plan(at(0, 0), at(1000, 0)).status(), String.join("=", shut));
        }
        // bollards: passable, marked, avoided when a way round is not much longer
        B bol = new B().node(1, 0, 0).node(2, 100, 0, "barrier", "bollard").node(3, 200, 0).node(4, 100, 100);
        bol.way(TRACK, 1, 2, 3).way(TRACK, 1, 4, 3);
        RoadPath round = new RoadPlanner(bol.g).plan(at(0, 0), at(200, 0));
        assertEquals(0, round.count(Mark.BARRIER), "283 m round beats 200 m through bollards");
        assertEquals(283, round.lengthM(), 1);
    }

    @Test
    void aGateIsAvoidedOnlyForAShortDetour() {
        // through the gate 1000 m, round 1100 m: the detour wins; round 1500 m: the gate wins
        for (double north : new double[]{229, 559}) {
            B b = new B().node(1, 0, 0).node(2, 500, 0, "barrier", "gate").node(3, 1000, 0).node(4, 500, north);
            b.way(TRACK, 1, 2, 3).way(TRACK, 1, 4, 3);
            RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(1000, 0));
            assertEquals(north < 300 ? 0 : 1, p.count(Mark.GATE), "round " + Math.round(p.lengthM()));
        }
    }

    @Test
    void fordsAreFlagged() {
        B node = new B().node(1, 0, 0).node(2, 300, 0, "ford", "yes").node(3, 600, 0);
        node.way(TRACK, 1, 2, 3);
        RoadPath p = new RoadPlanner(node.g).plan(at(0, 0), at(600, 0));
        assertEquals(1, p.count(Mark.FORD));
        assertTrue(p.summary().contains("1 ford"), p.summary());
        B way = new B().node(1, 0, 0).node(2, 300, 0).node(3, 330, 0).node(4, 600, 0);
        way.way(TRACK, 1, 2).way(tags("highway", "track", "tracktype", "grade2", "ford", "yes"), 2, 3).way(TRACK, 3, 4);
        RoadPath w = new RoadPlanner(way.g).plan(at(0, 0), at(600, 0));
        assertEquals(1, w.count(Mark.FORD));
        assertEquals(30, w.metres(Mark.FORD), 0.5);
    }

    @Test
    void publicRoadsAreMarkedAndTracksLikedBetter() {
        // 300 m of a county road between two tracks, a gate 100 m before the end
        B b = new B().node(1, 0, 0).node(2, 1000, 0).node(3, 1300, 0).node(4, 2200, 0, "barrier", "gate").node(5, 2400, 0);
        b.way(TRACK, 1, 2).way(tags("highway", "tertiary"), 2, 3).way(TRACK, 3, 4, 5);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(2300, 0), 10);
        assertEquals(300, p.metres(Mark.PUBLIC_ROAD), 0.5);
        assertEquals("2.3 km, 14 min, 1 gate, 300 m public road", p.summary());
        // a road straight (1000 m), or a track round it (1300 m): the track
        B c = new B().node(1, 0, 0).node(2, 1000, 0).node(3, 500, 415);
        c.way(tags("highway", "secondary"), 1, 2).way(TRACK, 1, 3, 2);
        RoadPath q = new RoadPlanner(c.g).plan(at(0, 0), at(1000, 0));
        assertEquals(0, q.metres(Mark.PUBLIC_ROAD), q.summary());
        // a private road: marked private, not public
        B d = new B().node(1, 0, 0).node(2, 1000, 0);
        d.way(tags("highway", "residential", "access", "private"), 1, 2);
        RoadPath r = new RoadPlanner(d.g).plan(at(0, 0), at(1000, 0));
        assertEquals(1000, r.metres(Mark.PRIVATE), 0.5);
        assertEquals(0, r.metres(Mark.PUBLIC_ROAD));
    }

    @Test
    void aTrackOfUnknownSurfaceIsMarked() {
        B b = new B().node(1, 0, 0).node(2, 400, 0).node(3, 800, 0);
        b.way(tags("highway", "track"), 1, 2).way(tags("highway", "path", "surface", "gravel"), 2, 3);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(800, 0));
        assertEquals(400, p.metres(Mark.UNKNOWN_SURFACE), 0.5);
        assertEquals(0, p.stretches().get(0).from());
        assertEquals(1, p.stretches().get(0).to());
    }

    @Test
    void closedWaysAndMotorwaysAreLeftOut() {
        for (Map<String, String> t : List.of(tags("highway", "track", "access", "no"), tags("highway", "motorway"),
                tags("highway", "trunk", "motorroad", "yes"), tags("highway", "construction"),
                tags("highway", "path", "sac_scale", "demanding_mountain_hiking"), tags("highway", "track", "smoothness", "impassable"),
                tags("highway", "pedestrian", "area", "yes"), tags("building", "yes"))) {
            B b = new B().node(1, 0, 0).node(2, 1000, 0);
            b.way(t, 1, 2);
            assertTrue(b.g.isEmpty(), t.toString());
        }
        B b = new B().node(1, 0, 0).node(2, 1000, 0);
        b.way(tags("highway", "track", "access", "no", "foot", "yes"), 1, 2);
        assertFalse(b.g.isEmpty(), "closed to cars, open on foot: a rover may use it");
    }

    @Test
    void aWayAddedTwiceCountsOnce() {
        RoadGraph g = new RoadGraph();
        double[] a = at(0, 0), c = at(100, 0);
        g.node(1, a[0], a[1], null);
        g.node(2, c[0], c[1], null);
        g.node(1, a[0], a[1], null);
        assertTrue(g.way(7, new long[]{1, 2}, TRACK));
        assertFalse(g.way(7, new long[]{1, 2}, TRACK));
        assertEquals(2, g.nodeCount());
        assertEquals(1, g.segmentCount());
        // a point missing cuts the way there
        g.way(8, new long[]{1, 99, 2}, TRACK);
        assertEquals(1, g.segmentCount());
    }

    @Test
    void timeAtTheGivenLimit() {
        B b = new B().node(1, 0, 0).node(2, 3000, 0);
        b.way(TRACK, 1, 2);
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 0), at(3000, 0), 12);
        assertEquals(900, p.timeS(), 1);
        assertEquals("15 min", RoadPath.duration(p.timeS()));
        assertEquals("1 h 20 min", RoadPath.duration(4800));
        assertEquals("1 min", RoadPath.duration(5));
        assertEquals("850 m", RoadPath.distance(848));
        assertEquals("1.0 km", RoadPath.distance(999.6));
    }

    @Test
    void aBiggerGridFindsTheCheapest() {
        // a 30 x 30 grid of tracks 100 m apart, with a band of residential street in the middle row
        B b = new B();
        int size = 30;
        for (int i = 0; i < size; i++) for (int j = 0; j < size; j++) b.node(i * 1000L + j, i * 100, j * 100);
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                if (i + 1 < size) b.way(j == 15 ? tags("highway", "residential") : TRACK, i * 1000L + j, (i + 1) * 1000L + j);
                if (j + 1 < size) b.way(TRACK, i * 1000L + j, i * 1000L + j + 1);
            }
        }
        RoadPath p = new RoadPlanner(b.g).plan(at(0, 1500), at(2900, 1500));
        assertTrue(p.found());
        assertEquals(3100, p.lengthM(), 5, "one row over, off the street: 2900 + 2 x 100 m (east-west metres shrink a little northwards)");
        assertEquals(0, p.metres(Mark.PUBLIC_ROAD));
    }
}
