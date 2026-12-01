package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;

/**
 * The fleet as the pilot flies it, in the real window against the SITL lab (2026-11-25, the test night): the lab's
 * phones (the real phone app in emulators, ArduPilot SITL their flight controllers) behind the sealed app, its own
 * FLEET buttons, PILOT UAV and the radio's switches pressed - and each step checked where it really happens, in
 * ArduPilot (armed, mode, height). Needs the emulator and SITL; ~15 min a scenario. {@code gradlew benchLab}.
 */
@Tag("lab")
class LabFleetScenario {
    private LabForBench lab;
    /**
     * The BTR scene's two reserves into the formation, from both armed (2026-11-26, lab-0045): two of the wedge's joins
     * at F-174's 4 - 5 min each, one at a time. The run: the first formed the group (in after 60 s), the second was 2 s
     * from its place at 240 s.
     */
    static final long BTR_JOINS_MS = 600_000;

    private AppRig.Plan withLab(String name, int phones) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, 0, user.root().resolve("lab"));
                });
    }

    /**
     * The pilot's height tiles (read) copied into the sealed app's tile cache: the bench's made-up internet has the
     * ground flat at 120 m everywhere, the lab's drones stand on the real ground (~250 m at Rena) - and the app rightly
     * refuses to launch a drone 105 m off the map's ground (FleetOps.heightOff). Found on the test night's first lab run.
     */
    static void realHeights(java.nio.file.Path tiles) throws java.io.IOException {
        String real = System.getProperty("bench.realAppData", "");
        if (real.isBlank()) return;
        java.nio.file.Path from = java.nio.file.Path.of(real, "DraupneLink", "tiles", "terrarium");
        if (!java.nio.file.Files.isDirectory(from)) return;
        java.nio.file.Path to = tiles.resolve("terrarium");
        try (java.util.stream.Stream<java.nio.file.Path> all = java.nio.file.Files.walk(from)) {
            for (java.nio.file.Path f : (Iterable<java.nio.file.Path>) all::iterator) {
                java.nio.file.Path t = to.resolve(from.relativize(f).toString());
                if (java.nio.file.Files.isDirectory(f)) java.nio.file.Files.createDirectories(t);
                else java.nio.file.Files.copy(f, t, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Closes an open pop-up menu (as a click elsewhere does) and waits until it is gone. */
    static void closeMenu(Ui ui) {
        Ui.edt(() -> {
            javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath();
            return null;
        });
        ui.until("the menu closed", 3000, () -> ui.all(javax.swing.JPopupMenu.class).stream().noneMatch(Component::isShowing));
    }

    /** A FLEET row's right-click menu's rows (the menu closed again). */
    static List<String> menuOf(Ui ui, Component row) {
        LabGroupKit.frontOf(ui, row); // 2026-11-26 (lab-0530): its window in front first, as LabGroupKit.rowMenu
        ui.rightClickAt(row, 100, 15);
        ui.until("the row's menu", 3000, () -> ui.all(javax.swing.JPopupMenu.class).stream().anyMatch(Component::isShowing));
        List<String> rows = new ArrayList<>(ui.buttons());
        closeMenu(ui);
        return rows;
    }

    /** The drone a FLEET row stands for: its right-click menu's OUT OF ACTION line names it. */
    static String nameOfRow(Ui ui, Component row) {
        for (String line : menuOf(ui, row)) {
            if (line.startsWith("Mark OUT OF ACTION") || line.startsWith("Clear OUT OF ACTION"))
                return line.substring(line.indexOf(':') + 1).trim();
        }
        throw new AssertionError("No OUT OF ACTION row in the menu");
    }

    /** Picks a drone in the PHONE list (main window), by its name. */
    static void choosePhone(Ui ui, AppRig rig, String name) {
        ui.front(rig.main());
        @SuppressWarnings("rawtypes")
        JComboBox phones = ui.all(JComboBox.class).get(0);
        // 2026-11-25 (the lab, T5's restart scene): looked at once, right after a restart, before the scan had listed the
        // phone - connecting worked a moment later. Waited for (30 s at most), and how long it took is said
        long from = System.currentTimeMillis();
        String entry = null;
        while (entry == null && System.currentTimeMillis() - from < 30_000) {
            entry = Ui.edt(() -> {
                for (int i = 0; i < phones.getItemCount(); i++) {
                    String e = String.valueOf(phones.getItemAt(i));
                    if (e.trim().startsWith(name)) return e;
                }
                return null;
            });
            if (entry == null) Ui.pause(250);
        }
        long took = System.currentTimeMillis() - from;
        if (took > 1000) rig.film.remark(String.format(java.util.Locale.ROOT, "The PHONE list had %s after %.1f s.", name, took / 1000.0));
        rig.check(entry != null, "the PHONE list has " + name);
        if (entry != null) ui.choose(phones, entry);
    }

    /**
     * 2026-12-01 F-247: a log line the app said since line from of its log (rig.log().size() before the step), waited for
     * this long - not one an earlier connection said.
     */
    static void waitForLogSince(AppRig rig, int from, String part, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (LabSceneKit.linesSince(rig, from, part).isEmpty()) {
            if (System.currentTimeMillis() > end) {
                rig.ui.shot("TIMED OUT after " + ms + " ms waiting for the log line \"" + part + "\"");
                throw new AssertionError("Timed out after " + ms + " ms waiting for the log line \"" + part + "\" (since the step began)");
            }
            Ui.pause(100);
        }
    }

    /**
     * 2026-12-01 F-247 (fin-lab, lab-btr-out): an arm that lasts - armed now and still 1.5 s later. There ArduPilot armed
     * for 0.3 s on the PC's first frames (the FC's state not known yet), the F-082 hold then disarmed it, and the scene,
     * having seen it armed, raised the throttle on a disarmed drone.
     */
    static boolean armLasts(java.util.function.BooleanSupplier armed) {
        if (!armed.getAsBoolean()) return false;
        Ui.pause(1500);
        return armed.getAsBoolean();
    }

    @Test
    void markAutolaunchTakeOverModesRescueGuidedAndHome() throws Exception {
        try {
            withLab("lab-autolaunch-takeover", 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1); // ARM off, mode switch up (POSHOLD), PREARM off, RESCUE off
                rig.film.remark("The lab: " + lab.size() + " SITL drones, each run by the real phone app in an emulator.");

                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 120_000, () -> FleetScenario.rows(ui).size() >= 2);
                ui.shot("FLEET with the lab's two phones");
                Component row = FleetScenario.rows(ui).get(0);
                String name = nameOfRow(ui, row);
                rig.film.remark("The drone tried: " + name);

                // SAFE TO AUTOLAUNCH: the phone checks level, landed, a fix - and takes the mark
                long fixBy = System.currentTimeMillis() + 120_000;
                List<String> menu = menuOf(ui, FleetScenario.rows(ui).get(0));
                while (!menu.contains("SAFE TO AUTOLAUNCH, ADD TO RESERVE") && System.currentTimeMillis() < fixBy) {
                    Ui.pause(3000);
                    menu = menuOf(ui, FleetScenario.rows(ui).get(0));
                }
                rig.film.remark("The row's menu: " + menu);
                rig.check(menu.contains("SAFE TO AUTOLAUNCH, ADD TO RESERVE"), "SAFE TO AUTOLAUNCH can be chosen once the phone has a fix");
                ui.rightClickAt(FleetScenario.rows(ui).get(0), 100, 15);
                ui.click("SAFE TO AUTOLAUNCH, ADD TO RESERVE");
                rig.waitForLog("SAFE TO AUTOLAUNCH: " + name + "'s phone took it", 60_000);
                ui.shot(name + " marked SAFE TO AUTOLAUNCH");

                // AUTOLAUNCH from the menu: up to the floor over itself, then it holds
                ui.rightClickAt(FleetScenario.rows(ui).get(0), 100, 15);
                String up = FleetScenario.menuRow(ui, "AUTOLAUNCH");
                ui.click(up);
                rig.waitForLog("AUTOLAUNCH: " + name, 10_000);
                pilot.until("ArduPilot to say one drone armed", 90_000, () -> lab.armedCount() == 1);
                int d = lab.firstArmed();
                pilot.until("the drone to climb past 5 m", 60_000, () -> lab.heightAboveHome(d) > 5);
                Ui.pause(25_000);
                double h1 = lab.heightAboveHome(d);
                Ui.pause(5000);
                double h2 = lab.heightAboveHome(d);
                rig.film.remark(String.format("After the autolaunch: %.1f m, then %.1f m 5 s later, mode %d.", h1, h2, lab.mode(d)));
                rig.check(lab.armed(d) && h1 > 5 && Math.abs(h2 - h1) < 3, "the autolaunched drone holds its height in the air");
                ui.shot(name + " autolaunched, holding");

                // PILOT UAV on the drone in the air, the ARM switch OFF: it must stay armed (the arm latch)
                choosePhone(ui, rig, name);
                pilot.connect();
                ui.shot("connected to " + name + " in the air, ARM switch off");
                for (int i = 0; i < 10; i++) {
                    Ui.pause(1000);
                    if (!lab.armed(d)) break;
                }
                rig.check(lab.armed(d), "connecting to a drone in the air with the ARM switch off does not disarm it");
                pilot.until("POSHOLD (the mode switch up) after the take-over", 20_000, () -> lab.mode(d) == LabForBench.POSHOLD);
                rig.film.remark("Mode after the take-over: " + lab.mode(d) + " (16 = POSHOLD).");

                // 2026-12-01 F-247 (fin-lab: this scene was older than F-215): the mode taken over in the air is kept until
                // the mode switch stands at POS HOLD - never at STABILIZE (Q-94) - and the switch stood at POS HOLD from the
                // start, so it never moved there. The middle keeps POS HOLD; up again ends the hold
                // 2026-12-01 (Q-94, the pilot: "any position - once it has stood still ~0.4 s"): the middle held would end
                // the hold at STABILIZE now - only a flick through it (under RcSession.MODE_SETTLE_MS) keeps POS HOLD
                rig.radio.sticks(0, 0, 0, 0); // throttle mid: holds its height in STABILIZE's manual throttle more or less
                int holdFrom = rig.log().size();
                rig.radio.aux(2, 0);
                Ui.pause(150);
                rig.radio.aux(2, 1); // up again, and it stands: the hold ends
                rig.check(lab.mode(d) == LabForBench.POSHOLD, "a flick to the middle keeps POS HOLD while the mode is kept (F-215): mode " + lab.mode(d));
                waitForLogSince(rig, holdFrom, "Mode switch at POS HOLD: the mode is the switch's again.", 10_000);
                pilot.until("POSHOLD at the hold's end", 10_000, () -> lab.mode(d) == LabForBench.POSHOLD);

                // the mode switch: STABILIZE in the middle, POSHOLD up
                rig.radio.aux(2, 0);
                pilot.until("STABILIZE (the mode switch in the middle)", 10_000, () -> lab.mode(d) == LabForBench.STABILIZE);
                rig.radio.aux(2, 1);
                pilot.until("POSHOLD again (the mode switch up)", 10_000, () -> lab.mode(d) == LabForBench.POSHOLD);
                rig.check(lab.armed(d), "still armed after the mode switch's turns");

                // GPS RESCUE: RTL while on; off again: the mode switch's mode
                rig.radio.aux(4, 1);
                pilot.until("RTL on GPS RESCUE", 10_000, () -> lab.mode(d) == LabForBench.RTL);
                ui.shot("GPS RESCUE: RTL");
                rig.radio.aux(4, -1);
                pilot.until("POSHOLD after GPS RESCUE off", 10_000, () -> lab.mode(d) == LabForBench.POSHOLD);

                // GUIDED POINT: the map's right-click, 120 m north of the drone, the height asked the first time
                double[] at = lab.position(d);
                double tLat = at[0] + 120 / 111_320.0, tLon = at[1];
                if (ui.has("POP OUT MAP")) ui.click("POP OUT MAP");
                java.awt.Window mapWindow = ui.window("DRAUPNE Link map");
                ui.front(mapWindow);
                Component map = ui.first(Component.class, c -> c.getClass().getSimpleName().equals("MapView") && c.isShowing()
                        && javax.swing.SwingUtilities.getWindowAncestor(c) == mapWindow);
                Point p = Ui.edt(() -> BenchAccess.onMap(map, tLat, tLon));
                rig.check(p != null && Ui.edt(() -> map.contains(p)), "the guided point is on the map: " + p);
                ui.rightClickAt(map, p.x, p.y);
                ui.until("the map's right-click menu", 5000, () -> ui.all(javax.swing.JPopupMenu.class).stream().anyMatch(Component::isShowing));
                String item = FleetScenario.menuRow(ui, "GUIDED POINT HERE");
                rig.film.remark("The map's right-click: " + item);
                ui.click(item);
                ui.until("the guided height's question", 5000, () -> ui.sees("Guided point height"));
                JTextComponent field = ui.first(JTextComponent.class, f -> f.isShowing() && f.isEditable());
                ui.fill(field, "35");
                ui.click("OK");
                pilot.until("GUIDED", 15_000, () -> lab.mode(d) == LabForBench.GUIDED);
                pilot.until("the drone at the point (within 15 m)", 90_000, () -> {
                    double[] q = lab.position(d);
                    return q != null && dist(q[0], q[1], tLat, tLon) < 15;
                });
                Ui.pause(4000);
                double gh = lab.heightAboveHome(d);
                rig.film.remark(String.format("At the guided point: %.1f m above home (35 asked).", gh));
                rig.check(Math.abs(gh - 35) < 4, "the guided point's height is the one typed: " + Math.round(gh) + " m");
                ui.shot("at the guided point");

                // home: GPS RESCUE (RTL) until it has landed and disarmed by itself
                rig.radio.aux(4, 1);
                pilot.until("RTL", 10_000, () -> lab.mode(d) == LabForBench.RTL);
                pilot.until("the drone home and disarmed (RTL lands it)", 240_000, () -> !lab.armed(d));
                rig.radio.aux(4, -1);
                ui.shot("home, landed, disarmed");
                ui.front(rig.main());
                pilot.standby();
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** The drone the pilot flies by hand now: armed, in the mode switch's mode (not GUIDED, AUTO, RTL or LAND); -1: none. */
    int flownByHand() {
        for (int i = 0; i < lab.size(); i++) {
            int m = lab.mode(i);
            if (lab.armed(i) && (m == LabForBench.POSHOLD || m == LabForBench.STABILIZE || m == LabForBench.ACRO || m == LabForBench.ALT_HOLD
                    || m == LabForBench.LOITER)) return i;
        }
        return -1;
    }

    /** The BTR card's words now (its window's text). */
    static String card(Ui ui) {
        return String.join(" | ", ui.texts()).toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * The lab's BTR scenario from start to end, every step as the card asks it (2026-11-25, the pilot's scenario): the
     * watcher's overwatch alerts, PILOT UAV on it, arm (PREARM, then ARM, throttle down) and take off, CALL RESERVE
     * twice, into the BTR (the pilot's own flying: the lab's MAVLink port flies it there), DISCARD LEAD, the next one
     * into the stopped BTR, DISCARD LEAD, and the last one looks at it burning.
     */
    @Test
    void theBtrScenarioFromAlertToTheBurningBtr() throws Exception {
        try {
            withLab("lab-btr", 3).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                FleetScenario.openFleet(ui);
                ui.until("the three lab phones in FLEET", 150_000, () -> FleetScenario.rows(ui).size() >= 3);
                pilot.until("the BTR scenario's vehicle in the lab", 30_000, () -> lab.btr() != null);
                Ui.edt(() -> {
                    BenchAccess.openBtrScenario(rig.main());
                    return null;
                });
                ui.until("the BTR card", 10_000, () -> card(ui).contains("BTR SCENARIO"));
                ui.shot("the BTR card: setting up");
                ui.until("WATCH (the three set up, the BTR set off)", 240_000, () -> card(ui).contains("WATCH:"));
                ui.shot("WATCH: the BTR drives");
                rig.film.remark("The BTR: " + lab.btr());
                ui.until("the watcher's alert (CONNECT ON ITS ALERT)", 180_000, () -> card(ui).contains("ALERT ON"));
                String c = card(ui);
                String watcher = c.substring(c.indexOf("ALERT ON ") + 9).split("[ .]")[0];
                rig.film.remark("Alert on " + watcher + ": " + c);
                ui.shot("the alert");

                // CONNECT ON ITS ALERT, ARM AND TAKE OFF
                String watcherName = null;
                for (Component r : FleetScenario.rows(ui)) {
                    String n = nameOfRow(ui, r);
                    if (n.toUpperCase(java.util.Locale.ROOT).endsWith(watcher)) watcherName = n;
                }
                rig.check(watcherName != null, "the watcher is in FLEET: " + watcher);
                choosePhone(ui, rig, watcherName);
                int connectFrom = rig.log().size();
                pilot.connect();
                rig.radio.sticks(0, 0, 0, -1);
                // 2026-12-01 F-247 (fin-lab): PREARM and ARM once the sticks are live, the FC's state known - this scene
                // passed only because the PC's first frames sent ARM on with the state unknown, unjudged
                waitForLogSince(rig, connectFrom, "RC output enabled", 30_000);
                rig.radio.aux(3, 1); // PREARM
                Ui.pause(1500);
                rig.radio.aux(1, 1); // ARM, the throttle down
                // as a pilot does it: if it doesn't arm (F-082 holds an ARM on before the sticks were live until the switch
                // has been off - "ARM off, then ARM"), off a moment and on again. F-247: only an arm that lasts counts
                for (int attempt = 0; attempt < 3; attempt++) {
                    long end = System.currentTimeMillis() + 5000;
                    while (System.currentTimeMillis() < end && lab.armedCount() == 0) Ui.pause(100);
                    if (armLasts(() -> lab.armedCount() > 0)) break;
                    rig.film.remark("Not armed (or not for long): ARM off and on again (" + (attempt + 1) + ")");
                    rig.radio.aux(1, -1);
                    Ui.pause(1500);
                    rig.radio.aux(1, 1);
                }
                pilot.until("ArduPilot armed, and staying armed (PREARM, ARM, throttle down)", 20_000,
                        () -> armLasts(() -> lab.armedCount() >= 1));
                int lead = lab.firstArmed();
                rig.radio.sticks(0, 0, 0, 0.6);
                pilot.until("the lead up past 15 m", 60_000, () -> lab.heightAboveHome(lead) > 15);
                rig.radio.sticks(0, 0, 0, 0); // POSHOLD holds with the throttle in the middle
                ui.shot("the watcher in the air");

                // CALL 2 RESERVES: the radio's CALL RESERVE button pressed twice in a row - the two soonest (F-101: on the
                // radio, as the pilot does it; GROUP FLIGHT's button pressed twice before)
                ui.until("CALL RESERVES on the card", 60_000, () -> card(ui).contains("CALL 2 RESERVES"));
                ui.front(ui.window("DRAUPNE Link map"));
                if (!ui.has("CALL RESERVE")) ui.click("GROUP FLIGHT");
                ui.waitForControl("CALL RESERVE", 10_000);
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 2);
                rig.waitForLog("CALL RESERVE x2", 10_000);
                pilot.until("both reserves armed in ArduPilot", 180_000, () -> lab.armedCount() >= 3);
                // 2026-11-26 (lab-0045): the wedge's joins are slow - one at a time down the BACK shaft, 4 - 5 min each
                // (F-174, the pilot asked about the way in). The second reserve came ~1 km from its post, down the shaft,
                // under the keel, and was climbing into its place, 1.6 m under it, when the 240 s ran out. Two joins' time
                ui.until("both reserves in the formation (CRASH INTO THE BTR)", BTR_JOINS_MS, () -> card(ui).contains("CRASH INTO THE BTR"));
                ui.shot("both reserves in the formation");

                // CRASH 1: the pilot flies the lead into the BTR
                lab.flyIntoBtr(lead);
                ui.until("LINK LOST: THE DRONE IS BROKEN", 120_000, () -> card(ui).contains("LINK LOST"));
                ui.shot("crash 1: the lead broken");

                // DISCARD LEAD and take the next drone: the radio's button (the window has none; F-101: pressed on the radio,
                // through a door into the app before)
                rig.radio.press(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 1);
                ui.until("THE BTR STOPPED. CRASH INTO IT AGAIN.", 90_000, () -> card(ui).contains("CRASH INTO IT AGAIN"));
                // the new lead leaves the formation first (POS HOLD - fly it): only then is it the pilot's to fly
                rig.waitForLog("is out of the group: POS HOLD", 90_000);
                Ui.pause(2000);
                int second = flownByHand();
                rig.check(second >= 0 && second != lead, "the next drone is flown by hand: " + second);
                ui.shot("the second drone taken");
                lab.flyIntoBtr(second);
                ui.until("TAKE CONTROL OF THE LAST DRONE", 120_000, () -> card(ui).contains("THE LAST DRONE"));
                ui.shot("crash 2");

                rig.radio.press(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 1);
                ui.until("THE BTR BURNS. SCENARIO DONE.", 90_000, () -> card(ui).contains("SCENARIO DONE"));
                // 2026-11-25 (test day): the last new lead leaves the formation first, in GUIDED, as the second did - only
                // then is it flown by hand (before, the scene asked at once, got -1 and failed on its own index)
                pilot.until("the last drone out of the group, flown by hand", 90_000, () -> {
                    int i = flownByHand();
                    return i >= 0 && i != lead && i != second;
                });
                int last = flownByHand();
                rig.check(last >= 0 && last != lead && last != second, "the last drone is flown by hand: " + last);
                ui.shot("the last drone looks at the burning BTR");
                rig.radio.aux(4, 1); // home
                pilot.until("the last drone home and disarmed", 300_000, () -> !lab.armed(last));
                rig.radio.aux(4, -1).aux(1, -1).aux(3, -1);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** A control with these words in that window (the map window's FLEET has buttons the main window's LINK card has too). */
    static Component inWindow(Ui ui, java.awt.Window w, String words) {
        for (Component c : ui.all(words)) if (Ui.edt(() -> javax.swing.SwingUtilities.getWindowAncestor(c)) == w) return c;
        throw new AssertionError("No \"" + words + "\" in that window");
    }

    /**
     * The arming rules on real ArduPilot (2026-11-25, the test night's fixes F-082 - F-084): an ARM switch already on at
     * PILOT UAV does not arm it; ARM with the throttle up is held off; ARM without PREARM is held off; ARM after PREARM
     * with the throttle down arms; ARM off disarms on the ground.
     */
    /**
     * F-158 (2026-11-25, the pilot: "the BTR setup did not work"): the scenario started with its watcher still out,
     * flown by the pilot 250 m from its post. Before, the lab put it in LAND where it was: it overwatched from there,
     * the road out of its sight, and no alert ever came. Now the card says it flies home, the lab flies it to its post
     * (its post as home, RTL), it lands there, and the BTR sets off and is seen.
     */
    @Test
    void theBtrSetupWithItsWatcherStillOutFliesItHomeFirst() throws Exception {
        try {
            withLab("lab-btr-out", 3).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                FleetScenario.openFleet(ui);
                ui.until("the three lab phones in FLEET", 150_000, () -> FleetScenario.rows(ui).size() >= 3);
                pilot.until("the BTR scenario's vehicle in the lab", 30_000, () -> lab.btr() != null);
                String ip = lab.btr().watcher();
                int w = Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1)) - 100;
                String watcherName = Ui.edt(() -> BenchAccess.nameAt(rig.main(), ip));
                rig.check(watcherName != null, "the watcher's name: " + ip);
                rig.film.remark("The watcher: " + watcherName + " (drone " + (w + 1) + ")");

                // the pilot flies the watcher, and it is 250 m from its post when the scenario starts
                choosePhone(ui, rig, watcherName);
                int connectFrom = rig.log().size();
                pilot.connect();
                rig.radio.sticks(0, 0, 0, -1);
                // 2026-12-01 F-247 (fin-lab: ArduPilot armed 0.3 s on the PC's first frames, the F-082 hold disarmed it, and
                // the throttle went up on a disarmed drone): PREARM and ARM once the sticks are live, and only an arm that
                // lasts counts
                waitForLogSince(rig, connectFrom, "RC output enabled", 30_000);
                rig.radio.aux(3, 1); // PREARM
                Ui.pause(1500);
                rig.radio.aux(1, 1); // ARM, the throttle down
                for (int attempt = 0; attempt < 3; attempt++) {
                    long end = System.currentTimeMillis() + 5000;
                    while (System.currentTimeMillis() < end && !lab.armed(w)) Ui.pause(100);
                    if (armLasts(() -> lab.armed(w))) break;
                    rig.film.remark("Not armed (or not for long): ARM off and on again (" + (attempt + 1) + ")");
                    rig.radio.aux(1, -1);
                    Ui.pause(1500);
                    rig.radio.aux(1, 1);
                }
                pilot.until("the watcher armed, and staying armed", 20_000, () -> armLasts(() -> lab.armed(w)));
                rig.radio.sticks(0, 0, 0, 0.6);
                pilot.until("the watcher up past 15 m", 60_000, () -> lab.heightAboveHome(w) > 15);
                rig.radio.sticks(0, 0, 0, 0);
                double[] home = lab.home(w);
                double[] away = de.droiddrone.common.group.GeoLocal.offset(home[0], home[1], 0, 250);
                lab.flyTo(w, away[0], away[1], 40);
                pilot.until("the watcher 200 m from its post", 120_000, () -> fromHome(w, home) > 200);
                ui.shot("the watcher out, 250 m from its post");

                Ui.edt(() -> {
                    BenchAccess.openBtrScenario(rig.main());
                    return null;
                });
                ui.until("the BTR card", 10_000, () -> card(ui).contains("BTR SCENARIO"));
                // 2026-11-30, item 3 (lab-btr-out): since F-214 the card says it in the lab's own words, the watcher by its
                // short name ("Bravo flies home to its post"); the window's own "MOBILEBRAVO: FLYING HOME TO ITS POST" only
                // when the lab's state carries none. Either wording, and it must name this watcher.
                String fullName = watcherName.toUpperCase(java.util.Locale.ROOT), shortName = fullName.replaceAll("\\bMOBILE(?=[A-Z0-9])", "");
                ui.until("the card: the watcher flies home to its post", 30_000, () -> card(ui).contains(shortName + " FLIES HOME TO ITS POST")
                        || card(ui).contains(fullName + ": FLYING HOME TO ITS POST"));
                ui.shot("the card: flying home to its post");
                rig.check(!card(ui).contains("WATCH:"), "the BTR waits while it flies home");
                pilot.until("the watcher home on its post, landed, disarmed", 300_000,
                        () -> !lab.armed(w) && fromHome(w, home) < 15);
                rig.film.remark("Home: " + Math.round(fromHome(w, home)) + " m from its post");
                ui.until("WATCH (the three set up on their posts, the BTR set off)", 300_000, () -> card(ui).contains("WATCH:"));
                ui.shot("WATCH: the BTR drives");
                ui.until("the watcher's alert (CONNECT ON ITS ALERT)", 180_000, () -> card(ui).contains("ALERT ON"));
                ui.shot("the alert on the watcher, from its post");
                ui.front(ui.window("BTR scenario")); // the card over the map window (the map was in front: "can't click End")
                ui.click("End"); // the card closed, as a pilot ends the scenario (the next scene opens its own)
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** Metres between a drone and a place {lat, lon} (flat), MAX without its position. */
    private double fromHome(int d, double[] place) {
        double[] p = lab.position(d);
        return p == null ? Double.MAX_VALUE : dist(p[0], p[1], place[0], place[1]);
    }

    @Test
    void theArmingRulesOnRealArduPilot() throws Exception {
        try {
            withLab("lab-arming", 1).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticks(0, 0, 0, -1);
                rig.radio.aux(1, 1).aux(2, 1).aux(3, -1).aux(4, -1); // ARM ON from the start, POSHOLD, PREARM off
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> FleetScenario.rows(ui).size() >= 1);
                String name = nameOfRow(ui, FleetScenario.rows(ui).get(0));
                pilot.until("ArduPilot's position (it is up)", 120_000, () -> lab.position(0) != null);
                choosePhone(ui, rig, name);
                pilot.connect();
                // 2026-12-01 F-247 (fin-lab: armed on the PC's first frames, the FC's state not known yet): watched all the
                // while, not looked at once after 10 s - a short arm (lab-btr-out's 0.3 s) would pass that
                boolean everArmed = false;
                for (long end = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < end; ) {
                    everArmed |= lab.armed(0);
                    Ui.pause(100);
                }
                rig.check(!everArmed && !lab.armed(0), "an ARM switch already on at PILOT UAV does not arm the drone (F-082)");
                // F-247: said once the FC's first word is in (a phone app before pc.66: after its config read)
                rig.check(rig.loggedWithin("ARM refused: the ARM switch was already on", 10_000), "the pilot is told: the ARM switch was already on");
                ui.shot("ARM on at PILOT UAV: held off");

                rig.radio.aux(1, -1);
                Ui.pause(1500);
                rig.radio.sticks(0, 0, 0, 0.4); // throttle up
                rig.radio.aux(3, 1); // PREARM on
                Ui.pause(800);
                rig.radio.aux(1, 1);
                Ui.pause(6000);
                rig.check(!lab.armed(0), "ARM with the throttle up does not arm it");
                rig.check(rig.logged("ARM refused"), "the pilot is told why");
                ui.shot("ARM with the throttle up: held off");

                rig.radio.aux(1, -1).aux(3, -1);
                rig.radio.sticks(0, 0, 0, -1);
                Ui.pause(1500);
                rig.radio.aux(1, 1); // ARM without PREARM, throttle down
                Ui.pause(6000);
                rig.check(!lab.armed(0), "ARM without PREARM does not arm it (F-084: from the first ARM)");
                rig.check(rig.logged("ARM refused: PREARM is off"), "the pilot is told: PREARM is off");
                ui.shot("ARM without PREARM: held off");

                rig.radio.aux(1, -1);
                Ui.pause(1500);
                rig.radio.aux(3, 1);
                Ui.pause(800);
                rig.radio.aux(1, 1); // PREARM, then ARM, throttle down
                pilot.until("ArduPilot armed (PREARM, ARM, throttle down)", 15_000, () -> lab.armed(0));
                ui.shot("armed as it should be");
                Ui.pause(2000);
                rig.radio.aux(1, -1).aux(3, -1);
                pilot.until("disarmed by the ARM switch on the ground", 10_000, () -> !lab.armed(0));
                ui.front(rig.main());
                pilot.standby();
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /**
     * The 30-minute camera picture (I-012, 2026-11-25): a lab drone put to DEEP SLEEP from FLEET (checks in every
     * minute) sends its picture at a check-in; hovering its sign on the map shows it with its age. Q-1 (the pilot's
     * answer): a resting drone is not woken by a hover - in STANDBY too the hover shows its picture and asks for no
     * video; VIEW on the hover gets its live picture with LIVE.
     */
    @Test
    void aSleepingDronesPictureOnTheHoverAndLiveOnceAwake() throws Exception {
        try {
            withLab("lab-snapshot", 1).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> FleetScenario.rows(ui).size() >= 1);
                Component row = FleetScenario.rows(ui).get(0);
                String name = nameOfRow(ui, row);
                java.awt.Window mapWindow = ui.window("DRAUPNE Link map");
                ui.front(mapWindow);
                ui.clickAt(FleetScenario.rows(ui).get(0), 100, 15);
                @SuppressWarnings("rawtypes")
                JComboBox every = ui.first(JComboBox.class, c -> {
                    for (int i = 0; i < c.getItemCount(); i++) if ("EVERY 1M".equals(String.valueOf(c.getItemAt(i)))) return true;
                    return false;
                });
                ui.choose(every, "EVERY 1M");
                ui.click(inWindow(ui, mapWindow, "DEEP SLEEP"));
                rig.waitForLog(name + " took DEEP SLEEP", 90_000);
                ui.shot(name + " in DEEP SLEEP, checking in every minute");
                pilot.until("its camera picture from a check-in", 300_000, () -> Ui.edt(() -> BenchAccess.snapshotId(rig.main(), name)) >= 0);
                rig.film.remark("The picture id: " + Ui.edt(() -> BenchAccess.snapshotId(rig.main(), name)));

                // hover its sign on the map
                double[] at = lab.position(0);
                Component map = ui.first(Component.class, c -> c.getClass().getSimpleName().equals("MapView") && c.isShowing()
                        && javax.swing.SwingUtilities.getWindowAncestor(c) == mapWindow);
                ui.front(mapWindow);
                Point p = Ui.edt(() -> BenchAccess.onMap(map, at[0], at[1]));
                ui.hoverAt(map, p.x, p.y);
                ui.until("the hover view", 8000, () -> BenchAccess.hoverShows(rig.main()) != null);
                Ui.pause(3000);
                String shown = Ui.edt(() -> BenchAccess.hoverShows(rig.main()));
                rig.film.remark("The hover shows: " + shown);
                rig.check(shown != null && shown.startsWith("PICTURE"), "a sleeping drone's hover shows its camera picture with its age: " + shown);
                rig.check(!Ui.edt(() -> BenchAccess.hoverStreaming(rig.main())), "the hover asks a sleeping drone for no video (Q-1)");
                ui.shot("the hover: the sleeping drone's picture and its age");
                ui.hoverAt(map, 5, 5);
                Ui.pause(1500);

                // STANDBY at its next check-in: still resting - the hover shows its picture, asks for no video (Q-1)
                ui.front(mapWindow);
                ui.clickAt(FleetScenario.rows(ui).get(0), 100, 15);
                ui.click(inWindow(ui, mapWindow, "STANDBY"));
                rig.waitForLog(name + " took STANDBY", 120_000);
                Ui.pause(3000);
                ui.hoverAt(map, p.x, p.y);
                ui.until("the hover view", 8000, () -> BenchAccess.hoverShows(rig.main()) != null);
                Ui.pause(4000);
                String standby = Ui.edt(() -> BenchAccess.hoverShows(rig.main()));
                rig.film.remark("The hover of the drone in STANDBY shows: " + standby);
                rig.check(standby != null && !"LIVE".equals(standby) && !Ui.edt(() -> BenchAccess.hoverStreaming(rig.main())),
                        "a STANDBY drone's hover wakes nothing: " + standby);
                ui.shot("the hover of the drone in STANDBY: its picture, VIEW for live");
                // VIEW on the hover: its live video
                java.awt.Window hover = Ui.edt(() -> BenchAccess.hoverWindow(rig.main()));
                rig.check(hover != null, "the hover view is there");
                ui.click(inWindow(ui, hover, "VIEW"));
                ui.until("LIVE on the hover after VIEW", 30_000, () -> "LIVE".equals(BenchAccess.hoverShows(rig.main())));
                ui.shot("VIEW clicked: LIVE");
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** Metres between two places (flat, short distances). */
    static double dist(double lat1, double lon1, double lat2, double lon2) {
        double n = (lat2 - lat1) * 111_320.0, e = (lon2 - lon1) * 111_320.0 * Math.cos(Math.toRadians(lat1));
        return Math.hypot(n, e);
    }
}
