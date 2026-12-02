package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.PadCalibrationWizard;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4: the rover calibration as the drone's - it opens on "Check and save" with CALIBRATE; on the TX16S CALIBRATE
 * runs every step (the main ones, then the switches and STOP) with no frames throughout, the first a centred one, only
 * on a rover known disarmed, each control taken as held, FINISH only with ARM off and the throttle at stop; on the Xbox
 * pad CALIBRATE runs the pad's steps under the same rules and FINISH keeps them; opened again it shows them and FINISH
 * changes nothing. Never shown.
 */
class RoverCalibrationWindowTest {
    @Test
    void theTx16sOpensOnTheCheckAndCalibrateRunsEveryStep() throws Exception {
        RoverControlsDialogTest t = new RoverControlsDialogTest();
        Map<String, String> file = new HashMap<>();
        t.driving.settings(new RoverSettings(file::get, file::putAll));
        t.driving.drive().onRoverState(RoverControlsDialogTest.disarmed());
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, t.driving);
            try {
                t.radio(d);
                assertEquals(RoverControlsDialog.Mode.RADIO, d.mode());
                assertEquals("Check and save", d.titleText(), "opens on its last page");
                assertTrue(d.calibrateOffered());
                assertFalse(t.driving.learning(), "nothing learnt by opening it");
                d.calibrate();
                assertTrue(t.driving.learning());
                assertEquals("Steer right", d.titleText());
                assertEquals(1500, t.radio(d).frame()[3], "R4-5: a centred frame first");
                t.axes[0] = 1f;
                assertNull(t.radio(d).frame(), "no frames while it learns");
                d.nextStep(true);
                t.axes[0] = 0;
                t.radio(d);
                t.axes[2] = 1f;
                t.radio(d);
                d.nextStep(true);
                t.radio(d);
                t.axes[4] = 1f; // ARM
                t.radio(d);
                d.nextStep(true);
                t.radio(d);
                t.buttons[3] = true; // MANUAL / SPEED
                t.radio(d);
                d.nextStep(true);
                d.nextStep(false); // camera, zoom: none
                d.nextStep(false);
                d.nextStep(false);
                assertTrue(t.driving.learning(), "CALIBRATE goes on into the switches: still no frames");
                assertEquals("Front diff switch", d.titleText());
                t.radio(d);
                t.axes[6] = 0.3f; // half way: not held yet
                t.radio(d);
                assertFalse(d.nextEnabled(), "R4-4: a control counts only as held");
                t.axes[6] = 1f;
                t.radio(d);
                assertTrue(d.nextEnabled());
                d.nextStep(true);
                d.nextStep(false); // rear diff
                d.nextStep(false); // lights
                assertEquals("STOP control", d.titleText());
                assertTrue(t.driving.learning());
                d.nextStep(false);
                assertFalse(t.driving.learning(), "done: the radio may drive again");
                assertEquals("Check and save", d.titleText());
                assertTrue(d.switchesText().contains("FRONT DIFF axis 7"), d.switchesText());
                t.radio(d);
                assertFalse(d.saveEnabled(), "ARM reads ARMED: no FINISH");
                t.axes[4] = -1f;
                t.axes[2] = 0;
                t.radio(d);
                assertTrue(d.saveEnabled(), d.statusText());
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        assertTrue(file.get(RadioControls.KEY).startsWith("steer=a0+;throttle=a2+;arm=a4+;speed=b3+"), file.get(RadioControls.KEY));
        assertFalse(t.driving.learning());
    }

    @Test
    void calibrateIsRefusedOnARoverNotKnownDisarmed() throws Exception {
        RoverControlsDialogTest t = new RoverControlsDialogTest();
        t.driving.settings(RoverSettings.inMemory());
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, t.driving);
            try {
                t.radio(d);
                d.calibrate();
                assertFalse(t.driving.learning(), "no word from the rover: no steps");
                assertTrue(d.promptText().startsWith("LEARN: no word from the rover"), d.promptText());
                assertEquals("Check and save", d.titleText());
            } finally {
                d.dispose();
            }
        });
    }

    /** A pad and nothing else, its reading set by the test; the rover's rules as RoverDriving's. */
    static final class PadOnly implements RoverControlsDialog.Source {
        final RoverSettings settings;
        PadState pad = PadState.rest();
        boolean learning;
        String refused;

        PadOnly(RoverSettings settings) {
            this.settings = settings;
        }

        public RoverSettings settings() {
            return settings;
        }

        public Joystick.State radioState() {
            return null;
        }

        public Joystick.Info radioDevice() {
            return null;
        }

        public String learnRefused() {
            return refused;
        }

        public void learning(boolean on) {
            learning = on;
        }

        public PadState padState() {
            return pad;
        }
    }

    long now = 50_000;

    void hold(RoverControlsDialog d, PadOnly s, PadState p, long ms) {
        s.pad = p;
        for (long k = 0; k <= ms; k += 20) d.padTickForTests(now += 20);
    }

    @Test
    void thePadOpensOnTheCheckCalibratesAndFinishKeepsIt() throws Exception {
        Map<String, String> file = new HashMap<>();
        RoverSettings settings = new RoverSettings(file::get, file::putAll);
        PadOnly s = new PadOnly(settings);
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, s, null);
            try {
                assertEquals(RoverControlsDialog.Mode.PAD, d.mode());
                assertEquals("Check and save", d.titleText());
                assertTrue(d.padWizard().isEmpty(), "nothing saved: nothing to show yet");
                s.refused = "disarm the rover first";
                d.startPadSteps();
                assertFalse(s.learning, "R4-5: not on an armed rover");
                assertFalse(d.padSteps());
                s.refused = null;
                d.startPadSteps();
                assertTrue(s.learning, "no frames while the pad's steps run");
                assertEquals("Steer right", d.titleText());
                PadState r = PadState.rest();
                hold(d, s, r.with(PadState.LEFT_X, 1f), 500);
                hold(d, s, r.with(PadState.LEFT_X, -1f), 500);
                hold(d, s, r, 700);
                d.padWizard().next(now);
                for (int trig : new int[]{PadState.RIGHT_TRIGGER, PadState.LEFT_TRIGGER}) {
                    hold(d, s, r.with(trig, 1f), 500);
                    hold(d, s, r, 400);
                }
                for (float[] cam : new float[][]{{PadState.RIGHT_X, 1}, {PadState.RIGHT_X, -1}, {PadState.RIGHT_Y, -1}, {PadState.RIGHT_Y, 1}}) {
                    hold(d, s, r.with((int) cam[0], cam[1]), 500);
                }
                while (d.padWizard().step().kind() == PadCalibrationWizard.Kind.BUTTON) {
                    assertTrue(s.learning, "no frames until the last button");
                    hold(d, s, r.press(d.padWizard().step().index(), true), 100);
                    hold(d, s, r, 40);
                }
                assertFalse(s.learning, "done: the pad may drive again");
                assertEquals("Check and save", d.titleText());
                assertTrue(d.padWizard().allPass(), d.padWizard().verdicts().toString());
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        String saved = file.get(PadCalibrationWizard.KEY);
        assertNotNull(saved, "FINISH keeps the pad's calibration");
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog again = new RoverControlsDialog(null, new PadOnly(settings), null);
            try {
                assertEquals("Check and save", again.titleText(), "opened again: on the check");
                assertTrue(again.padWizard().isCheckingSaved());
                assertFalse(again.padWizard().isEmpty(), "showing what was saved");
                again.saveAll();
            } finally {
                again.dispose();
            }
        });
        assertEquals(saved, file.get(PadCalibrationWizard.KEY), "FINISH with nothing recalibrated changes nothing");
    }
}
