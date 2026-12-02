package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.rover.RoverWire;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;

import org.junit.jupiter.api.Test;

/**
 * Round 3: the tour's rover steps light the OSD element that answers - the stand-in's place covers what RoverDriveOsd
 * draws there (LOCKED, the lights, the hold ring) at 1280x720 and 1920x1080; and the notices drawn offscreen over a
 * ground picture with that OSD, saved to %LOCALAPPDATA%\DraupneRover\round3\shots\k-tour-*.png when that folder is there.
 */
class TourRoverSpotsTest {
    static RoverWire.State state(boolean locked, boolean frontDiff, boolean rearDiff) {
        RoverWire.State s = new RoverWire.State();
        if (locked) s.flags |= RoverWire.FLAG_LOCKED;
        s.aux[RoverWire.FRONT_DIFF] = frontDiff ? RoverWire.POS_ON : RoverWire.POS_OFF;
        s.aux[RoverWire.REAR_DIFF] = rearDiff ? RoverWire.POS_ON : RoverWire.POS_OFF;
        s.aux[RoverWire.GEAR] = RoverWire.POS_OFF;
        s.aux[RoverWire.LIGHTS] = RoverWire.POS_ON;
        return s;
    }

    /** Share of the pixels the painter changed that lie inside the spot. */
    static double inside(int w, int h, java.util.function.Consumer<Graphics2D> painter, Rectangle spot) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, w, h);
        painter.accept(g);
        g.dispose();
        long all = 0, in = 0;
        int x0 = w, y0 = h, x1 = 0, y1 = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((img.getRGB(x, y) & 0xffffff) == 0x808080) continue;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
                all++;
                if (spot.contains(x, y)) in++;
            }
        }
        assertTrue(all > 0, "something drawn");
        return (double) in / all;
    }

    @Test
    void eachSpotCoversTheOsdElementItPointsAt() {
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            int w = size[0], h = size[1];
            Rectangle pic = new Rectangle(0, 0, w, h);
            // LOCKED alone (no diff light, no lamp): its word
            RoverWire.State locked = state(true, false, false);
            locked.aux[RoverWire.LIGHTS] = RoverWire.POS_OFF;
            double lockedIn = inside(w, h, g -> RoverDriveOsd.paintLights(g, pic, locked, false, 0), union(
                    TourRover.spot(TourRover.Osd.LOCKED, pic), TourRover.spot(TourRover.Osd.LIGHTS, pic)));
            assertTrue(lockedIn > 0.97, "LOCKED and the gear badge inside the two spots: " + lockedIn);
            double lightsIn = inside(w, h, g -> RoverDriveOsd.paintLights(g, pic, state(false, true, true), false, 0),
                    TourRover.spot(TourRover.Osd.LIGHTS, pic));
            assertTrue(lightsIn > 0.97, "the diff light, gear and lamp inside LIGHTS at " + w + ": " + lightsIn);
            double holdIn = inside(w, h, g -> RoverDriveOsd.paintHold(g, pic, new DriveInput.Hold("ARM", 0.6f)),
                    TourRover.spot(TourRover.Osd.HOLD, pic));
            assertTrue(holdIn > 0.97, "the hold ring and its word inside HOLD at " + w + ": " + holdIn);
            RoverInstruments.Values v = new RoverInstruments.Values(30, 45, 12, -8);
            double yawIn = inside(w, h, g -> RoverInstruments.paintYaw(g, RoverInstruments.layout(pic)[0][0],
                    RoverInstruments.layout(pic)[0][1], RoverInstruments.layout(pic)[0][2], v), TourRover.spot(TourRover.Osd.CAMERA, pic));
            assertTrue(yawIn > 0.97, "the yaw instrument inside CAMERA at " + w + ": " + yawIn);
            double tiltIn = inside(w, h, g -> RoverInstruments.paint(g, pic, v, de.droiddrone.pc.rover.cam.RoverCamView.tilt()),
                    TourRover.spot(TourRover.Osd.TILT, pic).union(TourRover.spot(TourRover.Osd.CAMERA, pic)));
            assertTrue(tiltIn > 0.97, "all three instruments inside CAMERA and TILT at " + w + ": " + tiltIn);
            double pitchRollIn = inside(w, h, g -> {
                double[][] at = RoverInstruments.layout(pic);
                RoverInstruments.paintPitch(g, at[1][0], at[1][1], at[1][2], 12, de.droiddrone.pc.rover.cam.RoverCamView.tilt());
                RoverInstruments.paintRoll(g, at[2][0], at[2][1], at[2][2], -8, de.droiddrone.pc.rover.cam.RoverCamView.tilt());
            }, TourRover.spot(TourRover.Osd.TILT, pic));
            assertTrue(pitchRollIn > 0.97, "pitch and roll inside TILT at " + w + ": " + pitchRollIn);
            double menuIn = inside(w, h, g -> RoverOsd.paintMenu(g, pic, RoverMenuShots.VIEW), TourRover.spot(TourRover.Osd.MENU, pic));
            assertTrue(menuIn > 0.97, "the pad menu inside MENU at " + w + ": " + menuIn);
            for (TourRover.Osd o : TourRover.Osd.values()) assertTrue(pic.contains(TourRover.spot(o, pic)), o + " on the picture");
        }
    }

    /** The rover's camera picture (the virtual one's ground view) with the OSD the step points at. */
    static BufferedImage ground(int w, int h, TourRover.OsdStep step) {
        int[] px = new int[w * h];
        de.droiddrone.rover.pi.virt.VirtualRoverCamera.render(px, w, h, 0, 0, 1.0, 0, -5,
                de.droiddrone.rover.pi.virt.VirtualRoverCamera.hfov(1));
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, w, h, px, 0, w);
        Graphics2D g = img.createGraphics();
        Rectangle pic = new Rectangle(0, 0, w, h);
        boolean locked = step == TourRover.S_UNLOCK;
        RoverDriveOsd.paintLights(g, pic, state(locked, false, step == TourRover.S_SWITCHES), false, 0);
        if (step == TourRover.S_ARM) RoverDriveOsd.paintHold(g, pic, new DriveInput.Hold("ARM", 0.6f));
        if (step == TourRover.S_STOP) RoverDriveOsd.paintHold(g, pic, new DriveInput.Hold("DISARM", 0.4f));
        if (step == TourRover.S_MENU) RoverOsd.paintMenu(g, pic, RoverMenuShots.VIEW);
        RoverInstruments.paint(g, pic, new RoverInstruments.Values(30, 45, 12, -8), de.droiddrone.pc.rover.cam.RoverCamView.tilt());
        g.dispose();
        return img;
    }

    /** Each OSD step's notice over the picture, lit where it points: k-tour-<step>-<width>.png in round3\shots. */
    @Test
    void theNoticesDrawnOffscreen() throws Exception {
        java.io.File dir = new java.io.File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round3/shots");
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            int w = size[0], h = size[1];
            for (TourRover.OsdStep st : TourRover.OSD_STEPS) {
                BufferedImage pictureImg = ground(w, h, st);
                javax.swing.JLayeredPane layer = new javax.swing.JLayeredPane();
                layer.setSize(w, h);
                javax.swing.JComponent picture = new javax.swing.JComponent() {
                    @Override
                    protected void paintComponent(java.awt.Graphics g) {
                        g.drawImage(pictureImg, 0, 0, null);
                    }
                };
                picture.setBounds(0, 0, w, h);
                layer.add(picture, javax.swing.JLayeredPane.DEFAULT_LAYER);
                TourRover.Spot spot = new TourRover.Spot(st.osd());
                spot.setBounds(TourRover.spot(st.osd(), new Rectangle(0, 0, w, h)));
                layer.add(spot, javax.swing.JLayeredPane.DEFAULT_LAYER);
                Tour.Step step = new Tour.Step(st.title(), st.text(), () -> spot);
                Tour.TourNotice n = new Tour.TourNotice(spot, step, 4, 10, () -> { }, () -> { }, false, null);
                n.attachForTest(layer, 10_000);
                layer.doLayout();
                BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = out.createGraphics();
                layer.printAll(g);
                g.dispose();
                assertTrue(n.getWidth() > 0 && n.getHeight() > 0, st.title() + ": the notice placed");
                assertFalse(n.getBounds().intersects(spot.getBounds()), st.title() + ": the notice beside what it points at, not over it");
                if (dir.isDirectory()) {
                    String name = st.title().toLowerCase(java.util.Locale.ROOT).replace(' ', '-');
                    javax.imageio.ImageIO.write(out, "png", new java.io.File(dir, "k-tour-" + name + "-" + w + ".png"));
                }
            }
        }
    }

    static Rectangle union(Rectangle a, Rectangle b) {
        return a.union(b);
    }
}
