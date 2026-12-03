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

import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static de.droiddrone.pc.gui.RoverTabTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 6, section 5 (the pilot: "Make rover settings be a tab such as tools and video"): the ROVER menu in the
 * menu bar, shown while a rover is chosen or connected; its sections in the pilot's order, each row asking through its
 * owner's own call. Round 9: the rows are found on their section's page (RoverTabTest's helpers), no longer in
 * submenus; what each row does is pinned as before. Made, never shown.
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

    void poll(int times) {
        for (int i = 0; i < times; i++) { // RoverSets: one in flight at a time; no rover answers here - each gives up, the next goes
            now += 2100;
            d.drive().sets().poll(now);
        }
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
            JPopupMenu m = menu.menu();
            assertTrue(row(m, "CALIBRATION") instanceof MenuRows.WindowRow, "round 9: a row that opens a window");
            ((MenuRows.WindowRow) row(m, "CALIBRATION")).doClick();
            assertEquals(1, calibrations, "CALIBRATION opens the controller calibration");
        });
    }

    @Test
    void theSectionsInThePilotsOrder() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            assertEquals(List.of("DRIVING", "CAMERA", "HOME", "PARKED", "WARNINGS", "BOOT", "CALIBRATION"), titles(m), "round 9: BOOT before CALIBRATION");
            List<String> all = new ArrayList<>();
            for (String p : new String[]{RoverMenu.DRIVING, RoverMenu.KEYS_PAGE, RoverMenu.CAMERA, RoverMenu.HOME, RoverMenu.PARKED,
                    RoverMenu.WARNINGS, RoverMenu.BOOT}) {
                menu.open(p);
                all.addAll(titles(m));
            }
            for (String gone : new String[]{"REC", "LOCK", "UNLOCK"})
                assertFalse(all.stream().anyMatch(t -> t.startsWith(gone)), gone + " is gone (round 6) " + all);
        });
    }

    @Test
    void drivingWithNoRoverIsGreyedWithWhy() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            assertEquals(RoverMenu.DRIVING, titles(m).get(0));
            click(m, RoverMenu.DRIVING);
            assertEquals(RoverMenu.DRIVING, menu.page());
            assertEquals(List.of("DRIVING", "KEYBOARD CONTROL", "THE KEYS", "DRIVE BACK", "DRIVE BACK AFTER", "SELF-DRIVING SPEED"), titles(m));
            assertEquals("Back to ROVER", detail(row(m, "DRIVING")));
            for (String r : new String[]{"KEYBOARD CONTROL", "DRIVE BACK", "DRIVE BACK AFTER", "SELF-DRIVING SPEED"}) {
                assertFalse(row(m, r).isEnabled(), r);
                assertEquals("No rover connected", detail(row(m, r)), r);
            }
            assertTrue(row(m, "THE KEYS").isEnabled(), "the keys can be read any time");
            click(m, "THE KEYS");
            assertEquals(RoverMenu.KEYS_PAGE, menu.page());
            assertTrue(titles(m).contains("SPACE"), titles(m).toString());
            assertEquals("cancel self-driving", detail(row(m, "SPACE")));
            click(m, "KEYS");
            assertEquals(RoverMenu.DRIVING, menu.page(), "BACK goes to DRIVING");
            click(m, "DRIVING");
            assertNull(menu.page(), "and BACK again to the sections");
        });
        assertTrue(sent.isEmpty());
    }

    @Test
    void drivingAsksThroughItsOwnersCalls() throws Exception {
        d = rover();
        d.drive().onRoverState(RoverMenuTest.state(false));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.DRIVING);
            assertEquals("30 s", ((MenuRows.StepRow) row(m, "DRIVE BACK AFTER")).value());
            assertEquals("6 km/h", ((MenuRows.StepRow) row(m, "SELF-DRIVING SPEED")).value());
            MenuRows.SwitchRow keys = (MenuRows.SwitchRow) row(m, "KEYBOARD CONTROL");
            assertFalse(keys.isOn());
            click(m, "KEYBOARD CONTROL");
            assertTrue(d.keys().on(), "Keyboard control: KeyDrive's own switch");
            assertTrue(keys.isOn());
            assertEquals(RoverMenu.DRIVING, menu.page(), "the menu stays on its page");
            step(m, "SELF-DRIVING SPEED", 1);
            assertEquals("6 km/h", ((MenuRows.StepRow) row(m, "SELF-DRIVING SPEED")).value(), "the rover's word until it answers, never the wish");
            assertEquals("Asking the rover ...", detail(row(m, "SELF-DRIVING SPEED")));
            step(m, "DRIVE BACK AFTER", 1);
        });
        poll(6);
        assertTrue(sent.stream().anyMatch(s -> s.item == RoverDriveWire.SET_SPEED_LIMIT_AUTO && s.value == 80), "6 -> 8 km/h: ROVER_SET 18, 80 " + sent);
        assertTrue(sent.stream().anyMatch(s -> s.item == RoverDriveWire.SET_LINKLOSS_WAIT && s.value == 45), "30 -> 45 s: ROVER_SET 80 " + sent);
    }

    @Test
    void cameraLookBackAndMastHeight() throws Exception {
        d = rover();
        d.drive().onRoverState(RoverMenuTest.state(false));
        menu(null);
        de.droiddrone.pc.rover.cam.RoverCamView.Settings before = de.droiddrone.pc.rover.cam.RoverCamView.settings();
        try {
            de.droiddrone.pc.rover.cam.RoverCamView.settings(new de.droiddrone.pc.rover.cam.RoverCamView.Settings(1.0, before.hfov1xDeg()));
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.menu();
                click(m, RoverMenu.CAMERA);
                assertEquals(List.of("CAMERA", "LOOK BACK WHEN REVERSING", "CAMERA HEIGHT"), titles(m));
                MenuRows.SwitchRow look = (MenuRows.SwitchRow) row(m, "LOOK BACK WHEN REVERSING");
                assertTrue(look.isEnabled());
                assertFalse(look.isOn(), "what the rover reports: off");
                click(m, "LOOK BACK WHEN REVERSING");
                assertEquals("Asking the rover ...", detail(look), "the rover's word until it answers");
                MenuRows.StepRow height = (MenuRows.StepRow) row(m, "CAMERA HEIGHT");
                assertEquals("For the view on the map", detail(height), "round 9: what it is for, in a few words");
                assertEquals("1.0 m", height.value());
                step(m, "CAMERA HEIGHT", 1);
                assertEquals(1.5, de.droiddrone.pc.rover.cam.RoverCamView.settings().mastM(), 1e-9);
                assertEquals("1.5", saved.get(de.droiddrone.pc.rover.cam.RoverCamView.MAST_KEY), "this PC's, kept");
                assertEquals("1.5 m", height.value());
                step(m, "CAMERA HEIGHT", -1);
                step(m, "CAMERA HEIGHT", -1);
                assertEquals("0.5 m", height.value());
                step(m, "CAMERA HEIGHT", -1);
                assertEquals("0.5 m", height.value(), "the lowest stays");
            });
            poll(4);
            assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverCamWire.SET_BACK_WHEN_REVERSING && x.value == 1), "the camera's own set " + sent);
        } finally {
            de.droiddrone.pc.rover.cam.RoverCamView.settings(before);
        }
    }

    @Test
    void homeRoutesOnlyWhileArmed() throws Exception {
        d = rover();
        d.drive().onRoverState(RoverMenuTest.state(true));
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        RoverAutoUi[] u = {null};
        SwingUtilities.invokeAndWait(() -> {
            u[0] = new RoverAutoUi(null, port);
            u[0].showBoxes = false;
        });
        menu(u[0]);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.HOME);
            JComponent home = row(m, "HOME ROUTES");
            assertTrue(home instanceof MenuRows.WindowRow, "it opens a box: a window row");
            assertTrue(home.isEnabled(), "armed: offered");
            ((MenuRows.WindowRow) home).doClick();
            assertNotNull(u[0].box(), "its HOME ROUTES box, nothing sent");
            assertTrue(port.sent.isEmpty());
            port.armed = false;
            menu.followNow();
            assertFalse(home.isEnabled());
            assertEquals("Arm first", detail(home));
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
        // round 9 (R3's overwatch): PARKED says the watch that is set and offers the one way to set it up and its end;
        // HOLD / SWEEP / Save view / Clear views went (OVERWATCH's question covers them)
        d = rover();
        d.drive().onRoverState(parked(false, 1));
        menu(null);
        int[] setUps = {0}, stops = {0};
        SwingUtilities.invokeAndWait(() -> {
            menu.overwatch(() -> setUps[0]++, () -> stops[0]++);
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.PARKED);
            assertEquals(List.of("PARKED", "OVERWATCH", "SET UP OVERWATCH", "STOP THE WATCH"), titles(m));
            assertEquals("STATIC", detail(row(m, "OVERWATCH")), "the watch that is set, in RoverParkControls' words");
            assertTrue(row(m, "SET UP OVERWATCH") instanceof MenuRows.WindowRow, "it opens OVERWATCH's question");
            assertEquals("STATIC or SWEEP", detail(row(m, "SET UP OVERWATCH")));
            assertFalse(row(m, "STOP THE WATCH").isEnabled(), "no watch running");
            ((JMenuItem) row(m, "SET UP OVERWATCH")).doClick();
            assertEquals(1, setUps[0], "Set up overwatch: the window's own question (askPower), one way only");
        });
        RoverWire.State watching = state(false);
        watching.extras.put(de.droiddrone.rover.RoverParkWire.EXTRA_PARK, new de.droiddrone.rover.RoverParkWire.Park(
                de.droiddrone.rover.RoverParkWire.Park.OVERWATCH, 1, de.droiddrone.rover.RoverParkWire.OVERWATCH_HOLD, 0, 0, 0, 30,
                de.droiddrone.rover.RoverParkWire.OVERWATCH_HOLD).encode());
        d.drive().onRoverState(watching);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.PARKED);
            assertEquals("STATIC - watching", detail(row(m, "OVERWATCH")));
            assertTrue(row(m, "STOP THE WATCH").isEnabled(), "a watch runs: it can be stopped");
            assertEquals("Camera back to normal", detail(row(m, "STOP THE WATCH")));
            ((JMenuItem) row(m, "STOP THE WATCH")).doClick();
            assertEquals(1, stops[0], "Stop the watch: the window's own end of it (wakePhone)");
        });
        assertTrue(sent.stream().noneMatch(x -> x.item >= 112 && x.item <= 127), "the menu itself asks the parked part nothing (its question and its end do)");
        d.drive().onRoverState(parked(true, 2));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.PARKED);
            for (String r : new String[]{"OVERWATCH", "SET UP OVERWATCH", "STOP THE WATCH"}) {
                assertEquals("Only while disarmed", detail(row(m, r)), r);
                if (!r.equals("OVERWATCH")) assertFalse(row(m, r).isEnabled(), r);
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
                JPopupMenu m = menu.menu();
                assertEquals("Tilt, yaw, battery cells: RoverAlpha", detail(row(m, "WARNINGS")));
                click(m, "WARNINGS");
                assertEquals("25°", ((MenuRows.StepRow) row(m, "PITCH AMBER")).value(), "never seen: the defaults");
                step(m, "PITCH AMBER", 1);
                step(m, "PITCH AMBER", 1);
                assertEquals("36°", ((MenuRows.StepRow) row(m, "PITCH RED")).value(), "red stays above amber, shown at once");
                step(m, "YAW RED ZONE RIGHT", -1);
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
                JPopupMenu m = menu.menu();
                assertEquals("Tilt, yaw, battery cells: RoverBravo", detail(row(m, "WARNINGS")), "the connected rover's");
                menu.open(RoverMenu.WARNINGS);
                step(m, "ROLL RED", 1);
                step(m, "ROLL RED", 1);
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
            JPopupMenu m = menu.menu();
            assertFalse(row(m, "WARNINGS").isEnabled());
            assertEquals("Choose a rover", detail(row(m, "WARNINGS")));
            click(m, "WARNINGS");
            assertNull(menu.page(), "greyed: it does not turn");
        });
    }
}
