package de.droiddrone.pc.rover.roads;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static de.droiddrone.pc.rover.roads.RoadPlannerTest.at;
import static de.droiddrone.pc.rover.roads.RoadPlannerTest.tags;
import static org.junit.jupiter.api.Assertions.*;

/** Lines of other sources (Norway's road database, trails) joined to OpenStreetMap's ways where their ends meet. */
class RoadGraphLineTest {
    static final Map<String, String> TRACK = RoadPlannerTest.TRACK;

    /** An OpenStreetMap track 1000 m east from the origin. */
    private static RoadPlannerTest.B osmTrack() {
        RoadPlannerTest.B b = new RoadPlannerTest.B().node(1, 0, 0).node(2, 1000, 0);
        b.way(TRACK, 1, 2);
        return b;
    }

    @Test
    void anEndNearAWayIsJoinedToIt() {
        RoadGraph g = osmTrack().g;
        // a trail from 5 m north of the track's 400 m point, 600 m north
        assertEquals(RoadGraph.Taken.ADDED, g.line("tur:a", List.of(at(400, 5), at(400, 605)), tags("highway", "path", "surface", "ground")));
        assertEquals(4, g.segmentCount(), "the track split in two, the trail, the 5 m join");
        RoadPath p = new RoadPlanner(g).plan(at(0, 0), at(400, 605));
        assertTrue(p.found(), p.message());
        assertEquals(400 + 5 + 600, p.lengthM(), 1);
        // the trail's far end, 600 m from the track: not joined to anything else
        RoadPath back = new RoadPlanner(g).plan(at(1000, 0), at(400, 600));
        assertEquals(600 + 5 + 595, back.lengthM(), 1);
    }

    @Test
    void anEndTooFarIsNotJoined() {
        RoadGraph g = osmTrack().g;
        assertEquals(RoadGraph.Taken.ADDED, g.line("tur:a", List.of(at(400, 20), at(400, 620)), TRACK));
        assertEquals(2, g.segmentCount());
        assertEquals(RoadPath.Status.NO_PATH, new RoadPlanner(g).plan(at(0, 0), at(400, 620)).status());
    }

    @Test
    void anEndOnAWaysPointIsJoinedToThatPoint() {
        RoadGraph g = osmTrack().g;
        g.line("nvdb:a", List.of(at(1000.2, 0.2), at(1000, 500)), tags("highway", "track", "surface", "gravel"));
        assertEquals(3, g.segmentCount(), "no split: the track, the line, the join to the track's end");
        assertTrue(new RoadPlanner(g).plan(at(0, 0), at(1000, 500)).found());
    }

    @Test
    void theSameWayAgainIsLeftOut() {
        RoadGraph g = osmTrack().g;
        // the road database's copy of the track, drawn 3 m off it
        assertEquals(RoadGraph.Taken.SAME_AGAIN, g.line("nvdb:a", List.of(at(0, 3), at(500, 2), at(1000, 3)), TRACK));
        assertEquals(1, g.segmentCount());
        // longer than the track: more than a copy
        assertEquals(RoadGraph.Taken.ADDED, g.line("nvdb:b", List.of(at(0, 3), at(1000, 3), at(1300, 3)), TRACK));
    }

    @Test
    void linesOfOneSourceMeetAtTheirEnds() {
        RoadGraph g = new RoadGraph();
        g.line("nvdb:a", List.of(at(0, 0), at(500, 0)), TRACK);
        g.line("nvdb:b", List.of(at(500, 0), at(500, 500)), TRACK);
        RoadPath p = new RoadPlanner(g).plan(at(0, 0), at(500, 500));
        assertTrue(p.found(), p.message());
        assertEquals(1000, p.lengthM(), 1);
    }

    @Test
    void aLineOnceAndNeverSteps() {
        RoadGraph g = osmTrack().g;
        assertEquals(RoadGraph.Taken.ADDED, g.line("tur:a", List.of(at(0, 100), at(500, 100)), TRACK));
        assertEquals(RoadGraph.Taken.NOT_USED, g.line("tur:a", List.of(at(0, 300), at(500, 300)), TRACK));
        assertEquals(RoadGraph.Taken.NOT_USED, g.line("nvdb:s", List.of(at(0, 200), at(500, 200)), tags("highway", "steps")));
        assertEquals(RoadGraph.Taken.NOT_USED, g.line("nvdb:x", List.of(at(0, 200)), TRACK));
    }

    @Test
    void bothEndsOnOneWay() {
        // a loop off the track: both ends join the same segment, in two places
        RoadGraph g = osmTrack().g;
        g.line("tur:loop", List.of(at(200, 4), at(200, 300), at(800, 300), at(800, 4)), TRACK);
        assertEquals(1 + 2 + 3 + 2, g.segmentCount(), "track in three, the loop's three, two joins");
        RoadPath p = new RoadPlanner(g).plan(at(500, 300), at(1000, 0));
        assertTrue(p.found(), p.message());
        assertEquals(300 + 296 + 4 + 200, p.lengthM(), 2);
    }
}
