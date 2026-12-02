package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** CONTROLS learnt by moving each control of a made-up TX16S, saved per PC; no frames while it learns. Never shown. */
class RoverControlsDialogTest {
    static final Joystick.Info TX16S = new Joystick.Info(2, "EdgeTX Radiomaster TX16S Joystick", "tx");
    long now = 9_000;
    final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public int mode() {
            return RoverRules.MODE_HOLD;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }
    };
    final GamepadInput.Source noPads = new GamepadInput.Source() {
        @Override
        public List<Joystick.Info> pads() {
            return List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return false;
        }
    };
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now),
            new GamepadInput(noPads), () -> RoverDriving.Pick.AUTO, () -> now);
    float[] axes = {0, 0, -1f, 0, -1f, -1f, 0, 0};

    static de.droiddrone.rover.RoverWire.State disarmed() {
        de.droiddrone.rover.RoverWire.State s = new de.droiddrone.rover.RoverWire.State();
        s.flags = de.droiddrone.rover.RoverWire.FLAG_FC_LINK;
        return s;
    }
    boolean[] buttons = new boolean[24];

    /** The radio as it is now, one poll (as JoystickService gives it); the dialog's timer tick. */
    RoverDriving.Out radio(RoverControlsDialog d) {
        now += 20;
        RoverDriving.Out o = driving.poll(new Joystick.State(axes.clone(), buttons.clone()), TX16S);
        d.tickForTests();
        return o;
    }

    @Test
    void learntSavedAndNoFramesWhileLearning() throws Exception {
        java.util.Map<String, String> file = new java.util.HashMap<>();
        RoverSettings settings = new RoverSettings(file::get, file::putAll);
        driving.settings(settings);
        driving.drive().onRoverState(disarmed()); // R4-5: LEARN only on a rover known disarmed
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, driving);
            try {
                radio(d);
                d.startLearning();
                assertTrue(driving.learning());
                assertEquals("Move the steering stick to the RIGHT", d.promptText());
                assertEquals(1500, radio(d).frame()[3], "R4-5: a centred frame first");
                axes[0] = 1f;
                assertNull(radio(d).frame(), "no frames while it learns");
                d.nextStep(true);
                axes[0] = 0;
                radio(d);
                axes[2] = 1f; // the throttle stick pushed up from the bottom
                radio(d);
                d.nextStep(true);
                radio(d);
                axes[4] = 1f; // the ARM switch
                radio(d);
                d.nextStep(true);
                radio(d);
                buttons[3] = true; // MANUAL / SPEED on a button
                radio(d);
                d.nextStep(true);
                d.nextStep(false); // camera: skipped
                d.nextStep(false);
                d.nextStep(false);
                assertFalse(driving.learning(), "done: the radio may drive again");
                assertEquals("axis 1", d.row(0));
                assertEquals("axis 3", d.row(1));
                assertEquals("axis 5", d.row(2));
                assertEquals("button 4", d.row(3));
                assertEquals("-", d.row(4));
                d.setCurves(40, 20);
                d.saveAll();
            } finally {
                d.dispose();
            }
        });
        RadioControls c = settings.radio();
        assertTrue(c.complete());
        assertEquals(new RadioControls.Binding(false, 2, false), c.throttle());
        assertEquals(TX16S.name(), c.device());
        assertEquals(new PadMapper.Curves(0.4, 0.2), settings.curves());
        assertTrue(file.get(RadioControls.KEY).startsWith("steer=a0+;throttle=a2+;arm=a4+;speed=b3+"), file.get(RadioControls.KEY));
        assertFalse(driving.learning());
    }

    @Test
    void closedWhileLearningTheRadioDrivesAgain() throws Exception {
        driving.settings(RoverSettings.inMemory());
        driving.drive().onRoverState(disarmed());
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, driving);
            d.startLearning();
            assertTrue(driving.learning());
            d.dispose();
        });
        SwingUtilities.invokeAndWait(() -> { }); // the closed event
        assertFalse(driving.learning());
    }
}
