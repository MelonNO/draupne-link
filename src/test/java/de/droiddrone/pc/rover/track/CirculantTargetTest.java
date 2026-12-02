package de.droiddrone.pc.rover.track;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (T): the tracker on made-up pictures at the tracker's size (640 x 360): a textured patch moving over a moving,
 * noisy background; the zoom going from 1x to 2.5x; a short cover (0.33 s) - LOST while covered, found again after.
 */
class CirculantTargetTest {
    static final int W = 640, H = 360, N = 150;

    private static boolean on(CirculantTarget.Step s, double[] truth) {
        return Math.hypot(s.cx() - truth[0], s.cy() - truth[1]) < 0.3 * truth[2];
    }

    @Test
    void followsAMovingTargetOverAMovingNoisyBackground() {
        SyntheticScene scene = new SyntheticScene(W, H, 1);
        CirculantTarget t = new CirculantTarget();
        int onTarget = 0;
        double[] ms = new double[N - 1];
        for (int i = 0; i < N; i++) {
            // the rover drives and turns (the background pans up to 4 px a picture), the target moves on its own (5 px)
            double camX = 1000 + 90 * Math.sin(i / 25.0), camY = 500 + 30 * Math.sin(i / 17.0);
            double tx = 1000 + 130 * Math.sin(i / 30.0), ty = 500 + 60 * Math.cos(i / 22.0);
            GreyPicture p = scene.picture(camX, camY, 1, tx, ty, 24, false, i, i * 33L);
            double[] truth = scene.box(camX, camY, 1, tx, ty, 24);
            if (i == 0) {
                t.lock(p, truth[0], truth[1], truth[2]);
                continue;
            }
            long a = System.nanoTime();
            CirculantTarget.Step s = t.step(p);
            ms[i - 1] = (System.nanoTime() - a) / 1e6;
            assertFalse(s.lost(), "lost at picture " + i);
            if (on(s, truth)) onTarget++;
        }
        Arrays.sort(ms);
        System.out.printf(Locale.ROOT, "tracker step at %dx%d: median %.2f ms, 95 %% %.2f ms, on target %d of %d%n", W, H,
                ms[ms.length / 2], ms[(int) (ms.length * 0.95)], onTarget, N - 1);
        assertTrue(onTarget >= (N - 1) * 0.97, "on target " + onTarget + " of " + (N - 1));
        assertTrue(ms[ms.length / 2] < 5, "a step takes " + ms[ms.length / 2] + " ms");
    }

    @Test
    void keepsTheTargetWhileZoomingInAndTheBoxFollowsTheZoomItIsTold() {
        SyntheticScene scene = new SyntheticScene(W, H, 2);
        CirculantTarget t = new CirculantTarget();
        double toldZoom = 1;
        CirculantTarget.Step last = null;
        double[] truth = null;
        for (int i = 0; i < N; i++) {
            double zoom = 1 + 1.5 * Math.min(1, i / 120.0); // 1x to 2.5x in 4 s
            double tx = 1010, ty = 505; // just off the picture's centre
            GreyPicture p = scene.picture(1000, 500, zoom, tx, ty, 20, false, i, i * 33L);
            truth = scene.box(1000, 500, zoom, tx, ty, 20);
            if (i == 0) {
                t.lock(p, truth[0], truth[1], truth[2]);
                continue;
            }
            if (i % 30 == 0) { // the camera says its zoom once a second
                t.zoomed(zoom / toldZoom, W, H);
                toldZoom = zoom;
            }
            last = t.step(p);
            assertFalse(last.lost(), "lost at picture " + i);
            assertTrue(on(last, truth), "off the target at picture " + i + ": " + last + " truth " + Arrays.toString(truth));
        }
        assertEquals(truth[2], last.side(), truth[2] * 0.25, "the box's side at 2.5x");
    }

    @Test
    void aShortCoverIsLostThenFoundAgain() {
        SyntheticScene scene = new SyntheticScene(W, H, 3);
        CirculantTarget t = new CirculantTarget();
        int lostWhileCovered = 0, onAfter = 0, after = 0;
        boolean foundAgain = false;
        for (int i = 0; i < N; i++) {
            double camX = 1000 + i, tx = 950 + 2 * i, ty = 500 + 20 * Math.sin(i / 20.0);
            boolean covered = i >= 60 && i < 70; // 10 pictures, 0.33 s
            GreyPicture p = scene.picture(camX, 500, 1, tx, ty, 24, covered, i, i * 33L);
            double[] truth = scene.box(camX, 500, 1, tx, ty, 24);
            if (i == 0) {
                t.lock(p, truth[0], truth[1], truth[2]);
                continue;
            }
            CirculantTarget.Step s = t.step(p);
            if (covered && s.lost()) lostWhileCovered++;
            if (!covered && i < 60) assertFalse(s.lost(), "lost before the cover, picture " + i);
            if (i >= 70 && !s.lost()) foundAgain = true;
            if (i >= 75) {
                after++;
                if (on(s, truth) && !s.lost()) onAfter++;
            }
        }
        assertTrue(lostWhileCovered >= 8, "LOST in " + lostWhileCovered + " of the 10 covered pictures");
        assertTrue(foundAgain, "never found again");
        assertTrue(onAfter >= after * 0.95, "on target after the cover " + onAfter + " of " + after);
    }
}
