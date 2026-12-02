package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadMenu;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: the pad menu drawn offscreen over a mid-grey and a busy picture at 1280x720 and 1920x1080 - it draws, stays
 * out of the picture's centre; the pictures go to %LOCALAPPDATA%\DraupneRover\round3\shots\ when that folder is there.
 */
class RoverMenuShots {
    static final PadMenu.View VIEW = new PadMenu.View(true, List.of(
            new PadMenu.Line("DRIVING", "THROTTLE LIMIT", "40 %", true),
            new PadMenu.Line("DRIVING", "HAND LIMIT", "10 km/h", true),
            new PadMenu.Line("DRIVING", "DRIVE BACK", "OFF", true),
            new PadMenu.Line("CAMERA", "REC WHEN ARMED", "ON", true),
            new PadMenu.Line("PARKED", "OVERWATCH", "HOLD", false)), 1);

    static BufferedImage picture(int w, int h, boolean busy) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, w, h);
        if (busy) {
            java.util.Random r = new java.util.Random(7);
            for (int i = 0; i < 400; i++) {
                g.setColor(new Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)));
                g.fillRect(r.nextInt(w), r.nextInt(h), 20 + r.nextInt(200), 10 + r.nextInt(120));
            }
        }
        g.dispose();
        return img;
    }

    @Test
    void theMenuDrawsOutOfTheCentre() throws Exception {
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (boolean busy : new boolean[]{false, true}) {
                BufferedImage img = picture(size[0], size[1], busy);
                BufferedImage before = picture(size[0], size[1], busy);
                Graphics2D g = img.createGraphics();
                assertTrue(RoverOsd.paintMenu(g, new Rectangle(0, 0, size[0], size[1]), VIEW));
                g.dispose();
                int cx = size[0] / 2, cy = size[1] / 2;
                for (int x = cx - 60; x < cx + 60; x += 3)
                    for (int y = cy - 60; y < cy + 60; y += 3) assertEquals(before.getRGB(x, y), img.getRGB(x, y), "the centre left alone");
                File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round3/shots");
                if (dir.isDirectory())
                    javax.imageio.ImageIO.write(img, "png", new File(dir, "g-menu-" + size[0] + (busy ? "-busy" : "-grey") + ".png"));
            }
        }
        assertFalse(RoverOsd.paintMenu(picture(10, 10, false).createGraphics(), new Rectangle(0, 0, 10, 10),
                new PadMenu.View(false, List.of(), -1)), "closed: nothing");
    }

    @Test
    void theHoldRing() throws Exception {
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            BufferedImage img = picture(size[0], size[1], true);
            Graphics2D g = img.createGraphics();
            assertTrue(RoverDriveOsd.paintHold(g, new Rectangle(0, 0, size[0], size[1]), new de.droiddrone.pc.rover.DriveInput.Hold("ARM", 0.6f)));
            assertTrue(RoverDriveOsd.paintHold(g, new Rectangle(0, 0, size[0], size[1] / 2), new de.droiddrone.pc.rover.DriveInput.Hold("DISARM", 0.3f)));
            g.dispose();
            File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round3/shots");
            if (dir.isDirectory()) javax.imageio.ImageIO.write(img, "png", new File(dir, "g-hold-ring-" + size[0] + ".png"));
        }
    }
}
