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
            JPopupMenu m = menu.menu();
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
            assertTrue(choices, "a few values: TOOLS's choice rows (BOOT's N / E / S / W, its LEVEL and CALIBRATE)");
        });
    }

    // ------------------------------------------------------------------ DRIVING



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
            JPopupMenu m = menu.menu();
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
    void cameraWithNoRoverIsGreyedButTheHeightIsThisPcs() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.CAMERA);
            assertFalse(row(m, "LOOK BACK WHEN REVERSING").isEnabled());
            assertEquals("No rover connected", detail(row(m, "LOOK BACK WHEN REVERSING")));
            assertTrue(row(m, "CAMERA HEIGHT").isEnabled(), "this PC's own setting");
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
    void warningsStepAndDefaults() throws Exception {
        de.droiddrone.pc.rover.cam.RoverCamView.Tilt tiltBefore = de.droiddrone.pc.rover.cam.RoverCamView.tilt();
        de.droiddrone.pc.rover.cam.RoverCamView.YawZone zoneBefore = de.droiddrone.pc.rover.cam.RoverCamView.yawZone();
        try {
            chosen = "RoverAlpha"; // chosen, not connected: its own rows
            menu(null);
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.menu();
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
                JPopupMenu m = menu.menu();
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
    void batteryCellsPerRoverInTheWarningsPage() throws Exception {
        chosen = "RoverAlpha";
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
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
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.WARNINGS);
            assertEquals("4S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "RoverBravo's");
            for (int i = 0; i < 5; i++) step(m, "BATTERY CELLS", -1);
            assertEquals("1S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "1S the fewest");
        });
        chosen = "RoverAlpha";
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.WARNINGS);
            assertEquals("6S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "RoverAlpha's, read back");
            for (int i = 0; i < 10; i++) step(m, "BATTERY CELLS", 1);
            assertEquals("14S", ((MenuRows.StepRow) row(m, "BATTERY CELLS")).value(), "14S the most");
        });
    }

    // ------------------------------------------------------------------ BOOT (section B)

    /** A disarmed rover's state with the Pi's boot part in it. */
    static RoverWire.State withBoot(boolean armed, de.droiddrone.rover.RoverBootWire.Boot b) {
        RoverWire.State s = RoverMenuTest.state(armed);
        s.extras.put(de.droiddrone.rover.RoverBootWire.EXTRA_ID, b.encode());
        return s;
    }

    static final de.droiddrone.rover.RoverBootWire.Boot NEVER = new de.droiddrone.rover.RoverBootWire.Boot(0, 0, 0, 0, 0, 0, "");

    @Test
    void bootWithNoRover_greyed_theHeadingIsThisPcs() throws Exception {
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            assertTrue(titles(m).contains("BOOT"));
            click(m, "BOOT");
            assertEquals(List.of("BOOT", "LEVEL", "NOSE POINTS TO", "QUICK", "COMPASS", "STEERING REVERSED"), titles(m));
            assertFalse(row(m, "LEVEL").isEnabled());
            assertEquals("No rover connected", detail(row(m, "LEVEL")));
            assertFalse(row(m, "COMPASS").isEnabled());
            MenuRows.StepRow nose = (MenuRows.StepRow) row(m, "NOSE POINTS TO");
            assertEquals("0\u00b0", nose.value());
            assertEquals(0, ((MenuRows.ChoiceRow) row(m, "QUICK")).selected(), "N lit");
            step(m, "NOSE POINTS TO", -10);
            assertEquals("350\u00b0", nose.value(), "round the circle");
            assertEquals(-1, ((MenuRows.ChoiceRow) row(m, "QUICK")).selected());
            choose(m, "QUICK", 1);
            assertEquals("90\u00b0", nose.value(), "E");
            step(m, "NOSE POINTS TO", 1);
            assertEquals("91\u00b0", nose.value());
        });
        assertTrue(sent.isEmpty());
    }

    @Test
    void bootAsksThePi_levelAndCompassAtTheHeading() throws Exception {
        d = rover();
        d.drive().onRoverState(withBoot(false, NEVER));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.BOOT);
            assertTrue(row(m, "LEVEL").isEnabled());
            assertEquals("Never levelled: flat ground, standing still", detail(row(m, "LEVEL")));
            assertEquals("COMPASS OFF (never calibrated) - point the nose, CALIBRATE", detail(row(m, "COMPASS")));
            choose(m, "LEVEL", 0);
            assertEquals(RoverMenu.BOOT, menu.page(), "the menu stays open: the answer comes on this row");
            choose(m, "QUICK", 2);
            step(m, "NOSE POINTS TO", 10);
            step(m, "NOSE POINTS TO", -1);
        });
        poll(2);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverBootWire.SET_LEVEL), "LEVEL: ROVER_SET 176 " + sent);
        sent.clear();
        d.drive().onRoverState(withBoot(false, new de.droiddrone.rover.RoverBootWire.Boot(1, 0, de.droiddrone.rover.RoverBootWire.RESULT_DONE, 0,
                de.droiddrone.rover.RoverBootWire.ACCEL_CALIBRATED | de.droiddrone.rover.RoverBootWire.CHECKED | de.droiddrone.rover.RoverBootWire.ACCEL_OK, 0, "")));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.BOOT);
            assertEquals("DONE - accelerometers OK", detail(row(m, "LEVEL")), "the result in plain words, and the Pixhawk's accelerometer check");
            assertEquals("189\u00b0", ((MenuRows.StepRow) row(m, "NOSE POINTS TO")).value(), "the heading kept while the window runs");
            choose(m, "COMPASS", 0);
        });
        poll(2);
        assertTrue(sent.stream().anyMatch(x -> x.item == de.droiddrone.rover.RoverBootWire.SET_COMPASS && x.value == 1890), "COMPASS at 189.0 deg: ROVER_SET 177, 1890 " + sent);
        RoverWire.State done = withBoot(false, new de.droiddrone.rover.RoverBootWire.Boot(2, 0, de.droiddrone.rover.RoverBootWire.RESULT_DONE,
                de.droiddrone.rover.RoverBootWire.RESULT_DONE, de.droiddrone.rover.RoverBootWire.COMPASS_ON | de.droiddrone.rover.RoverBootWire.COMPASS_CALIBRATED
                | de.droiddrone.rover.RoverBootWire.CHECKED | de.droiddrone.rover.RoverBootWire.COMPASS_OK, 1890, ""));
        done.lastSetSeq = sent.get(sent.size() - 1).seq; // the Pi answered the request (WORKING), its end in the boot state
        done.lastSetResult = RoverWire.RESULT_WORKING;
        d.drive().onRoverState(done);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.BOOT);
            assertEquals("CALIBRATED at 189\u00b0", detail(row(m, "COMPASS")));
        });
    }

    @Test
    void bootWhileArmed_greyed_nothingSent() throws Exception {
        d = rover();
        d.drive().onRoverState(withBoot(true, NEVER));
        menu(null);
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.BOOT);
            assertFalse(row(m, "LEVEL").isEnabled());
            assertEquals("Only while disarmed", detail(row(m, "LEVEL")));
            assertFalse(row(m, "COMPASS").isEnabled());
            assertEquals("COMPASS OFF (never calibrated) - Only while disarmed", detail(row(m, "COMPASS")));
            choose(m, "LEVEL", 0);
            choose(m, "COMPASS", 0);
        });
        poll(2);
        assertTrue(sent.stream().noneMatch(x -> x.item >= 176 && x.item <= 191), "nothing asked while armed " + sent);
    }

    @Test
    void bootWords() {
        de.droiddrone.rover.RoverBootWire.Boot noFix = new de.droiddrone.rover.RoverBootWire.Boot(1, 0, 0, de.droiddrone.rover.RoverBootWire.RESULT_NO_POSITION, 0, 900, "No GPS fix");
        assertEquals("COMPASS OFF (never calibrated) - no GPS fix: outdoors, wait for one", RoverMenu.compassWords(noFix, RoverMenu.compassState(noFix)));
        de.droiddrone.rover.RoverBootWire.Boot failed = new de.droiddrone.rover.RoverBootWire.Boot(1, 0, de.droiddrone.rover.RoverBootWire.RESULT_FAILED, 0,
                de.droiddrone.rover.RoverBootWire.ACCEL_CALIBRATED, 0, "Calibration failed");
        assertEquals("FAILED: Calibration failed", RoverMenu.levelWords(failed));
        de.droiddrone.rover.RoverBootWire.Boot onNoOffsets = new de.droiddrone.rover.RoverBootWire.Boot(1, 0, 0, 0, de.droiddrone.rover.RoverBootWire.COMPASS_ON, 0, "");
        assertEquals("NOT CALIBRATED", RoverMenu.compassState(onNoOffsets));
    }

    @Test
    void speedSteps() {
        assertEquals(8, RoverMenu.nextSpeed(60, 1));
        assertEquals(5, RoverMenu.nextSpeed(60, -1));
        assertEquals(6, RoverMenu.nextSpeed(55, 1), "between steps: the next one that way");
    }
}
