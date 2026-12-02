package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Round 3's look check without a screen: the rover calibration's pictures rendered offscreen to PNG in the folder
 * DRAUPNE_SHOTS names (nothing is shown, nothing written without it), for a person to look at.
 */
class RoverCalibrationShotsTest {
    static Path dir() {
        String d = System.getenv("DRAUPNE_SHOTS");
        Assumptions.assumeTrue(d != null && !d.isBlank(), "DRAUPNE_SHOTS not set");
        return Path.of(d);
    }

    static void shoot(JComponent c, int w, int h, Color bg, Path file) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        SwingUtilities.invokeAndWait(() -> {
            c.setSize(w, h);
            c.doLayout();
            Graphics2D g = img.createGraphics();
            g.setColor(bg);
            g.fillRect(0, 0, w, h);
            c.printAll(g);
            g.dispose();
        });
        Files.createDirectories(file.getParent());
        ImageIO.write(img, "png", file.toFile());
    }

    @Test
    void theDrawnPadAtRestAndInUse() throws Exception {
        Path d = dir();
        SwingUtilities.invokeAndWait(Theme::install);
        PadView v = new PadView();
        v.setModel(null);
        v.setState(PadState.rest());
        shoot(v, 640, 520, Theme.BG, d.resolve("M-pad-drawn-rest.png"));
        PadState busy = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.6f).with(PadState.LEFT_X, 0.9f).with(PadState.RIGHT_Y, -0.8f)
                .press(PadState.A, true).press(PadState.Y, true).press(PadState.MENU, true).press(PadState.DPAD_UP, true).press(PadState.LB, true);
        v.setState(busy);
        shoot(v, 640, 520, Theme.BG, d.resolve("M-pad-drawn-busy.png"));
        v.setState(null);
        shoot(v, 640, 520, Theme.BG, d.resolve("M-pad-drawn-none.png"));
    }

    /** A busy test picture: stripes, blocks and text, to see the window's edges against. */
    static BufferedImage busy(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        for (int y = 0; y < h; y += 40) {
            for (int x = 0; x < w; x += 40) {
                g.setColor(new Color((x * 7 + y * 3) % 256, (x * 3 + y * 5) % 256, (x + y * 11) % 256));
                g.fillRect(x, y, 40, 40);
            }
        }
        g.setColor(Color.WHITE);
        for (int i = 0; i < 30; i++) g.drawString("TEST PICTURE " + i, (i * 97) % w, (i * 53) % h);
        g.dispose();
        return img;
    }

    /** A window's content as it lays itself out (pack), centred on a canvas. */
    static void shootWindow(javax.swing.JDialog d, int w, int h, BufferedImage bg, Path file) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        SwingUtilities.invokeAndWait(() -> {
            Graphics2D g = img.createGraphics();
            g.drawImage(bg, 0, 0, null);
            java.awt.Container c = d.getContentPane();
            java.awt.Dimension p = c.getPreferredSize();
            c.setSize(Math.min(p.width, w), Math.min(p.height, h));
            layout(c);
            g.translate((w - c.getWidth()) / 2, (h - c.getHeight()) / 2);
            c.printAll(g);
            g.dispose();
        });
        Files.createDirectories(file.getParent());
        ImageIO.write(img, "png", file.toFile());
    }

    static void layout(java.awt.Component c) {
        c.doLayout();
        if (c instanceof java.awt.Container k) for (java.awt.Component x : k.getComponents()) layout(x);
    }

    @Test
    void theRoverCalibrationWindow() throws Exception {
        Path d = dir();
        SwingUtilities.invokeAndWait(Theme::install);
        BufferedImage grey = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = grey.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, 1920, 1080);
        g.dispose();
        RoverCalibrationTest.Sticks sticks = new RoverCalibrationTest.Sticks(RoverCalibrationTest.PAD,
                new de.droiddrone.pc.Joystick.State(new float[]{0.7f, 0, 0, 0.6f, -1, 0.4f}, new boolean[]{false, false, true, false, false, false, false, false}));
        javax.swing.JDialog[] w = {null};
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog dlg = new RoverControlsDialog(null, RoverCalibration.standalone(de.droiddrone.pc.rover.RoverSettings.inMemory(),
                    sticks::getSnapshot, () -> false), null);
            dlg.padView.setModel(null);
            dlg.tickForTests();
            w[0] = dlg;
        });
        shootWindow(w[0], 1280, 720, grey, d.resolve("M-rover-calibration-1280-grey.png"));
        shootWindow(w[0], 1920, 1080, busy(1920, 1080), d.resolve("M-rover-calibration-1920-busy.png"));
        SwingUtilities.invokeAndWait(() -> ((RoverControlsDialog) w[0]).padView.setModel(PadModel.loaded()));
        shootWindow(w[0], 1280, 720, grey, d.resolve("M-rover-calibration-3d-1280-grey.png"));
        shootWindow(w[0], 1920, 1080, busy(1920, 1080), d.resolve("M-rover-calibration-3d-1920-busy.png"));
        SwingUtilities.invokeAndWait(w[0]::dispose);
    }

    /** The pilot's 3D pad at a few view angles, at rest and in use (the angle is chosen by looking). */
    @Test
    void the3dPadAtSomeAngles() throws Exception {
        Path d = dir();
        SwingUtilities.invokeAndWait(Theme::install);
        PadModel m = PadModel.loaded();
        org.junit.jupiter.api.Assertions.assertNotNull(m, "the model reads");
        PadState busy = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.6f).with(PadState.LEFT_X, 0.9f).with(PadState.RIGHT_Y, -0.8f)
                .press(PadState.A, true).press(PadState.Y, true).press(PadState.MENU, true).press(PadState.DPAD_UP, true).press(PadState.LB, true);
        String angles = System.getenv().getOrDefault("DRAUPNE_PAD_TILTS", "-38");
        for (String a : angles.split(",")) {
            PadModel.tiltDeg = Double.parseDouble(a.trim());
            for (boolean used : new boolean[]{false, true}) {
                BufferedImage img = new BufferedImage(640, 440, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                g.setColor(Theme.BG);
                g.fillRect(0, 0, 640, 440);
                long t0 = System.nanoTime();
                m.paint(g, 0, 0, 640, 440, used ? busy : PadState.rest());
                long ms = (System.nanoTime() - t0) / 1_000_000;
                g.setColor(Color.WHITE);
                g.drawString("tilt " + a + ", " + m.triangles() + " triangles, " + ms + " ms", 8, 16);
                g.dispose();
                ImageIO.write(img, "png", d.resolve("M-pad-3d-tilt" + a.trim() + (used ? "-busy" : "-rest") + ".png").toFile());
            }
        }
        PadModel.tiltDeg = 45;
    }
}
