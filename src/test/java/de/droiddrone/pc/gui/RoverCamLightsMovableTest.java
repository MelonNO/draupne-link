package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.rover.RoverCamWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Round 3: the camera's lights (REC, PHOTO, zoom, the newest bad answer) as one movable, sized OSD element. */
class RoverCamLightsMovableTest {
    private static RoverOsdItems.Item lights() {
        RoverOsdItems.Item i = RoverOsdItems.find(RoverCamUi.LIGHTS_KEY);
        assertNotNull(i, "joined through RoverCamUi");
        return i;
    }

    private static int lit(BufferedImage img, Rectangle2D r) {
        int n = 0;
        for (int y = (int) Math.max(0, r.getY()); y < Math.min(img.getHeight(), r.getMaxY()); y++)
            for (int x = (int) Math.max(0, r.getX()); x < Math.min(img.getWidth(), r.getMaxX()); x++) if ((img.getRGB(x, y) >>> 24) != 0) n++;
        return n;
    }

    @Test
    void todaysPlaceByDefaultMovedAndSizedLikeAnyElement() {
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}, {640, 360}}) {
            Rectangle picture = new Rectangle(0, 0, size[0], size[1]);
            assertEquals(RoverCamUi.lightsStandardBox(picture), RoverOsdItems.box(picture, lights(), OsdLayout.defaultPlacement(lights())),
                    "where they stood before: " + size[0]);
        }
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        OsdLayout moved = OsdLayout.defaults().with(lights(), new OsdLayout.Placement(true, 0.4, 0.85, OsdLayout.SIZE_LARGE));
        assertEquals("on,0.40000,0.85000,large", moved.toSettings().get("osd.roverCamLights"));
        OsdLayout back = OsdLayout.forGround(OsdLayout.load(moved.toSettings()::get));
        Rectangle2D b = RoverOsdItems.box(picture, lights(), back.get(lights()));
        assertEquals(1.3 * RoverCamUi.lightsStandardBox(picture).getHeight(), b.getHeight(), 1e-6, "large");
        assertTrue(new Rectangle2D.Double(0, 0, 1280, 720).contains(b));
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        List<String> drawn = RoverCamUi.paintLightsAt(g, b, recording(), new RoverCamControl.Flash(true, 4), null, 20);
        g.dispose();
        assertEquals(List.of("REC 01:23", "PHOTO 4", "2.0 x"), drawn);
        assertTrue(lit(img, b) > 2000, "drawn at its new place");
        assertEquals(0, lit(img, RoverCamUi.lightsStandardBox(picture)), "not at the old one");
    }

    @Test
    void theEditorsPreviewShowsASampleAndPaintOsdNoLongerDrawsThem() {
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        new RoverCamUi().paintOsd(g, picture, null, null);
        assertEquals(0, lit(img, new Rectangle2D.Double(0, 0, 1280, 720)), "the layout system draws them, not the part");
        Map<OsdItem, Rectangle2D> bounds = new java.util.LinkedHashMap<>();
        RoverOsdItems.paintPreview(g, picture, OsdLayout.defaults(), bounds);
        g.dispose();
        assertTrue(bounds.containsKey(lights()));
        assertTrue(lit(img, bounds.get(lights())) > 1000, "the sample REC / PHOTO / zoom");
    }

    private static RoverCamWire.State recording() {
        RoverCamWire.State c = new RoverCamWire.State();
        c.flags = RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING;
        c.recordS = 83;
        return c;
    }

    @Test
    void offscreenPictures() throws Exception {
        Path dir = Path.of("round3-shots").toAbsolutePath();
        Files.createDirectories(dir);
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            Rectangle picture = new Rectangle(0, 0, size[0], size[1]);
            BufferedImage img = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setColor(new Color(128, 128, 128));
            g.fillRect(0, 0, size[0], size[1]);
            OsdLayout l = OsdLayout.defaults().with(lights(), new OsdLayout.Placement(true, 0.4, 0.85, OsdLayout.SIZE_LARGE));
            Rectangle2D large = RoverOsdItems.box(picture, lights(), l.get(lights()));
            RoverCamUi.paintLightsAt(g, large, recording(), new RoverCamControl.Flash(false, 3), "PHOTO FAILED", 35);
            l = OsdLayout.defaults().with(lights(), new OsdLayout.Placement(true, 0.03, 0.4, OsdLayout.SIZE_SMALL));
            RoverCamUi.paintLightsAt(g, RoverOsdItems.box(picture, lights(), l.get(lights())), recording(), new RoverCamControl.Flash(true, 12), null, 0);
            RoverCamUi.paintLightsAt(g, RoverCamUi.lightsStandardBox(picture), recording(), null, null, 25);
            g.dispose();
            ImageIO.write(img, "png", dir.resolve("L-lights-moved-sized-" + size[0] + "x" + size[1] + ".png").toFile());
        }
    }
}
