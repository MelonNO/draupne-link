package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3 (the pilot, 2 Dec): CALIBRATE asks DRONE or ROVER - the connected vehicle's kind first; DRONE runs the drone's
 * calibration as before (refused while connected); ROVER opens the rover's window, on the connected rover's driving
 * with every rule of the review, or with no link reading this PC's radio directly (LEARN refused once a link is up); a
 * drone's link refuses ROVER. The window never outlives its connection (R4-6, moved here from the rover panel). Never
 * shown: every question answered by the test, no window made visible.
 */
class RoverCalibrationTest {
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile Object answer = "ROVER";

    @BeforeEach
    void answers() {
        Dialogs.testAnswers = (message, title) -> {
            asked.add(title);
            return "Calibrate".equals(title) && answer != null && message instanceof String m && m.startsWith("Calibrate the") ? answer
                    : javax.swing.JOptionPane.OK_OPTION;
        };
    }

    @AfterEach
    void done() {
        Dialogs.testAnswers = null;
    }

    /** A made-up joystick list: one selected device and its state, as JoystickService gives them. */
    static final class Sticks extends JoystickService {
        volatile Joystick.Info selected;
        volatile Joystick.State state;

        Sticks(Joystick.Info selected, Joystick.State state) {
            super("", 50);
            this.selected = selected;
            this.state = state;
        }

        @Override
        public Snapshot getSnapshot() {
            return new Snapshot(selected == null ? List.of() : List.of(selected), selected, state);
        }
    }

    static final Joystick.Info PAD = new Joystick.Info(1, "Xbox Controller", "pad");

    @Test
    void theConnectedKindFirstElseThePadsRover() {
        assertEquals(RoverCalibration.Kind.ROVER, RoverCalibration.preselect(true, true, null), "a rover connected");
        assertEquals(RoverCalibration.Kind.DRONE, RoverCalibration.preselect(true, false, "Xbox Controller"), "a drone connected, even with a pad");
        assertEquals(RoverCalibration.Kind.ROVER, RoverCalibration.preselect(false, false, "Xbox Controller"), "no link, a pad");
        assertEquals(RoverCalibration.Kind.DRONE, RoverCalibration.preselect(false, false, RoverControlsDialogTest.TX16S.name()), "no link, a radio");
        assertEquals(RoverCalibration.Kind.DRONE, RoverCalibration.preselect(false, false, null), "no link, nothing plugged in");
    }

    @Test
    void droneRunsTheDronesCalibrationAndIsRefusedWhileConnected() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        RoverCalibration c = new RoverCalibration();
        answer = "DRONE";
        SwingUtilities.invokeAndWait(() -> assertNull(c.prepare(null, () -> false, null, new Sticks(null, null), RoverSettings.inMemory(),
                () -> ran.set(true)), "the drone's calibration, not the rover's window"));
        assertTrue(ran.get(), "DRONE: the drone's calibration as before");
        ran.set(false);
        SwingUtilities.invokeAndWait(() -> c.prepare(null, () -> true, null, new Sticks(null, null), RoverSettings.inMemory(), () -> ran.set(true)));
        assertFalse(ran.get(), "connected: not run");
        assertTrue(asked.stream().filter("Calibrate"::equals).count() >= 3, "asked, then told why: " + asked);
        answer = null; // closed
        SwingUtilities.invokeAndWait(() -> assertNull(c.prepare(null, () -> false, null, new Sticks(null, null), RoverSettings.inMemory(),
                () -> ran.set(true))));
        assertFalse(ran.get(), "closed: nothing");
    }

    @Test
    void roverIsRefusedOnADronesLink() throws Exception {
        RoverCalibration c = new RoverCalibration();
        SwingUtilities.invokeAndWait(() -> assertNull(c.prepare(null, () -> true, null, new Sticks(RoverControlsDialogTest.TX16S, null),
                RoverSettings.inMemory(), () -> fail("not the drone's")), "a drone connected: no rover window"));
        assertNull(c.open());
    }

    /** No link: the TX16S learnt through the window as on a connected rover, from the joystick list itself. */
    @Test
    void roverWithNoLinkLearnsTheRadioAndRefusesOnceALinkIsUp() throws Exception {
        RoverControlsDialogTest r = new RoverControlsDialogTest(); // its made-up TX16S: axes, buttons
        Sticks sticks = new Sticks(RoverControlsDialogTest.TX16S, new Joystick.State(r.axes.clone(), r.buttons.clone()));
        AtomicBoolean linked = new AtomicBoolean();
        RoverSettings settings = RoverSettings.inMemory();
        RoverCalibration c = new RoverCalibration();
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = c.prepare(null, linked::get, null, sticks, settings, () -> fail("not the drone's"));
            assertNotNull(d, "the rover's window");
            assertNull(d.driving(), "no link");
            assertEquals("Rover calibration", d.getTitle());
            d.startLearning();
            assertNotEquals("LEARN: end the link first (no sticks may reach a vehicle while learning).", d.promptText());
            // steering: right
            r.axes[0] = 0.9f;
            sticks.state = new Joystick.State(r.axes.clone(), r.buttons.clone());
            d.tickForTests();
            assertTrue(d.nextEnabled(), "found while held: " + d.promptText());
            d.nextStep(true);
            assertNotEquals("-", d.row(0), "steering learnt from the radio read with no link");
            // a link comes up: LEARN refused, and the window closes with it
            linked.set(true);
            d.startLearning();
            assertTrue(d.promptText().startsWith("LEARN: end the link first"), d.promptText());
            c.follow(null, true);
            assertFalse(d.isDisplayable(), "a window opened with no link closes when one comes up");
        });
    }

    @Test
    void theNoLinkSourceGivesThePadsPictureAndNeverItsAxesAsARadio() {
        PadState[] seen = {null};
        Joystick.State raw = new Joystick.State(new float[]{0.5f, 0, 0, 0, -1, 1}, new boolean[]{true, false, false, false, false, false, false, true});
        RoverControlsDialog.Source s = RoverCalibration.standalone(RoverSettings.inMemory(), new Sticks(PAD, raw)::getSnapshot, () -> false);
        assertNull(s.radioState(), "a pad is no radio: its raw axes never steer as one");
        assertNull(s.radioDevice());
        seen[0] = s.padState();
        assertNotNull(seen[0]);
        assertTrue(seen[0].button(PadState.A), "A pressed");
        assertTrue(seen[0].button(PadState.MENU), "MENU pressed");
        assertEquals(1f, seen[0].axis(PadState.RIGHT_TRIGGER), "RT pulled");
        assertEquals(0.5f, seen[0].axis(PadState.LEFT_X), "steering");
        RoverControlsDialog.Source radio = RoverCalibration.standalone(RoverSettings.inMemory(),
                new Sticks(RoverControlsDialogTest.TX16S, raw)::getSnapshot, () -> false);
        assertNull(radio.padState(), "a radio has no pad picture");
        assertSame(raw, radio.radioState());
    }

    /** Review R4-6 on the new owner: never outlives its connection, never reused for another (as RoverControlsLifeTest). */
    @Test
    void closedWithItsConnectionAndNewForTheNext() throws Exception {
        RoverControlsDialogTest one = new RoverControlsDialogTest(), two = new RoverControlsDialogTest();
        one.driving.drive().onRoverState(RoverControlsDialogTest.disarmed());
        SwingUtilities.invokeAndWait(() -> {
            RoverCalibration c = new RoverCalibration();
            c.follow(one.driving, true);
            RoverControlsDialog d = c.dialogFor(null, one.driving, () -> fail("connected: not the no-link window"));
            assertSame(d, c.dialogFor(null, one.driving, () -> null), "the same connection: the same window");
            d.startLearning();
            assertTrue(one.driving.learning(), "learning on the connected rover");
            c.follow(two.driving, true); // another connection
            assertFalse(d.isDisplayable(), "the old connection's window closed");
            assertFalse(one.driving.learning(), "its learning ended");
            RoverControlsDialog d2 = c.dialogFor(null, two.driving, () -> null);
            assertNotSame(d, d2);
            assertSame(two.driving, d2.driving());
            c.follow(null, false); // disconnected
            assertFalse(d2.isDisplayable(), "closed with the link");
        });
    }
}
