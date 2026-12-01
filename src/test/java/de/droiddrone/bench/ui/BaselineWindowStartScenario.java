package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.CrashRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Sandbox;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineWindowAccess;
import de.droiddrone.pc.gui.BenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static de.droiddrone.bench.ui.BaselineWindowKit.*;

/**
 * 2026-11-30 baseline (area A): the app's start and end as a pilot meets them every day. The start's reveal
 * (BootReveal) covers the window black at first, plays about four seconds and lets go by itself - then the window
 * takes presses; a press on it skips it at once. The window's X with a drone armed asks first, Keep flying the
 * default, and Keep flying keeps the link and the drone as they were; disarmed, the X closes without a question. What
 * the pilot set in the window - the drone chosen, the controller card expanded, CHECK EVERY, the map's picture and
 * position format, FLIGHT PATHS - is there after a restart, as the window shows it. And the app killed while a drone
 * was armed: the next start keeps the flight, says the drone may still be flying, offers IT'S DOWN - RESUME and slows
 * the downloads until it is pressed.
 */
@Tag("ui")
class BaselineWindowStartScenario {
    /** What the watch of the start saw: the reveal's frames and when it ended. */
    private static final class Start {
        volatile long firstSeen = -1, revealEnded = -1, pressedAt = -1;
        volatile boolean revealAtFirst;
        volatile BufferedImage early, late;
        final List<String> notes = Collections.synchronizedList(new ArrayList<>());
    }

    private static JFrame mainWindow() {
        for (Window w : Window.getWindows()) if (w.isShowing() && BenchAccess.isMainWindow(w)) return (JFrame) w;
        return null;
    }

    /** A watch of the window's start, on a thread of its own from before the app is started; press: skip the reveal after 800 ms. */
    private static Thread watchTheStart(Start s, boolean press) {
        Thread t = new Thread(() -> {
            long end = System.currentTimeMillis() + 60_000;
            while (System.currentTimeMillis() < end) {
                JFrame main;
                try {
                    main = Ui.edt(BaselineWindowStartScenario::mainWindow);
                } catch (RuntimeException e) {
                    main = null;
                }
                if (main != null) {
                    JFrame m = main;
                    long now = System.currentTimeMillis();
                    boolean running = Ui.edt(() -> BaselineWindowAccess.revealRunning(m));
                    if (s.firstSeen < 0) {
                        s.firstSeen = now;
                        s.revealAtFirst = running;
                    }
                    if (running && s.early == null && now - s.firstSeen >= 250) {
                        s.early = Ui.paint(m);
                        s.notes.add("a frame painted " + (now - s.firstSeen) + " ms after the window showed");
                    }
                    if (press && running && s.pressedAt < 0 && now - s.firstSeen >= 800) {
                        Component glass = Ui.edt(m::getGlassPane);
                        java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().postEvent(new MouseEvent(glass, MouseEvent.MOUSE_PRESSED, now,
                                InputEvent.BUTTON1_DOWN_MASK, Ui.edt(glass::getWidth) / 2, Ui.edt(glass::getHeight) / 2, 1, false, MouseEvent.BUTTON1));
                        s.pressedAt = now;
                    }
                    if (!running && s.revealEnded < 0) {
                        s.revealEnded = now;
                        Ui.pause(600);
                        s.late = Ui.paint(m);
                        return;
                    }
                }
                Ui.pause(25);
            }
        }, "baselineStartWatch");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static double dark(BufferedImage img) {
        return img == null ? -1 : brightness(img, 0, img.getWidth(), 0, img.getHeight());
    }

    @Test
    void theStartsRevealCoversTheWindowPlaysAndLetsGoByItself() throws Exception {
        Start s = new Start();
        Thread watch = watchTheStart(s, false);
        AppRig.scenario("baseline-window-reveal").drones(1).run(rig -> {
            Ui ui = rig.ui;
            watch.join(10_000);
            long played = s.revealEnded - s.firstSeen;
            rig.film.remark("The start: the window first seen with the reveal " + (s.revealAtFirst ? "running" : "NOT running") + "; it ended " + played
                    + " ms after; " + s.notes + String.format(java.util.Locale.ROOT, ". Brightness early %.1f, after %.1f (0..255).", dark(s.early), dark(s.late)));
            if (s.early != null) rig.film.extra("reveal-early", s.early);
            if (s.late != null) rig.film.extra("reveal-after", s.late);
            rig.check(s.revealAtFirst, "the window shows with the reveal over it");
            rig.check(s.early != null && dark(s.early) < 25, "the reveal's start covers the window dark: brightness " + String.format(java.util.Locale.ROOT, "%.1f", dark(s.early)));
            rig.check(s.revealEnded > 0 && played >= 3000 && played <= 7500, "it plays about four seconds and ends by itself: " + played + " ms");
            rig.check(s.late != null && dark(s.late) > dark(s.early) + 3, "after it the window's cards show: brightness "
                    + String.format(java.util.Locale.ROOT, "%.1f -> %.1f", dark(s.early), dark(s.late)));
            rig.check(!Ui.edt(() -> rig.main().getGlassPane().isVisible()), "nothing is left over the window");
            rig.check(ui.whyNotPressable(ui.find("PILOT UAV"), null) == null, "and PILOT UAV can be pressed");
            ui.shot("after the start's reveal");
        });
    }

    @Test
    void aPressOnTheRevealSkipsIt() throws Exception {
        Start s = new Start();
        Thread watch = watchTheStart(s, true);
        AppRig.scenario("baseline-window-reveal-skipped").drones(1).run(rig -> {
            watch.join(10_000);
            long afterPress = s.revealEnded - s.pressedAt, played = s.revealEnded - s.firstSeen;
            rig.film.remark("A press on the reveal " + (s.pressedAt - s.firstSeen) + " ms after the window showed; the reveal ended " + afterPress
                    + " ms after the press (" + played + " ms after the window showed).");
            rig.check(s.pressedAt > 0, "the bench pressed on the reveal while it ran");
            rig.check(s.revealEnded > 0 && afterPress >= 0 && afterPress <= 400, "a press skips it at once: ended " + afterPress + " ms after the press");
            rig.check(played < 3000, "well before it would have ended by itself: " + played + " ms");
            rig.check(rig.ui.whyNotPressable(rig.ui.find("PILOT UAV"), null) == null, "and the window takes presses");
            rig.ui.shot("the reveal skipped by a press");
        });
    }

    /** The question the window's X asks with a drone armed; null: none showing. */
    private static Window closeQuestion(Ui ui) {
        for (Window w : ui.windows()) {
            if (w instanceof Dialog d && String.valueOf(Ui.edt(d::getTitle)).startsWith("Close DRAUPNE Link")) return w;
        }
        return null;
    }

    @Test
    void theXWhileArmedAsksFirstAndKeepFlyingKeepsTheFlight() throws Exception {
        AppRig.scenario("baseline-window-close-armed").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Window main = rig.main();
            VirtualDrone drone = BaselineLinkTroubleScenario.connected(rig, pilot);
            pilot.arm(drone);
            pilot.throttle(0.15);
            pilot.until("the drone to climb past 4 m", 20_000, () -> drone.readout().altM() > 4);
            pilot.throttle(-0.1);
            ui.closeWindow(main);
            ui.until("the question at the X", 5000, () -> closeQuestion(ui) != null);
            Window q = closeQuestion(ui);
            String title = Ui.edt(() -> ((Dialog) q).getTitle());
            ui.shot("the X while armed: \"" + title + "\"");
            Component keep = in(ui, q, "Keep flying"), close = in(ui, q, "Close DRAUPNE Link");
            rig.check(keep != null && close != null, "it offers Keep flying and Close DRAUPNE Link: " + ui.buttons());
            javax.swing.JOptionPane pane = null;
            for (javax.swing.JOptionPane p : ui.all(javax.swing.JOptionPane.class)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(p)) == q) pane = p;
            javax.swing.JOptionPane optionPane = pane;
            Object initial = optionPane == null ? null : Ui.edt(optionPane::getInitialValue);
            JButton def = Ui.edt(() -> ((javax.swing.RootPaneContainer) q).getRootPane().getDefaultButton());
            rig.film.remark("The question's initial value: " + initial + "; its default button: " + (def == null ? "none" : Ui.edt(() -> Ui.textOf(def))));
            rig.check("Keep flying".equals(String.valueOf(initial)) && (def == null || "Keep flying".equals(Ui.edt(() -> Ui.textOf(def)))),
                    "Keep flying is the question's default, not Close: " + initial);
            rig.check(title.contains("armed"), "its title says the drone is armed: " + title);
            ui.click(keep);
            ui.until("the question gone", 5000, () -> closeQuestion(ui) == null);
            Ui.pause(1500);
            rig.check(Ui.edt(main::isDisplayable) && Ui.edt(main::isShowing), "Keep flying: the window stays");
            rig.check(drone.readout().armed() && drone.readout().altM() > 2, "the drone still armed and flying: " + drone.readout().altM() + " m");
            rig.check(pilot.linkUp() && pressable(ui, main, "STANDBY MODE"), "the link still up: " + pillNow(pill(rig)));
            rig.check(!rig.logged("Close DRAUPNE Link while armed: confirmed") && !rig.logged("Close DRAUPNE Link confirmed"), "nothing confirmed in the log");
            ui.shot("Keep flying: still flying");
            pilot.throttle(-1);
            pilot.until("the drone to come down", 40_000, () -> drone.readout().altM() < 0.5);
            pilot.disarm(drone);
            Ui.pause(2500); // the FC's DISARMED fresh in the window
            ui.closeWindow(main);
            long asked = firstTrue(2500, 60, () -> closeQuestion(ui) != null);
            rig.check(asked < 0, "disarmed, the X asks nothing");
            if (asked >= 0) ui.click(in(ui, closeQuestion(ui), "Close DRAUPNE Link"));
            pilot.until("the window gone", 30_000, () -> !Ui.edt(main::isDisplayable));
            rig.check(!drone.readout().armed(), "the drone disarmed after the close");
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static JComboBox comboWithTip(Ui ui, Window in, String tipStart) {
        for (JComboBox c : ui.all(JComboBox.class)) {
            if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) != in) continue;
            String tip = Ui.edt(c::getToolTipText);
            if (tip != null && Ui.norm(tip).startsWith(tipStart)) return c;
        }
        throw new AssertionError("No list whose tip begins \"" + tipStart + "\"");
    }

    @SuppressWarnings("rawtypes")
    private static String selected(JComboBox c) {
        return String.valueOf(Ui.edt(c::getSelectedItem));
    }

    @SuppressWarnings("rawtypes")
    private static String another(JComboBox c) {
        return Ui.edt(() -> {
            for (int i = 0; i < c.getItemCount(); i++) if (i != c.getSelectedIndex()) return String.valueOf(c.getItemAt(i));
            return null;
        });
    }

    @SuppressWarnings("rawtypes")
    private static JComboBox everyOrNull(AppRig rig) {
        try {
            return LabSceneKit.linkEvery(rig);
        } catch (AssertionError e) {
            return null;
        }
    }

    private static boolean lit(Component button) {
        return Ui.edt(() -> same(button.getBackground(), BaselineWindowAccess.theme("ACCENT")));
    }

    @Test
    void whatThePilotSetInTheWindowIsThereAfterARestart() throws Exception {
        Sandbox[] user = new Sandbox[1];
        Map<String, String> set = new LinkedHashMap<>();
        AppRig.scenario("baseline-window-kept-1").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Window main = rig.main();
            user[0] = rig.sandbox;
            ui.until("both drones in the PHONE list", 30_000, () -> phoneList(ui).stream().filter(l -> l.contains("online")).count() == 2);
            // the other drone chosen
            String first = chosen(ui);
            String other = rig.fleet.drones().stream().map(VirtualDrone::name).filter(n -> !n.equalsIgnoreCase(first)).findFirst().orElseThrow();
            choosePhone(ui, other);
            set.put("drone", other);
            // the controller card expanded: sticks and channels showing
            ui.click("EXPAND");
            ui.until("MINIMIZE offered", 3000, () -> ui.has("MINIMIZE"));
            rig.check(!ui.all(Component.class).stream().filter(c -> c.getClass().getSimpleName().equals("GimbalView")).toList().isEmpty(),
                    "EXPAND shows the sticks");
            // CHECK EVERY (on the LINK card while nothing is connected, when it shows there)
            @SuppressWarnings("rawtypes")
            JComboBox every = everyOrNull(rig);
            if (every != null) {
                String everyTo = another(every);
                ui.choose(every, everyTo);
                set.put("every", everyTo);
            } else {
                rig.film.remark("CHECK EVERY is not on the LINK card while nothing is connected: left out of what is kept.");
            }
            // the map: its picture, the position format, FLIGHT PATHS off
            Component map = mapView(ui);
            Window mapWindow = ui.window(MAP);
            @SuppressWarnings("rawtypes")
            JComboBox picture = comboWithTip(ui, mapWindow, "TOPO/PAPER"), format = comboWithTip(ui, mapWindow, "Position format");
            String pictureTo = another(picture), formatTo = another(format);
            ui.choose(picture, pictureTo);
            ui.choose(format, formatTo);
            set.put("picture", pictureTo);
            set.put("format", formatTo);
            MapToolsScenario.openTools(ui, "DRAW");
            Component paths = ui.find("FLIGHT PATHS");
            boolean pathsWere = Ui.edt(() -> BaselineWindowAccess.pathsShown(map));
            ui.click(paths);
            rig.check(Ui.edt(() -> BaselineWindowAccess.pathsShown(map)) == !pathsWere && lit(paths) == !pathsWere,
                    "FLIGHT PATHS pressed: the map's paths and the button's light follow (" + pathsWere + " -> " + !pathsWere + ")");
            set.put("paths", Boolean.toString(!pathsWere));
            ui.shot("set: " + set);
            rig.film.remark("Set before the restart: " + set);
            Ui.pause(1500);
            rig.check(rig.closeApp(), "the app closes by its X");
        });
        AppRig.scenario("baseline-window-kept-2").drones(2).sameUserAs(user[0]).run(rig -> {
            Ui ui = rig.ui;
            ui.until("the PHONE list filled", 30_000, () -> phoneList(ui).stream().anyMatch(l -> l.contains("online")));
            rig.check(chosen(ui).equalsIgnoreCase(set.get("drone")), "the PHONE list has the drone chosen before: " + chosen(ui) + " (was " + set.get("drone") + ")");
            rig.check(ui.has("MINIMIZE") && !ui.has("EXPAND"), "the controller card is expanded as it was left");
            if (set.containsKey("every")) {
                @SuppressWarnings("rawtypes")
                JComboBox every = everyOrNull(rig);
                rig.check(every != null && set.get("every").equals(selected(every)), "CHECK EVERY says what was chosen: " + (every == null ? "not showing" : selected(every)));
            }
            Component map = mapView(ui);
            Window mapWindow = ui.window(MAP);
            rig.check(set.get("picture").equals(selected(comboWithTip(ui, mapWindow, "TOPO/PAPER"))), "the map's picture is as chosen: "
                    + selected(comboWithTip(ui, mapWindow, "TOPO/PAPER")));
            rig.check(set.get("format").equals(selected(comboWithTip(ui, mapWindow, "Position format"))), "the position format is as chosen: "
                    + selected(comboWithTip(ui, mapWindow, "Position format")));
            MapToolsScenario.openTools(ui, "DRAW");
            boolean pathsNow = Ui.edt(() -> BaselineWindowAccess.pathsShown(map));
            rig.check(Boolean.toString(pathsNow).equals(set.get("paths")) && lit(ui.find("FLIGHT PATHS")) == pathsNow,
                    "FLIGHT PATHS is as it was left, on the map and on its button: " + pathsNow);
            ui.shot("after the restart: as it was left");
        });
    }

    @Test
    void killedWhileArmedTheNextStartSaysItMayStillFlyUntilItsDown() throws Exception {
        Sandbox user = CrashRig.killAt("baseline-window-crash", "armed");
        AppRig.scenario("baseline-window-crash-next-start").drones(2).sameUserAs(user).run(rig -> {
            Ui ui = rig.ui;
            Window main = rig.main();
            ui.shot("the start after the app was killed with a drone armed");
            rig.check(rig.logged("was not closed (app or PC stopped): kept."), "the log says the killed flight was kept");
            rig.check(rig.logged("may still be flying: downloads slowed"), "and that its drone may still be flying");
            ui.until("IT'S DOWN - RESUME on the LINK card", 10_000, () -> pressable(ui, main, "IT'S DOWN - RESUME"));
            // 2026-12-01 (fin-ui): the card's own line - ui.sees read the LOG too, whose "may still be flying: downloads
            // slowed" stays there after IT'S DOWN - RESUME
            javax.swing.JLabel slowed = label(ui, main, "Downloads slowed");
            rig.check(slowed != null, "the LINK card says why downloads are slowed: " + (slowed == null ? "-" : Ui.edt(() -> Ui.textOf(slowed))));
            String kept = String.valueOf(rig.settingsOnDisk().get("map.keptFlights"));
            rig.check(kept.contains(".gpx"), "the killed flight's path is among the map's kept flights: " + kept);
            ui.click("IT'S DOWN - RESUME");
            ui.until("IT'S DOWN - RESUME asks first", 5000, () -> ui.window("It's down - resume") != null);
            Window q = ui.window("It's down - resume");
            Component yes = null;
            for (Component c : ui.all("It's down - resume")) if (c instanceof JButton && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == q) yes = c;
            rig.check(yes != null, "the question has its own It's down - resume");
            if (yes == null) return;
            ui.click(yes);
            long gone = firstTrue(5000, 100, () -> !pressable(ui, main, "IT'S DOWN - RESUME"));
            rig.check(gone >= 0 && rig.logged("IT'S DOWN - RESUME"), "pressed and confirmed: the log says so and the button goes (" + gone + " ms)");
            long said = firstTrue(3000, 100, () -> label(ui, main, "Downloads slowed") == null);
            rig.check(said >= 0, "and the card no longer says downloads are slowed");
            ui.shot("IT'S DOWN - RESUME pressed after the restart");
        });
    }
}
