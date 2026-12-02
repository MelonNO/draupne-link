package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4: the pad drawn as the TX16S is (PadRender) - the model reads, fills the picture, the asked-for control glows
 * red and only then, and each control moves the part it should (the pixels round it change), offscreen.
 */
class PadRenderTest {
    static final int W = 280, H = 300;

    static int covered(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) >>> 24) > 200) n++;
        return n;
    }

    static int red(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight() - 20; y++) { // not the label
            for (int x = 0; x < img.getWidth(); x++) {
                int c = img.getRGB(x, y), r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if ((c >>> 24) > 200 && r > 150 && g < 90 && b < 90) n++;
            }
        }
        return n;
    }

    static int differ(BufferedImage a, BufferedImage b) {
        int n = 0;
        for (int y = 0; y < a.getHeight(); y++) for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) n++;
        return n;
    }

    @Test
    void theModelReadsAndFillsThePicture() {
        assertTrue(PadRender.available(), "the pad model reads");
        assertTrue(PadRender.triangles() > 30_000, "the full mesh, not a sketch: " + PadRender.triangles());
        BufferedImage rest = PadRender.frame(PadRender.Act.REST, 0, W, H);
        double share = covered(rest) / (double) (W * H);
        assertTrue(share > 0.28 && share < 0.8, "the pad fills the picture: " + share);
    }

    @Test
    void theAskedControlGlowsAndMoves() {
        PadRender.Act a = new PadRender.Act(PadRender.Control.A, 1, 0, "A");
        int restRed = red(PadRender.frame(PadRender.Act.LIVE, 0, W, H)), aRed = red(PadRender.frame(a, 1500, W, H));
        assertTrue(aRed - restRed > 150, "A glows red (" + aRed + "), nothing live (" + restRed + ")");
        assertTrue(restRed < 60, "live: nothing glows, no arrows: " + restRed);
        PadRender.Act rt = new PadRender.Act(PadRender.Control.RT, 1, 0, "RT");
        BufferedImage out = PadRender.frame(rt, 0, W, H), in = PadRender.frame(rt, 1500, W, H);
        assertTrue(differ(out, in) > 200, "the trigger swings: " + differ(out, in));
        PadRender.Act steer = new PadRender.Act(PadRender.Control.STEER, 1, 0, "STEER");
        assertTrue(differ(PadRender.frame(steer, 0, W, H), PadRender.frame(steer, 1500, W, H)) > 200, "the stick tilts");
        double[] ls = PadRender.pivot(PadRender.LSTICK), lt = PadRender.pivot(PadRender.LT);
        assertTrue(ls[0] < 0 && ls[2] < 0, "the left stick's pivot left, inside the body: " + java.util.Arrays.toString(ls));
        assertTrue(lt[1] > 3, "the trigger's hinge up by the bumpers: " + java.util.Arrays.toString(lt));
    }

    @Test
    void theLivePadFollowsTheReading() {
        PadState busy = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f).with(PadState.LEFT_X, 0.9f).press(PadState.A, true)
                .press(PadState.DPAD_UP, true).press(PadState.LB, true);
        BufferedImage rest = PadRender.still(PadState.rest(), null, W, H), moved = PadRender.still(busy, null, W, H);
        assertTrue(differ(rest, moved) > 500, "the live pad moves with the reading: " + differ(rest, moved));
        assertNotNull(PadRender.still(null, null, W, H), "no pad: at rest");
    }
}
