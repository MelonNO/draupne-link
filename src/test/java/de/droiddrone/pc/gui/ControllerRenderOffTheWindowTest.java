package de.droiddrone.pc.gui;

import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7 night (builder S1's real-window runs, a TX16S plugged in): ROVER > CALIBRATION... held the window 565 - 695 ms
 * and the drone's calibration 327 - 448 ms - the 3D TX16S was rendered inside its paint, on the window's thread, and
 * again on every paint while the sticks moved. As the pad's (PadRenderOffTheWindowTest): the window's thread only draws
 * the last finished picture, the render runs on a thread of its own, the newest reading wins, and a picture for a person
 * (print, the static pictures) is still made at once.
 */
class ControllerRenderOffTheWindowTest {
    static final int W = 560, H = 600;
    /** A paint that only draws a finished picture takes a few ms; the render alone took 300 - 700 ms cold on this PC. */
    static final long PAINT_BOUND_MS = 150;

    /** What the main window has drawn long before a calibration opens: drawn once here, so only the radio is cold. */
    private static void warmWindow() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage img = new BufferedImage(W, 40, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = Theme.smooth(img.createGraphics());
            g.setFont(Theme.headingFont(12f)); // the calibration window's own labels measure it while it lays out
            g.getFontMetrics().stringWidth("STEP 1 OF 9");
            g.setColor(new java.awt.Color(0, 0, 0, 190));
            g.fillRoundRect(2, 2, W - 4, 30, 8, 8);
            g.setColor(Theme.ACCENT);
            g.drawString("ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789 -,.()+%", 4, 20);
            g.setStroke(new java.awt.BasicStroke(3f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double(0, 0, 30, 10));
            g.setPaint(new java.awt.RadialGradientPaint(20f, 20f, 20f, new float[]{0f, 1f},
                    new java.awt.Color[]{new java.awt.Color(0, 0, 0, 170), new java.awt.Color(0, 0, 0, 0)}));
            g.fill(new java.awt.geom.Ellipse2D.Double(0, 0, 40, 20));
            g.drawImage(new BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB), 0, 0, null);
            g.dispose();
        });
    }

    private static BufferedImage paint(ControllerRender r) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        r.paintComponent(g);
        g.dispose();
        return img;
    }

    /** A printed picture (the shots' way): made at once, on the caller's thread. */
    private static BufferedImage print(ControllerRender r) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        r.printAll(g);
        g.dispose();
        return img;
    }

    @Test
    void aColdRadioIsNotRenderedOnTheWindowsThreadAndItsPaintReturnsAtOnce() throws Exception {
        warmWindow();
        List<Thread> renders = new CopyOnWriteArrayList<>();
        ControllerRender[] r = {null};
        Thread[] edt = {null};
        long[] took = {0};
        SwingUtilities.invokeAndWait(() -> {
            edt[0] = Thread.currentThread();
            r[0] = new ControllerRender();
            r[0].renderWatch = renders::add;
            r[0].setSize(W, H);
            long t0 = System.nanoTime();
            paint(r[0]);
            took[0] = (System.nanoTime() - t0) / 1_000_000;
        });
        assertFalse(renders.contains(edt[0]), "the radio rendered on the window's thread (its paint took " + took[0] + " ms)");
        assertTrue(took[0] < PAINT_BOUND_MS, "the window's thread held " + took[0] + " ms by the radio's first paint");
        Waits.waitFor(() -> r[0].pictureReady(), 15_000, "the radio's first picture");
        assertFalse(renders.isEmpty(), "rendered");
        for (Thread t : renders) assertNotSame(edt[0], t, "never on the window's thread");
        BufferedImage[] shown = {null};
        SwingUtilities.invokeAndWait(() -> shown[0] = paint(r[0]));
        assertTrue(PadRenderTest.covered(shown[0]) > W * H / 10, "the picture drawn once it is there: " + PadRenderTest.covered(shown[0]));
    }

    @Test
    void aBurstOfStickReadingsIsNotRenderedOnTheCallingThreadAndTheNewestIsShown() throws Exception {
        warmWindow();
        List<Thread> renders = new CopyOnWriteArrayList<>();
        List<Long> renderAt = new CopyOnWriteArrayList<>();
        ControllerRender[] r = {null};
        Thread[] edt = {null};
        SwingUtilities.invokeAndWait(() -> {
            edt[0] = Thread.currentThread();
            r[0] = new ControllerRender();
            r[0].renderWatch = t -> {
                renders.add(t);
                renderAt.add(System.nanoTime());
            };
            r[0].setSize(W, H);
            r[0].show(ControllerRender.Show.LIVE);
            r[0].holdClock(0); // each reading taken in full at once (no easing): the newest is a picture of its own
        });
        int burst = 30;
        long[] slowest = {0};
        float last = 0;
        for (int i = 0; i < burst; i++) { // the pilot's sticks: a new reading at each paint, as fast as the window paints
            float v = -1f + 2f * i / (burst - 1);
            last = v;
            SwingUtilities.invokeAndWait(() -> {
                r[0].setLive(v, v, -v, v);
                long t0 = System.nanoTime();
                paint(r[0]);
                slowest[0] = Math.max(slowest[0], (System.nanoTime() - t0) / 1_000_000);
            });
        }
        long burstEnd = System.nanoTime();
        assertFalse(renders.contains(edt[0]), "the burst rendered on the window's thread: " + renders.size() + " renders, slowest paint " + slowest[0] + " ms");
        assertTrue(slowest[0] < PAINT_BOUND_MS, "a paint during the burst held the window's thread " + slowest[0] + " ms");
        // the newest reading as a printed picture of another radio (made at once): what the window draws soon after
        float v = last;
        BufferedImage[] want = {null};
        SwingUtilities.invokeAndWait(() -> {
            ControllerRender p = new ControllerRender();
            p.setSize(W, H);
            p.show(ControllerRender.Show.LIVE);
            p.holdClock(0);
            p.setLive(v, v, -v, v);
            want[0] = print(p);
        });
        Waits.waitForOnSwing(() -> PadRenderTest.differ(paint(r[0]), want[0]) == 0, 15_000, "the newest reading's picture drawn");
        for (Thread t : renders) assertNotSame(edt[0], t, "never on the window's thread");
        long after = renderAt.stream().filter(t -> t > burstEnd).count();
        assertTrue(after <= 2, "no queue of old readings: " + after + " renders after the burst (of " + renders.size() + ")");
    }

    @Test
    void aPictureForAPersonHasTheRadioAtOnce() throws Exception {
        BufferedImage[] img = {null};
        SwingUtilities.invokeAndWait(() -> {
            ControllerRender r = new ControllerRender();
            r.setSize(W, H);
            img[0] = print(r); // the shots' way (RoverCalibrationWindowShotsTest): print, not the screen
        });
        assertTrue(PadRenderTest.covered(img[0]) > W * H / 10, "the radio in a printed picture: " + PadRenderTest.covered(img[0]));
    }
}
