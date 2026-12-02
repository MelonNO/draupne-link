package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.roads.Mark;
import de.droiddrone.pc.rover.roads.OsmRoads;
import de.droiddrone.pc.rover.roads.RoadGraph;
import de.droiddrone.pc.rover.roads.RoadPath;
import de.droiddrone.pc.rover.roads.RoadPlanner;
import de.droiddrone.pc.rover.roads.Roads;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The roads box and its map layer, without a window: a path is asked for, shown with its short list and drawn; APPROVE
 * hands it to the self-driving part's hook and nothing else; CANCEL drops it; FETCH ROADS when none are kept.
 */
class RoverRoadsBoxTest {
    static final double LAT0 = 60.0, LON0 = 10.0;

    static double[] at(double x, double y) {
        double m = 111_195.08;
        return new double[]{LAT0 + y / m, LON0 + x / (m * Math.cos(Math.toRadians(LAT0)))};
    }

    /** A track east with a gate at 500 m and 300 m of county road after it. */
    static RoadGraph graph() {
        RoadGraph g = new RoadGraph();
        double[][] p = {at(0, 0), at(500, 0), at(1000, 0), at(1300, 0)};
        for (int i = 0; i < p.length; i++) g.node(i + 1, p[i][0], p[i][1], i == 1 ? Map.of("barrier", "gate") : null);
        g.way(10, new long[]{1, 2, 3}, Map.of("highway", "track", "tracktype", "grade2"));
        g.way(11, new long[]{3, 4}, Map.of("highway", "tertiary"));
        return g;
    }

    static void onSwing(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    /** Flushes what the box handed back to the Swing thread. */
    static void settle() throws Exception {
        SwingUtilities.invokeAndWait(() -> { });
        SwingUtilities.invokeAndWait(() -> { });
    }

    @Test
    void approveHandsThePathOverAndNothingElse() throws Exception {
        RoadPlanner planner = new RoadPlanner(graph());
        List<RoadPath> approved = new ArrayList<>();
        AtomicInteger cancels = new AtomicInteger();
        RoverRoadsBox[] box = new RoverRoadsBox[1];
        onSwing(() -> box[0] = new RoverRoadsBox((f, t) -> planner.plan(f, t, 10), (f, t) -> fail("not fetched"), Runnable::run, approved::add, cancels::incrementAndGet));
        onSwing(() -> {
            assertFalse(box[0].approve.isEnabled(), "nothing to approve yet");
            assertEquals(RoverRoadsBox.ATTRIBUTION, box[0].attribution.getText());
        });
        onSwing(() -> box[0].ask(at(0, 0), at(1300, 0)));
        settle();
        onSwing(() -> {
            assertEquals("1.3 km, 8 min, 1 gate, 300 m public road", box[0].summary.getText());
            assertTrue(box[0].approve.isEnabled());
            assertFalse(box[0].fetch.isVisible());
            assertEquals(0, approved.size(), "nothing goes before APPROVE");
            box[0].approve.doClick(0);
        });
        assertEquals(1, approved.size());
        RoadPath p = approved.get(0);
        assertTrue(p.found());
        assertArrayEquals(at(0, 0), p.points().get(0), 1e-7);
        assertArrayEquals(at(1300, 0), p.points().get(p.points().size() - 1), 1e-7);
        assertEquals(1, p.count(Mark.GATE));
        onSwing(() -> {
            assertNull(box[0].path(), "handed over: off the map");
            assertFalse(box[0].approve.isEnabled());
            box[0].approve.doClick(0);
        });
        assertEquals(1, approved.size(), "once");
        assertEquals(0, cancels.get());
    }

    @Test
    void cancelDropsIt() throws Exception {
        RoadPlanner planner = new RoadPlanner(graph());
        List<RoadPath> approved = new ArrayList<>();
        AtomicInteger cancels = new AtomicInteger();
        RoverRoadsBox[] box = new RoverRoadsBox[1];
        onSwing(() -> box[0] = new RoverRoadsBox(planner::plan, (f, t) -> null, Runnable::run, approved::add, cancels::incrementAndGet));
        onSwing(() -> box[0].ask(at(0, 0), at(1000, 0)));
        settle();
        onSwing(() -> {
            assertNotNull(box[0].path());
            box[0].cancel.doClick(0);
            assertNull(box[0].path());
            assertFalse(box[0].approve.isEnabled());
        });
        assertEquals(1, cancels.get());
        assertEquals(0, approved.size());
    }

    @Test
    void noPathCannotBeApproved() throws Exception {
        RoadPlanner planner = new RoadPlanner(graph());
        RoverRoadsBox[] box = new RoverRoadsBox[1];
        onSwing(() -> box[0] = new RoverRoadsBox(planner::plan, (f, t) -> null, Runnable::run, p -> fail("approved"), () -> { }));
        onSwing(() -> box[0].ask(at(0, 0), at(500, 900)));
        settle();
        onSwing(() -> {
            assertEquals("No path", box[0].summary.getText());
            assertEquals("No road or trail within 150 m of the end point.", box[0].note.getText());
            assertFalse(box[0].approve.isEnabled());
            assertFalse(box[0].fetch.isVisible(), "roads are kept here: fetching changes nothing");
        });
    }

    @Test
    void fetchRoadsWhenNoneAreKept() throws Exception {
        RoadPlanner planner = new RoadPlanner(graph());
        AtomicInteger fetches = new AtomicInteger();
        boolean[] kept = {false};
        BiFunction<double[], double[], RoadPath> plan = (f, t) -> kept[0] ? planner.plan(f, t) : noRoads();
        BiFunction<double[], double[], OsmRoads.Report> fetch = (f, t) -> {
            fetches.incrementAndGet();
            kept[0] = true;
            return new OsmRoads.Report(1, 1, 0, null);
        };
        RoverRoadsBox[] box = new RoverRoadsBox[1];
        onSwing(() -> box[0] = new RoverRoadsBox(plan, fetch, Runnable::run, p -> { }, () -> { }));
        onSwing(() -> box[0].ask(at(0, 0), at(1000, 0)));
        settle();
        onSwing(() -> {
            assertEquals(Roads.FETCH_FIRST, box[0].note.getText());
            assertTrue(box[0].fetch.isVisible() && box[0].fetch.isEnabled());
            assertEquals(0, fetches.get(), "only on the pilot's request");
            box[0].fetch.doClick(0);
        });
        settle();
        onSwing(() -> {
            assertEquals(1, fetches.get());
            assertTrue(box[0].approve.isEnabled(), box[0].summary.getText());
            assertTrue(box[0].summary.getText().startsWith("1.0 km"), box[0].summary.getText());
        });
        // held: the plain message, no path
        RoverRoadsBox[] held = new RoverRoadsBox[1];
        onSwing(() -> held[0] = new RoverRoadsBox((f, t) -> noRoads(), (f, t) -> new OsmRoads.Report(1, 0, 0, OsmRoads.HELD), Runnable::run, p -> { }, () -> { }));
        onSwing(() -> held[0].ask(at(0, 0), at(1000, 0)));
        settle();
        onSwing(() -> held[0].fetch.doClick(0));
        settle();
        onSwing(() -> {
            assertEquals(OsmRoads.HELD, held[0].note.getText());
            assertFalse(held[0].approve.isEnabled());
        });
    }

    private static RoadPath noRoads() {
        // what Roads says for an area never fetched
        try {
            java.nio.file.Path empty = java.nio.file.Files.createTempDirectory("roads-none");
            return new Roads(new OsmRoads(empty, "test", java.net.URI.create("http://127.0.0.1:9/"), () -> false, java.time.Duration.ofSeconds(1), 0))
                    .plan(at(0, 0), at(1000, 0));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aLateAnswerToAnEarlierClickIsDropped() throws Exception {
        RoadPlanner planner = new RoadPlanner(graph());
        List<Runnable> queued = new ArrayList<>();
        RoverRoadsBox[] box = new RoverRoadsBox[1];
        onSwing(() -> box[0] = new RoverRoadsBox(planner::plan, (f, t) -> null, queued::add, p -> { }, () -> { }));
        onSwing(() -> {
            box[0].ask(at(0, 0), at(1300, 0));
            box[0].ask(at(0, 0), at(500, 0));
        });
        queued.get(1).run();
        settle();
        queued.get(0).run(); // the first click's answer comes last
        settle();
        onSwing(() -> assertEquals(500, box[0].path().lengthM(), 1));
    }

    @Test
    void drawnOnTheMapOverTheOverlayBefore() throws Exception {
        RoadPlanner planner = new RoadPlanner(graph());
        RoverRoadsBox[] box = new RoverRoadsBox[1];
        onSwing(() -> box[0] = new RoverRoadsBox(planner::plan, (f, t) -> null, Runnable::run, p -> { }, () -> { }));
        onSwing(() -> box[0].ask(at(0, 0), at(1300, 0)));
        settle();
        double[] mid = at(650, 0);
        MapProjection proj = MapProjection.of(mid[0], mid[1], 14, 19, 400, 200); // about 4.8 m a pixel
        BufferedImage img = new BufferedImage(400, 200, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        box[0].over(g, proj);
        g.dispose();
        // the track's middle (250 m) green, the county road (1150 m) orange, the gate's sign red
        assertColour(img, proj, at(250, 0), RoverRoadsLayer.PATH);
        assertColour(img, proj, at(1150, 0), RoverRoadsLayer.PUBLIC);
        Point2D gate = proj.toScreen(at(500, 0)[0], at(500, 0)[1]);
        Color sign = new Color(img.getRGB((int) Math.round(gate.getX()), (int) Math.round(gate.getY()) - 6), true);
        assertEquals(RoverRoadsLayer.POINT, sign, "the sign's red above its letter");
        // cleared: nothing drawn
        onSwing(() -> box[0].clear());
        BufferedImage none = new BufferedImage(400, 200, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = none.createGraphics();
        box[0].over(g2, proj);
        g2.dispose();
        Point2D p = proj.toScreen(at(250, 0)[0], at(250, 0)[1]);
        assertEquals(0, none.getRGB((int) p.getX(), (int) p.getY()) >>> 24, "transparent: nothing drawn");
    }

    private static void assertColour(BufferedImage img, MapProjection proj, double[] ll, Color want) {
        Point2D p = proj.toScreen(ll[0], ll[1]);
        Color got = new Color(img.getRGB((int) Math.round(p.getX()), (int) Math.round(p.getY())), true);
        assertTrue(Math.abs(got.getRed() - want.getRed()) < 40 && Math.abs(got.getGreen() - want.getGreen()) < 40
                && Math.abs(got.getBlue() - want.getBlue()) < 40, "at " + p + ": " + got + ", wanted " + want);
    }
}
