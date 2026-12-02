package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3, the pilot: "make the dials OSD elements so the user can move them" - the yaw, pitch and roll dials as the
 * rover's movable OSD elements: at today's places by default (exactly, at every picture size), moved, sized and hidden
 * like a drone's elements, where they were after a restart, never on a drone's video.
 */
class RoverDialsMovableTest {
    private static RoverOsdItems.Item dial(int i) {
        RoverOsdItems.Item it = RoverOsdItems.find(RoverInstruments.KEYS[i]);
        assertNotNull(it, RoverInstruments.KEYS[i] + " joined through RoverCamUi");
        return it;
    }

    private static int lit(BufferedImage img, Rectangle2D r) {
        int n = 0;
        for (int y = (int) Math.max(0, r.getY()); y < Math.min(img.getHeight(), r.getMaxY()); y++)
            for (int x = (int) Math.max(0, r.getX()); x < Math.min(img.getWidth(), r.getMaxX()); x++) if ((img.getRGB(x, y) >>> 24) != 0) n++;
        return n;
    }

    @Test
    void theDefaultsAreTodaysPlacesAtEverySize() {
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}, {640, 360}, {960, 720}, {1366, 768}}) {
            Rectangle picture = new Rectangle(0, 0, size[0], size[1]);
            double[][] today = RoverInstruments.layout(picture);
            for (int i = 0; i < 3; i++) {
                Rectangle2D b = RoverOsdItems.box(picture, dial(i), OsdLayout.defaultPlacement(dial(i)));
                assertEquals(today[i][0], b.getX(), 1e-9, size[0] + " " + i);
                assertEquals(today[i][1], b.getY(), 1e-9);
                assertEquals(today[i][2], b.getHeight(), 1e-9);
            }
        }
        for (int i = 0; i < 3; i++) {
            assertTrue(dial(i).sized() && dial(i).movable() && dial(i).hideable());
            assertTrue(OsdLayout.defaultPlacement(dial(i)).on(), "shown on a rover until hidden");
            assertEquals(OsdLayout.Align.RIGHT, OsdLayout.defaultPlacement(dial(i)).align());
        }
        // the default fractions say the same place on a 16:9 picture (what a drag starts from)
        Rectangle hd = new Rectangle(0, 0, 1280, 720);
        double[][] today = RoverInstruments.layout(hd);
        for (int i = 0; i < 3; i++) {
            assertEquals(today[i][0] + today[i][2] * 232 / 272, RoverInstruments.DEFAULT_X[i] * 1280, 0.01, "right edge " + i);
            assertEquals(today[i][1], RoverInstruments.DEFAULT_Y * 720, 0.01);
        }
    }

    @Test
    void aMovedDialIsDrawnAtItsNewPlaceAndStaysThereAfterARestart() {
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        OsdLayout moved = OsdLayout.defaults().with(dial(0), new OsdLayout.Placement(true, 0.05, 0.08, OsdLayout.SIZE_LARGE))
                .with(dial(2), new OsdLayout.Placement(false, DEFAULT_X(2), RoverInstruments.DEFAULT_Y));
        Map<String, String> file = new LinkedHashMap<>(moved.toSettings());
        assertEquals("on,0.05000,0.08000,large", file.get("osd.roverYaw"));
        assertEquals("off,0.99438,0.60000,normal", file.get("osd.roverRoll"));
        assertFalse(file.containsKey("osd.roverPitch"), "untouched: no line");
        OsdLayout ground = OsdLayout.forGround(OsdLayout.load(file::get)); // the app again, a rover connected
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        RoverOsdItems.paintAll(g, picture, ground, null, null, false);
        g.dispose();
        Rectangle2D yaw = RoverOsdItems.box(picture, dial(0), ground.get(dial(0)));
        assertEquals(64, yaw.getX(), 1e-9, "left third: its left edge at 5 %");
        assertEquals(57.6, yaw.getY(), 1e-9);
        assertEquals(1.3 * RoverInstruments.HEIGHT_SHARE * 720, yaw.getHeight(), 1e-9, "large (round 4: the dials 0.22 of the height)");
        assertTrue(lit(img, yaw) > 2000, "drawn at its new place");
        double[][] today = RoverInstruments.layout(picture);
        assertEquals(0, lit(img, new Rectangle2D.Double(today[0][0] + 10, today[0][1] + 10, today[0][2] * 232 / 272 - 20, today[0][2] - 20)),
                "and no longer at its old one");
        assertTrue(lit(img, new Rectangle2D.Double(today[1][0], today[1][1], today[1][2] * 232 / 272, today[1][2])) > 2000, "pitch where it was");
        assertEquals(0, lit(img, new Rectangle2D.Double(today[2][0] + 10, today[2][1] + 10, today[2][2] * 232 / 272 - 20, today[2][2] - 20)),
                "roll hidden");
        double[][] now = RoverInstruments.layoutNow(picture);
        assertEquals(64, now[0][0], 1e-9, "the layout system says where it is now");
        assertNull(now[2], "hidden");
    }

    private static double DEFAULT_X(int i) {
        return RoverInstruments.DEFAULT_X[i];
    }

    @Test
    void aDroneNeverShowsThemAndADialNeverLeavesThePicture() {
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        RoverOsdItems.paintAll(g, picture, OsdLayout.defaults(), null, null, false); // a drone's layout
        g.dispose();
        assertEquals(0, lit(img, new Rectangle2D.Double(0, 0, 1280, 720)), "nothing on a drone's video");
        for (double[] at : new double[][]{{1, 1}, {0, 0}, {0.999, 0.001}, {0.5, 1}}) {
            for (int size = 0; size < 3; size++) {
                Rectangle2D b = RoverOsdItems.box(picture, dial(1), new OsdLayout.Placement(true, at[0], at[1], size));
                assertTrue(new Rectangle2D.Double(0, 0, 1280, 720).contains(b), "inside at " + at[0] + "," + at[1] + " size " + size + ": " + b);
            }
        }
    }

    /** Pictures for the eye: moved and resized dials, and the OSD editor's preview with the rover's elements. */
    @Test
    void offscreenPictures() throws Exception {
        Path dir = Path.of("round3-shots").toAbsolutePath();
        Files.createDirectories(dir);
        OsdLayout moved = OsdLayout.defaults()
                .with(dial(0), new OsdLayout.Placement(true, 0.03, 0.08, OsdLayout.SIZE_LARGE))
                .with(dial(1), new OsdLayout.Placement(true, 0.5, 0.62, OsdLayout.SIZE_SMALL))
                .with(dial(2), new OsdLayout.Placement(true, 0.97, 0.1, OsdLayout.SIZE_NORMAL));
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (String bg : new String[]{"grey", "busy"}) {
                BufferedImage img = picture(size, bg);
                Graphics2D g = img.createGraphics();
                RoverOsdItems.paintAll(g, new Rectangle(0, 0, size[0], size[1]), OsdLayout.forGround(moved), null, null, false);
                g.dispose();
                ImageIO.write(img, "png", dir.resolve("L-dials-moved-" + size[0] + "x" + size[1] + "-" + bg + ".png").toFile());
            }
        }
        // the three sizes side by side at 1280 x 720, and the label's smallest font
        BufferedImage sizes = picture(new int[]{1280, 720}, "grey");
        Graphics2D g = sizes.createGraphics();
        double[] x = {0.03, 0.36, 0.69};
        for (int s = 0; s < 3; s++) {
            OsdLayout l = OsdLayout.forGround(OsdLayout.defaults().with(dial(0), new OsdLayout.Placement(true, x[s], 0.1, s)));
            Rectangle2D b = RoverOsdItems.box(new Rectangle(0, 0, 1280, 720), dial(0), l.get(dial(0)));
            RoverInstruments.paintYaw(g, b.getX(), b.getY(), b.getHeight(), new RoverInstruments.Values(-120, 200, 0, 0));
        }
        g.dispose();
        ImageIO.write(sizes, "png", dir.resolve("L-dials-sizes-1280x720.png").toFile());
        // the OSD editor's preview: the drone's sample OSD with the rover's elements on it, as dragged there
        BufferedImage editor = picture(new int[]{1280, 720}, "grey");
        g = editor.createGraphics();
        Map<OsdElement, Rectangle2D> drone = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), moved, drone);
        Map<OsdItem, Rectangle2D> bounds = new LinkedHashMap<>();
        RoverOsdItems.paintPreview(g, new Rectangle(0, 0, 1280, 720), moved, bounds);
        g.setColor(Theme.ACCENT);
        for (Rectangle2D r : bounds.values()) g.draw(r);
        g.dispose();
        ImageIO.write(editor, "png", dir.resolve("L-editor-preview-1280x720.png").toFile());
        for (int i = 0; i < 3; i++) assertTrue(bounds.containsKey(dial(i)), "each dial can be picked in the editor");
    }

    private static BufferedImage picture(int[] size, String bg) {
        BufferedImage img = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        if (bg.equals("grey")) {
            g.setColor(new Color(128, 128, 128));
            g.fillRect(0, 0, size[0], size[1]);
        } else {
            g.drawImage(RoverInstrumentsTest.busy(size[0], size[1]), 0, 0, null);
        }
        g.dispose();
        return img;
    }
}
