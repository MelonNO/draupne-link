package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 4, TOOLS > Rover settings: each row shows what the rover reports and asks through its owner's call
 * (ROVER_SET 18 for the self-driving limit, 32 for the lock ...); rover rows greyed with no rover ("no rover connected"),
 * the parked and lock rows only while disarmed, HOME only while armed; this PC's tilt thresholds and mast height always.
 * Made, never shown; with DRAUPNE_ROUND4_SHOTS set its pictures go to round4\shots\i-settings-*.png.
 */
class RoverSettingsWindowTest {
    private long now = 10_000;
    private final List<RoverWire.Set> sent = new ArrayList<>();
    private RoverDriving d;
    private final Map<String, String> saved = new HashMap<>();

    private RoverDriving rover() {
        RoverLinkPort link = new RoverLinkPort() {
            public boolean send(byte packetId, byte[] payload) {
                if (packetId == RoverWire.ROVER_SET) sent.add(RoverWire.Set.decode(payload, 0, payload.length));
                return true;
            }

            public boolean stop() {
                return true;
            }

            public boolean go() {
                return true;
            }

            public int mode() {
                return RoverRules.MODE_MANUAL;
            }

            public boolean isGroundVehicle() {
                return true;
            }
        };
        Joystick.Info pad = new Joystick.Info(0, "Xbox Controller", "pad-guid");
        GamepadInput.Source none = new GamepadInput.Source() {
            public List<Joystick.Info> pads() {
                return List.of();
            }

            public PadState read(Joystick.Info p) {
                return null;
            }

            public boolean isPad(Joystick.Info device) {
                return device.sameDevice(pad);
            }
        };
        RoverDriving r = new RoverDriving(link, new DriveInput(link, DriveInput.Layout.DEFAULT, () -> now), new GamepadInput(none),
                () -> RoverDriving.Pick.AUTO, () -> now);
        r.settings(new RoverSettings(saved::get, saved::putAll));
        return r;
    }

    static RoverWire.State state(boolean armed, boolean locked) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | (armed ? RoverWire.FLAG_ARMED : 0) | (locked ? RoverWire.FLAG_LOCKED : 0);
        RoverDriveWire.State dw = new RoverDriveWire.State();
        dw.flags = RoverDriveWire.FLAG_POSITION_OK | RoverDriveWire.FLAG_OUTPUTS_OK;
        dw.autoLimitX10 = 60;
        dw.waitS = 30;
        s.extras.put(RoverDriveWire.EXTRA_ID, dw.encode());
        RoverCamWire.State c = new RoverCamWire.State();
        c.flags = RoverCamWire.FLAG_RECORD_WHEN_ARMED;
        s.extras.put(RoverCamWire.EXTRA_ID, c.encode());
        return s;
    }

    private RoverSettingsWindow window(RoverAutoUi auto) throws Exception {
        RoverSettingsWindow[] w = {null};
        SwingUtilities.invokeAndWait(() -> w[0] = new RoverSettingsWindow(null, () -> d, auto, saved::get, saved::putAll));
        return w[0];
    }

    @Test
    void withNoRoverOnlyThisPcsRows() throws Exception {
        RoverSettingsWindow w = window(null);
        SwingUtilities.invokeAndWait(() -> {
            Map<String, String[]> s = w.shown();
            for (String r : new String[]{"SPEED LIMIT", "DRIVE BACK", "KEYS", "REC WHEN ARMED", "LOCK", "OVERWATCH"}) {
                assertEquals("-", s.get(r)[0], r);
                assertEquals("no rover connected", s.get(r)[1], r);
                assertFalse(w.press(r, r.equals("LOCK") ? "LOCK" : r.equals("OVERWATCH") ? "HOLD" : r.equals("SPEED LIMIT") ? "+" : "ON / OFF"), r);
            }
            assertEquals("25 / 30 deg", s.get("TILT PITCH")[0]);
            assertTrue(w.press("TILT PITCH", "WARN +"), "this PC's: always");
            assertEquals("26", saved.get(RoverSettings.PITCH_WARN_KEY));
            w.dispose();
        });
        assertTrue(sent.isEmpty());
    }

    @Test
    void aDisarmedRoverItsOwnWordsAndItsOwnersCalls() throws Exception {
        d = rover();
        d.drive().onRoverState(state(false, false));
        RoverSettingsWindow w = window(null);
        RoverCamView.Settings mastBefore = RoverCamView.settings();
        try {
            SwingUtilities.invokeAndWait(() -> {
                w.refresh();
                Map<String, String[]> s = w.shown();
                assertEquals("6 km/h", s.get("SPEED LIMIT")[0], "what the rover reports");
                assertEquals("ON", s.get("REC WHEN ARMED")[0]);
                assertEquals("OFF", s.get("BACK WHEN REVERSING")[0]);
                assertEquals("UNLOCKED", s.get("LOCK")[0]);
                assertEquals("OFF", s.get("KEYS")[0]);
                assertTrue(w.press("SPEED LIMIT", "+"));
                assertTrue(w.press("LOCK", "LOCK"));
                assertTrue(w.press("KEYS", "ON / OFF"));
                assertTrue(w.press("BACK WHEN REVERSING", "ON / OFF"));
                assertTrue(w.press("MAST HEIGHT", "+"));
                w.refresh();
                assertEquals("6 km/h ...", w.shown().get("SPEED LIMIT")[0], "the rover's word until it answers, never the wish");
                assertEquals("ON", w.shown().get("KEYS")[0]);
            });
            for (int i = 0; i < 12; i++) { // RoverSets: one in flight at a time; no rover answers here - each gives up, the next goes
                now += 2100;
                d.drive().sets().poll(now);
            }
            assertTrue(sent.stream().anyMatch(x -> x.item == RoverDriveWire.SET_SPEED_LIMIT_AUTO && x.value == 70), "ROVER_SET 18: 7 km/h " + sent);
            assertTrue(sent.stream().anyMatch(x -> x.item == RoverWire.SET_LOCK && x.value == 1), "ROVER_SET 32: lock");
            assertTrue(sent.stream().anyMatch(x -> x.item == RoverCamWire.SET_BACK_WHEN_REVERSING), "the camera's own set");
            assertEquals(mastBefore.mastM() + 0.1, RoverCamView.settings().mastM(), 1e-9);
            assertNotNull(saved.get(RoverCamView.MAST_KEY));
            SwingUtilities.invokeAndWait(w::dispose);
        } finally {
            RoverCamView.settings(mastBefore);
        }
    }

    @Test
    void armedNoLockNoParkedButHome() throws Exception {
        d = rover();
        d.drive().onRoverState(state(true, false));
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        RoverAutoUi[] u = {null};
        SwingUtilities.invokeAndWait(() -> {
            u[0] = new RoverAutoUi(null, port);
            u[0].showBoxes = false;
        });
        RoverSettingsWindow w = window(u[0]);
        SwingUtilities.invokeAndWait(() -> {
            w.refresh();
            Map<String, String[]> s = w.shown();
            assertEquals("only while disarmed", s.get("LOCK")[1]);
            assertFalse(w.press("LOCK", "LOCK"));
            assertTrue(w.press("HOME", "HOME..."), "armed: HOME offered");
            assertNotNull(u[0].box(), "its approval box, nothing sent");
            assertTrue(port.sent.isEmpty());
            port.armed = false;
            w.refresh();
            assertEquals("ARM first", w.shown().get("HOME")[1]);
            assertFalse(w.press("HOME", "HOME..."));
            w.dispose();
        });
    }

    /** Builder L's two settings: the yaw dial's red zone, +162 / -159 by default, 1 deg a press, 90 - 180 each, kept. */
    @Test
    void theYawDialsRedZone() throws Exception {
        RoverCamView.YawZone before = RoverCamView.yawZone();
        RoverCamView.yawZone(RoverCamView.YawZone.DEFAULT);
        try {
            RoverSettingsWindow w = window(null);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("+162 / -159 deg", w.shown().get("YAW RED ZONE")[0]);
                assertTrue(w.press("YAW RED ZONE", "RIGHT +"), "this PC's: always");
                assertTrue(w.press("YAW RED ZONE", "LEFT -"));
                w.refresh();
                assertEquals("+163 / -158 deg", w.shown().get("YAW RED ZONE")[0]);
                w.dispose();
            });
            assertEquals("163", saved.get(RoverCamView.YAW_RED_RIGHT_KEY));
            assertEquals("158", saved.get(RoverCamView.YAW_RED_LEFT_KEY));
            assertEquals(new RoverCamView.YawZone(163, 158), RoverCamView.YawZone.of(saved::get), "as L reads them back");
            RoverCamView.yawZone(new RoverCamView.YawZone(180, 90));
            RoverSettingsWindow e = window(null);
            SwingUtilities.invokeAndWait(() -> {
                e.press("YAW RED ZONE", "RIGHT +");
                e.press("YAW RED ZONE", "LEFT -");
                e.refresh();
                assertEquals("+180 / -90 deg", e.shown().get("YAW RED ZONE")[0], "held to 90 - 180");
                e.dispose();
            });
        } finally {
            RoverCamView.yawZone(before);
        }
    }

    @Test
    void pictures() throws Exception {
        String shots = System.getenv("DRAUPNE_ROUND4_SHOTS");
        d = rover();
        d.drive().onRoverState(state(false, false));
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        port.armed = false;
        RoverAutoUi[] u = {null};
        SwingUtilities.invokeAndWait(() -> u[0] = new RoverAutoUi(null, port));
        RoverSettingsWindow[] w = {window(u[0]), null};
        BufferedImage[] img = new BufferedImage[2];
        SwingUtilities.invokeAndWait(() -> {
            w[0].refresh();
            img[0] = paint(w[0]);
            w[0].dispose();
        });
        d = null;
        w[1] = window(null);
        SwingUtilities.invokeAndWait(() -> {
            w[1].refresh();
            img[1] = paint(w[1]);
            w[1].dispose();
        });
        assertTrue(img[0].getWidth() > 300 && img[0].getHeight() > 300);
        if (shots != null) {
            Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round4", "shots");
            Files.createDirectories(out);
            ImageIO.write(img[0], "png", out.resolve("i-settings-rover.png").toFile());
            ImageIO.write(img[1], "png", out.resolve("i-settings-no-rover.png").toFile());
        }
    }

    private static BufferedImage paint(RoverSettingsWindow w) {
        w.pack();
        java.awt.Container c = w.getContentPane();
        c.doLayout();
        BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.printAll(g);
        g.dispose();
        return img;
    }
}
