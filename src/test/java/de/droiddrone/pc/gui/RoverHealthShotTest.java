package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.park.RoverHealth;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: the health line is an OSD line only (RoverOsd.paintHealth, builder G's painter, draws RoverHealth.line). With
 * every warning at once it must fit a 1280-wide picture whole. Painted offscreen (no window); the pictures are written
 * only when DRAUPNE_SHOTS names a folder (the coordinator's check: 1280x720 and 1920x1080, over mid-grey and a busy
 * picture).
 */
class RoverHealthShotTest {
    /** Everything wrong at once, and the most there is besides. */
    static RoverWire.State everyWarning() {
        RoverWire.State s = new RoverWire.State();
        s.piTempC = 82;
        s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(0x50007, 200, 99, 100, 3600).encode());
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.READ_OK | RoverParkWire.Router.UNPROVEN,
                -113, -140, -20, -10, RoverParkWire.Router.NET_5G_NSA, "Example Net", 45, 9999, 99999).encode());
        s.extras.put(RoverParkWire.EXTRA_VIDEO, new RoverParkWire.Video(RoverParkWire.Video.PATH_SMALL, 410, 1500, 480, 270, 15, 250, 40,
                3, 1480, 30).encode());
        return s;
    }

    /** All well, the longest ok words. */
    static RoverWire.State allWell() {
        RoverWire.State s = new RoverWire.State();
        s.piTempC = 55;
        s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(0x50000, 25_000, 20, 7000, 3600).encode());
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.READ_OK | RoverParkWire.Router.CONNECTED
                | RoverParkWire.Router.UNPROVEN, -61, -97, -11, 8, RoverParkWire.Router.NET_5G_NSA, "Example Net", 40, 1500, 2500).encode());
        s.extras.put(RoverParkWire.EXTRA_VIDEO, new RoverParkWire.Video(RoverParkWire.Video.PATH_SMALL, 910, 40, 640, 360, 30, 1000, 22,
                2, 1480, 30).encode());
        return s;
    }

    static BufferedImage picture(int w, int h, boolean busy) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, w, h);
        if (busy) { // sky, a bright field, dark trees, white posts, noise: the worst behind small text
            g.setPaint(new java.awt.GradientPaint(0, 0, new Color(170, 200, 240), 0, h / 2f, new Color(235, 240, 250)));
            g.fillRect(0, 0, w, h / 2);
            g.setPaint(new java.awt.GradientPaint(0, h / 2f, new Color(120, 150, 70), 0, h, new Color(200, 190, 140)));
            g.fillRect(0, h / 2, w, h - h / 2);
            Random r = new Random(7);
            for (int i = 0; i < 400; i++) {
                g.setColor(new Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)));
                int x = r.nextInt(w), y = h / 3 + r.nextInt(h * 2 / 3);
                g.fillRect(x, y, 2 + r.nextInt(40), 2 + r.nextInt(30));
            }
            g.setColor(Color.WHITE);
            for (int x = 20; x < w; x += 90) g.fillRect(x, h - 120, 6, 120);
        }
        g.dispose();
        return img;
    }

    /** The line's painted width as paintHealth measures it (its font for this picture height). */
    static int lineWidth(String line, int pictureHeight) {
        BufferedImage img = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setFont(Theme.font(Font.PLAIN, Math.max(10f, Math.min(14f, pictureHeight / 50f))));
        FontMetrics fm = g.getFontMetrics();
        int w = 0;
        String[] parts = line.split(" · ");
        for (int i = 0; i < parts.length; i++) w += fm.stringWidth(parts[i]) + (i > 0 ? fm.stringWidth(" · ") : 0);
        g.dispose();
        return w;
    }

    @Test
    void everyWarningAtOnceFitsA1280WidePicture() throws Exception {
        String bad = RoverHealth.line(everyWarning()), good = RoverHealth.line(allWell());
        for (String part : bad.split(" · ")) {
            boolean warning = part.equals(part.toUpperCase(java.util.Locale.ROOT)) && part.chars().anyMatch(Character::isLetter);
            boolean meant = part.startsWith("PI ") || part.startsWith("DISK") || part.startsWith("MOBILE") || part.startsWith("CAMERA") || part.startsWith("NO ");
            assertEquals(meant, warning && RoverPanel.healthWarns(part), "warned in the warning colour exactly when meant: " + part);
        }
        System.out.println("health, every warning: " + bad.length() + " chars, " + lineWidth(bad, 720) + " px at 720p: " + bad);
        System.out.println("health, all well: " + good.length() + " chars, " + lineWidth(good, 720) + " px at 720p: " + good);
        // the line starts 8 px in and has 4 px of backing either side: it must end inside the picture with room to spare
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            assertTrue(lineWidth(bad, size[1]) <= size[0] - 2 * 16, "every warning at " + size[0] + "x" + size[1] + ": "
                    + lineWidth(bad, size[1]) + " px");
            assertTrue(lineWidth(good, size[1]) <= size[0] - 2 * 16);
        }
        String dir = System.getenv("DRAUPNE_SHOTS");
        if (dir == null || dir.isBlank()) return;
        Path out = Path.of(dir);
        Files.createDirectories(out);
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (boolean busy : new boolean[]{false, true}) {
                for (RoverWire.State s : new RoverWire.State[]{everyWarning(), allWell()}) {
                    BufferedImage img = picture(size[0], size[1], busy);
                    Graphics2D g = img.createGraphics();
                    assertTrue(RoverOsd.paintHealth(g, new Rectangle(0, 0, size[0], size[1]), s));
                    g.dispose();
                    String name = "N-health-" + (s.piTempC > 75 ? "warnings" : "well") + "-" + size[0] + "x" + size[1] + (busy ? "-busy" : "-grey") + ".png";
                    ImageIO.write(img, "png", out.resolve(name).toFile());
                }
            }
        }
    }
}
