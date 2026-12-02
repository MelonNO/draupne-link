package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4 (the pilot): a rover's picture without mAh/km, without the video decoder text at the bottom middle, and the
 * health line without "mobile not read" / the camera's own video rate. Painted offscreen with the OSD editor's sample
 * data (both elements switched on, as a pilot's layout may have them): before (the drone's look) and after (a rover's).
 * PNGs only when DRAUPNE_SHOTS names a folder.
 */
class RoverRound4ShotTest {
    static OsdLayout withBoth(OsdLayout l) {
        return l.with(OsdElement.DEBUG, new OsdLayout.Placement(true, OsdElement.DEBUG.defaultX, OsdElement.DEBUG.defaultY))
                .with(OsdElement.EFFICIENCY, new OsdLayout.Placement(true, OsdElement.EFFICIENCY.defaultX, OsdElement.EFFICIENCY.defaultY));
    }

    /** A rover's state as round 3 drew its health line: the router not read, the camera's own stream. */
    static RoverWire.State roverState() {
        RoverWire.State s = new RoverWire.State();
        s.piTempC = 52;
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.NO_CREDENTIALS | RoverParkWire.Router.UNPROVEN,
                RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, 0, "", 0, 0, 0).encode());
        s.extras.put(RoverParkWire.EXTRA_VIDEO, new RoverParkWire.Video(RoverParkWire.Video.PATH_CAMERA, 1500, 40, 0, 0, 0, 0, 0, 0, 1480, 30).encode());
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 2, 0, 20, 1).encode());
        return s;
    }

    static Map<OsdElement, Rectangle2D> paint(BufferedImage img, OsdLayout layout, boolean rover) {
        OsdRenderer.Data d = new OsdPreview().data();
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, img.getWidth(), img.getHeight(), d, layout, bounds);
        if (rover) { // the rover's own elements, where the layout puts them - as VideoView paints them
            Rectangle pic = new Rectangle(0, 0, img.getWidth(), img.getHeight());
            RoverOsdItems.paintAll(g, pic, layout, roverState(), d.telemetry(), false);
        }
        g.dispose();
        return bounds;
    }

    @Test
    void aRoversPictureBeforeAndAfter() throws Exception {
        OsdLayout pilots = withBoth(OsdLayout.defaults());
        String dir = System.getenv("DRAUPNE_SHOTS");
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            BufferedImage before = RoverHealthShotTest.picture(size[0], size[1], true), after = RoverHealthShotTest.picture(size[0], size[1], true);
            Map<OsdElement, Rectangle2D> drawnBefore = paint(before, pilots, false);
            Map<OsdElement, Rectangle2D> drawnAfter = paint(after, OsdLayout.forGround(pilots), true);
            assertTrue(drawnBefore.containsKey(OsdElement.DEBUG), "the drone's look: the video text drawn " + drawnBefore.keySet());
            assertFalse(drawnAfter.containsKey(OsdElement.DEBUG), "a rover: no video text at the bottom middle");
            assertFalse(drawnAfter.containsKey(OsdElement.EFFICIENCY), "a rover: no mAh/km");
            String health = de.droiddrone.pc.rover.park.RoverHealth.line(roverState());
            assertFalse(health.contains("mobile") || health.contains("video"), health);
            if (dir != null && !dir.isBlank()) {
                Files.createDirectories(Path.of(dir));
                ImageIO.write(before, "png", Path.of(dir, "N-picture-before-" + size[0] + ".png").toFile());
                ImageIO.write(after, "png", Path.of(dir, "N-picture-after-" + size[0] + ".png").toFile());
            }
        }
    }
}
