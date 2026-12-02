package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.KeyDrive;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3 (G): the OSD editor open (SETTINGS > OSD, a window of its own that takes the focus) changes nothing for the
 * rover's pad - its stick frames keep coming, View's tap still cancels a self-driving action (round 4: no STOP for the
 * driver) - and Space typed in the editor while KEYS is on is that cancel too, whoever drives. The editor is made and painted offscreen, never shown, as the drone side's window tests do.
 */
class RoverOsdEditorDrivingTest {
    long now = 60_000;
    int stops;
    /** The rover's mode as its link says it: MANUAL, HOLD once a STOP got there (no STOP repeated then, A4). */
    int mode = RoverRules.MODE_MANUAL;
    final RoverLinkPort port = new RoverLinkPort() {
        public boolean send(byte packetId, byte[] payload) {
            return true;
        }

        public boolean stop() {
            stops++;
            mode = RoverRules.MODE_HOLD;
            return true;
        }

        public boolean go() {
            return true;
        }

        public int mode() {
            return mode;
        }

        public boolean isGroundVehicle() {
            return true;
        }
    };
    PadState pad = PadState.rest();
    boolean padThere = true;
    final Joystick.Info padInfo = new Joystick.Info(0, "Xbox Controller", "g");
    final GamepadInput.Source pads = new GamepadInput.Source() {
        public List<Joystick.Info> pads() {
            return padThere ? List.of(padInfo) : List.of();
        }

        public PadState read(Joystick.Info p) {
            return padThere ? pad : null;
        }

        public boolean isPad(Joystick.Info device) {
            return true;
        }
    };
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now);
    final RoverDriving driving = new RoverDriving(port, drive, new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    OsdSettingsDialog editor;
    OsdLayout layout = OsdLayout.defaults();

    /** The rover says: armed, unlocked, its flight controller there, MANUAL. */
    void roverSays() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_ARMED | RoverWire.FLAG_FC_LINK;
        s.throttleLimitPct = 100;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.flags = RoverDriveWire.FLAG_POSITION_OK;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        drive.onRoverState(s);
    }

    /** The joystick thread's polls for ms (4 ms apart, the rover told about itself every 200 ms): every frame. */
    List<short[]> polls(long ms) {
        List<short[]> frames = new java.util.ArrayList<>();
        for (long end = now + ms; now < end; now += 4) {
            if (now % 200 < 4) roverSays();
            RoverDriving.Out o = driving.poll(null, null);
            frames.add(o == null ? null : o.frame());
        }
        return frames;
    }

    /** The editor made as SETTINGS > OSD makes it (the rover's elements in its list and preview), laid out, painted. */
    void openTheEditor() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            editor = new OsdSettingsDialog(null, () -> layout, l -> layout = l);
            Offscreen.layout(editor, 1300, 780);
        });
        assertFalse(editor.isShowing(), "offscreen: never on the screen");
        paintTheEditor();
    }

    void paintTheEditor() throws Exception {
        BufferedImage[] img = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                img[0] = Offscreen.shot(editor, "rover-osd-editor-open");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        assertTrue(img[0].getWidth() > 0);
    }

    @AfterEach
    void close() throws Exception {
        if (editor != null) SwingUtilities.invokeAndWait(editor::dispose);
    }

    /** Polls of ms with the editor painted between them (the window thread busy with it): every one a frame. */
    List<short[]> pollsWithTheEditorPainting(long ms) throws Exception {
        List<short[]> all = new java.util.ArrayList<>();
        for (long n = 0; n < ms; n += 100) {
            all.addAll(polls(100));
            paintTheEditor();
        }
        return all;
    }

    @Test
    void thePadKeepsDrivingAndViewStillCancelsWithTheEditorOpen() throws Exception {
        roverSays();
        polls(100); // the pad at rest first: its triggers trusted
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.5f).with(PadState.LEFT_X, 0.4f);
        short[] before = polls(200).get(49);
        assertTrue(before[3] > RoverRules.NEUTRAL_US && before[0] > RoverRules.NEUTRAL_US, "the pad drives: throttle and steering");

        openTheEditor();
        List<short[]> open = pollsWithTheEditorPainting(1000);
        assertEquals(250, open.size());
        for (short[] f : open) {
            assertNotNull(f, "a stick frame every poll while the editor is open");
            assertEquals(before[3], f[3], "the same throttle");
            assertEquals(before[0], f[0], "the same steering");
        }
        assertEquals(0, stops);

        pad = pad.press(PadState.VIEW, true); // a tap of View while the driver drives: nothing (round 4)
        polls(60);
        pad = pad.press(PadState.VIEW, false);
        polls(100);
        assertEquals(0, stops, "no STOP for the driver");
        mode = RoverRules.MODE_GUIDED; // GO HERE: the rover drives itself
        pad = pad.press(PadState.VIEW, true);
        List<short[]> tap = polls(60);
        pad = pad.press(PadState.VIEW, false);
        tap.addAll(polls(100));
        assertEquals(1, stops, "View tap: the self-driving cancelled (HOLD), with the editor open");
        assertTrue(tap.stream().allMatch(f -> f != null), "and the frames go on");
        assertTrue(drive.note(now) != null && drive.note(now).startsWith("CANCELLED"), "the OSD says so: " + drive.note(now));
    }

    @Test
    void spaceInTheEditorCancelsWhileThePadDrivesWithKeysOn() throws Exception {
        roverSays();
        polls(100);
        KeyDrive keys = driving.keys();
        keys.on(true, now); // KEYS on, but the pad is there: the pad drives
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.5f);
        polls(100);
        assertEquals(RoverDriving.Use.PAD, driving.using());
        openTheEditor();
        keys.clear("the window lost the focus"); // what the main window's focus listener does when the editor takes it

        // the editor's keys while it has the focus (RoverPanel.dispatchKey: another window of the app)
        assertFalse(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_W, 'w', now), "W is the editor's");
        assertFalse(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER, '\n', now), "Enter: the editor's Close");
        assertFalse(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_M, 'm', now), "M opens no pad menu there");
        assertFalse(keys.anyDown(), "no key of the rover's held");
        assertTrue(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE, ' ', now), "Space is the rover's");
        assertTrue(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, ' ', now), "no space typed, no button pressed");
        List<short[]> f = polls(20);
        assertTrue(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_RELEASED, KeyEvent.VK_SPACE, ' ', now));
        f.addAll(polls(100));
        assertEquals(0, stops, "the driver's own driving: nothing to cancel");
        mode = RoverRules.MODE_RTL; // HOME
        assertTrue(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE, ' ', now));
        f.addAll(polls(20));
        assertTrue(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_RELEASED, KeyEvent.VK_SPACE, ' ', now));
        f.addAll(polls(100));
        assertEquals(1, stops, "Space: HOME cancelled, though the pad drives and the editor has the focus");
        assertTrue(f.stream().allMatch(x -> x != null && x[3] > RoverRules.NEUTRAL_US), "the pad's frames go on");
        polls(500);
        assertEquals(1, stops, "one STOP a press");
    }

    @Test
    void theKeysLetGoWhenTheEditorTakesTheFocusAndSpaceStaysTheCancel() throws Exception {
        padThere = false;
        KeyDrive keys = driving.keys();
        keys.on(true, now);
        roverSays();
        polls(40);
        assertEquals(RoverDriving.Use.KEYS, driving.using());
        assertTrue(RoverPanel.handleKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_W, 0, 'w', false, now));
        List<short[]> w = polls(400);
        assertTrue(w.get(w.size() - 1)[3] > RoverRules.NEUTRAL_US, "W held in the main window drives");

        openTheEditor();
        keys.clear("the window lost the focus"); // RoverPanel's focusLost: W's release would come to the editor
        short[] let = polls(4).get(0);
        assertEquals(RoverRules.NEUTRAL_US, let[3], "let go at once: throttle neutral at the next poll");
        assertEquals("the window lost the focus", keys.doubt(), "the OSD says why");
        assertFalse(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_W, 'w', now), "W in the editor drives nothing");
        assertEquals(RoverRules.NEUTRAL_US, polls(100).get(24)[3]);
        mode = RoverRules.MODE_AUTO; // a route
        assertTrue(RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE, ' ', now));
        polls(20);
        RoverPanel.anotherWindowsKey(keys, KeyEvent.KEY_RELEASED, KeyEvent.VK_SPACE, ' ', now);
        polls(100);
        assertEquals(1, stops, "Space in the editor: the route cancelled");
    }
}
