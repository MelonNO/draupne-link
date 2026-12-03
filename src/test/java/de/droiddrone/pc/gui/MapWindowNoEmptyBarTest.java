package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Elevation;
import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Pins;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 6, section 9 ("When in the map there is a big empty black bar at the bottom of the map"): in DEMO the
 * WEDGE DEMO side view sat under the map from the start, 180 px of dark panel until a wedge group existed - for rovers
 * and drones alike. Now the slot under the map takes height only while its side view has something to show; the map's
 * bottom edge meets the next real thing (the figures card's gap). Laid out offscreen (a peer, never shown); with
 * DRAUPNE_ROUND6_SHOTS set the window goes to round6\shots\i-map-*.png.
 */
class MapWindowNoEmptyBarTest {
    @TempDir
    Path dir;

    private static MapView find(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof MapView m) return m;
            if (k instanceof Container kc) {
                MapView m = find(kc);
                if (m != null) return m;
            }
        }
        return null;
    }

    /** The space under the map, inside its own column (0: the map reaches the column's bottom). */
    private static int under(MapView m) {
        Container column = m.getParent();
        return column.getHeight() - (m.getY() + m.getHeight());
    }

    @Test
    void theSlotUnderTheMapTakesNoHeightWhileItsSideViewIsEmpty() throws Exception {
        Theme.install();
        javax.swing.JFrame owner = new javax.swing.JFrame(); // never shown
        MapWindow[] w = {null};
        BufferedImage[] img = new BufferedImage[2];
        int[] gaps = new int[4];
        SwingUtilities.invokeAndWait(() -> {
            w[0] = new MapWindow(owner, new TileCache(dir.resolve("tiles"), "test", false), new Elevation("test", false),
                    new Pins(dir.resolve("pins.txt")), new MapGraphics(dir.resolve("graphics.kml")), TileSource.KARTVERKET_TOPO,
                    Coordinates.Format.MGRS, null, m -> { }, s -> { }, f -> { }, () -> { });
            w[0].addNotify(); // a peer, never shown: the layout runs
            w[0].setSize(1180, 780);
            w[0].validate();
            MapView map = find(w[0].getContentPane());
            gaps[0] = under(map); // nothing under it
            WedgeSideView side = new WedgeSideView();
            side.show(null, List.of(), 0); // DEMO's wedge up, no group yet: nothing to draw
            w[0].setDemoSide(side);
            w[0].validate();
            gaps[1] = under(map);
            img[0] = paint(w[0]);
            JPanel full = new JPanel(); // a side view with something to show
            full.setPreferredSize(new java.awt.Dimension(600, WedgeSideView.HEIGHT_PX));
            w[0].setDemoSide(full);
            w[0].validate();
            gaps[2] = under(map);
            full.setVisible(false); // and when it hides again (its event comes on the next turn of the event queue)
        });
        SwingUtilities.invokeAndWait(() -> {
            w[0].validate();
            gaps[3] = under(find(w[0].getContentPane()));
            img[1] = paint(w[0]);
            w[0].dispose();
        });
        owner.dispose();
        assertEquals(0, gaps[0], "no DEMO: the map to the bottom of its column");
        assertEquals(0, gaps[1], "DEMO, no group: no empty bar under the map");
        assertTrue(gaps[2] >= WedgeSideView.HEIGHT_PX, "a side view with something to show still gets its place: " + gaps[2]);
        assertEquals(0, gaps[3], "hidden again: gone again");
        String shots = System.getenv("DRAUPNE_ROUND6_SHOTS");
        if (shots != null) {
            Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round6", "shots");
            Files.createDirectories(out);
            ImageIO.write(img[0], "png", out.resolve("i-map-demo-no-bar.png").toFile());
        }
    }

    @Test
    void theSideViewHidesWhileItHasNoGroup() {
        WedgeSideView side = new WedgeSideView();
        side.show(null, List.of(), 0);
        assertFalse(side.isVisible(), "nothing to draw: not shown");
    }

    private static BufferedImage paint(MapWindow w) {
        Container c = (Container) w.getContentPane();
        BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.printAll(g);
        g.dispose();
        return img;
    }
}
