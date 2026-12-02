package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3 (the pilot: "make everything OSD elements so they all can be moved"): G's elements and N's and I's that G
 * places - today's place as the default, moved, saved and found again after a restart, never outside the picture; the
 * safety words moved but never switched off; a drone's layout as before.
 */
class RoverDriveElementsTest {
    static final List<String> KEYS = List.of(RoverDriveElements.LIGHTS, RoverDriveElements.LOCK, RoverDriveElements.WORDS,
            RoverDriveElements.WARNINGS, RoverDriveElements.HEALTH, RoverDriveElements.PARKED,
            RoverDriveElements.AUTO_STATUS);
    static final List<String> ALWAYS_ON = List.of(RoverDriveElements.LOCK, RoverDriveElements.WORDS, RoverDriveElements.WARNINGS,
            RoverDriveElements.HEALTH, RoverDriveElements.AUTO_STATUS);

    static RoverOsdItems.Item item(String key) {
        RoverOsdItems.Item i = RoverOsdItems.find(key);
        assertNotNull(i, key + " joined");
        return i;
    }

    @Test
    void atTheDefaultTodaysPlaceExactly() {
        OsdLayout l = OsdLayout.forGround(OsdLayout.defaults());
        for (Rectangle p : new Rectangle[]{new Rectangle(0, 0, 1280, 720), new Rectangle(0, 0, 1920, 1080), new Rectangle(40, 30, 1000, 560)}) {
            assertEquals(RoverDriveElements.lightsBox(p), RoverOsdItems.boxIn(p, l, RoverDriveElements.LIGHTS));
            assertEquals(RoverDriveElements.healthBox(p), RoverOsdItems.boxIn(p, l, RoverDriveElements.HEALTH));
        }
        // round 6 (the pilot: "use the current OSD layout as the standard"): his places are the defaults
        assertEquals(0.55938, OsdLayout.defaultPlacement(item(RoverDriveElements.LOCK)).x(), 1e-9);
        assertEquals(0.14444, OsdLayout.defaultPlacement(item(RoverDriveElements.LOCK)).y(), 1e-9);
        assertEquals(0.98750, OsdLayout.defaultPlacement(item(RoverDriveElements.WORDS)).x(), 1e-9);
        assertEquals(0.50000, OsdLayout.defaultPlacement(item(RoverDriveElements.AUTO_STATUS)).x(), 1e-9);
        assertEquals(RoverDriveElements.WARNINGS_X, OsdLayout.defaultPlacement(item(RoverDriveElements.WARNINGS)).x(), 1e-9,
                "the warnings box where he put the NOT ARMED hint");
        assertEquals(RoverDriveElements.WARNINGS_Y, OsdLayout.defaultPlacement(item(RoverDriveElements.WARNINGS)).y(), 1e-9);
    }

    @Test
    void eachMovedSavedAndFoundAgainAfterARestart() {
        Rectangle p = new Rectangle(0, 0, 1280, 720);
        OsdLayout l = OsdLayout.defaults();
        for (String k : KEYS) l = l.with(item(k), new OsdLayout.Placement(true, 0.2, 0.35));
        Map<String, String> file = new HashMap<>(l.toSettings());
        for (String k : KEYS) assertTrue(file.containsKey("osd." + k), k + " saved");
        OsdLayout again = OsdLayout.forGround(OsdLayout.load(file::get)); // the next start
        for (String k : KEYS) {
            Rectangle2D b = RoverOsdItems.boxIn(p, again, k);
            assertNotNull(b, k);
            assertEquals(0.2 * 1280, b.getX(), 1.0, k + " where it was put");
            assertEquals(0.35 * 720, b.getY(), Math.max(1.0, 720 - 0.35 * 720 - b.getHeight() + 1), k);
            assertTrue(p.contains(b), k + " inside the picture");
        }
    }

    @Test
    void neverOutsideThePicture() {
        for (Rectangle p : new Rectangle[]{new Rectangle(0, 0, 1280, 720), new Rectangle(0, 0, 640, 360)})
            for (String k : KEYS)
                for (double[] at : new double[][]{{1, 1}, {0, 0}, {1, 0}, {0, 1}}) {
                    OsdLayout l = OsdLayout.forGround(OsdLayout.defaults().with(item(k), new OsdLayout.Placement(true, at[0], at[1])));
                    Rectangle2D b = RoverOsdItems.boxIn(p, l, k);
                    assertTrue(p.contains(b), k + " at " + at[0] + "," + at[1] + " on " + p + ": " + b);
                }
    }

    @Test
    void theSafetyWordsAreMovedNeverSwitchedOff() {
        for (String k : ALWAYS_ON) {
            RoverOsdItems.Item i = item(k);
            assertFalse(i.hideable(), k);
            OsdLayout l = OsdLayout.defaults().with(i, new OsdLayout.Placement(false, 0.1, 0.4));
            assertTrue(l.get(i).on(), k + ": switching it off keeps it on");
            Map<String, String> file = new HashMap<>(Map.of("osd." + k, "off,0.10000,0.40000"));
            OsdLayout read = OsdLayout.forGround(OsdLayout.load(file::get));
            assertTrue(read.isOn(i), k + ": a saved 'off' is read on");
            assertEquals(0.1, read.get(i).x(), 1e-9, "but moved");
        }
        for (String k : List.of(RoverDriveElements.LIGHTS, RoverDriveElements.PARKED)) {
            RoverOsdItems.Item i = item(k);
            assertTrue(i.hideable(), k);
            assertFalse(OsdLayout.forGround(OsdLayout.defaults().with(i, new OsdLayout.Placement(false, 0.9, 0.1))).isOn(i), k + " may be hidden");
        }
    }

    @Test
    void aDronesLayoutAsBefore() {
        OsdLayout d = OsdLayout.defaults();
        assertTrue(d.toSettings().keySet().stream().noneMatch(k -> KEYS.stream().anyMatch(r -> k.equals("osd." + r))),
                "no rover line in a drone's (default) settings");
        for (String k : KEYS) assertFalse(d.isOn(item(k)), k + ": never on a drone's video");
        assertEquals(d, OsdLayout.load(new HashMap<String, String>()::get));
    }

    @Test
    void aMovedLayoutInPictures() throws Exception {
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round3/shots");
        OsdLayout l = OsdLayout.defaults()
                .with(item(RoverDriveElements.LOCK), new OsdLayout.Placement(true, 0.05, 0.62))
                .with(item(RoverDriveElements.LIGHTS), new OsdLayout.Placement(true, 0.5, 0.05))
                .with(item(RoverDriveElements.WORDS), new OsdLayout.Placement(true, 0.03, 0.05))
                .with(item(RoverDriveElements.WARNINGS), new OsdLayout.Placement(true, 0.5, 0.86));
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            BufferedImage img = RoverMenuShots.picture(size[0], size[1], true);
            Graphics2D g = img.createGraphics();
            Rectangle p = new Rectangle(0, 0, size[0], size[1]);
            Map<OsdItem, Rectangle2D> bounds = new HashMap<>();
            RoverOsdItems.paintPreview(g, p, OsdLayout.forGround(l), bounds);
            g.dispose();
            Rectangle2D lock = bounds.get(item(RoverDriveElements.LOCK));
            assertTrue(lock.getX() < size[0] * 0.1 && lock.getY() > size[1] * 0.55, "LOCKED and its ring moved: " + lock);
            if (dir.isDirectory()) javax.imageio.ImageIO.write(img, "png", new File(dir, "g-moved-layout-" + size[0] + ".png"));
        }
    }
}
