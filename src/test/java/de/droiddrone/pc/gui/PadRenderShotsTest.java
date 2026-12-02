package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Round 4's look check without a screen: the new pad (PadRender) offscreen to PNG in the folder DRAUPNE_SHOTS names,
 * on the window's background, beside the TX16S as the drone calibration draws it. Nothing written without it.
 */
class PadRenderShotsTest {
    static void save(BufferedImage img, Path file) throws Exception {
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(Theme.BG);
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        g.drawImage(img, 0, 0, null);
        g.dispose();
        Files.createDirectories(file.getParent());
        ImageIO.write(out, "png", file.toFile());
    }

    static PadState busy() {
        return PadState.rest().with(PadState.RIGHT_TRIGGER, 1f).with(PadState.LEFT_TRIGGER, 0.5f).with(PadState.LEFT_X, 0.9f)
                .with(PadState.RIGHT_Y, -0.9f).press(PadState.A, true).press(PadState.Y, true).press(PadState.DPAD_UP, true)
                .press(PadState.LB, true).press(PadState.MENU, true);
    }

    @Test
    void thePadFromEachCameraAtRestAndMoved() throws Exception {
        Path d = RoverCalibrationShotsTest.dir();
        javax.swing.SwingUtilities.invokeAndWait(Theme::install);
        int w = 560, h = 600;
        save(PadRender.frame(PadRender.Act.REST, 0, w, h), d.resolve("M-pad3d-rest.png"));
        save(PadRender.frame(new PadRender.Act(PadRender.Control.STEER, 1, 0, "STEER  RIGHT"), 1500, w, h), d.resolve("M-pad3d-steer-right.png"));
        save(PadRender.frame(new PadRender.Act(PadRender.Control.RT, 1, 0, "RT  FULLY IN"), 1500, w, h), d.resolve("M-pad3d-rt-in.png"));
        save(PadRender.frame(new PadRender.Act(PadRender.Control.RT, 1, 0, "RT  FULLY IN"), 0, w, h), d.resolve("M-pad3d-rt-out.png"));
        save(PadRender.frame(new PadRender.Act(PadRender.Control.LB, 1, 0, "LB  (ZOOM OUT)"), 1500, w, h), d.resolve("M-pad3d-lb.png"));
        save(PadRender.frame(new PadRender.Act(PadRender.Control.A, 1, 0, "PRESS A  (LIGHTS)"), 1500, w, h), d.resolve("M-pad3d-a.png"));
        save(PadRender.frame(new PadRender.Act(PadRender.Control.DUP, 1, 0, "D-PAD UP  (CAMERA FORWARD)"), 1500, w, h), d.resolve("M-pad3d-dup.png"));
        save(PadRender.still(busy(), null, w, h), d.resolve("M-pad3d-live-busy.png"));
        save(PadRender.still(PadState.rest(), new double[]{60, 0, 1.2, 0, 4, -2}, w, h), d.resolve("M-pad3d-top-rest.png"));
        save(PadRender.still(busy(), new double[]{60, 0, 1.2, 0, 4, -2}, w, h), d.resolve("M-pad3d-top-busy.png"));
        save(PadRender.still(busy(), new double[]{10, 35, 1, 0, 0, -2}, w, h), d.resolve("M-pad3d-side-busy.png"));
        PadState pulled = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f).with(PadState.LEFT_TRIGGER, -1f);
        PadRender.Act rt = new PadRender.Act(PadRender.Control.RT, 1, 0, "RT");
        save(PadRender.view(rt, 0, new double[]{5, -90, 1.5, 5.8, 3, -4}, w, h), d.resolve("M-pad3d-x-side-rest.png"));
        save(PadRender.view(rt, 1500, new double[]{5, -90, 1.5, 5.8, 3, -4}, w, h), d.resolve("M-pad3d-x-side-pulled.png"));
        save(PadRender.view(rt, 0, new double[]{150, 0, 1.3, 0, 3, -4}, w, h), d.resolve("M-pad3d-x-back.png"));
        save(PadRender.still(PadState.rest(), new double[]{20, 0, 3.2, -2.7, -0.9, -1.5}, w, h), d.resolve("M-pad3d-x-dpad.png"));
        save(PadRender.still(PadState.rest(), new double[]{24, 0, 2.0, -3.5, 1.5, -1}, w, h), d.resolve("M-pad3d-x-stick.png"));
        save(PadRender.still(PadState.rest(), new double[]{20, 0, 3.2, 5.6, 2.5, -1.5}, w, h), d.resolve("M-pad3d-x-buttons.png"));
        // the sheet: the TX16S as the drone calibration draws it, the pad as the rover's will
        BufferedImage tx = ControllerRender.frame(ControllerRender.Show.REST, -1, 0, w, h);
        BufferedImage pad = PadRender.frame(PadRender.Act.REST, 0, w, h);
        BufferedImage sheet = new BufferedImage(2 * w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sheet.createGraphics();
        g.drawImage(tx, 0, 0, null);
        g.drawImage(pad, w, 0, null);
        g.setColor(new Color(255, 255, 255, 40));
        g.drawLine(w, 0, w, h);
        g.dispose();
        save(sheet, d.resolve("M-sheet-tx16s-and-pad.png"));
    }
}
