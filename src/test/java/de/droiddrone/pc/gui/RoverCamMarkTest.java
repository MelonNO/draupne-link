package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/** The rover's NOSE mark on the video and the camera's angles in words. */
class RoverCamMarkTest {
    private static RoverWire.State state(int yawCd, int pitchCd, boolean gimbal) {
        RoverWire.State s = new RoverWire.State();
        s.gimbalYawCd = yawCd;
        s.gimbalPitchCd = pitchCd;
        s.zoomX10 = 10;
        if (gimbal) s.flags |= RoverWire.FLAG_GIMBAL;
        return s;
    }

    @Test
    void theNoseIsWhereTheCameraIsNotTurned() {
        assertEquals(0, RoverCamMark.noseAcross(0, 60), 1e-9, "ahead: the nose in the middle");
        assertEquals(-1, RoverCamMark.noseAcross(30, 60), 1e-9, "turned 30 right of a 60 degree picture: the nose at its left edge");
        assertEquals(Math.tan(Math.toRadians(15)) / Math.tan(Math.toRadians(30)), RoverCamMark.noseAcross(-15, 60), 1e-9);
        assertTrue(RoverCamMark.noseAcross(-15, 60) > 0, "turned left: the nose right of the middle");
        assertTrue(RoverCamMark.noseAcross(60, 60) < -1, "off the picture to the left");
        assertEquals(Double.NEGATIVE_INFINITY, RoverCamMark.noseAcross(150, 60), "behind: the way back is to the left");
        assertEquals(Double.POSITIVE_INFINITY, RoverCamMark.noseAcross(-120, 60));
    }

    @Test
    void wordsOnlyWhileTurned() {
        assertNull(RoverCamMark.words(1, -2), "ahead and level: nothing");
        assertEquals("CAM 35° R", RoverCamMark.words(35, 0));
        assertEquals("CAM 20° L  12° DOWN", RoverCamMark.words(-20, -12));
        assertEquals("CAM 5° UP", RoverCamMark.words(0, 5));
        assertEquals("CAM BACK", RoverCamMark.words(-170, 0));
        assertEquals("CAM BACK  10° DOWN", RoverCamMark.words(180, -10));
    }

    private static int lit(BufferedImage img, Rectangle r) {
        int n = 0;
        for (int y = r.y; y < r.y + r.height; y++)
            for (int x = r.x; x < r.x + r.width; x++) if ((img.getRGB(x, y) >>> 24) != 0) n++;
        return n;
    }

    @Test
    void drawnAtTheNoseOrAtTheSideItIsOffTo() {
        Rectangle picture = new Rectangle(0, 0, 640, 360);
        // ahead: the mark in the middle of the top
        BufferedImage img = new BufferedImage(640, 360, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        RoverCamMark.paint(g, picture, state(0, 0, true));
        g.dispose();
        assertTrue(lit(img, new Rectangle(300, 0, 40, 40)) > 20, "the mark in the middle");
        assertEquals(0, lit(img, new Rectangle(0, 0, 100, 40)), "nothing at the left");
        // turned 120 right: an arrow at the left side
        img = new BufferedImage(640, 360, BufferedImage.TYPE_INT_ARGB);
        g = img.createGraphics();
        RoverCamMark.paint(g, picture, state(12000, 0, true));
        g.dispose();
        assertTrue(lit(img, new Rectangle(0, 0, 100, 40)) > 20, "the way back at the left");
        assertEquals(0, lit(img, new Rectangle(560, 0, 80, 30)), "nothing at the right");
        // no gimbal: nothing at all
        img = new BufferedImage(640, 360, BufferedImage.TYPE_INT_ARGB);
        g = img.createGraphics();
        RoverCamMark.paint(g, picture, state(12000, 0, false));
        RoverCamMark.paint(g, picture, null);
        g.dispose();
        assertEquals(0, lit(img, picture));
    }
}
