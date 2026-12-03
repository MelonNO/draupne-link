package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.rover.RoverDriving;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10: SETUP > Set up the controller, built and painted off the screen (no window shown): the list offers AUTO and
 * every controller, a press keeps the choice under today's keys, the CALIBRATE buttons lock as CALIBRATE did with its
 * words shown, and both calibrations open as they did.
 */
class ControllerSetupScreenTest {
    static final Joystick.Info TX16S = ControllerSetupWordsTest.TX16S, PAD = ControllerSetupWordsTest.PAD;

    /** A made-up main window. */
    static final class FakeHost implements ControllerSetupScreen.Host {
        List<Joystick.Info> seen = List.of(TX16S, PAD);
        Joystick.Info selected = TX16S;
        final Map<String, String> settings = new HashMap<>();
        final List<Joystick.Info> selects = new ArrayList<>();
        boolean connected, roverLinked, roverDisarmed, mappingValid = true, droneCalibrated = true;
        String inUse = "TX16S Joystick";
        int droneCalibrations, roverCalibrations;
        short[] channels = {1500, 1500, 1500, 1000, 1000, 2000, 1500, 1500};

        public JoystickService.Snapshot snapshot() {
            return new JoystickService.Snapshot(seen, selected, selected == null ? null : new Joystick.State(new float[8], new boolean[0]));
        }

        public String saved(String key) {
            return settings.get(key);
        }

        public void choose(Map<String, String> store, Joystick.Info select) {
            settings.putAll(store);
            if (select != null) {
                selects.add(select);
                selected = select;
            }
        }

        public boolean connected() {
            return connected;
        }

        public String endButton() {
            return "STANDBY MODE";
        }

        public boolean roverLinked() {
            return roverLinked;
        }

        public boolean roverDisarmed() {
            return roverDisarmed;
        }

        public String inUseNow() {
            return inUse;
        }

        public boolean mappingValid() {
            return mappingValid;
        }

        public boolean droneCalibrated() {
            return droneCalibrated;
        }

        public short[] channels() {
            return channels;
        }

        public int channelRows() {
            return 8;
        }

        public de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes() {
            return null;
        }

        public void calibrateDrone(Window over) {
            droneCalibrations++;
        }

        public void calibrateRover(Window over) {
            roverCalibrations++;
        }
    }

    private static <T> T onEdt(java.util.concurrent.Callable<T> c) throws Exception {
        Object[] out = new Object[1];
        Exception[] err = new Exception[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                out[0] = c.call();
            } catch (Exception e) {
                err[0] = e;
            }
        });
        if (err[0] != null) throw err[0];
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    @Test
    void offersAutoAndEveryControllerTheOneInUseMarked() throws Exception {
        FakeHost h = new FakeHost();
        ControllerSetupScreen.View v = onEdt(() -> new ControllerSetupScreen.View(h, () -> null));
        assertEquals(List.of("AUTO", "TX16S JOYSTICK - RADIO - IN USE", "XBOX CONTROLLER - PAD"), onEdt(v::rows));
        assertEquals("AUTO", onEdt(v::chosenRow), "rover.input never set: AUTO");
        assertTrue(onEdt(v::says).contains("IN USE NOW: TX16S Joystick"), onEdt(v::says));
        assertTrue(onEdt(v::says).contains("PLUGGED IN"));
        assertTrue(onEdt(v::says).contains("DRONE: CALIBRATED"));
        assertTrue(onEdt(v::says).contains("ROVER: NOT CALIBRATED"));
    }

    @Test
    void aPressKeepsTheChoiceUnderTodaysKeys() throws Exception {
        FakeHost h = new FakeHost();
        ControllerSetupScreen.View v = onEdt(() -> new ControllerSetupScreen.View(h, () -> null));
        assertTrue(onEdt(() -> v.pressRow("XBOX CONTROLLER - PAD")));
        assertEquals("PAD", h.settings.get(RoverDriving.PICK_KEY));
        assertEquals("Xbox Controller", h.settings.get(MainWindow.JOYSTICK_KEY));
        assertEquals(List.of(PAD), h.selects, "read from now on");
        onEdt(() -> {
            v.refresh();
            return null;
        });
        assertEquals("XBOX CONTROLLER - PAD - IN USE", onEdt(v::chosenRow));
        assertTrue(onEdt(() -> v.pressRow("AUTO")));
        assertEquals("AUTO", h.settings.get(RoverDriving.PICK_KEY));
        assertEquals("TX16S Joystick", h.settings.get(MainWindow.JOYSTICK_KEY), "AUTO: a drone flies with the radio");
        assertEquals("AUTO", onEdt(v::chosenRow));
    }

    @Test
    void nothingIsChosenWhileConnected() throws Exception {
        FakeHost h = new FakeHost();
        h.connected = true;
        ControllerSetupScreen.View v = onEdt(() -> new ControllerSetupScreen.View(h, () -> null));
        assertFalse(onEdt(() -> v.pressRow("XBOX CONTROLLER - PAD")), "locked");
        assertTrue(h.settings.isEmpty() && h.selects.isEmpty(), "nothing stored");
        assertTrue(onEdt(v::says).contains("Locked while connected: STANDBY MODE first"), onEdt(v::says));
    }

    @Test
    void theCalibrationsOpenAsTheyDidAndLockAsCalibrateDid() throws Exception {
        FakeHost h = new FakeHost();
        ControllerSetupScreen.View v = onEdt(() -> new ControllerSetupScreen.View(h, () -> null));
        assertTrue(onEdt(v::droneOffered) && onEdt(v::roverOffered), "no link, a controller: both");
        onEdt(() -> {
            v.pressDrone();
            v.pressRover();
            return null;
        });
        assertEquals(1, h.droneCalibrations);
        assertEquals(1, h.roverCalibrations);

        h.connected = true; // a drone connected
        onEdt(() -> {
            v.refresh();
            return null;
        });
        assertFalse(onEdt(v::droneOffered) || onEdt(v::roverOffered));
        String says = onEdt(v::says);
        assertTrue(says.contains("CALIBRATE IS LOCKED") && says.contains("Connected: STANDBY MODE first. No sticks may reach the drone while calibrating."), says);
        assertTrue(says.contains(RoverCalibration.DRONE_NOT_ROVER), says);
        onEdt(() -> {
            v.pressDrone();
            v.pressRover();
            return null;
        });
        assertEquals(1, h.droneCalibrations, "locked: nothing opens");
        assertEquals(1, h.roverCalibrations);

        h.roverLinked = true; // a rover connected, armed or not heard
        onEdt(() -> {
            v.refresh();
            return null;
        });
        assertFalse(onEdt(v::roverOffered));
        assertTrue(onEdt(v::says).contains("DISARM FIRST"));
        h.roverDisarmed = true;
        onEdt(() -> {
            v.refresh();
            return null;
        });
        assertTrue(onEdt(v::roverOffered), "a rover known disarmed: its own calibration");
        assertFalse(onEdt(v::droneOffered));

        h.connected = false;
        h.roverLinked = false;
        h.selected = null;
        h.seen = List.of();
        onEdt(() -> {
            v.refresh();
            return null;
        });
        assertFalse(onEdt(v::droneOffered) || onEdt(v::roverOffered), "no controller");
        assertTrue(onEdt(v::says).contains("NO CONTROLLER"));
    }

    @Test
    void paintsOffTheScreen() throws Exception {
        FakeHost h = new FakeHost();
        ControllerSetupScreen.View v = onEdt(() -> new ControllerSetupScreen.View(h, () -> null));
        BufferedImage img = onEdt(() -> {
            v.refresh();
            v.setSize(v.getPreferredSize());
            v.doLayout();
            layoutAll(v);
            BufferedImage b = new BufferedImage(v.getWidth(), v.getHeight(), BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = b.createGraphics();
            v.paint(g);
            g.dispose();
            return b;
        });
        assertTrue(img.getWidth() > 300 && img.getHeight() > 300, img.getWidth() + " x " + img.getHeight());
        System.out.println("C2 view size " + img.getWidth() + " x " + img.getHeight());
        String out = System.getenv("DRAUPNE_C2_SHOTS");
        if (out != null) javax.imageio.ImageIO.write(img, "png", new java.io.File(out, "controller-setup.png"));
    }

    static void layoutAll(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component k : c.getComponents()) if (k instanceof java.awt.Container kc) layoutAll(kc);
    }
}
