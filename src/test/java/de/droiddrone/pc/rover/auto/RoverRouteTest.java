package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A rover's route (rover round 2): points on the ground, no heights, one speed capped at the self-driving limit,
 * forwards or backwards (DO_SET_REVERSE); sent to the rover (its Pi uploads and reads it back), then START (AUTO) only
 * if nothing stopped it meanwhile; "continue without link" only once AUTO shows; PAUSE = HOLD, CONTINUE pressed only;
 * HOLD at the last point. The rover made up.
 */
class RoverRouteTest {
    private static final List<RoverRoute.Point> PTS = List.of(new RoverRoute.Point(59.901, 10.7),
            new RoverRoute.Point(59.901, 10.702), new RoverRoute.Point(59.902, 10.702));
    private final FakeAutoPort rover = new FakeAutoPort();
    private long now = 5_000;
    private final RoverAuto auto = new RoverAuto(rover, () -> now);

    @Test
    void theMissionHasNoHeightsTheSpeedCappedAndForwardsOrBackwards() {
        RoverRoute r = new RoverRoute("Track", PTS, 9, false);
        List<MissionItem> m = r.mission(59.9, 10.7, 6);
        assertEquals(5, m.size(), "home, speed, three points");
        assertEquals(MissionItem.NAV_WAYPOINT, m.get(0).command);
        assertEquals(MissionItem.DO_CHANGE_SPEED, m.get(1).command);
        assertEquals(6 / 3.6, m.get(1).param2, 1e-6, "capped at the self-driving limit");
        assertEquals(1f, m.get(1).param1, "ground speed");
        for (int i = 2; i < 5; i++) {
            assertEquals(MissionItem.NAV_WAYPOINT, m.get(i).command);
            assertEquals(0f, m.get(i).z, "no height");
            assertEquals(i, m.get(i).seq);
        }
        assertEquals(599_020_000, m.get(4).x);
        List<MissionItem> b = r.withBackwards(true).mission(59.9, 10.7, 6);
        assertEquals(7, b.size());
        assertEquals(RoverRoute.DO_SET_REVERSE, b.get(2).command);
        assertEquals(1f, b.get(2).param1, "reverse on before the points");
        assertEquals(RoverRoute.DO_SET_REVERSE, b.get(6).command);
        assertEquals(0f, b.get(6).param1, "and off at the end");
        assertEquals(3, r.withSpeed(3).mission(59.9, 10.7, 6).get(1).param2 * 3.6, 1e-4, "slower than the limit: as asked");
        assertEquals(RoverRoute.MIN_KMH, RoverRoute.capped(0.2, 6), 1e-9);
        assertEquals(6, RoverRoute.capped(Double.NaN, 6), 1e-9);
    }

    @Test
    void reversedOrderLengthAndProblems() {
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertEquals(PTS.get(2), r.reversedOrder().points().get(0));
        assertEquals(PTS.get(0), r.reversedOrder().points().get(2));
        double legs = r.lengthM(Double.NaN, Double.NaN);
        assertTrue(legs > 200 && legs < 240, "about 111 + 111 m: " + legs);
        assertTrue(r.lengthM(59.9, 10.7) > legs + 100, "from the rover too");
        assertEquals("No points: draw the route on the map", new RoverRoute("x", List.of(), 5, false).problem());
        assertNull(r.problem());
        assertEquals(2, new RoverRoute("x", List.of(new RoverRoute.Point(91, 0), PTS.get(0), PTS.get(1)), 5, false).size(), "off the globe: dropped");
    }

    @Test
    void thePlanShowsLengthSpeedAndWay() {
        RoverAuto.Plan p = auto.planRoute(new RoverRoute("Track", PTS, 9, true));
        assertNull(p.refusal());
        assertEquals(RoverAuto.Kind.ROUTE, p.kind());
        assertEquals(6.0, p.speedKmh(), 1e-9, "held to the limit");
        assertEquals("3 points, BACKWARDS (in reverse).", p.lines().get(0));
        assertEquals("Speed held to the self-driving limit.", p.lines().get(1));
        assertEquals(59.901, p.lat(), 1e-9, "its first point");
        assertEquals("No points: draw the route on the map", auto.planRoute(new RoverRoute("x", List.of(), 5, false)).refusal());
        rover.state.flags &= ~RoverWire.FLAG_FC_LINK; // round 6: the lock is gone - the next refusal in line
        assertEquals("The Pi has no link to the Pixhawk", auto.planRoute(new RoverRoute("Track", PTS, 5, false)).refusal());
        assertTrue(rover.uploads.isEmpty());
    }

    @Test
    void startSendsTheRouteThenStartAndTheTickOnlyOnceItRuns() {
        rover.slowUpload = true;
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertNull(auto.startRoute(auto.planRoute(r), r, true));
        assertEquals(1, rover.uploads.size());
        assertEquals(5 / 3.6, rover.uploads.get(0).get(1).param2, 1e-6);
        assertEquals("ROUTE: SENDING", auto.status());
        assertTrue(rover.sent.isEmpty(), "no START before the route is on the rover");
        for (int i = 0; i < 50; i++) tick(200); // a slow upload: waited for (its sender gives up by itself)
        assertTrue(auto.busy());
        rover.uploadEnds(null);
        assertEquals(1, rover.sent.size());
        assertEquals(FcCommand.MISSION_START, rover.commands().get(0).kind);
        assertTrue(rover.sets.isEmpty(), "the tick goes only once the route runs");
        tick(200);
        assertTrue(rover.sets.isEmpty());
        rover.mode = RoverRules.MODE_AUTO;
        tick(200);
        assertEquals("ROUTE: DRIVING", auto.status());
        assertEquals(1, rover.sets.size());
        assertArrayEquals(new int[]{RoverDriveWire.SET_CONTINUE_WITHOUT_LINK, 1}, rover.sets.get(0));
        for (int i = 0; i < 10; i++) tick(200);
        assertEquals(1, rover.sets.size(), "once");
        // the last point reached, standing: HOLD
        rover.fix = new AutoPort.Fix(59.902, 10.702, true, 0.1, 0, 0);
        tick(200);
        assertEquals("ARRIVED", auto.status());
        assertEquals(RoverRules.MODE_HOLD, rover.commands().get(1).mode);
    }

    @Test
    void notTickedNothingSent() {
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertNull(auto.startRoute(auto.planRoute(r), r, false));
        rover.mode = RoverRules.MODE_AUTO;
        for (int i = 0; i < 5; i++) tick(200);
        assertTrue(rover.sets.isEmpty());
    }

    @Test
    void stopWhileItGoesUpStartsNothing() {
        rover.slowUpload = true;
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertNull(auto.startRoute(auto.planRoute(r), r, true));
        auto.stop("screen");
        rover.uploadEnds(null);
        assertTrue(rover.sent.isEmpty(), "on the rover, never started");
        assertEquals("CANCELLED", auto.status());
        assertNull(auto.paused(), "not started: nothing to go on with");
    }

    @Test
    void anUploadThatFailedIsSaid() {
        rover.uploadAnswer = "Route upload failed: the rover is LOCKED";
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertNull(auto.startRoute(auto.planRoute(r), r, false));
        assertEquals("NOT ON THE ROVER: Route upload failed: the rover is LOCKED", auto.status());
        assertTrue(rover.sent.isEmpty());
        assertFalse(auto.busy());
    }

    @Test
    void pauseIsHoldAndContinueOnlyWhenPressed() {
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertNull(auto.startRoute(auto.planRoute(r), r, true));
        rover.mode = RoverRules.MODE_AUTO;
        tick(200);
        auto.pause("screen");
        assertEquals(1, rover.stops, "PAUSE is the rover's HOLD");
        assertEquals("PAUSED", auto.status());
        RoverAuto.Plan paused = auto.paused();
        assertNotNull(paused);
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.sent.size(), "nothing goes on by itself");
        assertNull(auto.continueRoute(paused));
        assertEquals(FcCommand.CONTINUE, rover.commands().get(1).kind);
        assertNull(auto.paused());
        rover.mode = RoverRules.MODE_AUTO;
        tick(200);
        assertEquals(2, rover.sets.size(), "its tick again, for the same route going on");
        assertEquals("No route to go on with", auto.continueRoute(paused), "once");
    }

    @Test
    void aRouteEndedByTheLinkLossHoldIsOfferedToContinue() {
        RoverRoute r = new RoverRoute("Track", PTS, 5, false);
        assertNull(auto.startRoute(auto.planRoute(r), r, false));
        rover.mode = RoverRules.MODE_AUTO;
        tick(200);
        rover.mode = RoverRules.MODE_HOLD;
        tick(200);
        assertEquals("ENDED: now HOLD", auto.status());
        assertNotNull(auto.paused());
        assertEquals(1, rover.sent.size());
    }

    private void tick(long ms) {
        now += ms;
        rover.again();
        auto.tick();
    }
}
