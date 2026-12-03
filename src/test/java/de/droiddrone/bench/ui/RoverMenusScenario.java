package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.Names;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * What the rover rounds added to the menus, which MenusScenario was written before. The ROVER menu (round 6, the pilot:
 * "Make rover settings be a tab such as tools and video etc."), shown while the device chosen is a rover - here one
 * chosen and not connected, so its rows say "No rover connected" and are greyed: it opens, each of its sections
 * (DRIVING, CAMERA, HOME, PARKED, WARNINGS) turns the menu to its page (round 9: one menu as TOOLS, no submenus) and
 * BACK turns it back, CALIBRATION opens the rover's calibration, and each,
 * closed, leaves nothing behind - no menu showing, no closing picture left on the window, and on the screen no grey of
 * the menu where it stood (the menus are windows of their own, and their opening and closing are pictures played over
 * the window: a "menu ghost" is one left there). And a fresh install (round 6: "the first time setup has set selector
 * of what type of vehicle is to be used"): it opens on ROVER or DRONE by itself, DRONE asks ARDUPILOT or BETAFLIGHT,
 * BACK goes back, ROVER opens the setup guide.
 */
@Tag("ui")
class RoverMenusScenario {
    static final String ROVER = "RoverAlpha";
    static final List<String> SECTIONS = List.of("DRIVING", "CAMERA", "HOME", "PARKED", "WARNINGS", "BOOT");
    /** The menus' grey (Theme.PANEL_2): what a menu left on the screen would mostly be. */
    static final int MENU_GREY = 0x161616;

    /** The showing pop-up menus. */
    private static List<JPopupMenu> popups(Ui ui) {
        List<JPopupMenu> out = new ArrayList<>();
        for (JPopupMenu p : ui.all(JPopupMenu.class)) if (Ui.edt(p::isShowing)) out.add(p);
        return out;
    }

    /** A menu's closing pictures still on the window (TacticalCombo's Ghost): none once the closing has played. */
    private static int ghostsOn(Window w) {
        return Ui.edt(() -> {
            if (!(w instanceof javax.swing.RootPaneContainer r)) return 0;
            int n = 0;
            for (Component c : r.getLayeredPane().getComponents()) if (c.getClass().getName().endsWith("$Ghost")) n++;
            return n;
        });
    }

    private static Rectangle onScreen(Component c) {
        return Ui.edt(() -> new Rectangle(c.getLocationOnScreen(), c.getSize()));
    }

    /** The part of the screen inside the main window, as a pilot sees it now; null when the bench does not use the screen. */
    private static BufferedImage screen(Ui ui, Rectangle window) {
        if (ui.mode() != Ui.Mode.DESKTOP) return null;
        try {
            return new java.awt.Robot().createScreenCapture(window);
        } catch (Exception e) {
            return null;
        }
    }

    /** The share of the menus' grey in a part of the screen (screen co-ordinates), within the window's picture. */
    private static double greyShare(BufferedImage shot, Rectangle window, Rectangle part) {
        Rectangle r = part.intersection(window);
        if (shot == null || r.isEmpty()) return 0;
        int grey = 0, all = 0;
        for (int y = r.y; y < r.y + r.height; y += 2) {
            for (int x = r.x; x < r.x + r.width; x += 2) {
                all++;
                if ((shot.getRGB(x - window.x, y - window.y) & 0xFFFFFF) == MENU_GREY) grey++;
            }
        }
        return all == 0 ? 0 : grey / (double) all;
    }

    /**
     * Closed, nothing of these menus is left: no menu showing, no closing picture on the window, and where each stood the
     * screen has no more of the menus' grey than before it opened.
     */
    private static void nothingLeft(AppRig rig, Window main, Rectangle window, BufferedImage before, List<Rectangle> stood, String what) {
        Ui ui = rig.ui;
        rig.check(within(3000, () -> popups(ui).isEmpty()), what + ": no menu showing");
        rig.check(within(3000, () -> ghostsOn(main) == 0), what + ": no closing picture left on the window (" + ghostsOn(main) + ")");
        Ui.pause(500); // the window repainted where the menus were
        BufferedImage after = screen(ui, window);
        if (before == null || after == null) {
            rig.film.remark(what + ": the screen not looked at (the bench presses without the screen now).");
            return;
        }
        for (Rectangle r : stood) {
            double was = greyShare(before, window, r), now = greyShare(after, window, r);
            rig.film.remark(String.format(java.util.Locale.ROOT, "%s: the menus' grey where one stood %s: %.0f %% before, %.0f %% after.",
                    what, r.x + "," + r.y + " " + r.width + "x" + r.height, was * 100, now * 100));
            rig.check(now <= was + 0.25, what + ": no menu picture left on the screen where it stood ("
                    + Math.round(now * 100) + " % menu grey, " + Math.round(was * 100) + " % before)");
        }
    }

    /** ROVER opened; its rows. */
    private static JPopupMenu openRover(Ui ui) {
        MenusScenario.open(ui, "ROVER");
        ui.until("the ROVER menu's rows", 5000, () -> LabSceneKit.menuRow(ui, "DRIVING") != null);
        return Ui.edt(() -> (JPopupMenu) LabSceneKit.menuRow(ui, "DRIVING").getParent());
    }

    private static List<String> rowsOf(JPopupMenu menu) {
        return Ui.edt(() -> {
            List<String> out = new ArrayList<>();
            for (Component c : menu.getComponents()) {
                String t = Ui.textOf(c);
                if (t != null && !t.isBlank()) out.add(t + (c.isEnabled() ? "" : " (greyed)"));
            }
            return out;
        });
    }

    /** ROVER and each of its sections opened, looked at, closed (CALIBRATION: the test after this). */
    @Test
    void theRoverMenuAndEachOfItsSectionsOpenAndCloseLeavingNothing() throws Exception {
        AppRig.scenario("rover-menu").drones(0).setting(Names.PHONE_NAME_KEY, ROVER).run(rig -> {
            Ui ui = rig.ui;
            Window main = rig.main();
            ui.front(main);
            ui.until("ROVER in MENU's bar (a rover chosen)", 10_000, () -> MenusScenario.inTheBar(ui, "ROVER"));
            Rectangle window = onScreen(main);

            // the menu itself: its sections in order, then CALIBRATION
            BufferedImage before = screen(ui, window);
            JPopupMenu rover = openRover(ui);
            List<String> rows = rowsOf(rover);
            rig.film.remark("ROVER has the rows: " + rows);
            ui.shot("the ROVER menu, a rover chosen and not connected");
            List<String> want = new ArrayList<>(SECTIONS);
            want.add("CALIBRATION");
            int at = -1;
            boolean inOrder = true;
            for (String w : want) {
                int i = -1;
                for (int k = 0; k < rows.size(); k++) if (rows.get(k).startsWith(w)) i = k;
                rig.check(i >= 0, "ROVER has " + w);
                if (i >= 0 && i < at) inOrder = false;
                at = Math.max(at, i);
            }
            rig.check(inOrder, "in the pilot's order: DRIVING, CAMERA, HOME, PARKED, WARNINGS, BOOT, CALIBRATION: " + rows);
            rig.check(rows.stream().anyMatch(r -> r.startsWith("WARNINGS") && r.contains(ROVER)), "WARNINGS are the chosen rover's own (round 6: per rover): " + rows);
            Rectangle roverStood = onScreen(rover);
            ui.key(KeyEvent.VK_ESCAPE);
            nothingLeft(rig, main, window, before, List.of(roverStood), "ROVER closed");
            Ui.pause(400);

            // each section: its row turns the menu to its page (round 9: no submenus), BACK turns it back, closed
            for (String section : SECTIONS) {
                before = screen(ui, window);
                JPopupMenu menu = openRover(ui);
                roverStood = onScreen(menu);
                JMenuItem row = LabSceneKit.menuRow(ui, section);
                rig.check(row != null && !(row instanceof JMenu), section + " is a row of the menu, no submenu");
                if (row == null || !Ui.edt(row::isEnabled)) { // WARNINGS with no rover chosen; here one is
                    rig.check(false, section + " can be opened: " + (row == null ? "no row" : "greyed"));
                    MenusScenario.closeAndWait(ui);
                    continue;
                }
                ui.click(row);
                boolean turned = within(3000, () -> Ui.edt(menu::isShowing) && rowsOf(menu).stream().anyMatch(r -> r.startsWith(section + " Back to")));
                rig.check(turned, section + " turns the menu to its page, the menu staying open: " + rowsOf(menu));
                if (turned) {
                    List<String> its = rowsOf(menu);
                    rig.film.remark(section + " has the rows: " + its);
                    rig.check(its.size() > 1, section + " shows rows: " + its);
                    ui.shot("ROVER > " + section);
                    Rectangle sectionStood = onScreen(menu);
                    ui.click(LabSceneKit.menuRow(ui, section + " Back to"));
                    rig.check(within(3000, () -> rowsOf(menu).stream().anyMatch(r -> r.startsWith("CALIBRATION"))), section + ": BACK turns it back to the sections");
                    ui.key(KeyEvent.VK_ESCAPE);
                    nothingLeft(rig, main, window, before, List.of(roverStood, sectionStood), section + " closed");
                } else {
                    ui.shot("ROVER > " + section + " did not turn");
                    ui.key(KeyEvent.VK_ESCAPE);
                }
                Ui.pause(400);
            }
        });
    }

    /**
     * ROVER > CALIBRATION: the rover's calibration window (here with the bench's TX16S, no rover connected), the menu
     * gone behind it and nothing of it left. A test of its own: the window's first picture of the 3D radio is drawn on
     * the window's thread and took 565 and 577 ms in two of three runs on 3 Dec (the bench's freeze limit is 500 ms) -
     * when that fails, it is that, not the menu.
     */
    @Test
    void theRoverMenusCalibrationOpensTheRoversCalibrationLeavingNothing() throws Exception {
        AppRig.scenario("rover-menu-calibration").drones(0).setting(Names.PHONE_NAME_KEY, ROVER).run(rig -> {
            Ui ui = rig.ui;
            Window main = rig.main();
            ui.front(main);
            ui.until("ROVER in MENU's bar (a rover chosen)", 10_000, () -> MenusScenario.inTheBar(ui, "ROVER"));
            Rectangle window = onScreen(main);
            BufferedImage before = screen(ui, window);
            JPopupMenu rover = openRover(ui);
            Rectangle roverStood = onScreen(rover);
            ui.click(LabSceneKit.menuRow(ui, "CALIBRATION"));
            // round 10: CALIBRATION... opens SETUP > Set up the controller; its CALIBRATE FOR A ROVER the rover's calibration
            ui.until("SETUP > Set up the controller", 10_000, () -> dialog(ui, "Set up the controller") != null);
            Window setup = dialog(ui, "Set up the controller");
            ui.click(in(ui, setup, "CALIBRATE FOR A ROVER"));
            ui.until("the rover's calibration window", 10_000, () -> dialog(ui, "Rover calibration") != null);
            Window cal = dialog(ui, "Rover calibration");
            ui.shot("ROVER > CALIBRATION: the rover's calibration");
            rig.check(within(3000, () -> popups(ui).isEmpty()) && within(3000, () -> ghostsOn(main) == 0), "CALIBRATION: the menu closed, nothing of it left on the window");
            ui.closeWindow(cal);
            ui.until("the rover's calibration closed by its X", 5000, () -> !cal.isShowing());
            ui.closeWindow(setup);
            ui.until("the controller's setup closed by its X", 5000, () -> !setup.isShowing());
            ui.front(main);
            nothingLeft(rig, main, window, before, List.of(roverStood), "CALIBRATION closed");
        });
    }

    /** "STEP 2 OF 7   ·   THIS PC" of a guide; "" while none shows. */
    private static String counter(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t != null && t.startsWith("STEP ")) return t;
        }
        return "";
    }

    @Test
    void aFreshInstallAsksRoverOrDroneFirst() throws Exception {
        AppRig.scenario("rover-first-start").firstStart().run(rig -> {
            Ui ui = rig.ui;
            ui.until("the vehicle choice opens by itself", 15_000, () -> dialog(ui, "Set up a new vehicle") != null);
            Window choice = dialog(ui, "Set up a new vehicle");
            rig.check(ui.sees("What will you set up?") && has(ui, choice, "ROVER") && has(ui, choice, "DRONE"),
                    "a fresh install asks first: ROVER or DRONE: " + LabMoreScenario.saysIn(ui, choice));
            ui.shot("a fresh install: ROVER or DRONE");
            ui.click(in(ui, choice, "DRONE"));
            rig.check(within(3000, () -> has(ui, choice, "ARDUPILOT") && has(ui, choice, "BETAFLIGHT")), "DRONE: ARDUPILOT or BETAFLIGHT");
            ui.shot("DRONE: ARDUPILOT or BETAFLIGHT");
            ui.click(in(ui, choice, "BACK"));
            rig.check(within(3000, () -> has(ui, choice, "ROVER") && !has(ui, choice, "ARDUPILOT")), "BACK: ROVER or DRONE again");
            ui.click(in(ui, choice, "ROVER"));
            ui.until("the setup guide", 15_000, () -> dialog(ui, "DRAUPNE Link setup") != null);
            Window guide = dialog(ui, "DRAUPNE Link setup");
            rig.check(!Ui.edt(choice::isShowing), "the choice closes when the guide opens");
            rig.check(within(10_000, () -> counter(ui, guide).matches("STEP 1 OF \\d+.*")), "ROVER: the setup guide, its count: " + counter(ui, guide));
            ui.shot("ROVER: the setup guide");
            ui.click(in(ui, guide, "NEXT"));
            // the rover's guide: THIS PC's steps (those this PC still needs), then the ROVER's - no drone, no device part
            rig.check(within(5000, () -> counter(ui, guide).startsWith("STEP 2 OF") && (counter(ui, guide).endsWith("THIS PC") || counter(ui, guide).endsWith("ROVER"))),
                    "NEXT: STEP 2, of this PC or the rover (" + counter(ui, guide) + ")");
            ui.front(guide);
            keyLater(ui, guide, KeyEvent.VK_ESCAPE, "key Esc in the setup guide");
            Window ask = waitDialog(ui, "Close setup", 5000);
            ui.click(in(ui, ask, "Yes"));
            ui.until("the setup guide closed", 5000, () -> !guide.isShowing());
            rig.check(!"true".equals(settings(rig).get("setup.done")), "closed before FINISH: setup.done is not set");
            ui.shot("the main window after the rover's guide closed by Esc");
        });
    }
}
