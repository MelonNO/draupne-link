package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static de.droiddrone.pc.rover.PadLayout.Control.button;
import static de.droiddrone.pc.rover.PadLayout.Control.stick;
import static de.droiddrone.pc.rover.PadLayout.Control.trigger;
import static de.droiddrone.pc.rover.PadLayout.Fn.*;
import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10 (the pilot: "if the user is prompted to stick right and they stick left. left is now right."): the pad's
 * calibration asks for each FUNCTION in a fixed order, and whatever fitting control the pilot moves or presses becomes
 * it - the same stick the other way: that axis reversed; another stick, trigger or button: moved there. A control that
 * cannot serve the function (a button for steering) is waited past in silence; a control taken from another function
 * leaves that one to be asked again; a control still held from the step before is not taken until let go. SKIP leaves a
 * function without a control, BACK redoes the last, DEFAULT LAYOUT puts today's layout back. Never a "wrong".
 */
class PadRemapWizardTest {
    long now = 1_000;
    final List<String> said = new ArrayList<>();

    void feed(PadCalibrationWizard w, PadState s, long ms) {
        for (long t = 0; t <= ms; t += 20) {
            w.update(s, now += 20);
            said.add(w.step().title() + " | " + w.step().hint());
        }
    }

    static PadState rest() {
        return PadState.rest();
    }

    /** Steering done as suggested and the centre taken. */
    void steerAndCentre(PadCalibrationWizard w) {
        feed(w, rest().with(LEFT_X, 1f), 100);
        feed(w, rest().with(LEFT_X, -1f), 100);
        feed(w, rest(), 700);
        assertTrue(w.canNext(now));
        w.next(now);
    }

    /** Accelerate and brake as suggested (RT, LT), each in and let go. */
    void triggers(PadCalibrationWizard w) {
        for (int t : new int[]{RIGHT_TRIGGER, LEFT_TRIGGER}) {
            feed(w, rest().with(t, 1f), 100);
            feed(w, rest(), 400);
        }
    }

    void camera(PadCalibrationWizard w) {
        for (float[] c : new float[][]{{RIGHT_X, 1}, {RIGHT_X, -1}, {RIGHT_Y, -1}, {RIGHT_Y, 1}}) {
            feed(w, rest().with((int) c[0], c[1]), 100);
            feed(w, rest(), 40);
        }
    }

    void press(PadCalibrationWizard w, int b) {
        feed(w, rest().press(b, true), 80);
        feed(w, rest(), 40);
    }

    @Test
    void theStickPushedTheOtherWayIsThatAxisReversed() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        assertEquals(STEER, w.step().fn());
        assertEquals("Steer right", w.step().title());
        feed(w, rest().with(LEFT_X, -1f), 100);
        assertEquals(stick(LEFT_X, -1), w.layout().get(STEER), "left is now right");
        assertEquals("Steer left", w.step().title());
        assertEquals(LEFT_X, w.step().index());
        assertEquals(1, w.step().way(), "steer left is now the stick to the right");
        feed(w, rest().with(LEFT_X, -1f), 300);
        assertEquals("Steer left", w.step().title(), "the same way again is no left end");
        feed(w, rest().with(LEFT_X, 1f), 100);
        assertEquals(PadCalibrationWizard.Kind.CENTRE, w.step().kind());
    }

    @Test
    void theOtherStickTakesTheSteeringAndTheCameraIsAskedForItsOwnAgain() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        feed(w, rest().with(RIGHT_X, 1f), 100);
        assertEquals(stick(RIGHT_X, 1), w.layout().get(STEER));
        assertNull(w.layout().get(CAM_YAW), "the camera lost the right stick's X");
        feed(w, rest().with(RIGHT_X, -1f), 100);
        feed(w, rest(), 700);
        w.next(now);
        triggers(w);
        assertEquals(CAM_YAW, w.step().fn());
        assertTrue(w.step().hint().contains("NO CONTROL YET"), w.step().hint());
        feed(w, rest().with(LEFT_X, 1f), 100);
        assertEquals(stick(LEFT_X, 1), w.layout().get(CAM_YAW), "the left stick aims the camera now");
        assertEquals(stick(RIGHT_X, 1), w.layout().get(STEER), "a free axis: the steering keeps its own");
    }

    @Test
    void whatCannotServeAFunctionIsWaitedPastInSilence() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        feed(w, rest().press(A, true), 200);
        feed(w, rest().with(RIGHT_TRIGGER, 1f), 200);
        feed(w, rest(), 100);
        assertEquals("Steer right", w.step().title(), "a button, a trigger: nothing happens");
        assertEquals(PadLayout.DEFAULT, w.layout());
        assertTrue(w.step().hint().contains("A STICK"), w.step().hint());
        steerAndCentre(w);
        assertEquals(ACCELERATE, w.step().fn());
        assertTrue(w.step().hint().contains("A TRIGGER OR A STICK"), w.step().hint());
        feed(w, rest().press(B, true), 200);
        feed(w, rest(), 60);
        assertEquals(ACCELERATE, w.step().fn(), "no throttle on a button");
        assertEquals(PadLayout.DEFAULT, w.layout());
    }

    @Test
    void aButtonPressedBecomesTheFunctionAndTheOneThatLostItIsAskedAgain() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        steerAndCentre(w);
        triggers(w);
        camera(w);
        assertEquals(ZOOM_IN, w.step().fn());
        press(w, RB);
        press(w, LB);
        press(w, MENU);
        press(w, VIEW);
        assertEquals(TRACK, w.step().fn());
        feed(w, rest().press(B, true), 80);
        assertEquals(TRACK, w.step().fn(), "not taken while still held");
        feed(w, rest(), 40);
        assertEquals(PadState.B, w.layout().button(TRACK), "asked for TRACK, pressed B: B is TRACK");
        assertNull(w.layout().get(REAR_DIFF));
        press(w, X);
        assertEquals(REAR_DIFF, w.step().fn());
        assertTrue(w.step().hint().contains("NO CONTROL YET"), w.step().hint());
        press(w, RB); // the zoom's: taken over
        assertEquals(PadState.RB, w.layout().button(REAR_DIFF));
        assertNull(w.layout().get(ZOOM_IN));
        assertEquals(ZOOM_IN, w.step().fn(), "the zoom lost RB: asked again next");
        press(w, A);
        assertEquals(PadState.A, w.layout().button(ZOOM_IN));
        assertEquals(LIGHTS, w.step().fn(), "then on where it was");
    }

    @Test
    void aControlStillHeldFromTheStepBeforeIsTakenOnlyOnceLetGo() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        steerAndCentre(w);
        triggers(w);
        feed(w, rest().with(RIGHT_X, 1f), 100);
        feed(w, rest().with(RIGHT_X, -1f), 100);
        assertEquals(CAM_PITCH, w.step().fn(), "camera up asked, the right stick still held left");
        feed(w, rest().with(RIGHT_X, -1f), 2000);
        assertEquals(CAM_PITCH, w.step().fn());
        assertEquals(stick(RIGHT_X, 1), w.layout().get(CAM_YAW), "not taken for the camera's up");
        feed(w, rest(), 60);
        feed(w, rest().with(RIGHT_X, -1f), 100);
        assertEquals(stick(RIGHT_X, -1), w.layout().get(CAM_PITCH), "let go and pushed again: it is his choice");
    }

    @Test
    void accelerateAndBrakeOnOneStickUpAndDown() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        steerAndCentre(w);
        feed(w, rest().with(LEFT_Y, -1f), 100);
        assertEquals(stick(LEFT_Y, -1), w.layout().get(ACCELERATE));
        assertEquals(PadCalibrationWizard.Kind.TRIGGER_OUT, w.step().kind());
        feed(w, rest(), 400);
        assertEquals(BRAKE, w.step().fn());
        feed(w, rest().with(LEFT_Y, 1f), 100);
        feed(w, rest(), 400);
        assertEquals(stick(LEFT_Y, 1), w.layout().get(BRAKE));
        assertEquals(stick(LEFT_Y, -1), w.layout().get(ACCELERATE), "the two halves of one axis");
        assertEquals(stick(LEFT_X, 1), w.layout().get(STEER));
        assertEquals(CAM_YAW, w.step().fn());
    }

    @Test
    void skipBackAndTheDefaultLayout() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        assertFalse(w.canSkip(), "the steering is needed");
        feed(w, rest().with(LEFT_X, -1f), 100);
        assertTrue(w.canBack());
        w.back();
        assertEquals("Steer right", w.step().title(), "BACK: asked again");
        feed(w, rest(), 60);
        feed(w, rest().with(RIGHT_X, 1f), 100);
        assertEquals(stick(RIGHT_X, 1), w.layout().get(STEER), "and what he moves now is it");
        feed(w, rest().with(RIGHT_X, -1f), 100);
        feed(w, rest(), 700);
        w.next(now);
        triggers(w);
        assertTrue(w.canSkip(), "the camera may be left out");
        w.skip();
        assertNull(w.layout().get(CAM_YAW), "skipped: no control");
        assertEquals(CAM_PITCH, w.step().fn());
        w.defaultLayout();
        assertEquals(PadLayout.DEFAULT, w.layout(), "today's layout back");
        assertEquals(STEER, w.step().fn(), "the steering's control changed back: asked again");
        assertEquals(stick(LEFT_X, 1), stick(w.step().index(), w.step().way()), "suggesting today's");
        for (PadCalibrationWizard.Item it : w.checklist()) {
            if (it.name().equals("RT  FORWARD")) assertEquals(PadCalibrationWizard.Mark.DONE, it.mark(), "unchanged: still done");
        }
    }

    @Test
    void neverAWrongWord() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        feed(w, rest().press(Y, true).with(LEFT_TRIGGER, 1f), 300);
        feed(w, rest().with(RIGHT_Y, 1f), 100);
        feed(w, rest().with(RIGHT_Y, -1f), 100);
        feed(w, rest(), 700);
        w.next(now);
        feed(w, rest().with(RIGHT_X, -1f), 100);
        feed(w, rest(), 400);
        feed(w, rest().press(DPAD_UP, true), 100);
        feed(w, rest(), 400);
        for (String s : said) {
            String l = s.toLowerCase(Locale.ROOT);
            for (String bad : new String[]{"wrong", "that is", "instead", "not that", "incorrect", "error"})
                assertFalse(l.contains(bad), s);
        }
    }

    @Test
    void saveNeedsSteeringAccelerateBrakeAndArm() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        assertNull(w.saveBlocked(), "today's layout has them all");
        PadCalibrationWizard c = PadCalibrationWizard.checking(null, PadLayout.DEFAULT.without(ARM));
        assertEquals("ARM / DISARM: no control yet", c.saveBlocked());
        c.defaultLayout();
        assertNull(c.saveBlocked());
        assertEquals(trigger(RIGHT_TRIGGER), c.layout().get(ACCELERATE));
    }
}
