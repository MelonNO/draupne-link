package de.droiddrone.pc.gui;

import de.droiddrone.pc.AxisCalibration;
import de.droiddrone.pc.CalibrationWizard;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4 (the pilot: "Make both controller calibration ... start with the last step ... 'Check and save' and add a
 * button for the user to calibrate"): with a calibration saved, the drone's calibration opens on "Check and save"
 * showing it, FINISH there writes back exactly what was saved, CALIBRATE starts the steps from the first; with none
 * saved it starts on the first step as before. The steps themselves are unchanged (CalibrationWizardTest). Never shown.
 */
class CalibrationCheckFirstTest {
    static final String[] SAVED = {"axis0", "axis1", "-axis3", "axis2", "button4", "axis5", null, null};
    static final Map<Integer, AxisCalibration> CAL = Map.of(0, new AxisCalibration(-0.98f, 0.01f, 0.97f), 1, new AxisCalibration(-1f, 0f, 1f),
            2, new AxisCalibration(-0.9f, -0.05f, 0.95f), 3, new AxisCalibration(-1f, 0.02f, 1f), 5, new AxisCalibration(-1f, 0f, 1f));

    @Test
    void theWizardOpensOnTheCheckAndFinishChangesNothing() {
        CalibrationWizard w = CalibrationWizard.checking(8, 24, new de.droiddrone.pc.setup.ModeSwitch.Purpose[0], SAVED, CAL);
        assertEquals(CalibrationWizard.StepKind.SUMMARY, w.getStep().kind(), "opens on Check and save");
        assertEquals("Check and save", w.getStep().title());
        assertTrue(w.isCheckingSaved());
        Map<String, String> r = w.result();
        assertEquals("-axis3", r.get("yaw"), "the saved sources as they are (inverted kept)");
        assertEquals("button4", r.get("aux1"));
        assertEquals("", r.get("aux3"), "a spare left empty stays empty");
        assertEquals("-0.9800", r.get("axis0.min"));
        assertEquals("0.0100", r.get("axis0.center"));
        assertEquals("0.9500", r.get("axis2.max"));
        w.back();
        assertEquals(CalibrationWizard.StepKind.SUMMARY, w.getStep().kind(), "no BACK: nothing before it was done here");
        assertEquals(CalibrationWizard.StepKind.RANGE, new CalibrationWizard(8, 24).getStep().kind(), "the steps start as before");
    }

    @Test
    void theDialogOffersCalibrateAndStartsTheStepsFromTheFirst() throws Exception {
        Joystick.Info radio = new Joystick.Info(2, "EdgeTX Radiomaster TX16S Joystick", "tx");
        Joystick.State rest = new Joystick.State(new float[8], new boolean[24]);
        JoystickService service = new JoystickService("", 50) {
            @Override
            public Snapshot getSnapshot() {
                return new Snapshot(java.util.List.of(radio), radio, rest);
            }
        };
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            CalibrationDialog d = CalibrationDialog.forTests(service, radio, rest, new de.droiddrone.pc.setup.ModeSwitch.Purpose[0], SAVED, CAL);
            try {
                d.tickForTests();
                assertEquals(CalibrationWizard.StepKind.SUMMARY, d.wizardForTests().getStep().kind());
                assertTrue(d.calibrateOffered(), "CALIBRATE on the check");
                assertEquals("-axis3", d.resultForTests().get("yaw"), "FINISH: what was saved");
                d.startSteps();
                d.tickForTests();
                assertEquals(CalibrationWizard.StepKind.RANGE, d.wizardForTests().getStep().kind(), "CALIBRATE: from the first step");
                assertFalse(d.calibrateOffered(), "not on a step");
            } finally {
                d.dispose();
            }
            CalibrationDialog fresh = CalibrationDialog.forTests(service, radio, rest, new de.droiddrone.pc.setup.ModeSwitch.Purpose[0], null, null);
            try {
                fresh.tickForTests();
                assertEquals(CalibrationWizard.StepKind.RANGE, fresh.wizardForTests().getStep().kind(), "nothing saved: the first step");
            } finally {
                fresh.dispose();
            }
        });
    }
}
