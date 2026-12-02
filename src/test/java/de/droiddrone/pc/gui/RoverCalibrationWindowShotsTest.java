package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Round 4's look check without a screen: the rover calibration window (its Check and save and three steps, for the pad
 * and for the TX16S) and the drone's beside it, offscreen to PNG in the folder DRAUPNE_SHOTS names. Nothing written
 * without it; nothing shown.
 */
class RoverCalibrationWindowShotsTest {
    static final int W = 1320, H = 900;

    static void shoot(javax.swing.JDialog d, Path file) throws Exception {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        SwingUtilities.invokeAndWait(() -> {
            java.awt.Container c = d.getContentPane();
            c.setSize(W, H);
            RoverCalibrationShotsTest.layout(c);
            Graphics2D g = img.createGraphics();
            c.printAll(g);
            g.dispose();
        });
        Files.createDirectories(file.getParent());
        ImageIO.write(img, "png", file.toFile());
    }

    @Test
    void theWindowForThePadAndTheTx16s() throws Exception {
        Path dir = RoverCalibrationShotsTest.dir();
        SwingUtilities.invokeAndWait(Theme::install);
        Map<String, String> file = new HashMap<>();
        RoverCalibrationWindowTest.PadOnly pad = new RoverCalibrationWindowTest.PadOnly(new RoverSettings(file::get, file::putAll));
        RoverCalibrationWindowTest walk = new RoverCalibrationWindowTest();
        RoverControlsDialog[] d = {null};
        SwingUtilities.invokeAndWait(() -> {
            d[0] = new RoverControlsDialog(null, pad, null);
            d[0].stopTimerForTests();
        });
        shoot(d[0], dir.resolve("M-cal-pad-check-empty.png"));
        SwingUtilities.invokeAndWait(() -> {
            d[0].startPadSteps();
            d[0].holdPictures(1500);
        });
        shoot(d[0], dir.resolve("M-cal-pad-step1-steer.png"));
        SwingUtilities.invokeAndWait(() -> {
            PadState r = PadState.rest();
            walk.hold(d[0], pad, r.with(PadState.LEFT_X, 1f), 500);
            walk.hold(d[0], pad, r.with(PadState.LEFT_X, -1f), 500);
            walk.hold(d[0], pad, r.with(PadState.LEFT_X, 0.01f), 700);
            d[0].padWizard().next(walk.now);
            walk.hold(d[0], pad, r.with(PadState.RIGHT_TRIGGER, 0.4f), 40);
            d[0].holdPictures(1500);
        });
        shoot(d[0], dir.resolve("M-cal-pad-step4-rt.png"));
        SwingUtilities.invokeAndWait(() -> {
            PadState r = PadState.rest();
            walk.hold(d[0], pad, r.with(PadState.RIGHT_TRIGGER, 1f), 500);
            walk.hold(d[0], pad, r, 400);
            walk.hold(d[0], pad, r.with(PadState.LEFT_TRIGGER, 1f), 500);
            walk.hold(d[0], pad, r, 400);
            for (float[] cam : new float[][]{{PadState.RIGHT_X, 1}, {PadState.RIGHT_X, -1}, {PadState.RIGHT_Y, -1}, {PadState.RIGHT_Y, 1}}) {
                walk.hold(d[0], pad, r.with((int) cam[0], cam[1]), 500);
            }
            walk.hold(d[0], pad, r.press(PadState.LB, true), 60);
            walk.hold(d[0], pad, r, 40);
            walk.hold(d[0], pad, r.press(PadState.RB, true), 60);
            walk.hold(d[0], pad, r, 40);
            d[0].holdPictures(1500);
        });
        shoot(d[0], dir.resolve("M-cal-pad-step14-a.png"));
        SwingUtilities.invokeAndWait(() -> {
            PadState r = PadState.rest();
            while (d[0].padWizard().step().kind() == de.droiddrone.pc.rover.PadCalibrationWizard.Kind.BUTTON) {
                walk.hold(d[0], pad, r.press(d[0].padWizard().step().index(), true), 60);
                walk.hold(d[0], pad, r, 40);
            }
            walk.hold(d[0], pad, r.with(PadState.LEFT_X, 0.6f).with(PadState.RIGHT_TRIGGER, 0.5f).press(PadState.A, true), 40);
            d[0].holdPictures(0);
        });
        shoot(d[0], dir.resolve("M-cal-pad-check.png"));
        SwingUtilities.invokeAndWait(() -> d[0].dispose());

        // the TX16S driving a rover
        RoverControlsDialogTest t = new RoverControlsDialogTest();
        t.driving.settings(RoverSettings.inMemory());
        t.driving.drive().onRoverState(RoverControlsDialogTest.disarmed());
        SwingUtilities.invokeAndWait(() -> {
            d[0] = new RoverControlsDialog(null, t.driving);
            d[0].stopTimerForTests();
            t.radio(d[0]);
        });
        shoot(d[0], dir.resolve("M-cal-tx16s-check-empty.png"));
        SwingUtilities.invokeAndWait(() -> {
            d[0].calibrate();
            t.radio(d[0]);
            d[0].holdPictures(1500);
        });
        shoot(d[0], dir.resolve("M-cal-tx16s-step1-steer.png"));
        SwingUtilities.invokeAndWait(() -> {
            t.axes[0] = 1f;
            t.radio(d[0]);
            d[0].nextStep(true);
            t.axes[0] = 0;
            t.radio(d[0]);
            t.axes[2] = 1f;
            t.radio(d[0]);
            d[0].holdPictures(1500);
        });
        shoot(d[0], dir.resolve("M-cal-tx16s-step2-throttle.png"));
        SwingUtilities.invokeAndWait(() -> {
            d[0].nextStep(true);
            t.radio(d[0]);
            d[0].holdPictures(1500);
        });
        shoot(d[0], dir.resolve("M-cal-tx16s-step3-arm.png"));
        SwingUtilities.invokeAndWait(() -> {
            t.axes[4] = 1f;
            t.radio(d[0]);
            d[0].nextStep(true);
            t.buttons[3] = true;
            t.radio(d[0]);
            d[0].nextStep(true);
            for (int k = 0; k < 7; k++) d[0].nextStep(false);
            t.axes[4] = -1f;
            t.axes[2] = 0;
            t.axes[0] = 0.5f;
            t.radio(d[0]);
            d[0].holdPictures(0);
        });
        shoot(d[0], dir.resolve("M-cal-tx16s-check.png"));
        SwingUtilities.invokeAndWait(() -> d[0].dispose());
    }

    /** The drone's TX16S calibration as it opens now (round 4): on Check and save with the saved calibration, CALIBRATE offered. */
    @Test
    void theDronesOpensOnTheCheck() throws Exception {
        Path dir = RoverCalibrationShotsTest.dir();
        SwingUtilities.invokeAndWait(Theme::install);
        de.droiddrone.pc.Joystick.Info radio = new de.droiddrone.pc.Joystick.Info(2, "EdgeTX Radiomaster TX16S Joystick", "tx");
        float[] axes = new float[8];
        axes[0] = 0.4f;
        axes[2] = -0.6f;
        de.droiddrone.pc.Joystick.State st = new de.droiddrone.pc.Joystick.State(axes, new boolean[24]);
        de.droiddrone.pc.JoystickService service = new de.droiddrone.pc.JoystickService("", 50) {
            @Override
            public Snapshot getSnapshot() {
                return new Snapshot(java.util.List.of(radio), radio, st);
            }
        };
        CalibrationDialog[] d = {null};
        SwingUtilities.invokeAndWait(() -> {
            d[0] = CalibrationDialog.forTests(service, radio, st, new de.droiddrone.pc.setup.ModeSwitch.Purpose[0],
                    CalibrationCheckFirstTest.SAVED, CalibrationCheckFirstTest.CAL);
            d[0].tickForTests();
        });
        shoot(d[0], dir.resolve("M-cal-drone-check-first.png"));
        SwingUtilities.invokeAndWait(() -> d[0].dispose());
    }
}
