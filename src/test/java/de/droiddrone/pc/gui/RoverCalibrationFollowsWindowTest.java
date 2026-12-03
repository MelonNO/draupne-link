package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadCalibrationWizard;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7, the pilot (3 Dec): "Calibration must follow the button inputs. and not say the user pressed the wrong button."
 * The rover calibration window with the Xbox pad: CALIBRATE, then the controls in the pilot's own order - the window's
 * title follows the control he moves, nothing on it ever says or implies a wrong control, no controller's frames go
 * until every control is done, FINISH keeps a calibration that passes. Never shown.
 */
class RoverCalibrationFollowsWindowTest {
    static final PadState R = PadState.rest();
    long now = 80_000;
    /** Every title, prompt and footer line the window showed. */
    final List<String> shown = new ArrayList<>();

    void hold(RoverControlsDialog d, RoverCalibrationWindowTest.PadOnly s, PadState p, long ms) {
        s.pad = p;
        for (long k = 0; k <= ms; k += 20) {
            d.padTickForTests(now += 20);
            shown.add(d.titleText() + " | " + d.promptText() + " | " + d.statusText());
        }
    }

    @Test
    void thePictureAndTheListShowTheControlMoved() throws Exception {
        assertTrue(PadRender.available(), "the 3D pad reads");
        RoverCalibrationWindowTest.PadOnly s = new RoverCalibrationWindowTest.PadOnly(RoverSettings.inMemory());
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, s, null);
            try {
                d.stopTimerForTests();
                d.startPadSteps();
                hold(d, s, R, 40);
                assertFalse(d.padActShown().follow(), "nothing moved: the first not done acted out");
                assertEquals(PadRender.Control.STEER, d.padActShown().control());
                assertTrue(d.padListTexts().contains("STEERING: NEXT"), d.padListTexts().toString());
                assertEquals("Any order.", d.statusText());
                hold(d, s, R.with(PadState.RIGHT_TRIGGER, 0.3f), 60);
                assertTrue(d.padActShown().follow(), "RT moved: shown as it is held, lit");
                assertEquals(PadRender.Control.RT, d.padActShown().control());
                assertTrue(d.padListTexts().contains("RT  FORWARD: NOW"), d.padListTexts().toString());
                assertTrue(d.padListTexts().contains("STEERING: -"), d.padListTexts().toString());
                assertEquals("Next: STEER RIGHT", d.statusText(), "only a hint");
                hold(d, s, R.with(PadState.RIGHT_TRIGGER, 0.3f).press(PadState.MENU, true), 60);
                assertEquals(PadRender.Control.MENU, d.padActShown().control(), "MENU pressed too: the last one moved is shown");
                assertTrue(d.padListTexts().contains("RT  FORWARD: NOW"), "both followed: " + d.padListTexts());
                assertTrue(d.padListTexts().contains("MENU  ARM / DISARM (HOLD 1 S): NOW"), d.padListTexts().toString());
                assertTrue(s.learning, "MENU in the calibration arms nothing: no frames go");
                hold(d, s, R, 400);
                assertTrue(d.padListTexts().contains("MENU  ARM / DISARM (HOLD 1 S): DONE"), d.padListTexts().toString());
            } finally {
                d.dispose();
            }
        });
    }

    @Test
    void theWindowFollowsThePadInAnyOrderAndNeverSaysWrong() throws Exception {
        Map<String, String> file = new HashMap<>();
        RoverSettings settings = new RoverSettings(file::get, file::putAll);
        RoverCalibrationWindowTest.PadOnly s = new RoverCalibrationWindowTest.PadOnly(settings);
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, s, null);
            try {
                d.stopTimerForTests();
                d.startPadSteps();
                assertTrue(s.learning, "no frames while the pad's steps run");
                assertEquals("STEER RIGHT", d.titleText(), "nothing moved yet: the first not done");
                hold(d, s, R.with(PadState.RIGHT_TRIGGER, 0.3f), 60);
                assertEquals("THROTTLE: RT IN", d.titleText(), "RT moved while the steering was shown: RT is calibrated now");
                hold(d, s, R.with(PadState.RIGHT_TRIGGER, 1f), 60);
                assertEquals("RELEASE RT", d.titleText());
                hold(d, s, R, 400);
                assertEquals("STEER RIGHT", d.titleText(), "hands off: the first not done again");
                hold(d, s, R.press(PadState.Y, true), 60);
                assertEquals("PRESS Y", d.titleText());
                hold(d, s, R, 40);
                for (int k = PadCalibrationWizard.STEPS.size() - 1; k >= 0; k--) { // the other buttons, the last first
                    PadCalibrationWizard.Step st = PadCalibrationWizard.STEPS.get(k);
                    if (st.kind() != PadCalibrationWizard.Kind.BUTTON || st.index() == PadState.Y) continue;
                    hold(d, s, R.press(st.index(), true), 60);
                    assertEquals(st.title().toUpperCase(java.util.Locale.ROOT), d.titleText());
                    assertTrue(s.learning, "no frames until every control is done");
                    hold(d, s, R, 40);
                }
                hold(d, s, R.with(PadState.LEFT_TRIGGER, 1f), 100);
                hold(d, s, R, 400);
                for (long t = 0; t <= 1000; t += 20) { // the camera stick once round
                    double a = 2 * Math.PI * t / 1000.0;
                    hold(d, s, R.with(PadState.RIGHT_X, (float) Math.cos(a)).with(PadState.RIGHT_Y, (float) -Math.sin(a)), 0);
                }
                hold(d, s, R.with(PadState.LEFT_X, -1f), 100);
                hold(d, s, R.with(PadState.LEFT_X, 1f), 100);
                hold(d, s, R, 700);
                assertEquals("CENTRE THE STICKS", d.titleText());
                assertTrue(s.learning);
                d.padWizard().next(now);
                d.padTickForTests(now += 20);
                assertFalse(s.learning, "done: the pad may drive again");
                assertEquals("CHECK AND SAVE", d.titleText());
                assertTrue(d.padWizard().allPass(), d.padWizard().verdicts().toString());
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        for (String t : shown) {
            assertFalse(t.toLowerCase(java.util.Locale.ROOT).matches(".*\\b(wrong|instead|not that|that is)\\b.*"), "the window said: " + t);
        }
        String saved = file.get(PadCalibrationWizard.KEY);
        assertNotNull(saved, "FINISH keeps it");
        assertTrue(PadCalibrationWizard.checking(saved).allPass());
    }
}
