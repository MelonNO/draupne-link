package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: the hold ring drawn offscreen over a busy picture at 1280x720 and 1920x1080 (round 4: the pad menu is gone),
 * and the test pictures; the shots go to %LOCALAPPDATA%\DraupneRover\round3\shots\ when that folder is there.
 */
class RoverMenuShots {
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
