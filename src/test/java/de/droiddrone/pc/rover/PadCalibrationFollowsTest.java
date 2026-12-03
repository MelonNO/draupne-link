package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7, the pilot (3 Dec): "Calibration must follow the button inputs. and not say the user pressed the wrong button."
 * The pad's calibration is a checklist in any order: whatever control he moves is the one being calibrated now (its
 * step is the current one), its ends, rest or press come from what he does, it is ticked when it has what it needs; two
 * moved at once are both followed; a ticked one is redone by moving it again. With nothing moved, the current step is
 * the first not done (only a hint).
 */
class PadCalibrationFollowsTest {
    long now = 1_000;

    void feed(PadCalibrationWizard w, PadState s, long ms) {
        for (long t = 0; t <= ms; t += 20) w.update(s, now += 20);
    }

    static final PadState R = PadState.rest();

    /** Every button pressed once and let go, the last first. */
    void buttonsBackwards(PadCalibrationWizard w) {
        for (int k = PadCalibrationWizard.STEPS.size() - 1; k >= 0; k--) {
            PadCalibrationWizard.Step st = PadCalibrationWizard.STEPS.get(k);
            if (st.kind() != PadCalibrationWizard.Kind.BUTTON) continue;
            feed(w, R.press(st.index(), true), 60);
            assertEquals(st.title(), w.step().title(), "the button pressed is the current one");
            feed(w, R, 40);
            assertTrue(w.seenRows().contains(st.row()), st.row() + " ticked once pressed and let go");
        }
    }

    @Test
    void theControlMovedIsTheOneCalibratedNow() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        assertEquals("Steer right", w.step().title(), "nothing moved: the first not done");
        feed(w, R.with(PadState.RIGHT_TRIGGER, 0.2f), 60); // RT half way in
        assertEquals("Throttle: RT in", w.step().title(), "RT moved: RT is calibrated now");
        feed(w, R.with(PadState.RIGHT_TRIGGER, 1f), 60);
        assertEquals("Release RT", w.step().title(), "fully in: its release is next");
        feed(w, R.with(PadState.RIGHT_TRIGGER, 1f).press(PadState.B, true), 60);
        assertEquals("Press B", w.step().title(), "B pressed too: B now");
        feed(w, R.with(PadState.RIGHT_TRIGGER, 1f), 60);
        assertTrue(w.seenRows().contains("B  REAR DIFF"));
        assertEquals("Release RT", w.step().title(), "B done: back to the trigger still held");
        feed(w, R, 400);
        assertTrue(w.seenRows().contains("RT  FORWARD"), w.seenRows().toString());
        assertEquals(-1f, w.rest(PadState.RIGHT_TRIGGER), 1e-6, "its rest: where it was let go");
        assertEquals("Steer right", w.step().title(), "hands off: the first not done again");
    }

    @Test
    void anyOrderEndsOnTheCheckWithEveryControlPassing() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        buttonsBackwards(w);
        for (float[] cam : new float[][]{{PadState.RIGHT_Y, 1}, {PadState.RIGHT_Y, -1}, {PadState.RIGHT_X, -1}, {PadState.RIGHT_X, 1}}) {
            feed(w, R.with((int) cam[0], cam[1]), 100);
            feed(w, R, 100);
        }
        for (int trig : new int[]{PadState.LEFT_TRIGGER, PadState.RIGHT_TRIGGER}) {
            feed(w, R.with(trig, 1f), 100);
            feed(w, R, 400);
        }
        feed(w, R.with(PadState.LEFT_X, -1f), 100);
        assertNotEquals("Check and save", w.step().title());
        feed(w, R.with(PadState.LEFT_X, 1f), 100);
        assertEquals(PadCalibrationWizard.Kind.CENTRE, w.step().kind(), "only the centre left: hands off, then Next");
        feed(w, R, 700);
        assertTrue(w.canNext(now));
        w.next(now);
        assertEquals("Check and save", w.step().title());
        assertTrue(w.allPass(), w.verdicts().toString());
    }

    @Test
    void twoControlsAtOnceAreBothFollowed() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        feed(w, R.with(PadState.LEFT_TRIGGER, 1f).with(PadState.RIGHT_TRIGGER, 1f), 100);
        feed(w, R, 400);
        assertTrue(w.seenRows().contains("RT  FORWARD"), w.seenRows().toString());
        assertTrue(w.seenRows().contains("LT  BRAKE / REVERSE"), w.seenRows().toString());
        feed(w, R.with(PadState.LEFT_X, 1f).with(PadState.RIGHT_Y, -1f).press(PadState.A, true).press(PadState.X, true), 100);
        feed(w, R.with(PadState.LEFT_X, -1f).with(PadState.RIGHT_Y, 1f), 100);
        feed(w, R, 100);
        assertTrue(w.seenRows().containsAll(java.util.List.of("STEERING", "CAMERA  UP / DOWN", "A  TRACK", "X  FRONT DIFF")),
                w.seenRows().toString());
    }

    @Test
    void aSticksCircleTakesItsEnds() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        for (long t = 0; t <= 1000; t += 33) { // the left stick once round in a second, as the window reads it (every 33 ms)
            double a = 2 * Math.PI * t / 1000.0;
            w.update(R.with(PadState.LEFT_X, (float) Math.cos(a)).with(PadState.LEFT_Y, (float) -Math.sin(a)), now += 33);
        }
        for (long t = 0; t <= 1000; t += 33) { // the right stick too
            double a = 2 * Math.PI * t / 1000.0;
            w.update(R.with(PadState.RIGHT_X, (float) Math.cos(a)).with(PadState.RIGHT_Y, (float) -Math.sin(a)), now += 33);
        }
        feed(w, R, 100);
        assertTrue(w.seenRows().containsAll(java.util.List.of("STEERING", "CAMERA  LEFT / RIGHT", "CAMERA  UP / DOWN")),
                "one circle each: " + w.seenRows());
        assertEquals(PadCalibrationWizard.Kind.CENTRE, w.step().kind(), "then their rest: hands off");
    }

    @Test
    void aTickedControlIsRedoneByMovingItAgain() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        feed(w, R.with(PadState.RIGHT_TRIGGER, 1f), 100);
        feed(w, R, 400);
        assertTrue(w.seenRows().contains("RT  FORWARD"));
        assertEquals("Steer right", w.step().title());
        feed(w, R.with(PadState.RIGHT_TRIGGER, 0.5f), 60);
        assertEquals("Throttle: RT in", w.step().title(), "moved again: followed again");
        feed(w, R.with(PadState.RIGHT_TRIGGER, 1f), 60);
        assertEquals("Release RT", w.step().title());
        PadState restsIn = R.with(PadState.RIGHT_TRIGGER, -0.97f);
        feed(w, restsIn, 400);
        assertEquals(-0.97f, w.rest(PadState.RIGHT_TRIGGER), 1e-6, "its rest taken again");
        assertTrue(w.seenRows().contains("RT  FORWARD"), "still ticked");
    }

    static PadCalibrationWizard.Mark mark(PadCalibrationWizard w, String item) {
        for (PadCalibrationWizard.Item it : w.checklist()) if (it.name().equals(item)) return it.mark();
        throw new AssertionError("no line " + item + " in " + w.checklist());
    }

    @Test
    void theChecklistSaysWhatIsDoneMovedAndNext() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        assertEquals(PadCalibrationWizard.itemCount(), w.checklist().size());
        assertEquals(20, PadCalibrationWizard.itemCount(), "the steering, the centre, two triggers, the camera's two ways, 14 buttons");
        assertEquals(new PadCalibrationWizard.Item("STEERING", PadCalibrationWizard.Mark.NEXT), w.checklist().get(0));
        assertFalse(w.following());
        feed(w, R.press(PadState.B, true), 40);
        assertTrue(w.following());
        assertEquals(PadCalibrationWizard.Mark.NOW, mark(w, "B  REAR DIFF"));
        assertEquals(PadCalibrationWizard.Mark.TODO, mark(w, "STEERING"), "B moved: the steering is only the hint");
        assertEquals("Steer right", w.hintStep().title(), "the first not done, for 'Next: ...'");
        feed(w, R, 40);
        assertEquals(PadCalibrationWizard.Mark.DONE, mark(w, "B  REAR DIFF"));
        assertEquals(PadCalibrationWizard.Mark.NEXT, mark(w, "STEERING"));
        assertEquals(1, w.itemsDone());
        // two at once: both lines NOW
        feed(w, R.with(PadState.LEFT_TRIGGER, 0.5f).with(PadState.RIGHT_X, 0.5f), 40);
        assertEquals(PadCalibrationWizard.Mark.NOW, mark(w, "LT  BRAKE / REVERSE"));
        assertEquals(PadCalibrationWizard.Mark.NOW, mark(w, "CAMERA  LEFT / RIGHT"));
        feed(w, R, 40);
        // SKIP leaves out the control shown, all of it
        feed(w, R.with(PadState.RIGHT_X, 0.5f), 40);
        assertEquals("Camera right", w.step().title());
        assertTrue(w.canSkip());
        w.skip();
        assertEquals(PadCalibrationWizard.Mark.SKIPPED, mark(w, "CAMERA  LEFT / RIGHT"));
        assertFalse(w.following(), "left out: no longer shown while still held");
        feed(w, R, 40);
        // moved again after SKIP: followed and done
        feed(w, R.with(PadState.RIGHT_X, 1f), 40);
        feed(w, R.with(PadState.RIGHT_X, -1f), 40);
        feed(w, R, 40);
        assertEquals(PadCalibrationWizard.Mark.DONE, mark(w, "CAMERA  LEFT / RIGHT"));
        assertTrue(w.seenRows().contains("CAMERA  LEFT / RIGHT"));
        assertTrue(w.verdicts().stream().noneMatch(v -> v.words().equals("SKIPPED") && v.row().startsWith("CAMERA  LEFT")), w.verdicts().toString());
        // BACK takes the last one done back and shows it
        assertTrue(w.canBack());
        w.back();
        assertEquals("Camera left", w.step().title());
        assertEquals(PadCalibrationWizard.Mark.NEXT, mark(w, "CAMERA  LEFT / RIGHT"));
        assertFalse(w.seenRows().contains("CAMERA  LEFT / RIGHT"));
    }

    @Test
    void theSteeringAndTheCentreStayRequired() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        assertFalse(w.canSkip(), "the steering may not be left out");
        w.skip();
        assertEquals("Steer right", w.step().title());
        feed(w, R.press(PadState.A, true), 60);
        assertTrue(w.canSkip(), "A is moved: it may be left out");
        feed(w, R, 40);
        assertEquals("Steer right", w.step().title());
    }
}
