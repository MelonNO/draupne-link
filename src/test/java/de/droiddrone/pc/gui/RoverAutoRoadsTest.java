package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.rover.auto.RoadRoute;
import de.droiddrone.pc.rover.auto.RoverRoute;
import de.droiddrone.pc.rover.roads.Mark;
import de.droiddrone.pc.rover.roads.RoadPath;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * GO HERE BY ROADS (rover round 2): builder J's box finds and shows the path; its APPROVE only hands it over - here it
 * becomes the rover's route (thinned, forwards, at the self-driving limit) in the rover's own route box with J's marks as
 * the pilot's notes; nothing is sent before that box's START. A made-up path; boxes made, never shown.
 */
class RoverAutoRoadsTest {
    static final double LAT = 59.9, LON = 10.7, M = 1 / 111_320.0, MLON = 1 / (111_320.0 * Math.cos(Math.toRadians(LAT)));

    /** 400 m: 200 m north (20 points, a public road on its second half), a gate, then 200 m east (a ford at its end). */
    static RoadPath path() {
        List<double[]> pts = new ArrayList<>();
        for (int i = 0; i <= 20; i++) pts.add(new double[]{LAT + i * 10 * M, LON});
        for (int i = 1; i <= 20; i++) pts.add(new double[]{LAT + 200 * M, LON + i * 10 * MLON});
        List<RoadPath.Stretch> marks = List.of(
                new RoadPath.Stretch(Mark.PUBLIC_ROAD, 10, 20, 100, 200, ""),
                new RoadPath.Stretch(Mark.GATE, 20, 20, 200, 200, "gate"),
                new RoadPath.Stretch(Mark.FORD, 40, 40, 400, 400, "ford"),
                new RoadPath.Stretch(Mark.OFF_WAY, 0, 1, 0, 10, ""));
        return new RoadPath(RoadPath.Status.FOUND, "", pts, 400, 240, marks);
    }

    @Test
    void aRoadPathAsTheRoversRoute() {
        RoverRoute r = RoadRoute.of(path());
        assertEquals(3, r.size(), "thinned: start, the corner, the end - " + r.points());
        assertFalse(r.backwards());
        assertTrue(Double.isNaN(r.speedKmh()), "at the self-driving limit (the box caps it)");
        assertEquals(List.of("1 gate, 1 ford on the way: look at them on the map before START.",
                "100 m public road: your risk assessment.", "10 m off any way (a straight line)."), RoadRoute.notes(path()));
        RoadPath none = new RoadPath(RoadPath.Status.NO_PATH, "No path", List.of(), 0, 0, List.of());
        assertEquals(0, RoadRoute.of(none).size());
        assertTrue(RoadRoute.notes(none).isEmpty());
    }

    @Test
    void approvedInJsBoxThenTheRoversOwnBoxThenStart() throws Exception {
        RoverAutoRoutesTest.Port port = new RoverAutoRoutesTest.Port();
        RoverAutoStrip[] strip = {null};
        List<double[][]> asked = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            strip[0] = new RoverAutoStrip(null, port);
            strip[0].showBoxes = false;
            strip[0].roads().boxes = (approve, cancel) -> new RoverRoadsBox((f, t) -> {
                asked.add(new double[][]{f, t});
                return path();
            }, (f, t) -> null, Runnable::run, approve, cancel);
            strip[0].goHere("RoverAlpha", LAT + 200 * M, LON + 200 * MLON);
            for (Component c : RoverAutoGoHereTestAccess.all(strip[0].box())) {
                if (c instanceof JButton b && b.getText().equals("BY ROADS")) b.doClick();
            }
        });
        SwingUtilities.invokeAndWait(() -> { }); // J's answer comes by invokeLater
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(1, asked.size());
            assertArrayEquals(new double[]{59.9, 10.7}, asked.get(0)[0], 1e-9, "from the rover");
            RoverRoadsBox j = strip[0].roads().box();
            assertNotNull(j);
            assertTrue(j.approve.isEnabled(), "J's box shows the path");
            assertTrue(port.sent.isEmpty() && port.uploads.isEmpty(), "nothing sent yet");
            j.approve.doClick(); // J's APPROVE: only hands the path over
            assertNull(strip[0].roads().box(), "J's box closed");
            RoverAutoBox mine = strip[0].box();
            assertNotNull(mine, "the rover's own route box");
            List<String> t = mine.texts();
            assertTrue(t.contains("3 points, FORWARDS."), t.toString());
            assertTrue(strip[0].routes().notes().contains("1 gate, 1 ford on the way: look at them on the map before START."));
            assertTrue(port.sent.isEmpty() && port.uploads.isEmpty(), "nothing sent before START");
            mine.clickGo();
        });
        assertEquals(1, port.uploads.size(), "START: the route to the rover");
        assertEquals(FcCommand.MISSION_START, FcCommand.read(port.sent.get(0), port.sent.get(0).length).kind);
    }
}
