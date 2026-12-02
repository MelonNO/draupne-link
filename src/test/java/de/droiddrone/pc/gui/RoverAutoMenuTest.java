package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3: the self-driving strip under the video is gone; its functions are on the map's right-click, under GO
 * HERE - ROUTE TO HERE, HOME (where armed, my point, the way it came), SET HOME POINT HERE, DRIVES, CONTINUE ROUTE -
 * each start through its approval box as before (nothing sent by a menu item itself). A drone's right-click is as
 * before. The rover made up; boxes made, never shown.
 */
class RoverAutoMenuTest {
    @TempDir
    Path dir;

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText());
        return out;
    }

    private static JMenuItem find(List<JMenuItem> items, String start) {
        for (JMenuItem i : items) if (i.getText().startsWith(start)) return i;
        fail("no item " + start + " in " + items.stream().map(JMenuItem::getText).toList());
        return null;
    }

    @Test
    void theRoversItemsOnTheMapAndEachOpensItsBox() throws Exception {
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        RoverAutoUi[] u = {null};
        MapView[] map = {null};
        SwingUtilities.invokeAndWait(() -> {
            u[0] = new RoverAutoUi(null, port);
            u[0].showBoxes = false;
            map[0] = new MapView(new TileCache(dir, "test", false));
            map[0].setSize(400, 300);
            map[0].centreOn(59.9, 10.7, 15);
            RoverAutoUi ui = u[0];
            map[0].setGuided(new MapView.GuidedHost() { // as the window's: its rover lines
                public String drone() {
                    return ui.goHereWhyNot() != null ? null : "RoverAlpha";
                }

                public String whyNot() {
                    return ui.goHereWhyNot();
                }

                public double[] point() {
                    return ui.mapPoint();
                }

                public void here(String to, double lat, double lon) {
                    ui.goHere(to, lat, lon);
                }

                public void changeHeight() {
                }

                public boolean flies() {
                    return !ui.ground();
                }

                public List<JMenuItem> moreItems(double lat, double lon) {
                    return ui.menuItems(lat, lon);
                }
            });
        });
        RoverAutoUi ui = u[0];
        SwingUtilities.invokeAndWait(() -> {
            List<String> t = texts(map[0].menu(200, 150));
            // round 5 (the pilot): no ROUTE TO HERE; the ways home and the home point under "Home options"
            assertEquals(List.of("GO HERE: RoverAlpha", "Home options", "DRIVES..."), t.subList(0, 3), t.toString());
            assertFalse(t.stream().anyMatch(x -> x.startsWith("ROUTE TO HERE") || x.startsWith("HOME -")), t.toString());
            javax.swing.JMenu home = (javax.swing.JMenu) find(ui.menuItems(59.9005, 10.7), "Home options");
            List<JMenuItem> sub = java.util.Arrays.stream(home.getMenuComponents()).map(c -> (JMenuItem) c).toList();
            assertEquals(List.of("Home routes...", "Set home point here"), sub.stream().map(JMenuItem::getText).toList());
            sub.get(1).doClick();
            assertArrayEquals(new double[]{59.9005, 10.7}, ui.auto().homePoint(), 1e-9);
            sub.get(0).doClick(); // HOME ROUTES: the three ways, the speed, the diffs
            assertTrue(ui.box().texts().contains("RoverAlpha"), ui.box().texts().toString());
            ui.setHomeWay(RoverAutoUi.HomeWay.TRACK);
            ui.box().refresh();
            ui.box().clickGo();
            ui.tick(); // the diffs as they are: the start at once
            find(ui.menuItems(59.9, 10.7), "DRIVES").doClick();
            assertNotNull(ui.drivesBox());
            ui.drivesBox().dispose();
        });
        assertEquals(1, port.sent.size(), "only the box's GO sent: SMART_RTL");
        assertEquals(RoverRules.MODE_SMART_RTL, FcCommand.read(port.sent.get(0), port.sent.get(0).length).mode);
        assertTrue(port.places.isEmpty());
    }

    /**
     * Round 4 (the pilot: no STOP / GO for the driver): while the rover drives itself the map's right-click has the one
     * fast cancel - STOP, first in the list - which puts it in HOLD (the Pi then hands it back to the driver); none while
     * it does not.
     */
    @Test
    void theMapsStopCancelsASelfDrivingActionOnly() throws Exception {
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        SwingUtilities.invokeAndWait(() -> {
            RoverAutoUi ui = new RoverAutoUi(null, port);
            ui.showBoxes = false;
            assertTrue(ui.menuItems(59.9, 10.7).stream().noneMatch(i -> i.getText().startsWith("STOP")), "nothing to cancel");
            ui.goHere("RoverAlpha", 59.901, 10.7);
            ui.box().clickGo();
            List<JMenuItem> items = ui.menuItems(59.9, 10.7);
            assertEquals("STOP: RoverAlpha (cancel GO HERE)", items.get(0).getText());
            items.get(0).doClick();
            assertEquals(1, port.stops, "HOLD");
            assertEquals("CANCELLED", ui.words());
            assertFalse(ui.auto().busy());
        });
    }

    @Test
    void aDronesRightClickIsAsBefore() throws Exception {
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        port.pilot = false;
        SwingUtilities.invokeAndWait(() -> {
            RoverAutoUi ui = new RoverAutoUi(null, port);
            assertTrue(ui.menuItems(59.9, 10.7).isEmpty());
            assertNull(ui.mapPoint());
            assertNull(ui.mapPath());
            assertTrue(ui.osdLines().isEmpty());
            assertNull(ui.osdApproval());
        });
    }
}
