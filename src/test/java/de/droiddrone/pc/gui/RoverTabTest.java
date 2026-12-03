package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JPopupMenu;
import javax.swing.JSeparator;
import javax.swing.SwingUtilities;
import javax.swing.border.LineBorder;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 9, section A (the pilot: "The style of the rover tab is compleetly diffrent to the other tabs. change the
 * rover tab to be in the same style as the other tabs."): the ROVER tab is one menu of the other tabs' kind with their
 * rows - no submenus - a section's row turning it to that section's page; each row still asks through its owner's own
 * call. Made and laid out, never shown.
 */
class RoverTabTest {
    long now = 10_000;
    final List<RoverWire.Set> sent = new ArrayList<>();
    final Map<String, String> saved = new HashMap<>();
    RoverDriving d;
    String chosen;
    RoverMenu menu;
    int calibrations;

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

    RoverMenu menu(RoverAutoUi auto) throws Exception {
        RoverMenu[] m = {null};
        SwingUtilities.invokeAndWait(() -> m[0] = new RoverMenu(() -> d, auto, saved::get, saved::putAll, () -> chosen, () -> calibrations++, () -> { }));
        menu = m[0];
        return m[0];
    }

    @AfterEach
    void stop() {
        if (menu != null) menu.stop();
    }

    // ------------------------------------------------------------------ helpers: the rows as the pilot sees them

    /** Laid out at its own size, as it opens (nothing shown). */
    static JPopupMenu laidOut(JPopupMenu m) {
        m.setSize(m.getPreferredSize());
        layoutAll(m);
        return m;
    }

    private static void layoutAll(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container x) layoutAll(x);
    }

    /** A row's title as shown (capitals), or its plain text. */
    static String title(Component c) {
        String t = c instanceof javax.swing.JMenuItem i ? i.getText() : c instanceof JLabel l ? l.getText() : null;
        if (t == null) return null;
        int b = t.indexOf("<b>");
        return b < 0 ? t : t.substring(b + 3, t.indexOf("</b>"));
    }

    /** The line under a row's title (its detail, or why it is greyed). */
    static String detail(Component c) {
        String t = c instanceof javax.swing.JMenuItem i ? i.getText() : ((JLabel) c).getText();
        int s = t.indexOf("<span");
        return s < 0 ? "" : t.substring(t.indexOf('>', s) + 1, t.indexOf("</span>"));
    }

    /** The titles of the page shown, in order (separators left out). */
    static List<String> titles(JPopupMenu m) {
        List<String> t = new ArrayList<>();
        for (Component c : m.getComponents()) if (title(c) != null) t.add(title(c));
        return t;
    }

    /** The row of the page shown with this title (capitals as shown). */
    static JComponent row(JPopupMenu m, String title) {
        for (Component c : m.getComponents()) if (title.equals(title(c))) return (JComponent) c;
        throw new AssertionError("no row " + title + " in " + titles(m));
    }

    /** A click as the mouse makes it, released at this point of the row (the menu laid out first). */
    static void release(JPopupMenu m, JComponent row, Point p) {
        laidOut(m);
        row.dispatchEvent(new MouseEvent(row, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, p.x, p.y, 1, false, MouseEvent.BUTTON1));
    }

    /** A click in the middle of a row (a switch flips, a page row turns the page). */
    static void click(JPopupMenu m, String title) {
        laidOut(m);
        JComponent r = row(m, title);
        release(m, r, new Point(r.getWidth() / 2, r.getHeight() / 2));
    }

    /** A click on a step row's - (-1) or + (1). */
    static void step(JPopupMenu m, String title, int s) {
        laidOut(m);
        MenuRows.StepRow r = (MenuRows.StepRow) row(m, title);
        release(m, r, r.where(s));
    }

    void poll(int times) {
        for (int i = 0; i < times; i++) { // RoverSets: one in flight at a time; no rover answers here - each gives up, the next goes
            now += 2100;
            d.drive().sets().poll(now);
        }
    }

    // ------------------------------------------------------------------ the parts

    /** Every kind of row the other tabs' menus are made of (MainWindow's VIDEO, LINK, TOOLS) and the round-9 ones of the same look. */
    static boolean aMenuRowsPart(Component c) {
        return c instanceof MenuRows.SwitchRow || c instanceof MenuRows.ChoiceRow || c instanceof MenuRows.WindowRow
                || c instanceof MenuRows.PageRow || c instanceof MenuRows.StepRow || c instanceof JSeparator
                || c instanceof JLabel
                || c.getClass() == javax.swing.JMenuItem.class; // a row that does one thing, as SETUP's (MainWindow.addMenuItem)
    }

    /** All pages of the tab, each opened in turn: page name -> its rows. */
    Map<String, List<Component>> allPages(JPopupMenu m) {
        Map<String, List<Component>> pages = new java.util.LinkedHashMap<>();
        pages.put("ROVER", List.of(m.getComponents()));
        for (String p : new String[]{RoverMenu.DRIVING, RoverMenu.KEYS_PAGE, RoverMenu.CAMERA, RoverMenu.HOME, RoverMenu.PARKED,
                RoverMenu.WARNINGS, RoverMenu.BOOT}) {
            menu.open(p);
            pages.put(p, List.of(m.getComponents()));
        }
        menu.open(null);
        return pages;
    }

    @Test
    void theTabIsBuiltFromTheSamePartsAsTools() throws Exception {
        // TOOLS's menu is MainWindow.styledMenu(); its on / off and choice rows are MenuRows' (read from its source)
        java.lang.reflect.Method styled = MainWindow.class.getDeclaredMethod("styledMenu");
        styled.setAccessible(true);
        Path root = Path.of("").toAbsolutePath(); // the tests run in build/test-work
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        String source = Files.readString(root.resolve("src/main/java/de/droiddrone/pc/gui/MainWindow.java"));
        int at = source.indexOf("private JPopupMenu toolsMenu()");
        String tools = source.substring(at, source.indexOf("\n    }", at)); // to the method's end
        assertTrue(tools.contains("new MenuRows.SwitchRow("), "TOOLS's switch rows are MenuRows.SwitchRow");
        assertTrue(tools.contains("new MenuRows.ChoiceRow("), "TOOLS's choice rows are MenuRows.ChoiceRow");
        chosen = "RoverAlpha";
        d = rover();
        d.drive().onRoverState(RoverMenuTest.state(false));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu toolsMenu;
            try {
                toolsMenu = (JPopupMenu) styled.invoke(null);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            JPopupMenu m = menu.tab();
            assertSame(toolsMenu.getClass(), m.getClass(), "the menu: the same class as TOOLS's");
            assertEquals(toolsMenu.getBackground(), m.getBackground(), "the same background");
            assertEquals(((LineBorder) toolsMenu.getBorder()).getLineColor(), ((LineBorder) m.getBorder()).getLineColor(), "the same frame");
            assertEquals(((LineBorder) toolsMenu.getBorder()).getThickness(), ((LineBorder) m.getBorder()).getThickness());
            assertEquals(toolsMenu.isLightWeightPopupEnabled(), m.isLightWeightPopupEnabled(), "a window of its own, as TOOLS's");
            assertEquals(toolsMenu.getPopupMenuListeners().length, m.getPopupMenuListeners().length, "the same wipe out (TacticalCombo.menu)");
            Map<String, List<Component>> pages = allPages(m);
            boolean switches = false, choices = false;
            for (Map.Entry<String, List<Component>> p : pages.entrySet()) {
                for (Component c : p.getValue()) {
                    assertFalse(c instanceof JMenu, p.getKey() + ": no submenu (" + title(c) + ")");
                    assertFalse(c instanceof javax.swing.JCheckBoxMenuItem || c instanceof javax.swing.JRadioButtonMenuItem,
                            p.getKey() + ": no tick box or radio row (" + title(c) + ")");
                    assertTrue(aMenuRowsPart(c), p.getKey() + ": " + c.getClass() + " " + title(c));
                    if (c.getClass() == MenuRows.SwitchRow.class) switches = true;
                    if (c.getClass() == MenuRows.ChoiceRow.class) choices = true;
                }
            }
            assertTrue(switches, "on / off rows are TOOLS's switch rows");
            assertTrue(choices, "a few values: TOOLS's choice rows");
        });
    }

    // ------------------------------------------------------------------ DRIVING

    @Test
    void drivingWithNoRoverIsGreyedWithWhy() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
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
            JPopupMenu m = menu.tab();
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
    void driveBackOnAsksTwiceAsBefore() throws Exception {
        d = rover();
        RoverWire.State s = RoverMenuTest.state(false);
        RoverDriveWire.State dw = RoverDriveWire.State.of(s);
        dw.waitS = RoverDriveWire.WAIT_NEVER;
        s.extras.put(RoverDriveWire.EXTRA_ID, dw.encode());
        d.drive().onRoverState(s);
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.DRIVING);
            MenuRows.SwitchRow back = (MenuRows.SwitchRow) row(m, "DRIVE BACK");
            assertFalse(back.isOn());
            assertFalse(row(m, "DRIVE BACK AFTER").isEnabled(), "the wait only while it is on");
            click(m, "DRIVE BACK");
            assertFalse(back.isOn(), "the first press only asks to confirm: the switch stays OFF");
            assertEquals("Press again within 4 s to switch on", detail(back));
            click(m, "DRIVE BACK");
            assertTrue(back.isOn(), "asked: ON while the rover is asked");
            assertEquals("Asking the rover ...", detail(back));
        });
        poll(1);
        assertTrue(sent.stream().anyMatch(x -> x.item == RoverDriveWire.SET_LINKLOSS_WAIT && x.value == RoverDriveWire.OFFERED_WAIT_S), "DriveSettings' own ON " + sent);
    }

    // ------------------------------------------------------------------ CAMERA, HOME

    @Test
    void cameraLookBackAndCameraHeight() throws Exception {
        d = rover();
        d.drive().onRoverState(RoverMenuTest.state(false));
        menu(null);
        de.droiddrone.pc.rover.cam.RoverCamView.Settings before = de.droiddrone.pc.rover.cam.RoverCamView.settings();
        try {
            de.droiddrone.pc.rover.cam.RoverCamView.settings(new de.droiddrone.pc.rover.cam.RoverCamView.Settings(1.0, before.hfov1xDeg()));
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.tab();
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
    void cameraWithNoRoverIsGreyedButTheHeightIsThisPcs() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.CAMERA);
            assertFalse(row(m, "LOOK BACK WHEN REVERSING").isEnabled());
            assertEquals("No rover connected", detail(row(m, "LOOK BACK WHEN REVERSING")));
            assertTrue(row(m, "CAMERA HEIGHT").isEnabled(), "this PC's own setting");
        });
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
            JPopupMenu m = menu.tab();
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

    // ------------------------------------------------------------------ PARKED, WARNINGS

    /** A click on one option of a choice row. */
    static void choose(JPopupMenu m, String title, int option) {
        laidOut(m);
        MenuRows.ChoiceRow r = (MenuRows.ChoiceRow) row(m, title);
        release(m, r, r.where(option));
    }

    @Test
    void parkedOnlyWhileDisarmedThroughItsOwnersCalls() throws Exception {
        d = rover();
        d.drive().onRoverState(RoverMenuTest.parked(false, 1));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.PARKED);
            assertEquals(List.of("PARKED", "OVERWATCH", "SAVE VIEW", "CLEAR VIEWS"), titles(m));
            MenuRows.ChoiceRow watch = (MenuRows.ChoiceRow) row(m, "OVERWATCH");
            assertEquals(0, watch.selected(), "the rover's choice lit: HOLD");
            assertEquals("SWEEP: save two views first", detail(watch), "one view: no sweep");
            assertEquals("Where the camera looks (1 saved)", detail(row(m, "SAVE VIEW")));
            choose(m, "OVERWATCH", 1);
            assertEquals(0, watch.selected(), "SWEEP refused by its owner (one view): back to the rover's HOLD");
            ((javax.swing.JMenuItem) row(m, "SAVE VIEW")).doClick();
            ((javax.swing.JMenuItem) row(m, "CLEAR VIEWS")).doClick();
        });
        poll(6);
        assertFalse(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_OVERWATCH), "no SWEEP with one view " + sent);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_SAVE_VIEW), "Save view " + sent);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_CLEAR_VIEWS), "Clear views " + sent);
        sent.clear();
        d.drive().onRoverState(RoverMenuTest.parked(false, 2));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.PARKED);
            choose(m, "OVERWATCH", 1);
        });
        poll(2);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverParkWire.SET_OVERWATCH
                && x.value == de.droiddrone.rover.RoverParkWire.OVERWATCH_SWEEP), "two views: SWEEP " + sent);
        d.drive().onRoverState(RoverMenuTest.parked(true, 2));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.PARKED);
            for (String r : new String[]{"OVERWATCH", "SAVE VIEW", "CLEAR VIEWS"}) {
                assertFalse(row(m, r).isEnabled(), r);
                assertEquals("Only while disarmed", detail(row(m, r)), r);
            }
        });
    }

    @Test
    void warningsArePerRoverByItsNameAndANewRoverTakesTheDefaults() throws Exception {
        de.droiddrone.pc.rover.cam.RoverCamView.Tilt tiltBefore = de.droiddrone.pc.rover.cam.RoverCamView.tilt();
        de.droiddrone.pc.rover.cam.RoverCamView.YawZone zoneBefore = de.droiddrone.pc.rover.cam.RoverCamView.yawZone();
        try {
            chosen = "RoverAlpha"; // chosen, not connected: its own rows
            menu(null);
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.tab();
                assertEquals("Tilt, yaw, battery cells: RoverAlpha", detail(row(m, "WARNINGS")));
                click(m, "WARNINGS");
                assertEquals("FOR ROVERALPHA, ON THIS PC", title(m.getComponent(2)));
                assertEquals("25°", ((MenuRows.StepRow) row(m, "PITCH AMBER")).value(), "never seen: the defaults");
                for (int i = 0; i < 2; i++) step(m, "PITCH AMBER", 1);
                assertEquals("35°", ((MenuRows.StepRow) row(m, "PITCH AMBER")).value());
                assertEquals("36°", ((MenuRows.StepRow) row(m, "PITCH RED")).value(), "red stays above amber");
                step(m, "YAW RED ZONE RIGHT", -1);
            });
            assertEquals("35", saved.get(RoverMenu.key("RoverAlpha", "pitchAmberDeg")), "kept in this PC's settings by its name");
            assertEquals("36", saved.get(RoverMenu.key("RoverAlpha", "pitchRedDeg")));
            assertEquals("150", saved.get(RoverMenu.key("RoverAlpha", "yawRedRightDeg")));
            assertEquals(new RoverMenu.Warnings(35, 36, 15, 20, 150, 159), menu.warnings("RoverAlpha"));
            assertEquals(RoverMenu.Warnings.DEFAULT, menu.warnings("RoverBravo"), "a rover never seen: the defaults");
            chosen = "RoverBravo";
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.tab();
                menu.open(RoverMenu.WARNINGS);
                assertEquals("25°", ((MenuRows.StepRow) row(m, "PITCH AMBER")).value(), "RoverBravo's own");
                step(m, "ROLL RED", 1);
                ((javax.swing.JMenuItem) row(m, "DEFAULTS")).doClick();
            });
            assertEquals(RoverMenu.Warnings.DEFAULT, menu.warnings("RoverBravo"), "DEFAULTS");
            assertEquals(new RoverMenu.Warnings(35, 36, 15, 20, 150, 159), menu.warnings("RoverAlpha"), "RoverAlpha's untouched");
        } finally {
            de.droiddrone.pc.rover.cam.RoverCamView.tilt(tiltBefore);
            de.droiddrone.pc.rover.cam.RoverCamView.yawZone(zoneBefore);
        }
    }

    @Test
    void noRoverChosenNoWarningsPage() throws Exception {
        chosen = "MobileWhiskey";
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            assertFalse(row(m, "WARNINGS").isEnabled());
            assertEquals("Choose a rover", detail(row(m, "WARNINGS")));
            click(m, "WARNINGS");
            assertNull(menu.page(), "greyed: it does not turn");
        });
    }

    @Test
    void batteryCellsPerRoverInTheWarningsPage() throws Exception {
        chosen = "RoverAlpha";
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.WARNINGS);
            MenuRows.StepRow cells = (MenuRows.StepRow) row(m, "BATTERY CELLS");
            assertEquals("4S", cells.value(), "never set: 4");
            step(m, "BATTERY CELLS", 1);
            step(m, "BATTERY CELLS", 1);
            assertEquals("6S", cells.value());
        });
        assertEquals("6", saved.get("rover.battery.RoverAlpha.cells"), "kept in this PC's settings by the rover's name");
        assertEquals(4, de.droiddrone.pc.rover.RoverBattery.cells(saved::get, "RoverBravo"), "another rover: its own");
        chosen = "RoverBravo";
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.WARNINGS);
            assertEquals("4S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "RoverBravo's");
            for (int i = 0; i < 5; i++) step(m, "BATTERY CELLS", -1);
            assertEquals("1S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "1S the fewest");
        });
        chosen = "RoverAlpha";
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.tab();
            menu.open(RoverMenu.WARNINGS);
            assertEquals("6S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "RoverAlpha's, read back");
            for (int i = 0; i < 10; i++) step(m, "BATTERY CELLS", 1);
            assertEquals("14S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "14S the most");
        });
    }

    @Test
    void speedSteps() {
        assertEquals(8, RoverMenu.nextSpeed(60, 1));
        assertEquals(5, RoverMenu.nextSpeed(60, -1));
        assertEquals(6, RoverMenu.nextSpeed(55, 1), "between steps: the next one that way");
    }
}
