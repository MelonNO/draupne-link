package de.droiddrone.pc.gui;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: the pilot's yaw, pitch and roll instruments on the rover's video - their words and colours as the pilot's page
 * makes them, the values from the rover's state and telemetry, where they sit, and offscreen pictures of them
 * (build/test-work/round3-shots) at 1280x720 and 1920x1080 over grey and over a busy picture.
 */
class RoverInstrumentsTest {
    private static final RoverCamView.Tilt TILT = RoverCamView.Tilt.DEFAULT;

    @Test
    void theWordsAsThePilotsPageWritesThem() {
        assertEquals("12:00", RoverInstruments.clock(0));
        assertEquals("2:30", RoverInstruments.clock(75));
        assertEquals("3:00", RoverInstruments.clock(90));
        assertEquals("8:00", RoverInstruments.clock(-120));
        assertEquals("5:00", RoverInstruments.clock(150));
        assertEquals("11:30", RoverInstruments.clock(-15));
        assertEquals("12:00", RoverInstruments.clock(359.9), "rounds up to the next hour");
        assertEquals("YAW +75° 2:30", RoverInstruments.yawWords(75), "the SVG's own sample");
        assertEquals("YAW -120° 8:00", RoverInstruments.yawWords(-120));
        assertEquals("YAW -170° 6:20", RoverInstruments.yawWords(190), "wrapped");
        assertEquals("PITCH +12°", RoverInstruments.pitchWords(12));
        assertEquals("ROLL -18°", RoverInstruments.rollWords(-18));
        assertEquals("PITCH +0°", RoverInstruments.pitchWords(-0.4), "no minus zero");
        assertEquals("YAW --", RoverInstruments.yawWords(Double.NaN));
        assertEquals("PITCH --", RoverInstruments.pitchWords(Double.NaN));
        assertEquals("ROLL --", RoverInstruments.rollWords(Double.NaN));
    }

    @Test
    void coloursByThePilotsThresholds() {
        assertEquals(RoverInstruments.GREEN, RoverInstruments.level(24.9, 25, 30));
        assertEquals(RoverInstruments.AMBER, RoverInstruments.level(25, 25, 30), "amber from 25");
        assertEquals(RoverInstruments.AMBER, RoverInstruments.level(-29.9, 25, 30));
        assertEquals(RoverInstruments.RED, RoverInstruments.level(30, 25, 30), "red from 30");
        assertEquals(RoverInstruments.RED, RoverInstruments.level(-35, 25, 30));
        assertEquals(RoverInstruments.GREEN, RoverInstruments.level(14, TILT.rollAmberDeg(), TILT.rollRedDeg()), "roll: 10 less");
        assertEquals(RoverInstruments.AMBER, RoverInstruments.level(17, TILT.rollAmberDeg(), TILT.rollRedDeg()));
        assertEquals(RoverInstruments.RED, RoverInstruments.level(20, TILT.rollAmberDeg(), TILT.rollRedDeg()));
        assertEquals(RoverInstruments.GREY, RoverInstruments.level(Double.NaN, 25, 30));
        assertEquals(new RoverCamView.Tilt(25, 30, 15, 20), TILT, "the pilot's placeholders");
        RoverCamView.Tilt set = RoverCamView.Tilt.of(java.util.Map.of(RoverCamView.PITCH_AMBER_KEY, "20", RoverCamView.PITCH_RED_KEY, "28",
                RoverCamView.ROLL_AMBER_KEY, "30", RoverCamView.ROLL_RED_KEY, "12")::get);
        assertEquals(20, set.pitchAmberDeg());
        assertEquals(28, set.pitchRedDeg());
        assertEquals(15, set.rollAmberDeg(), "red below amber: the default pair");
        assertEquals(20, set.rollRedDeg());
    }

    private static FcTelemetry telemetry(double rollDeg, double pitchNoseUpDeg, int headingDeg) throws Exception {
        FcTelemetry t = new FcTelemetry();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(FcCommon.MSP_ATTITUDE);
        out.writeShort((int) Math.round(rollDeg * 10));
        out.writeShort((int) Math.round(-pitchNoseUpDeg * 10)); // as the Pi writes it: nose down +
        out.writeShort(headingDeg);
        out.writeShort(FcCommon.MSP_STATUS);
        out.writeShort(125);
        out.writeShort(0);
        out.writeShort(1 | 4 | 8 | 32);
        out.writeByte(0);
        out.writeShort(10);
        out.writeByte(4);
        out.writeInt(0);
        out.writeInt(0);
        out.writeByte(0);
        out.writeShort(38);
        t.parse(new DataReader(bytes.toByteArray(), true), new FcInfo(FcInfo.FC_VARIANT_BETAFLIGHT, 4, 4, 1, 0, 1, 45, 0));
        return t;
    }

    private static RoverWire.State gimbal(int yawCd, boolean there) {
        RoverWire.State s = new RoverWire.State();
        s.gimbalYawCd = yawCd;
        if (there) s.flags |= RoverWire.FLAG_GIMBAL;
        return s;
    }

    @Test
    void theValuesFromTheRoversStateAndTelemetry() throws Exception {
        FcTelemetry t = telemetry(-7, 12, 40);
        long now = MonoClock.ms();
        RoverInstruments.Values v = RoverInstruments.values(gimbal(7500, true), t, false, now);
        assertEquals(75, v.yawDeg(), 1e-9);
        assertEquals(12, v.pitchDeg(), 0.05, "nose up +, the Pi's sign turned back");
        assertEquals(-7, v.rollDeg(), 0.05, "right side down +");
        assertEquals(40, v.headingDeg(), 0.5);
        v = RoverInstruments.values(gimbal(7500, false), t, false, now);
        assertTrue(Double.isNaN(v.yawDeg()), "no FLAG_GIMBAL (none, quiet or dead): no gimbal line");
        assertEquals(40, v.headingDeg(), 0.5, "north still drawn");
        v = RoverInstruments.values(gimbal(7500, true), t, true, now);
        assertTrue(Double.isNaN(v.pitchDeg()) && Double.isNaN(v.rollDeg()), "the flight controller lost: not known");
        v = RoverInstruments.values(gimbal(7500, true), t, false, now + RoverInstruments.ATTITUDE_STALE_MS + 100);
        assertTrue(Double.isNaN(v.pitchDeg()), "an old attitude: not known");
        assertTrue(Double.isNaN(RoverInstruments.values(null, null, false, now).yawDeg()));
    }

    private static int lit(BufferedImage img, Rectangle r) {
        int n = 0;
        for (int y = Math.max(0, r.y); y < Math.min(img.getHeight(), r.y + r.height); y++)
            for (int x = Math.max(0, r.x); x < Math.min(img.getWidth(), r.x + r.width); x++) if ((img.getRGB(x, y) >>> 24) != 0) n++;
        return n;
    }

    private static int count(BufferedImage img, Rectangle r, Color c) {
        int n = 0;
        for (int y = Math.max(0, r.y); y < Math.min(img.getHeight(), r.y + r.height); y++)
            for (int x = Math.max(0, r.x); x < Math.min(img.getWidth(), r.x + r.width); x++)
                if ((img.getRGB(x, y) & 0xFFFFFF) == (c.getRGB() & 0xFFFFFF)) n++;
        return n;
    }

    @Test
    void theyStayOutOfThePicturesMiddleAndScaleWithIt() {
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            Rectangle picture = new Rectangle(0, 0, size[0], size[1]);
            BufferedImage img = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            RoverInstruments.paint(g, picture, new RoverInstruments.Values(90, 40, 20, 10), TILT);
            g.dispose();
            Rectangle middle = new Rectangle(size[0] / 3, size[1] / 3, size[0] / 3, size[1] / 3);
            assertEquals(0, lit(img, middle), "nothing in the middle third of the picture");
            double[][] boxes = RoverInstruments.layout(picture);
            assertTrue(boxes[0][1] + boxes[0][2] <= size[1] * 0.96 + 1e-9, "lifted over the health line at the bottom");
            double[][] at = RoverInstruments.layout(picture);
            assertEquals(size[1] * RoverInstruments.HEIGHT_SHARE, at[0][2], 1e-9, "round 4: 0.22 of the picture's height");
            for (double[] a : at) {
                Rectangle box = new Rectangle((int) a[0], (int) a[1], (int) (a[2] * 232 / 272), (int) a[2]);
                assertTrue(picture.contains(box), "inside the picture: " + box);
                assertTrue(lit(img, box) > 500, "drawn: " + box);
            }
        }
    }

    @Test
    void aDeadGimbalDrawsNoGimbalLineAndUnknownAttitudeIsGrey() {
        BufferedImage alive = new BufferedImage(232, 272, BufferedImage.TYPE_INT_ARGB), dead = new BufferedImage(232, 272, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = alive.createGraphics();
        RoverInstruments.paintYaw(g, 0, 0, 272, new RoverInstruments.Values(90, 0, 0, 0));
        g.dispose();
        g = dead.createGraphics();
        RoverInstruments.paintYaw(g, 0, 0, 272, new RoverInstruments.Values(Double.NaN, 0, 0, 0));
        g.dispose();
        int dy = (int) RoverInstruments.RING_DY; // round 4: the dial sits lower in its box (its value above or below)
        Rectangle gimbalLine = new Rectangle(16 + 135, 16 + 97 + dy, 20, 6); // right of the rover, short of the "3": yaw +90
        assertTrue(count(alive, gimbalLine, RoverInstruments.GREEN) > 8, "the dashed line to 3 o'clock");
        assertEquals(0, count(dead, gimbalLine, RoverInstruments.GREEN), "none while the gimbal is dead");
        Rectangle north = new Rectangle(16 + 92, dy, 16, 22); // above the ring at 12: heading 0
        assertTrue(count(dead, north, RoverInstruments.GREEN) > 10, "north still there");
        BufferedImage grey = new BufferedImage(232, 272, BufferedImage.TYPE_INT_ARGB);
        g = grey.createGraphics();
        RoverInstruments.paintPitch(g, 0, 0, 272, Double.NaN, TILT);
        g.dispose();
        Rectangle all = new Rectangle(0, 0, 232, 272);
        assertEquals(0, count(grey, all, RoverInstruments.GREEN), "nothing green when not known");
        assertTrue(count(grey, all, RoverInstruments.GREY) > 200);
        BufferedImage red = new BufferedImage(232, 272, BufferedImage.TYPE_INT_ARGB);
        g = red.createGraphics();
        RoverInstruments.paintPitch(g, 0, 0, 272, 35, TILT);
        g.dispose();
        Rectangle rover = new Rectangle(16 + 60, 16 + 60 + dy, 80, 40);
        assertTrue(count(red, rover, RoverInstruments.RED) > 30, "35 degrees: the rover red");
        assertEquals(0, count(red, rover, RoverInstruments.GREEN));
    }

    /** A busy picture: stripes, blocks, bright green and white patches, noise (the OSD must read over anything). */
    static BufferedImage busy(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Random r = new Random(7);
        for (int x = 0; x < w; x += 24) {
            g.setColor(new Color(60 + r.nextInt(120), 70 + r.nextInt(120), 50 + r.nextInt(100)));
            g.fillRect(x, 0, 24, h);
        }
        for (int i = 0; i < 80; i++) {
            g.setColor(i % 5 == 0 ? new Color(0x39ff6a) : i % 7 == 0 ? Color.WHITE : new Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)));
            g.fillRect(r.nextInt(w), r.nextInt(h), 20 + r.nextInt(w / 6), 10 + r.nextInt(h / 6));
        }
        g.dispose();
        for (int i = 0; i < w * h / 6; i++) img.setRGB(r.nextInt(w), r.nextInt(h), r.nextInt(0xFFFFFF));
        return img;
    }

    /** The pictures for the eye: build/test-work/round3-shots (the coordinator's copies go to round3\shots). */
    @Test
    void offscreenPictures() throws Exception {
        Path dir = Path.of("round3-shots").toAbsolutePath();
        Files.createDirectories(dir);
        Object[][] cases = {
                {"level", new RoverInstruments.Values(0, 0, 0, 0)},
                {"p20-r10-y90", new RoverInstruments.Values(90, 40, 20, 10)},
                {"p27-r17-ym120", new RoverInstruments.Values(-120, 200, 27, 17)},
                {"p35-r25-y150", new RoverInstruments.Values(150, 300, 35, 25)},
                {"pm27-rm17-y0", new RoverInstruments.Values(0, 95, -27, -17)},
                {"dead-unknown", new RoverInstruments.Values(Double.NaN, 75, Double.NaN, Double.NaN)}};
        int written = 0;
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (String bg : new String[]{"grey", "busy"}) {
                for (Object[] c : cases) {
                    BufferedImage img = "busy".equals(bg) ? toArgb(busy(size[0], size[1])) : new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_ARGB);
                    Graphics2D g = img.createGraphics();
                    if ("grey".equals(bg)) {
                        g.setColor(new Color(128, 128, 128));
                        g.fillRect(0, 0, size[0], size[1]);
                    }
                    RoverInstruments.paint(g, new Rectangle(0, 0, size[0], size[1]), (RoverInstruments.Values) c[1], TILT);
                    g.dispose();
                    String name = "L-instruments-" + size[0] + "x" + size[1] + "-" + bg + "-" + c[0];
                    ImageIO.write(img, "png", dir.resolve(name + ".png").toFile());
                    double[][] at = RoverInstruments.layout(new Rectangle(0, 0, size[0], size[1]));
                    int cx = (int) at[0][0] - 8, cy = (int) at[0][1] - 8; // the corner at its own pixels, for the eye
                    ImageIO.write(img.getSubimage(cx, cy, size[0] - cx, size[1] - cy), "png", dir.resolve(name + "-corner.png").toFile());
                    written++;
                }
            }
        }
        // each instrument at the SVG's own size (232 x 272) with the SVG's sample values, beside each other over grey
        BufferedImage same = new BufferedImage(3 * 232, 272, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = same.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, same.getWidth(), same.getHeight());
        RoverInstruments.paintYaw(g, 0, 0, 272, new RoverInstruments.Values(75, 40, 12, -18));
        RoverInstruments.paintPitch(g, 232, 0, 272, 12, new RoverCamView.Tilt(20, 30, 20, 30)); // the SVGs' own thresholds
        RoverInstruments.paintRoll(g, 464, 0, 272, -18, new RoverCamView.Tilt(20, 30, 20, 30));
        g.dispose();
        ImageIO.write(same, "png", dir.resolve("L-instruments-svg-samples-232x272.png").toFile());
        assertEquals(24, written);
    }

    private static BufferedImage toArgb(BufferedImage rgb) {
        BufferedImage out = new BufferedImage(rgb.getWidth(), rgb.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(rgb, 0, 0, null);
        g.dispose();
        return out;
    }
}
