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
 * Round 4's pictures for the eye (build/test-work/round4-shots, copied to round4\shots): the dials with their values
 * above, the crosshair over a busy picture, the OSD editor's two sections, a rover's heading strip.
 */
class Round4ShotsTest {
    private static Path dir() throws Exception {
        Path dir = Path.of("round4-shots").toAbsolutePath();
        Files.createDirectories(dir);
        return dir;
    }

    private static BufferedImage picture(int w, int h, boolean busy) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        if (busy) {
            g.drawImage(RoverInstrumentsTest.busy(w, h), 0, 0, null);
        } else {
            g.setColor(new Color(128, 128, 128));
            g.fillRect(0, 0, w, h);
        }
        g.dispose();
        return img;
    }

    @Test
    void dialsAndCrosshair() throws Exception {
        Path dir = dir();
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (boolean busy : new boolean[]{false, true}) {
                BufferedImage img = picture(size[0], size[1], busy);
                Graphics2D g = img.createGraphics();
                RoverInstruments.paint(g, new Rectangle(0, 0, size[0], size[1]), new RoverInstruments.Values(-120, 200, 27, -17),
                        de.droiddrone.pc.rover.cam.RoverCamView.Tilt.DEFAULT);
                RoverCrosshair.paint(g, RoverCrosshair.standardBox(new Rectangle(0, 0, size[0], size[1])));
                g.dispose();
                String name = "L-dials-" + size[1] + "p-" + (busy ? "busy" : "grey");
                ImageIO.write(img, "png", dir.resolve(name + ".png").toFile());
                double[][] at = RoverInstruments.layout(new Rectangle(0, 0, size[0], size[1]));
                int x = (int) at[0][0] - 8, y = (int) at[0][1] - 8;
                ImageIO.write(img.getSubimage(x, y, size[0] - x, Math.min(size[1] - y, (int) at[0][2] + 16)), "png", dir.resolve(name + "-corner.png").toFile());
            }
            BufferedImage img = picture(size[0], size[1], true);
            Graphics2D g = img.createGraphics();
            Rectangle p = new Rectangle(0, 0, size[0], size[1]);
            Rectangle2D box = RoverCrosshair.standardBox(p);
            RoverCrosshair.paint(g, box);
            g.dispose();
            int cx = size[0] / 2, cy = size[1] / 2;
            ImageIO.write(img.getSubimage(cx - 120, cy - 80, 240, 160), "png", dir.resolve("L-crosshair-" + size[1] + "p-busy.png").toFile());
        }
    }

    @Test
    void theEditorsTwoSections() throws Exception {
        Path dir = dir();
        for (boolean rover : new boolean[]{false, true}) {
            BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            Map<OsdItem, Rectangle2D> bounds = new LinkedHashMap<>();
            OsdSettingsDialog.paintSection(g, 1280, 720, OsdLayout.defaults(), rover, new OsdRenderer(), new OsdPreview().data(), bounds, false);
            g.setColor(Theme.ACCENT);
            for (Rectangle2D r : bounds.values()) g.draw(r);
            g.dispose();
            ImageIO.write(img, "png", dir.resolve("L-editor-" + (rover ? "rover" : "drone") + "-section.png").toFile());
            if (rover) {
                assertTrue(bounds.keySet().stream().allMatch(i -> i instanceof RoverOsdItems.Item), "the ROVER section picks only the rover's");
                assertFalse(bounds.isEmpty());
            } else {
                assertTrue(bounds.keySet().stream().allMatch(i -> i instanceof OsdElement), "the DRONE section only the drone's");
            }
        }
        assertTrue(OsdSettingsDialog.sectionItems(true).stream().allMatch(i -> i instanceof RoverOsdItems.Item));
        assertEquals(OsdElement.values().length, OsdSettingsDialog.sectionItems(false).size());
    }

    /** A rover's heading strip at the top (the pilot's "compass"): its number under the strip for a rover. */
    @Test
    void aRoversHeadingStrip() throws Exception {
        Path dir = dir();
        for (boolean ground : new boolean[]{false, true}) {
            BufferedImage img = picture(1280, 720, false);
            Graphics2D g = img.createGraphics();
            OsdLayout l = ground ? OsdLayout.forGround(OsdLayout.defaults()) : OsdLayout.defaults();
            new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), l, new EnumMap<>(OsdElement.class));
            g.dispose();
            ImageIO.write(img.getSubimage(340, 0, 600, 130), "png", dir.resolve("L-heading-" + (ground ? "rover" : "drone") + ".png").toFile());
        }
    }
}
