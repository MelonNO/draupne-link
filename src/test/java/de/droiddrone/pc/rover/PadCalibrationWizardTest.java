package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4: the Xbox pad's calibration steps as the drone's wizard runs them - each step goes on by itself once its
 * control is held (a button: pressed and let go), the centre takes Next, SKIP only where it may; the check judges each
 * control; opened on "Check and save" with what was saved, it changes nothing.
 */
class PadCalibrationWizardTest {
    long now = 1_000;

    void feed(PadCalibrationWizard w, PadState s, long ms) {
        for (long t = 0; t <= ms; t += 20) w.update(s, now += 20);
    }

    /** Every step done the right way, the left stick resting at the given centre. */
    PadCalibrationWizard walk(float leftRest) {
        PadCalibrationWizard w = new PadCalibrationWizard();
        PadState r = PadState.rest().with(PadState.LEFT_X, leftRest);
        assertEquals("Steer right", w.step().title());
        feed(w, r.with(PadState.LEFT_X, 1f), 500);
        assertEquals("Steer left", w.step().title(), "on by itself once held");
        feed(w, r.with(PadState.LEFT_X, -1f), 500);
        assertEquals(PadCalibrationWizard.Kind.CENTRE, w.step().kind());
        feed(w, r, 200);
        assertFalse(w.canNext(now), "the sticks must rest first");
        feed(w, r, 600);
        assertTrue(w.canNext(now));
        w.next(now);
        for (int trig : new int[]{PadState.RIGHT_TRIGGER, PadState.LEFT_TRIGGER}) {
            feed(w, r.with(trig, 1f), 500);
            assertEquals(PadCalibrationWizard.Kind.TRIGGER_OUT, w.step().kind());
            feed(w, r, 400);
        }
        for (float[] cam : new float[][]{{PadState.RIGHT_X, 1}, {PadState.RIGHT_X, -1}, {PadState.RIGHT_Y, -1}, {PadState.RIGHT_Y, 1}}) {
            feed(w, r.with((int) cam[0], cam[1]), 500);
        }
        while (w.step().kind() == PadCalibrationWizard.Kind.BUTTON) {
            int b = w.step().index();
            String title = w.step().title();
            feed(w, r.press(b, true), 100);
            assertEquals(title, w.step().title(), "not on while still held");
            feed(w, r, 40);
        }
        assertEquals("Check and save", w.step().title());
        return w;
    }

    @Test
    void theStepsRunAsTheDronesAndEveryControlPasses() {
        PadCalibrationWizard w = walk(0.01f);
        assertEquals(26, PadCalibrationWizard.stepCount());
        assertTrue(w.allPass(), w.verdicts().toString());
        assertEquals(0.01f, w.rest(PadState.LEFT_X), 0.001f);
        assertEquals(-1f, w.rest(PadState.RIGHT_TRIGGER), 0.001f);
    }

    @Test
    void aStickRestingOffCentreFailsTheCheck() {
        PadCalibrationWizard w = walk(0.14f);
        PadCalibrationWizard.Verdict steer = w.verdicts().get(0);
        assertFalse(steer.pass());
        assertTrue(steer.words().contains("DEAD ZONE"), steer.words());
    }

    /**
     * Round 10 (the pilot: what he moves becomes the function asked; replaces round 7's "RT moved is followed"): RT cannot
     * steer - nothing happens, nothing is said; the steering stays asked.
     */
    @Test
    void whatCannotSteerIsWaitedPastAndOnlyOptionalStepsSkip() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        feed(w, PadState.rest().with(PadState.RIGHT_TRIGGER, 1f), 100);
        assertEquals("Steer right", w.step().title(), "RT moved: a trigger cannot steer, the steering is still asked");
        feed(w, PadState.rest(), 300);
        assertEquals("Steer right", w.step().title());
        assertFalse(w.canSkip());
        w.skip();
        assertEquals("Steer right", w.step().title(), "the steering may not be left out");
    }

    @Test
    void openedOnTheCheckItShowsTheSavedAndChangesNothing() {
        String saved = walk(0.02f).encode();
        PadCalibrationWizard c = PadCalibrationWizard.checking(saved);
        assertTrue(c.isCheckingSaved());
        assertEquals("Check and save", c.step().title());
        assertFalse(c.canBack(), "nothing before it was done here");
        feed(c, PadState.rest().with(PadState.LEFT_X, 0.5f), 200);
        assertEquals(saved, c.encode(), "the check only shows");
        assertTrue(c.allPass());
        assertEquals("Steer right", PadCalibrationWizard.checking(null).step().title(), "nothing saved: the first step");
        assertEquals("Steer right", PadCalibrationWizard.checking("rubbish").step().title());
    }

    /** Rounds 5 and 6 changed the buttons' jobs: a calibration saved before still shows its buttons seen, in today's words. */
    @Test
    void aCalibrationSavedBeforeTheJobsChangedStillReads() {
        String old = walk(0f).encode().replace("A  TRACK", "A  LIGHTS").replace("Y  LIGHTS", "Y  PHOTO")
                .replace("RIGHT STICK CLICK  AUTOFOCUS", "RIGHT STICK CLICK  REC").replace("VIEW  CANCEL SELF-DRIVING", "VIEW  CANCEL / LOCK");
        PadCalibrationWizard c = PadCalibrationWizard.checking(old);
        assertTrue(c.seenRows().contains("A  TRACK"), c.seenRows().toString());
        assertTrue(c.seenRows().contains("Y  LIGHTS"));
        assertTrue(c.seenRows().contains("VIEW  CANCEL SELF-DRIVING"));
        assertTrue(c.allPass(), c.verdicts().toString());
    }
}
