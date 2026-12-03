package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7 night (the rover walk, runs W-r1 / W-r2 / W-defects): ROVER > CALIBRATION... held the window 0.6 - 0.7 s -
 * the 3D pad was rendered inside its paint, on the window's thread, and again on every paint while the pilot moved a
 * control. Now the window's thread only draws the last finished picture: the render runs on a thread of its own, the
 * newest reading wins (no queue), and a picture for a person (print, the shots) is still made at once.
 */
class PadRenderOffTheWindowTest {
    static final int W = 560, H = 600;
    /** A paint that only draws a finished picture takes a few ms; the render alone took 600+ ms cold on this PC. */
    static final long PAINT_BOUND_MS = 150;

    /**
     * What the main window has drawn long before the calibration opens (its fonts, smooth shapes, a gradient, a picture):
     * drawn once here, so only the pad is cold.
     */
    private static void warmFonts() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage img = new BufferedImage(W, 40, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = Theme.smooth(img.createGraphics());
            g.setFont(Theme.headingFont(12f)); // the calibration window's own labels measure it while it lays out
            g.getFontMetrics().stringWidth("STEP 1 OF 20");
            g.setColor(new java.awt.Color(0, 0, 0, 190));
            g.fillRoundRect(2, 2, W - 4, 30, 8, 8);
            g.setColor(Theme.ACCENT);
            g.drawString("ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789 -,.()+%", 4, 20);
            g.setPaint(new java.awt.RadialGradientPaint(20f, 20f, 20f, new float[]{0f, 1f},
                    new java.awt.Color[]{new java.awt.Color(0, 0, 0, 170), new java.awt.Color(0, 0, 0, 0)}));
            g.fill(new java.awt.geom.Ellipse2D.Double(0, 0, 40, 20));
            g.drawImage(new BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB), 0, 0, null);
            g.dispose();
        });
    }

    private static BufferedImage paint(PadRender r) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        r.paintComponent(g);
        g.dispose();
        return img;
    }

    @Test
    void aColdPadIsNotRenderedOnTheWindowsThreadAndItsPaintReturnsAtOnce() throws Exception {
        warmFonts();
        List<Thread> renders = new CopyOnWriteArrayList<>();
        PadRender[] r = {null};
        Thread[] edt = {null};
        long[] took = {0};
        SwingUtilities.invokeAndWait(() -> {
            edt[0] = Thread.currentThread();
            r[0] = new PadRender();
            r[0].renderWatch = renders::add;
            r[0].setSize(W, H);
            long t0 = System.nanoTime();
            paint(r[0]);
            took[0] = (System.nanoTime() - t0) / 1_000_000;
        });
        assertFalse(renders.contains(edt[0]), "the pad rendered on the window's thread (its paint took " + took[0] + " ms)");
        assertTrue(took[0] < PAINT_BOUND_MS, "the window's thread held " + took[0] + " ms by the pad's first paint");
        // its first picture comes by itself, made elsewhere
        Waits.waitFor(() -> r[0].pictureReady(), 15_000, "the pad's first picture");
        assertFalse(renders.isEmpty(), "rendered");
        for (Thread t : renders) assertNotSame(edt[0], t, "never on the window's thread");
        BufferedImage shown = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        SwingUtilities.invokeAndWait(() -> {
            Graphics2D g = shown.createGraphics();
            r[0].paintComponent(g);
            g.dispose();
        });
        assertTrue(PadRenderTest.covered(shown) > W * H / 10, "the picture drawn once it is there: " + PadRenderTest.covered(shown));
    }

    @Test
    void aBurstOfReadingsIsNotRenderedOnTheCallingThreadAndTheNewestIsShown() throws Exception {
        warmFonts();
        List<Thread> renders = new CopyOnWriteArrayList<>();
        List<Long> renderAt = new CopyOnWriteArrayList<>();
        PadRender[] r = {null};
        Thread[] edt = {null};
        SwingUtilities.invokeAndWait(() -> {
            edt[0] = Thread.currentThread();
            r[0] = new PadRender();
            r[0].renderWatch = t -> {
                renders.add(t);
                renderAt.add(System.nanoTime());
            };
            r[0].setSize(W, H);
            r[0].show(PadRender.Act.LIVE);
            r[0].holdClock(0); // each reading taken in full at once (no easing): the newest is a picture of its own
        });
        int burst = 30;
        long[] slowest = {0};
        PadState last = null;
        for (int i = 0; i < burst; i++) { // the pilot's hands: a new reading at each paint, as fast as the window paints
            PadState s = PadState.rest().with(PadState.LEFT_X, -1f + 2f * i / (burst - 1)).with(PadState.RIGHT_TRIGGER, -1f + 2f * i / (burst - 1));
            last = s;
            SwingUtilities.invokeAndWait(() -> {
                r[0].setLive(s);
                long t0 = System.nanoTime();
                paint(r[0]);
                slowest[0] = Math.max(slowest[0], (System.nanoTime() - t0) / 1_000_000);
            });
        }
        long burstEnd = System.nanoTime();
        assertFalse(renders.contains(edt[0]), "the burst rendered on the window's thread: " + renders.size() + " renders, slowest paint " + slowest[0] + " ms");
        assertTrue(slowest[0] < PAINT_BOUND_MS, "a paint during the burst held the window's thread " + slowest[0] + " ms");
        // the window's timer paints on: the newest reading's picture is what is drawn soon after
        BufferedImage want = PadRender.still(last, null, W, H);
        Waits.waitForOnSwing(() -> PadRenderTest.differ(paint(r[0]), want) == 0, 15_000, "the newest reading's picture drawn");
        for (Thread t : renders) assertNotSame(edt[0], t, "never on the window's thread");
        long after = renderAt.stream().filter(t -> t > burstEnd).count();
        assertTrue(after <= 2, "no queue of old readings: " + after + " renders after the burst (of " + renders.size() + ")");
    }

    @Test
    void aPictureForAPersonHasThePadAtOnce() throws Exception {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        SwingUtilities.invokeAndWait(() -> {
            PadRender r = new PadRender();
            r.setSize(W, H);
            Graphics2D g = img.createGraphics();
            r.printAll(g); // the shots' way (RoverCalibrationWindowShotsTest): print, not the screen
            g.dispose();
        });
        assertTrue(PadRenderTest.covered(img) > W * H / 10, "the pad in a printed picture: " + PadRenderTest.covered(img));
    }
}
