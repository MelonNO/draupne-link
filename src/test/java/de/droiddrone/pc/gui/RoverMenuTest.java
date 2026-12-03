package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 6, section 5 (the pilot: "Make rover settings be a tab such as tools and video"): the ROVER menu in the
 * menu bar, shown while a rover is chosen or connected; its sections in the pilot's order, each row asking through its
 * owner's own call. Made, never shown.
 */
class RoverMenuTest {
    long now = 10_000;
    final List<RoverWire.Set> sent = new ArrayList<>();
    final Map<String, String> saved = new HashMap<>();
    RoverDriving d;
    String chosen;
    RoverMenu menu;
    int calibrations, relayouts;

    RoverDriving rover() {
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
        GamepadInput.Source none = new GamepadInput.Source() {
            public List<Joystick.Info> pads() {
                return List.of();
            }

            public PadState read(Joystick.Info p) {
                return null;
            }

            public boolean isPad(Joystick.Info device) {
                return false;
            }
        };
        RoverDriving r = new RoverDriving(link, new DriveInput(link, DriveInput.Layout.DEFAULT, () -> now), new GamepadInput(none),
                () -> RoverDriving.Pick.AUTO, () -> now);
        r.settings(new RoverSettings(saved::get, saved::putAll));
        return r;
    }

    static RoverWire.State state(boolean armed) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | (armed ? RoverWire.FLAG_ARMED : 0);
        RoverDriveWire.State dw = new RoverDriveWire.State();
        dw.flags = RoverDriveWire.FLAG_POSITION_OK | RoverDriveWire.FLAG_OUTPUTS_OK;
        dw.autoLimitX10 = 60;
        dw.waitS = 30;
        s.extras.put(RoverDriveWire.EXTRA_ID, dw.encode());
        RoverCamWire.State c = new RoverCamWire.State();
        s.extras.put(RoverCamWire.EXTRA_ID, c.encode());
        return s;
    }

    RoverMenu menu(RoverAutoUi auto) throws Exception {
        RoverMenu[] m = {null};
        SwingUtilities.invokeAndWait(() -> m[0] = new RoverMenu(() -> d, auto, saved::get, saved::putAll, () -> chosen, () -> calibrations++, () -> relayouts++));
        menu = m[0];
        return m[0];
    }

    @AfterEach
    void stop() {
        if (menu != null) menu.stop();
    }

    /** The texts of a menu's rows, in order. */
    static List<String> texts(MenuElement m) {
        List<String> t = new ArrayList<>();
        for (MenuElement e : (m instanceof JMenu j ? j.getPopupMenu() : m).getSubElements())
            if (e instanceof JMenuItem i) t.add(i.getText());
        return t;
    }

    /** A row by the start of its text, searched through every submenu. */
    static JMenuItem find(MenuElement m, String start) {
        for (MenuElement e : (m instanceof JMenu j ? j.getPopupMenu() : m).getSubElements()) {
            if (e instanceof JMenuItem i && i.getText().startsWith(start)) return i;
            if (e instanceof JMenu j) {
                JMenuItem i = find(j, start);
                if (i != null) return i;
            }
        }
        return null;
    }

    @Test
    void shownWhileARoverIsChosenOrConnected() {
        assertFalse(RoverMenu.shown(null, false));
        assertFalse(RoverMenu.shown("MobileWhiskey", false), "a drone chosen: no ROVER");
        assertTrue(RoverMenu.shown("RoverAlpha", false), "a rover chosen (kept from the last run too)");
        assertTrue(RoverMenu.shown("MobileWhiskey", true), "a rover connected");
    }

    @Test
    void theButtonFollowsTheDeviceChosenAndCalibrationOpens() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            menu.tick();
            assertFalse(menu.button().isVisible(), "nothing chosen: no ROVER");
            chosen = "RoverAlpha";
            menu.tick();
            assertTrue(menu.button().isVisible());
            assertEquals(1, relayouts, "the menu bar laid out again");
            chosen = "MobileWhiskey";
            menu.tick();
            assertFalse(menu.button().isVisible(), "a drone chosen, no rover connected: gone");
            assertEquals("ROVER", menu.button().getText().toUpperCase());
            find(menu.menu(), "CALIBRATION...").doClick();
            assertEquals(1, calibrations, "CALIBRATION... opens the controller calibration");
        });
    }

    @Test
    void theSectionsInThePilotsOrder() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            List<String> t = texts(menu.menu());
            assertEquals("DRIVING", t.get(0));
            assertEquals("CAMERA", t.get(1));
            assertEquals("HOME", t.get(2));
            assertEquals("PARKED", t.get(3));
            assertTrue(t.get(4).startsWith("WARNINGS"), t.get(4));
            assertEquals("CALIBRATION...", t.get(5));
            assertEquals(6, t.size(), String.valueOf(t));
            for (String gone : new String[]{"REC", "LOCK", "UNLOCK"})
                assertNull(find(menu.menu(), gone), gone + " is gone (round 6)");
        });
    }

    @Test
    void drivingWithNoRoverIsGreyedWithWhy() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            JMenu driving = (JMenu) m.getComponent(0);
            List<String> t = texts(driving);
            assertEquals("Keyboard control: - (no rover connected)", t.get(0));
            assertEquals("Keyboard control: the keys", t.get(1));
            assertTrue(t.get(2).startsWith("Drive back when the link is lost: -"), t.get(2));
            assertTrue(t.get(3).startsWith("Self-driving speed limit: -"), t.get(3));
            assertFalse(find(m, "Keyboard control: -").isEnabled());
            assertFalse(find(m, "Drive back").isEnabled());
            assertFalse(find(m, "Self-driving speed").isEnabled());
            assertTrue(find(m, "Keyboard control: the keys").isEnabled(), "the keys can be read any time");
            assertNotNull(find(m, "Space: cancel self-driving"));
        });
        assertTrue(sent.isEmpty());
    }

    @Test
    void drivingAsksThroughItsOwnersCalls() throws Exception {
        d = rover();
        d.drive().onRoverState(state(false));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            assertEquals("Drive back when the link is lost: 30 s", find(m, "Drive back").getText());
            assertEquals("Self-driving speed limit: 6 km/h", find(m, "Self-driving speed").getText());
            assertTrue(((JMenuItem) find(m, "6 km/h")).isSelected(), "what the rover reports is the one ticked");
            assertEquals("Keyboard control: OFF", find(m, "Keyboard control").getText());
            find(m, "Keyboard control").doClick();
            assertTrue(d.keys().on(), "Keyboard control: KeyDrive's own switch");
            assertEquals("Keyboard control: ON", find(menu.menu(), "Keyboard control").getText());
            find(m, "8 km/h").doClick();
            assertEquals("Self-driving speed limit: 6 km/h ...", find(menu.menu(), "Self-driving speed").getText(),
                    "the rover's word until it answers, never the wish");
            find(menu.menu(), "Wait longer").doClick();
        });
        for (int i = 0; i < 6; i++) { // RoverSets: one in flight at a time; no rover answers here - each gives up, the next goes
            now += 2100;
            d.drive().sets().poll(now);
        }
        assertTrue(sent.stream().anyMatch(s -> s.item == RoverDriveWire.SET_SPEED_LIMIT_AUTO && s.value == 80), "8 km/h: ROVER_SET 18, 80");
        assertTrue(sent.stream().anyMatch(s -> s.item == RoverDriveWire.SET_LINKLOSS_WAIT), "the wait: ROVER_SET 80");
    }

    @Test
    void cameraLookBackAndMastHeight() throws Exception {
        d = rover();
        d.drive().onRoverState(state(false));
        menu(null);
        de.droiddrone.pc.rover.cam.RoverCamView.Settings mastBefore = de.droiddrone.pc.rover.cam.RoverCamView.settings();
        try {
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.menu();
                JMenuItem look = find(m, "Look back when reversing");
                assertEquals("Look back when reversing: OFF", look.getText());
                assertTrue(look.isEnabled());
                assertFalse(look.isSelected(), "what the rover reports: off");
                look.doClick();
                assertEquals("Look back when reversing: OFF ...", find(menu.menu(), "Look back").getText(), "the rover's word until it answers");
                find(menu.menu(), "2.0 m").doClick();
                assertEquals(2.0, de.droiddrone.pc.rover.cam.RoverCamView.settings().mastM(), 1e-9);
                assertEquals("2.0", saved.get(de.droiddrone.pc.rover.cam.RoverCamView.MAST_KEY), "this PC's, kept");
                assertEquals("Mast height: 2.0 m", find(menu.menu(), "Mast height").getText());
            });
            for (int i = 0; i < 4; i++) {
                now += 2100;
                d.drive().sets().poll(now);
            }
            assertTrue(sent.stream().anyMatch(x -> x.item == RoverCamWire.SET_BACK_WHEN_REVERSING && x.value == 1), "the camera's own set " + sent);
        } finally {
            de.droiddrone.pc.rover.cam.RoverCamView.settings(mastBefore);
        }
    }

    @Test
    void homeRoutesOnlyWhileArmed() throws Exception {
        d = rover();
        d.drive().onRoverState(state(true));
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        RoverAutoUi[] u = {null};
        SwingUtilities.invokeAndWait(() -> {
            u[0] = new RoverAutoUi(null, port);
            u[0].showBoxes = false;
        });
        menu(u[0]);
        SwingUtilities.invokeAndWait(() -> {
            JMenuItem home = find(menu.menu(), "Home routes...");
            assertEquals("Home routes...", home.getText());
            assertTrue(home.isEnabled(), "armed: offered");
            home.doClick();
            assertNotNull(u[0].box(), "its HOME ROUTES box, nothing sent");
            assertTrue(port.sent.isEmpty());
            port.armed = false;
            JMenuItem again = find(menu.menu(), "Home routes...");
            assertEquals("Home routes... (arm first)", again.getText());
            assertFalse(again.isEnabled());
            u[0].box().dispose();
        });
    }

    static RoverWire.State parked(boolean armed, int views) {
        RoverWire.State s = state(armed);
        s.extras.put(de.droiddrone.rover.RoverParkWire.EXTRA_PARK, new de.droiddrone.rover.RoverParkWire.Park(
                de.droiddrone.rover.RoverParkWire.Park.NORMAL, 1, de.droiddrone.rover.RoverParkWire.OVERWATCH_OFF, 0, views, 0, 30,
                de.droiddrone.rover.RoverParkWire.OVERWATCH_HOLD).encode());
        return s;
    }

    @Test
    void parkedOnlyWhileDisarmedThroughItsOwnersCalls() throws Exception {
        d = rover();
        d.drive().onRoverState(parked(false, 1));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            assertEquals(List.of("Overwatch HOLD", "Overwatch SWEEP (save two views first)", "Save view (1 saved)", "Clear views"),
                    texts((JMenu) m.getComponent(3)));
            assertTrue(find(m, "Overwatch HOLD").isSelected(), "the rover's choice ticked");
            assertFalse(find(m, "Overwatch SWEEP").isEnabled(), "one view: no sweep");
            find(m, "Overwatch HOLD").doClick();
            find(m, "Save view").doClick();
            find(m, "Clear views").doClick();
        });
        for (int i = 0; i < 6; i++) {
            now += 2100;
            d.drive().sets().poll(now);
        }
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_OVERWATCH), "HOLD " + sent);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_SAVE_VIEW), "Save view " + sent);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_CLEAR_VIEWS), "Clear views " + sent);
        sent.clear();
        d.drive().onRoverState(parked(true, 2));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            for (String r : new String[]{"Overwatch HOLD", "Overwatch SWEEP", "Save view", "Clear views"}) {
                JMenuItem i = find(m, r);
                assertEquals(r + " (only while disarmed)", i.getText());
                assertFalse(i.isEnabled(), r);
            }
        });
    }

    String flown = "RoverAlpha";

    @Test
    void warningsArePerRoverByItsNameAndANewRoverTakesTheDefaults() throws Exception {
        de.droiddrone.pc.rover.cam.RoverCamView.Tilt tiltBefore = de.droiddrone.pc.rover.cam.RoverCamView.tilt();
        de.droiddrone.pc.rover.cam.RoverCamView.YawZone zoneBefore = de.droiddrone.pc.rover.cam.RoverCamView.yawZone();
        try {
            chosen = "RoverAlpha"; // chosen, not connected: its own rows
            menu(null);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("WARNINGS: RoverAlpha", ((JMenuItem) menu.menu().getComponent(4)).getText());
                assertEquals("Pitch amber from: 25 deg", find(menu.menu(), "Pitch amber").getText(), "never seen: the defaults");
                find(find(menu.menu(), "Pitch amber"), "35 deg").doClick();
                find(find(menu.menu(), "Yaw red zone from +"), "150 deg").doClick();
            });
            assertEquals("35", saved.get(RoverMenu.key("RoverAlpha", "pitchAmberDeg")), "kept in this PC's settings by its name");
            assertEquals("36", saved.get(RoverMenu.key("RoverAlpha", "pitchRedDeg")), "red stays above amber");
            menu.stop();
            menu(null); // a new run reads them back
            assertEquals(new RoverMenu.Warnings(35, 36, 15, 20, 150, 159), menu.warnings("RoverAlpha"));
            assertEquals(RoverMenu.Warnings.DEFAULT, menu.warnings("RoverBravo"), "a rover never seen: the defaults");
            menu.stop();

            d = rover(); // RoverAlpha connects: its own warnings in force - the tilt warning and the dials
            de.droiddrone.pc.rover.auto.AutoPort port = (de.droiddrone.pc.rover.auto.AutoPort) java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{de.droiddrone.pc.rover.auto.AutoPort.class}, (o, m, a) -> switch (m.getName()) {
                        case "name" -> flown; // only its name matters here
                        case "pilotOfRover" -> true;
                        case "hashCode" -> 1;
                        case "equals" -> o == a[0];
                        case "toString" -> "port";
                        default -> m.getReturnType() == boolean.class ? false : m.getReturnType().isPrimitive() && m.getReturnType() != void.class ? 0 : null;
                    });
            RoverAutoUi[] u = {null};
            SwingUtilities.invokeAndWait(() -> u[0] = new RoverAutoUi(null, port));
            menu(u[0]);
            SwingUtilities.invokeAndWait(() -> menu.tick());
            assertEquals(35, d.settings().tilt().pitchWarnDeg());
            assertEquals(36, d.settings().tilt().pitchAlarmDeg());
            assertEquals(35, de.droiddrone.pc.rover.cam.RoverCamView.tilt().pitchAmberDeg(), 1e-9);
            assertEquals(150, de.droiddrone.pc.rover.cam.RoverCamView.yawZone().rightDeg(), 1e-9);
            flown = "RoverBravo"; // another rover, never seen: the defaults
            SwingUtilities.invokeAndWait(() -> menu.tick());
            assertEquals(25, d.settings().tilt().pitchWarnDeg());
            assertEquals(162, de.droiddrone.pc.rover.cam.RoverCamView.yawZone().rightDeg(), 1e-9);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("WARNINGS: RoverBravo", ((JMenuItem) menu.menu().getComponent(4)).getText(), "the connected rover's");
                find(find(menu.menu(), "Roll red from"), "30 deg").doClick();
            });
            assertEquals(30, d.settings().tilt().rollAlarmDeg(), "set for the rover connected: in force at once");
            assertEquals(new RoverMenu.Warnings(35, 36, 15, 20, 150, 159), menu.warnings("RoverAlpha"), "RoverAlpha's untouched");
        } finally {
            de.droiddrone.pc.rover.cam.RoverCamView.tilt(tiltBefore);
            de.droiddrone.pc.rover.cam.RoverCamView.yawZone(zoneBefore);
        }
    }

    @Test
    void noRoverChosenNoWarningsRows() throws Exception {
        chosen = "MobileWhiskey";
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JMenuItem w = (JMenuItem) menu.menu().getComponent(4);
            assertEquals("WARNINGS (choose a rover)", w.getText());
            assertFalse(w.isEnabled());
        });
    }
}
