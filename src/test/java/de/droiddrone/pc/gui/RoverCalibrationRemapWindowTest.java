package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.PadLayout;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10 (the pilot: "if the user is prompted to stick right and they stick left. left is now right."): the rover
 * calibration window with the Xbox pad - CALIBRATE, each function asked, the stick pushed the other way taken as that
 * function reversed; the list beside the pad shows each function with the control it has now; no controller's frames
 * while the steps run; FINISH keeps the layout for THIS pad (its name and id) in this PC's settings, and DEFAULT LAYOUT
 * puts today's back. Nothing shown on it says "wrong". Never shown on the screen (built and ticked on the window thread).
 */
class RoverCalibrationRemapWindowTest {
    static final Joystick.Info PAD = new Joystick.Info(0, "Xbox Controller", "78696e70757401000000000000000000");
    long now = 90_000;
    final List<String> shown = new ArrayList<>();

    /** A pad (named) and nothing else; the rover's rules as RoverDriving's. */
    static final class NamedPad implements RoverControlsDialog.Source {
        final RoverSettings settings;
        PadState pad = PadState.rest();
        boolean learning;

        NamedPad(RoverSettings settings) {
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
            return null;
        }

        public void learning(boolean on) {
            learning = on;
        }

        public PadState padState() {
            return pad;
        }

        @Override
        public Joystick.Info padDevice() {
            return PAD;
        }
    }

    void hold(RoverControlsDialog d, NamedPad s, PadState p, long ms) {
        s.pad = p;
        for (long k = 0; k <= ms; k += 20) {
            d.padTickForTests(now += 20);
            shown.add(d.titleText() + " | " + d.promptText() + " | " + d.statusText());
        }
    }

    /** CALIBRATE, steering reversed, everything else as suggested, to "Check and save". */
    void walkReversed(RoverControlsDialog d, NamedPad s) {
        d.startPadSteps();
        assertTrue(s.learning, "no frames while the steps run");
        assertEquals("STEER RIGHT", d.titleText());
        PadState r = PadState.rest();
        hold(d, s, r.with(LEFT_X, -1f), 200);
        // its line names the new control at once; the left end is asked next (the stick still held the first way)
        assertTrue(d.padListTexts().contains("STEER RIGHT  LEFT STICK LEFT: NEXT"), d.padListTexts().toString());
        hold(d, s, r.with(LEFT_X, 1f), 200);
        hold(d, s, r, 700);
        d.padWizard().next(now);
        for (int t : new int[]{RIGHT_TRIGGER, LEFT_TRIGGER}) {
            hold(d, s, r.with(t, 1f), 200);
            hold(d, s, r, 400);
        }
        for (float[] c : new float[][]{{RIGHT_X, 1}, {RIGHT_X, -1}, {RIGHT_Y, -1}, {RIGHT_Y, 1}}) hold(d, s, r.with((int) c[0], c[1]), 200);
        hold(d, s, r, 60);
        while (d.padSteps()) {
            assertTrue(s.learning, "no frames until the last function");
            hold(d, s, r.press(d.padWizard().step().index(), true), 100);
            hold(d, s, r, 40);
        }
        assertFalse(s.learning, "done: the pad may drive again");
        assertEquals("CHECK AND SAVE", d.titleText());
    }

    @Test
    void theStickPushedTheOtherWayIsSavedForThisPadAndDrives() throws Exception {
        Map<String, String> file = new HashMap<>();
        NamedPad s = new NamedPad(new RoverSettings(file::get, file::putAll));
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, s, null);
            try {
                d.stopTimerForTests();
                walkReversed(d, s);
                assertTrue(d.padWizard().allPass(), d.padWizard().verdicts().toString());
                assertTrue(d.padListTexts().contains("STEER RIGHT  LEFT STICK LEFT: DONE"), d.padListTexts().toString());
                assertTrue(d.padListTexts().contains("TRACK  A: DONE"), d.padListTexts().toString());
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        PadLayout.Parsed p = PadLayout.parse(file.get(PadLayout.key(PAD)), PAD);
        assertNull(p.problem(), String.valueOf(p.problem()));
        assertEquals(PadLayout.DEFAULT.with(PadLayout.Fn.STEER, PadLayout.Control.stick(LEFT_X, -1)), p.layout(), "kept for this pad");
        assertNotNull(file.get(de.droiddrone.pc.rover.PadCalibrationWizard.KEY), "the ranges as before");
        for (String line : shown) {
            String l = line.toLowerCase(Locale.ROOT);
            for (String bad : new String[]{"wrong", "that is", "instead", "any order"}) assertFalse(l.contains(bad), line);
        }
        SwingUtilities.invokeAndWait(() -> { // opened again: the saved layout shown, FINISH as it is writes nothing new
            RoverControlsDialog again = new RoverControlsDialog(null, s, null);
            try {
                assertEquals(PadLayout.DEFAULT.with(PadLayout.Fn.STEER, PadLayout.Control.stick(LEFT_X, -1)), again.padWizard().layout());
                assertTrue(again.padCheckTexts().contains("STEER RIGHT  LEFT STICK LEFT: PASS"), again.padCheckTexts().toString());
            } finally {
                again.dispose();
            }
        });
    }

    @Test
    void defaultLayoutPutsTodaysBackAndFinishKeepsIt() throws Exception {
        Map<String, String> file = new HashMap<>();
        file.put(PadLayout.key(PAD), PadLayout.DEFAULT.with(PadLayout.Fn.TRACK, PadLayout.Control.button(B)).format(PAD));
        NamedPad s = new NamedPad(new RoverSettings(file::get, file::putAll));
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, s, null);
            try {
                d.stopTimerForTests();
                assertEquals(PadState.B, d.padWizard().layout().button(PadLayout.Fn.TRACK), "this pad's saved layout");
                d.defaultLayout();
                assertEquals(PadLayout.DEFAULT, d.padWizard().layout());
                assertFalse(s.learning, "on the check: nothing started");
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        assertEquals(PadLayout.DEFAULT, PadLayout.parse(file.get(PadLayout.key(PAD)), PAD).layout());
        assertNull(PadLayout.parse(file.get(PadLayout.key(PAD)), PAD).problem());
    }

    @Test
    void nothingChangedWritesNoLayout() throws Exception {
        Map<String, String> file = new HashMap<>();
        NamedPad s = new NamedPad(new RoverSettings(file::get, file::putAll));
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, s, null);
            try {
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        assertNull(file.get(PadLayout.key(PAD)), "today's layout and nothing saved: nothing written (the pad as today)");
    }
}
