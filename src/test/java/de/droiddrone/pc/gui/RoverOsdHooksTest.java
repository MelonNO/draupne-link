package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverOsdElement;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3, the pilot: "make everything OSD elements so they all can be moved" - the rover's movable OSD elements in the
 * app's own OSD layout: declared by a screen part, placed, sized, shown and hidden, saved and read back like a drone's,
 * drawn only for a ground vehicle, never outside the picture; a drone's layout and its saved lines as they were.
 */
class RoverOsdHooksTest {
    private static RoverOsdItems.Item item(String key) {
        RoverOsdItems.Item i = RoverOsdItems.find(key);
        assertNotNull(i, key + " joined");
        return i;
    }

    @Test
    void aPartsElementsJoinTheLayoutAndADronesKeyIsLeftOut() {
        assertNotNull(RoverOsdItems.find("testDial"));
        assertNotNull(RoverOsdItems.find("testTile"));
        assertTrue(RoverOsdItems.all().stream().noneMatch(i -> i.key().equals("battery")), "a drone's key is never a rover element's");
        RoverOsdItems.Item dial = item("testDial");
        assertTrue(dial.movable() && dial.hideable() && dial.sized());
        assertEquals("Test: dial", dial.title());
    }

    @Test
    void aDronesLayoutAndItsSavedLinesAreAsTheyWere() {
        OsdLayout d = OsdLayout.defaults();
        Map<String, String> saved = d.toSettings();
        assertEquals(OsdElement.values().length, saved.size(), "no rover line in a drone's settings until one is placed");
        for (OsdElement e : OsdElement.values()) {
            OsdLayout.Placement p = OsdLayout.defaultPlacement(e);
            assertEquals(String.format(java.util.Locale.ROOT, "%s,%.5f,%.5f", p.on() ? "on" : "off", p.x(), p.y()), saved.get("osd." + e.key));
        }
        RoverOsdItems.Item dial = item("testDial");
        assertFalse(d.isOn(dial), "never shown in a drone's layout");
        assertTrue(d.get(dial).on(), "on for a rover by its default");
        OsdLayout moved = d.with(dial, new OsdLayout.Placement(true, 0.2, 0.3, OsdLayout.SIZE_LARGE));
        for (OsdElement e : OsdElement.values()) assertEquals(d.get(e), moved.get(e), "the drone's elements untouched by a rover element");
        assertFalse(moved.isOn(dial));
    }

    @Test
    void placedSizedSavedAndReadBack() {
        RoverOsdItems.Item dial = item("testDial"), tile = item("testTile");
        OsdLayout l = OsdLayout.defaults().with(dial, new OsdLayout.Placement(true, 0.2, 0.3, OsdLayout.SIZE_LARGE))
                .with(tile, new OsdLayout.Placement(true, 0.5, 0.6));
        Map<String, String> file = new HashMap<>(l.toSettings());
        assertEquals("on,0.20000,0.30000,large", file.get("osd.testDial"), "a sized element: its size as the fourth word");
        assertEquals("on,0.50000,0.60000", file.get("osd.testTile"));
        OsdLayout back = OsdLayout.load(file::get); // the app started again
        assertEquals(new OsdLayout.Placement(true, 0.2, 0.3, OsdLayout.SIZE_LARGE), back.get(dial));
        assertEquals(new OsdLayout.Placement(true, 0.5, 0.6), back.get(tile));
        OsdLayout ground = OsdLayout.forGround(back);
        assertTrue(ground.isOn(dial) && ground.isOn(tile), "a ground vehicle shows them");
        OsdLayout hidden = back.with(dial, new OsdLayout.Placement(false, 0.2, 0.3, OsdLayout.SIZE_LARGE));
        assertFalse(OsdLayout.forGround(OsdLayout.load(hidden.toSettings()::get)).isOn(dial), "hidden, and hidden after a restart");
        OsdLayout home = back.with(dial, OsdLayout.defaultPlacement(dial));
        assertFalse(home.toSettings().containsKey("osd.testDial"), "back at its default: its line goes again");
        assertTrue(OsdLayout.load(Map.of("osd.testDial", "on,0.2,0.3,huge")::get).get(dial).equals(OsdLayout.defaultPlacement(dial)),
                "a broken size: the default");
        assertEquals(OsdLayout.defaultPlacement(tile), OsdLayout.load(Map.of("osd.testTile", "on,0.2,0.3,large")::get).get(tile),
                "no size for an element without one: a fourth word is a broken line");
    }

    @Test
    void theBoxFollowsThePlacementAndNeverLeavesThePicture() {
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        RoverOsdItems.Item dial = item("testDial");
        Rectangle2D standard = RoverOsdItems.box(picture, dial, OsdLayout.defaultPlacement(dial));
        assertEquals(0.2 * 720, standard.getHeight(), 1e-9, "its height share");
        assertEquals(standard.getHeight(), standard.getWidth(), 1e-9, "its shape");
        assertEquals(0.9 * 1280, standard.getMaxX(), 1e-9, "right third: x is its right edge");
        assertEquals(0.1 * 720, standard.getY(), 1e-9, "y its top");
        Rectangle2D left = RoverOsdItems.box(picture, dial, new OsdLayout.Placement(true, 0.1, 0.5));
        assertEquals(0.1 * 1280, left.getX(), 1e-9, "left third: x is its left edge");
        Rectangle2D mid = RoverOsdItems.box(picture, dial, new OsdLayout.Placement(true, 0.5, 0.5));
        assertEquals(640, mid.getCenterX(), 1e-9, "middle third: centred");
        Rectangle2D large = RoverOsdItems.box(picture, dial, new OsdLayout.Placement(true, 0.5, 0.5, OsdLayout.SIZE_LARGE));
        assertEquals(1.3 * 0.2 * 720, large.getHeight(), 1e-9);
        Rectangle2D small = RoverOsdItems.box(picture, dial, new OsdLayout.Placement(true, 0.5, 0.5, OsdLayout.SIZE_SMALL));
        assertEquals(0.8 * 0.2 * 720, small.getHeight(), 1e-9);
        for (double[] at : new double[][]{{1, 1}, {0, 0}, {0.99, 0.999}, {0.34, 1}}) {
            Rectangle2D b = RoverOsdItems.box(picture, dial, new OsdLayout.Placement(true, at[0], at[1], OsdLayout.SIZE_LARGE));
            assertTrue(picture.contains(b), "inside the picture at " + at[0] + ", " + at[1] + ": " + b);
        }
        RoverOsdItems.Item tile = item("testTile");
        assertEquals(new Rectangle2D.Double(10, 10, 300, 100), RoverOsdItems.box(picture, tile, OsdLayout.defaultPlacement(tile)),
                "at its default place: its standard box exactly");
        Rectangle2D movedTile = RoverOsdItems.box(picture, tile, new OsdLayout.Placement(true, 0.05, 0.5));
        assertEquals(100, movedTile.getHeight(), 1e-9, "moved: the standard box's size kept");
        assertEquals(300, movedTile.getWidth(), 1e-9, "its own shape (aspect 3)");
    }

    @Test
    void drawnOnlyForAGroundVehicleAndInTheEditorsPreview() {
        RoverOsdItems.Item dial = item("testDial");
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        int before = TestOsdPart.painted.get();
        OsdLayout l = OsdLayout.defaults().with(dial, new OsdLayout.Placement(true, 0.2, 0.3));
        RoverOsdItems.paintAll(g, picture, l, null, null, false);
        assertEquals(before, TestOsdPart.painted.get(), "a drone's layout: nothing");
        RoverOsdItems.paintAll(g, picture, OsdLayout.forGround(l), null, null, false);
        assertTrue(TestOsdPart.painted.get() > before, "a ground vehicle's: drawn");
        assertEquals(RoverOsdItems.box(picture, dial, l.get(dial)), TestOsdPart.lastBox, "where the layout puts it");
        assertFalse(TestOsdPart.lastContext.preview());
        assertEquals(TestOsdPart.lastBox, RoverOsdItems.boxNow(picture, "testDial"), "the layout system says where it is now");
        Map<OsdItem, Rectangle2D> bounds = new LinkedHashMap<>();
        RoverOsdItems.paintPreview(g, picture, l, bounds);
        g.dispose();
        assertTrue(TestOsdPart.lastContext.preview(), "the editor's preview: sample values");
        assertTrue(bounds.containsKey(dial), "its box for picking and dragging");
        assertFalse(bounds.containsKey(item("testTile")), "off by default: not in the preview");
    }

    @Test
    void theDeclarationsAreCheckedOnce() {
        List<RoverOsdItems.Item> made = RoverOsdItems.make(java.util.Arrays.asList(TestOsdPart.DIAL, TestOsdPart.DIAL, null, TestOsdPart.CLASH,
                new RoverOsdElement("noPainter", "x", "", true, 0.5, 0.5, 0.1, 1, false, null, null)));
        assertEquals(1, made.size(), "a key twice, a drone's key, no painter: left out");
    }
}
