package de.droiddrone.pc.route;

import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.map.Mercator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (F-175): a route planned while the drone flies was planned as if the drone were at the route's height
 * already. The mission leaves the start out, so ArduPilot flies a straight line from where the drone really is to the
 * first waypoint - a drone hovering at 25 m, with a hill right after the start under a line planned from 135 m up,
 * came within a few metres of it. Now the way out is planned from the drone's own height: it climbs along the first
 * leg as fast as it may, under the set height only by what it hasn't climbed yet, and climbs in place first where the
 * ground needs it. Checked on the path ArduPilot flies: straight lines from the drone's real place through the
 * mission's items, every metre.
 */
class RouteFromTheAirTest {
    /** 20 m/s cruise, 5 up, 2.5 down: a climb grade of 0.25. */
    private static final RoutePlanner.Limits LIM = new RoutePlanner.Limits(20, 5, 2.5);
    private static final double UP = 0.25;

    /** A valley at 100 m, a hill 80 m high 150 m east of the start, and a plateau at 300 m from 600 m east on. */
    static Ground hillThenPlateau() {
        return new Ground((e, n) -> 100 + 80 * Math.exp(-Math.pow((e - 150) / 40, 2))
                + (e < 450 ? 0 : e > 600 ? 200 : 200 * (e - 450) / 150));
    }

    /**
     * The path ArduPilot flies from (start, startAmsl) through the mission's items up to its hold, straight between
     * them: each metre's {horizontal distance flown, clearance over the ground}.
     */
    static double[][] flown(MissionBuilder.Mission m, double[] start, double startAmsl, TerrainSource t) {
        java.util.List<double[]> pts = new java.util.ArrayList<>();
        pts.add(new double[]{start[0], start[1], startAmsl});
        for (int i = 1; i <= m.holdSeq(); i++) {
            MissionItem it = m.items().get(i);
            pts.add(new double[]{it.x / 1e7, it.y / 1e7, it.z});
        }
        java.util.List<double[]> out = new java.util.ArrayList<>();
        double along = 0;
        for (int k = 1; k < pts.size(); k++) {
            double[] a = pts.get(k - 1), b = pts.get(k);
            double leg = Mercator.distanceM(a[0], a[1], b[0], b[1]);
            int steps = Math.max(1, (int) Math.ceil(leg));
            for (int j = 0; j <= steps; j++) {
                double f = (double) j / steps;
                double lat = a[0] + (b[0] - a[0]) * f, lon = a[1] + (b[1] - a[1]) * f, z = a[2] + (b[2] - a[2]) * f;
                out.add(new double[]{along + leg * f, z - t.heightM(lat, lon)});
            }
            along += leg;
        }
        return out.toArray(new double[0][]);
    }

    private static double lowest(double[][] path) {
        double low = Double.POSITIVE_INFINITY;
        for (double[] p : path) low = Math.min(low, p[1]);
        return low;
    }

    /** The rule: never lower over the ground than the set height, but for what it can't have climbed yet from where it was. */
    private static void checkClimbOut(double[][] path, double startOver, double setHeight) {
        for (double[] p : path) {
            double need = Math.min(setHeight, startOver + UP * p[0]);
            assertTrue(p[1] >= need - 0.05, String.format(java.util.Locale.ROOT, "%.2f m over the ground %.0f m along (needs %.1f)", p[1], p[0], need));
        }
    }

    @Test
    void aDroneHoveringLowBeforeAHillClimbsFirstInsteadOfSkimmingIt() throws Exception {
        Ground g = hillThenPlateau();
        double[] start = Ground.at(0, 0);
        double startAmsl = 125; // hovering 25 m over the valley
        Route r = Ground.route(new double[]{1000, 0});

        // as before: planned as if at the route's height - the mission's first leg from where it really is skims the hill
        RoutePlanner.Plan old = RoutePlanner.plan(r, start, false, g, LIM);
        double oldLow = lowest(flown(MissionBuilder.build(old, start[0], start[1], 100), start, startAmsl, g));
        assertTrue(oldLow < 10, "the finding: the old plan flown from 25 m comes within " + oldLow + " m of the ground");

        RoutePlanner.Plan p = RoutePlanner.plan(r, start, false, startAmsl, g, LIM);
        assertEquals(startAmsl, p.startAmslM());
        assertTrue(p.climbFirst(), "the hill needs more than it climbs along the leg: up in place first");
        MissionBuilder.Mission m = MissionBuilder.build(p, start[0], start[1], 100);
        MissionItem first = m.items().get(1);
        assertEquals(MissionItem.NAV_WAYPOINT, first.command);
        assertEquals(Math.round(start[0] * 1e7), first.x, "the first item is where it is");
        assertEquals(Math.round(start[1] * 1e7), first.y);
        assertTrue(first.z > startAmsl + RoutePlanner.CLIMB_FIRST_MIN_M, "and higher: " + first.z);
        double[][] path = flown(m, start, startAmsl, g);
        checkClimbOut(path, 25, 60);
        // over the hill (150 m along) the full set height: it had the room to climb there first
        for (double[] q : path) if (q[0] > 100 && q[0] < 200) assertTrue(q[1] >= 60 - 0.05, "over the hill: " + q[1] + " m at " + q[0]);
    }

    @Test
    void overFlatGroundItClimbsAlongTheLegAndNotInPlace() throws Exception {
        Ground g = Ground.flat(100);
        double[] start = Ground.at(0, 0), there = Ground.at(800, 0);
        RoutePlanner.Plan p = RoutePlanner.plan(Route.flyToHere(there[0], there[1]), start, false, 125, g, LIM);
        assertFalse(p.climbFirst(), "nothing in the way: no climb in place");
        MissionBuilder.Mission m = MissionBuilder.build(p, start[0], start[1], 100);
        assertNotEquals(Math.round(start[0] * 1e7) + "," + Math.round(start[1] * 1e7), m.items().get(1).x + "," + m.items().get(1).y,
                "no item at the start");
        double[][] path = flown(m, start, 125, g);
        checkClimbOut(path, 25, 60);
        assertTrue(lowest(path) >= 25 - 0.05, "never lower over the ground than it started");
        for (double[] q : path) if (q[0] >= 150) assertTrue(q[1] >= 60 - 0.05, "at the set height once climbed: " + q[1] + " m at " + q[0]);
    }

    @Test
    void aDroneAsHighAsTheWayNeedsOrHigherIsPlannedAsBefore() throws Exception {
        Ground g = hillThenPlateau();
        double[] start = Ground.at(0, 0);
        Route r = Ground.route(new double[]{1000, 0});
        RoutePlanner.Plan before = RoutePlanner.plan(r, start, false, g, LIM);
        double needed = before.out().waypoints().get(0).altAmslM();
        for (double at : new double[]{needed, needed + 40}) {
            RoutePlanner.Plan p = RoutePlanner.plan(r, start, false, at, g, LIM);
            assertFalse(p.climbFirst());
            assertEquals(before.out().waypoints(), p.out().waypoints(), "the same way out from " + at + " m");
            assertEquals(MissionBuilder.build(before, start[0], start[1], 100).items().size(),
                    MissionBuilder.build(p, start[0], start[1], 100).items().size());
            assertTrue(lowest(flown(MissionBuilder.build(p, start[0], start[1], 100), start, at, g)) >= 60 - 0.05);
        }
    }

    @Test
    void aTakeOffStartsOnTheGroundWhateverHeightIsGiven() throws Exception {
        Ground g = Ground.flat(100);
        double[] start = Ground.at(0, 0);
        Route r = Ground.route(new double[]{500, 0});
        RoutePlanner.Plan p = RoutePlanner.plan(r, start, true, 125, g, LIM);
        assertTrue(Double.isNaN(p.startAmslM()));
        assertFalse(p.climbFirst());
        assertEquals(RoutePlanner.plan(r, start, true, g, LIM).out().waypoints(), p.out().waypoints());
        assertEquals(MissionItem.NAV_TAKEOFF, MissionBuilder.build(p, start[0], start[1], 100).items().get(1).command);
    }

    @Test
    void theClimbInPlaceCountsInTheFlightTime() throws Exception {
        Ground g = hillThenPlateau();
        double[] start = Ground.at(0, 0);
        RoutePlanner.Plan p = RoutePlanner.plan(Ground.route(new double[]{1000, 0}), start, false, 125, g, LIM);
        assertTrue(p.climbFirst());
        RouteProfile prof = RouteProfile.of(p, RouteProfile.Battery.DEFAULT, null);
        double climb = (p.out().waypoints().get(0).altAmslM() - 125) / LIM.climbMs();
        assertEquals(RouteProfile.time(p.out(), LIM) + climb, prof.outS(), 1e-6);
        List<RoutePlanner.Waypoint> w = p.out().waypoints();
        assertEquals(-1, w.get(0).routePoint(), "the start is the line's first waypoint");
    }
}
