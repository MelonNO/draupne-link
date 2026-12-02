package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.route.Route;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 2, item 5: what only flies is not offered for a rover flown here - on the map's right-click no FLY HERE
 * (AUTO), no GUIDED HEIGHT, no route point's own height, no "Fly to here" (round 3: the rover's own ROUTE TO HERE among
 * its items instead); for a drone all of it as before. (The mode bar's MAN / STP only: ArduModeBarRoverTest; AUTOLAUNCH, reserves and group flying off a rover:
 * FleetOps' review B2.)
 */
class RoverAutoFliesOnlyTest {
    @TempDir
    Path dir;

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText());
        return out;
    }

    @Test
    void aRoverGetsNoHeightsNoFlyHereAndARouteToHere() {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(59.9, 10.7, 15);
        boolean[] rover = {true};
        map.setFlyHere(() -> rover[0] ? "RoverAlpha" : "MobileOscar", (lat, lon) -> fail("not pressed"));
        map.setGuided(new MapView.GuidedHost() {
            public String drone() {
                return rover[0] ? "RoverAlpha" : "MobileOscar";
            }

            public double[] point() {
                return null;
            }

            public void here(String to, double lat, double lon) {
            }

            public void changeHeight() {
            }

            public boolean flies() {
                return !rover[0];
            }

            public List<JMenuItem> moreItems(double lat, double lon) {
                return rover[0] ? List.of(new JMenuItem("ROUTE TO HERE: RoverAlpha")) : List.of();
            }
        });
        map.setRouteHost(new MapView.RouteHost() {
            public void drawn(List<de.droiddrone.pc.map.MapGraphics.LatLon> points) {
            }

            public void edited() {
            }

            public void selected(int index) {
            }

            public void flyToHere(double lat, double lon) {
            }

            public void askHeight(int index) {
            }
        });
        Route r = new Route("Track");
        r.add(59.9, 10.7); // under the click (the map's middle)
        r.add(59.901, 10.7);
        map.setRoute(r, null);
        List<String> t = texts(map.menu(200, 150));
        assertTrue(t.contains("GO HERE: RoverAlpha"), t.toString());
        assertTrue(t.contains("ROUTE TO HERE: RoverAlpha"), "round 3: the rover's own items, under GO HERE: " + t);
        assertFalse(t.contains("Route to here"), "round 3: one way to it, the rover's own: " + t);
        assertTrue(t.contains("Route point 1: delete"), t.toString());
        for (String s : t) {
            assertFalse(s.startsWith("FLY HERE") || s.startsWith("GUIDED") || s.contains("height") || s.equals("Fly to here"), s);
        }
        rover[0] = false; // a drone: as before
        t = texts(map.menu(200, 150));
        assertTrue(t.contains("FLY HERE (AUTO): MobileOscar"), t.toString());
        assertTrue(t.contains("GUIDED HEIGHT..."), t.toString());
        assertTrue(t.contains("Route point 1: its own height..."), t.toString());
        assertTrue(t.contains("Fly to here"), t.toString());
    }
}
