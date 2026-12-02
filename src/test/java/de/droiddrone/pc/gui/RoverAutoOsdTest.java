package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3, the self-driving part on the OSD, drawn offscreen at 1280x720 and 1920x1080 over mid-grey and over a busy
 * picture: the line of what it does, a refusal in the warning colour, the pad's HOME approval (going, held half, refused).
 * Nothing is drawn in the picture's middle. With DRAUPNE_ROUND3_SHOTS set, the pictures are written to
 * %LOCALAPPDATA%\DraupneRover\round3\shots\i-*.png to be looked at.
 */
class RoverAutoOsdTest {
    static final int[][] SIZES = {{1280, 720}, {1920, 1080}};

    static RoverAutoOsd.Approval approval(double hold, String refusal) {
        return new RoverAutoOsd.Approval("HOME: RoverAlpha", List.of(new String[]{"TO", "WHERE IT WAS ARMED"},
                new String[]{"DISTANCE", "340 m"}, new String[]{"SPEED", "up to 6 km/h"},
                new String[]{"DIFFS, GEAR", "FRONT DIFF OPEN, REAR DIFF LOCKED, GEAR LOW"}), refusal, hold);
    }

    record Scene(String name, List<RoverAutoOsd.Line> lines, RoverAutoOsd.Approval approval) {}

    static final List<Scene> SCENES = List.of(
            new Scene("driving", List.of(new RoverAutoOsd.Line("GO HERE: 35 m TO GO", false)), null),
            new Scene("refused", List.of(new RoverAutoOsd.Line("REFUSED: Rear diff still moving: not at an end", true)), null),
            new Scene("home-approval", List.of(), approval(0, null)),
            new Scene("home-held", List.of(new RoverAutoOsd.Line("ROUTE: DRIVING", false)), approval(0.55, null)),
            new Scene("home-refused", List.of(new RoverAutoOsd.Line("Not armed: ARM first", true)),
                    approval(0, "Position not good enough yet: wait for GPS")));

    static BufferedImage background(int w, int h, boolean busy) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, w, h);
        if (busy) {
            Random r = new Random(3);
            g.setPaint(new java.awt.GradientPaint(0, 0, new Color(150, 190, 230), 0, h / 2f, new Color(235, 235, 225)));
            g.fillRect(0, 0, w, h / 2);
            g.setPaint(new java.awt.GradientPaint(0, h / 2f, new Color(70, 95, 50), 0, h, new Color(120, 100, 70)));
            g.fillRect(0, h / 2, w, h - h / 2);
            for (int i = 0; i < 400; i++) {
                g.setColor(new Color(r.nextInt(256), r.nextInt(256), r.nextInt(256), 120 + r.nextInt(135)));
                int x = r.nextInt(w), y = r.nextInt(h), s = 4 + r.nextInt(w / 12);
                if (r.nextBoolean()) g.fillRect(x, y, s, 2 + r.nextInt(s));
                else g.fillOval(x, y, s, s);
            }
            g.setColor(Color.WHITE);
            for (int i = 0; i < 60; i++) g.drawLine(r.nextInt(w), r.nextInt(h), r.nextInt(w), r.nextInt(h));
        }
        g.dispose();
        return img;
    }

    @Test
    void drawnOffTheMiddleAtBothSizesAndWritten() throws Exception {
        String shots = System.getenv("DRAUPNE_ROUND3_SHOTS");
        Path out = shots == null ? null : Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round3", "shots");
        if (out != null) Files.createDirectories(out);
        for (int[] size : SIZES) {
            int w = size[0], h = size[1];
            for (boolean busy : new boolean[]{false, true}) {
                for (Scene s : SCENES) {
                    BufferedImage plain = background(w, h, busy), img = background(w, h, busy);
                    Graphics2D g = img.createGraphics();
                    RoverAutoOsd.paint(g, w, h, s.lines(), s.approval());
                    g.dispose();
                    // the middle (a third of each side) untouched
                    for (int y = h / 3; y < 2 * h / 3; y += 3) {
                        for (int x = w / 3; x < 2 * w / 3; x += 3) {
                            assertEquals(plain.getRGB(x, y), img.getRGB(x, y), s.name() + " " + w + "x" + h + " draws in the middle at " + x + "," + y);
                        }
                    }
                    boolean drew = false;
                    for (int y = 0; y < h && !drew; y += 2) for (int x = 0; x < w && !drew; x += 2) drew = plain.getRGB(x, y) != img.getRGB(x, y);
                    assertTrue(drew, s.name() + " drew something");
                    if (out != null) ImageIO.write(img, "png", out.resolve("i-" + s.name() + "-" + w + "x" + h + (busy ? "-busy" : "-grey") + ".png").toFile());
                }
            }
        }
    }

    @Test
    void longWordsAreCutNotOverTheEdge() {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        String very = "REFUSED: " + "a very long reason ".repeat(20);
        RoverAutoOsd.paint(g, 1280, 720, List.of(new RoverAutoOsd.Line(very, true)), approval(0, very));
        java.awt.FontMetrics fm = g.getFontMetrics(Theme.headingFont(720 / 38f));
        assertTrue(fm.stringWidth(RoverAutoOsd.fit(very, fm, (int) (1280 * 0.6))) <= 1280 * 0.6);
        assertTrue(RoverAutoOsd.wrap(very, fm, 300).size() <= 3);
        g.dispose();
    }
}
